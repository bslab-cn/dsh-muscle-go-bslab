use std::collections::{HashMap, VecDeque};
use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

use bytes::Bytes;
use dsh_link_proto::{
    AttentionDigestWire, DirectEndpoint, MLNK_PROTOCOL_LABEL, compute_device_challenge_proof,
    constant_time_eq, seal_device_challenge,
};
use futures_util::{SinkExt, StreamExt};
use http::header::{
    AUTHORIZATION, CONNECTION, CONTENT_TYPE, SEC_WEBSOCKET_ACCEPT, SEC_WEBSOCKET_KEY, UPGRADE,
};
use http::{Method, Request, Response, StatusCode};
use http_body_util::{BodyExt, Full, Limited};
use hyper::body::Incoming;
use hyper::server::conn::http1;
use hyper::service::service_fn;
use hyper_util::rt::TokioIo;
use rand::RngCore;
use serde::Deserialize;
use serde_json::{Value, json};
use tokio::net::TcpListener;
use tokio::sync::{Mutex, Notify, Semaphore, mpsc, oneshot};
use tokio_tungstenite::WebSocketStream;
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::handshake::derive_accept_key;
use tokio_tungstenite::tungstenite::protocol::{Role, WebSocketConfig};
use uuid::Uuid;

use crate::config::RelayConfig;
use crate::store::{
    AuthPrincipal, PreseedFile, RegisterDeviceInput, RelayStore, StoreError, device_view,
    random_token_b64,
};

type WsStream = WebSocketStream<TokioIo<hyper::upgrade::Upgraded>>;
type BoxBody = Full<Bytes>;

const TUNNEL_QUEUE_CAPACITY: usize = 32;
const HOST_CTRL_QUEUE_CAPACITY: usize = 64;
const MAX_HTTP_BODY_BYTES: usize = 256 * 1024;
const MAX_WS_FRAME_BYTES: usize = 256 * 1024;
const MAX_DEVICE_CHALLENGES: usize = 128;
const DEVICE_CHALLENGE_TTL: Duration = Duration::from_secs(30);

fn ws_config() -> WebSocketConfig {
    let mut cfg = WebSocketConfig::default();
    cfg.max_message_size = Some(MAX_WS_FRAME_BYTES);
    cfg.max_frame_size = Some(MAX_WS_FRAME_BYTES);
    cfg
}

struct ActiveHost {
    generation: u64,
    ctrl_tx: mpsc::Sender<Message>,
}

struct PendingTunnel {
    host_device_id: String,
    ticket: String,
    host_ws_tx: Option<oneshot::Sender<WsStream>>,
    client_ws_tx: Option<oneshot::Sender<WsStream>>,
}

struct DeviceChallenge {
    device_id: String,
    nonce32: [u8; 32],
    expires_at: Instant,
}

impl Drop for DeviceChallenge {
    fn drop(&mut self) {
        for b in &mut self.nonce32 {
            unsafe { std::ptr::write_volatile(b, 0) };
        }
        std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
    }
}

const MAX_CHALLENGES_PER_DEVICE: usize = 4;
const LOGIN_RATE_WINDOW: Duration = Duration::from_secs(5 * 60);
const LOGIN_LOCKOUT_DURATION: Duration = Duration::from_secs(15 * 60);
const LOGIN_MAX_FAILURES_PER_IP: usize = 6;
const LOGIN_MAX_FAILURES_PER_ACCOUNT: usize = 10;
const MAX_TRACKED_LOGIN_KEYS: usize = 4096;
const MAX_CONCURRENT_PBKDF2: usize = 4;

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
enum IpRateKey {
    V4([u8; 4]),
    V6Prefix([u8; 8]),
}

impl IpRateKey {
    fn from_ip(ip: IpAddr) -> Self {
        match ip {
            IpAddr::V4(v4) => Self::V4(v4.octets()),
            IpAddr::V6(v6) => {
                if let Some(v4) = v6.to_ipv4_mapped() {
                    Self::V4(v4.octets())
                } else {
                    let octets = v6.octets();
                    let mut prefix = [0u8; 8];
                    prefix.copy_from_slice(&octets[..8]);
                    Self::V6Prefix(prefix)
                }
            }
        }
    }
}

struct LoginRateEntry {
    failures: VecDeque<Instant>,
    locked_until: Option<Instant>,
}

struct LoginRateTable<K: Eq + std::hash::Hash + Clone> {
    entries: HashMap<K, LoginRateEntry>,
}

impl<K: Eq + std::hash::Hash + Clone> LoginRateTable<K> {
    fn new() -> Self {
        Self {
            entries: HashMap::new(),
        }
    }

    fn check_locked(&mut self, key: &K, now: Instant) -> Option<u64> {
        let entry = self.entries.get_mut(key)?;
        if let Some(until) = entry.locked_until {
            if now < until {
                return Some(until.saturating_duration_since(now).as_secs().max(1));
            }
            entry.locked_until = None;
            entry.failures.clear();
        }
        None
    }

    fn record_failure(&mut self, key: K, max_failures: usize, now: Instant) {
        if self.entries.len() >= MAX_TRACKED_LOGIN_KEYS && !self.entries.contains_key(&key) {
            self.entries.retain(|_, e| {
                e.locked_until.is_some_and(|u| now < u)
                    || e.failures
                        .back()
                        .is_some_and(|t| now.saturating_duration_since(*t) < LOGIN_RATE_WINDOW)
            });
            if self.entries.len() >= MAX_TRACKED_LOGIN_KEYS {
                // Hard-bound table size: evict a non-locked entry first, else the earliest-expiring lock.
                let evict = self
                    .entries
                    .iter()
                    .find(|(_, e)| e.locked_until.is_none())
                    .map(|(k, _)| k.clone())
                    .or_else(|| {
                        self.entries
                            .iter()
                            .min_by_key(|(_, e)| e.locked_until)
                            .map(|(k, _)| k.clone())
                    });
                if let Some(evict_key) = evict {
                    self.entries.remove(&evict_key);
                }
            }
        }
        let entry = self.entries.entry(key).or_insert_with(|| LoginRateEntry {
            failures: VecDeque::new(),
            locked_until: None,
        });
        if entry.locked_until.is_some_and(|u| now < u) {
            return;
        }
        while let Some(&front) = entry.failures.front() {
            if now.saturating_duration_since(front) >= LOGIN_RATE_WINDOW {
                entry.failures.pop_front();
            } else {
                break;
            }
        }
        entry.failures.push_back(now);
        if entry.failures.len() >= max_failures {
            entry.locked_until = Some(now + LOGIN_LOCKOUT_DURATION);
            entry.failures.clear();
        }
    }

    fn clear_on_success(&mut self, key: &K) {
        if let Some(entry) = self.entries.get_mut(key)
            && entry.locked_until.is_none()
        {
            entry.failures.clear();
        }
    }
}

struct LoginRateLimiter {
    ips: LoginRateTable<IpRateKey>,
    accounts: LoginRateTable<String>,
}

impl LoginRateLimiter {
    fn new() -> Self {
        Self {
            ips: LoginRateTable::new(),
            accounts: LoginRateTable::new(),
        }
    }
}

struct ActiveTunnelHandle {
    host_device_id: String,
    client_device_id: String,
    cancel: Arc<Notify>,
}

pub(crate) struct RelayState {
    config: RelayConfig,
    store: Mutex<RelayStore>,
    conn_gen: AtomicU64,
    active_hosts: Mutex<HashMap<String, ActiveHost>>,
    active_tunnels: Mutex<HashMap<String, ActiveTunnelHandle>>,
    pending_tunnels: Mutex<HashMap<String, PendingTunnel>>,
    device_challenges: Mutex<HashMap<String, DeviceChallenge>>,
    login_limiter: Mutex<LoginRateLimiter>,
    pbkdf2_sem: Arc<Semaphore>,
}

impl RelayState {
    async fn kick_devices(&self, device_ids: &[String]) {
        if device_ids.is_empty() {
            return;
        }
        let hosts_to_kick: Vec<mpsc::Sender<Message>> = {
            let mut active = self.active_hosts.lock().await;
            let mut senders = Vec::new();
            for id in device_ids {
                if let Some(entry) = active.remove(id) {
                    senders.push(entry.ctrl_tx);
                }
            }
            senders
        };
        for tx in hosts_to_kick {
            let _ = tx.send(Message::Close(None)).await;
        }

        let tunnels_to_kick: Vec<Arc<Notify>> = {
            let mut tunnels = self.active_tunnels.lock().await;
            let keys: Vec<String> = tunnels
                .iter()
                .filter(|(_, t)| {
                    device_ids
                        .iter()
                        .any(|id| id == &t.host_device_id || id == &t.client_device_id)
                })
                .map(|(k, _)| k.clone())
                .collect();
            let mut out = Vec::with_capacity(keys.len());
            for k in keys {
                if let Some(h) = tunnels.remove(&k) {
                    out.push(h.cancel);
                }
            }
            out
        };
        for cancel in tunnels_to_kick {
            cancel.notify_waiters();
        }

        let mut pending = self.pending_tunnels.lock().await;
        pending.retain(|_, p| !device_ids.iter().any(|id| id == &p.host_device_id));
    }

    pub(crate) async fn handle_admin_op(&self, req: Value) -> Value {
        let op = req.get("op").and_then(Value::as_str).unwrap_or("");
        match op {
            "user.add" => {
                let email = req.get("email").and_then(Value::as_str).unwrap_or("");
                let password = req.get("password").and_then(Value::as_str).unwrap_or("");
                let mut store = self.store.lock().await;
                match store.create_or_update_user(email, password, false) {
                    Ok(user) => json!({
                        "ok": true,
                        "user": {
                            "id": user.id,
                            "email": user.email,
                            "createdAt": user.created_at,
                        }
                    }),
                    Err(e) => json!({ "ok": false, "error": e.to_string() }),
                }
            }
            "user.passwd" => {
                let email = req.get("email").and_then(Value::as_str).unwrap_or("");
                let password = req.get("password").and_then(Value::as_str).unwrap_or("");
                let mut store = self.store.lock().await;
                match store.update_user_password(email, password) {
                    Ok(user) => json!({
                        "ok": true,
                        "user": {
                            "id": user.id,
                            "email": user.email,
                        }
                    }),
                    Err(e) => json!({ "ok": false, "error": e.to_string() }),
                }
            }
            "user.list" => {
                let active = self.active_hosts.lock().await;
                let store = self.store.lock().await;
                let users = store.list_users_summary(|id| active.contains_key(id));
                json!({ "ok": true, "users": users })
            }
            "user.delete" => {
                let email = req.get("email").and_then(Value::as_str).unwrap_or("");
                let res = {
                    let mut store = self.store.lock().await;
                    store.delete_user(email)
                };
                match res {
                    Ok((user, removed_devices)) => {
                        self.kick_devices(&removed_devices).await;
                        json!({
                            "ok": true,
                            "user": {
                                "id": user.id,
                                "email": user.email,
                            },
                            "removedDevices": removed_devices,
                        })
                    }
                    Err(e) => json!({ "ok": false, "error": e.to_string() }),
                }
            }
            "devices.list" => {
                let email_filter = req.get("email").and_then(Value::as_str);
                let active = self.active_hosts.lock().await;
                let store = self.store.lock().await;
                let devices = store.list_devices_admin(email_filter, |id| active.contains_key(id));
                json!({ "ok": true, "devices": devices })
            }
            other => json!({ "ok": false, "error": format!("unknown admin op: {other}") }),
        }
    }
}

pub struct RelayServer {
    local_addr: SocketAddr,
    admin_socket: std::path::PathBuf,
    state: Arc<RelayState>,
    shutdown_tx: Option<oneshot::Sender<()>>,
    admin_shutdown_tx: Option<oneshot::Sender<()>>,
    join_handle: Option<tokio::task::JoinHandle<()>>,
    admin_handle: Option<tokio::task::JoinHandle<()>>,
}

impl RelayServer {
    pub async fn bind(config: RelayConfig) -> anyhow::Result<Self> {
        let mut store = RelayStore::open(
            &config.data_dir,
            config.pbkdf2_iterations,
            config.access_token_ttl_secs,
            config.refresh_token_ttl_secs,
        )?;
        if let (Some(email), Some(password)) = (&config.admin_email, &config.admin_password)
            && !email.trim().is_empty()
            && !password.is_empty()
        {
            store.ensure_user(email, password)?;
        }
        if let Some(preseed_path) = &config.preseed_file
            && preseed_path.exists()
        {
            let bytes = std::fs::read(preseed_path)?;
            let preseed: PreseedFile = serde_json::from_slice(&bytes)?;
            store.import_preseed(&preseed)?;
        }

        let admin_socket = crate::admin::admin_socket_path(&config.data_dir);
        let listener = TcpListener::bind(config.bind_addr).await?;
        let local_addr = listener.local_addr()?;
        let state = Arc::new(RelayState {
            config,
            store: Mutex::new(store),
            conn_gen: AtomicU64::new(1),
            active_hosts: Mutex::new(HashMap::new()),
            active_tunnels: Mutex::new(HashMap::new()),
            pending_tunnels: Mutex::new(HashMap::new()),
            device_challenges: Mutex::new(HashMap::new()),
            login_limiter: Mutex::new(LoginRateLimiter::new()),
            pbkdf2_sem: Arc::new(Semaphore::new(MAX_CONCURRENT_PBKDF2)),
        });

        #[cfg(unix)]
        let (admin_shutdown_tx, admin_handle) = {
            let (tx, rx) = oneshot::channel::<()>();
            let h = crate::admin::unix::start_admin_socket(
                admin_socket.clone(),
                Arc::clone(&state),
                rx,
            )
            .await?;
            (Some(tx), Some(h))
        };
        #[cfg(not(unix))]
        let (admin_shutdown_tx, admin_handle): (
            Option<oneshot::Sender<()>>,
            Option<tokio::task::JoinHandle<()>>,
        ) = (None, None);

        let (shutdown_tx, mut shutdown_rx) = oneshot::channel::<()>();
        let state_for_loop = Arc::clone(&state);
        let join_handle = tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = &mut shutdown_rx => break,
                    accept_res = listener.accept() => {
                        let Ok((stream, peer)) = accept_res else {
                            continue;
                        };
                        let _ = stream.set_nodelay(true);
                        let state = Arc::clone(&state_for_loop);
                        tokio::spawn(async move {
                            let io = TokioIo::new(stream);
                            let svc = service_fn(move |req| {
                                handle_http_request(Arc::clone(&state), peer, req)
                            });
                            let _ = http1::Builder::new()
                                .serve_connection(io, svc)
                                .with_upgrades()
                                .await;
                        });
                    }
                }
            }
        });

        Ok(Self {
            local_addr,
            admin_socket,
            state,
            shutdown_tx: Some(shutdown_tx),
            admin_shutdown_tx,
            join_handle: Some(join_handle),
            admin_handle,
        })
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    pub fn admin_socket_path(&self) -> &std::path::Path {
        &self.admin_socket
    }

    pub fn http_origin(&self) -> String {
        match self.local_addr {
            SocketAddr::V4(v4) => format!("http://{v4}"),
            SocketAddr::V6(v6) => format!("http://[{addr}]:{port}", addr = v6.ip(), port = v6.port()),
        }
    }

    pub fn ws_origin(&self) -> String {
        match self.local_addr {
            SocketAddr::V4(v4) => format!("ws://{v4}"),
            SocketAddr::V6(v6) => format!("ws://[{addr}]:{port}", addr = v6.ip(), port = v6.port()),
        }
    }

    pub async fn pending_tunnel_count(&self) -> usize {
        self.state.pending_tunnels.lock().await.len()
    }

    pub async fn shutdown(mut self) {
        if let Some(tx) = self.shutdown_tx.take() {
            let _ = tx.send(());
        }
        if let Some(tx) = self.admin_shutdown_tx.take() {
            let _ = tx.send(());
        }
        if let Some(jh) = self.join_handle.take() {
            let _ = jh.await;
        }
        if let Some(ah) = self.admin_handle.take() {
            let _ = ah.await;
        }
    }
}

impl Drop for RelayServer {
    fn drop(&mut self) {
        if let Some(tx) = self.shutdown_tx.take() {
            let _ = tx.send(());
        }
        if let Some(tx) = self.admin_shutdown_tx.take() {
            let _ = tx.send(());
        }
    }
}

fn json_response(status: StatusCode, body: Value) -> Response<BoxBody> {
    let bytes = serde_json::to_vec(&body).unwrap_or_else(|_| b"{}".to_vec());
    Response::builder()
        .status(status)
        .header(CONTENT_TYPE, "application/json; charset=utf-8")
        .body(Full::new(Bytes::from(bytes)))
        .unwrap()
}

fn error_response(status: StatusCode, code: &str, message: &str, retryable: bool) -> Response<BoxBody> {
    json_response(
        status,
        json!({
            "error": {
                "code": code,
                "message": message,
                "retryable": retryable,
            }
        }),
    )
}

fn map_store_error(err: StoreError) -> Response<BoxBody> {
    match err {
        StoreError::InvalidCredentials => {
            error_response(StatusCode::UNAUTHORIZED, "AUTH_INVALID", "invalid email or password", false)
        }
        StoreError::InvalidToken => {
            error_response(StatusCode::UNAUTHORIZED, "AUTH_INVALID", "invalid or expired token", false)
        }
        StoreError::TokenRevoked => {
            error_response(StatusCode::UNAUTHORIZED, "TOKEN_REVOKED", "refresh token replay detected; tokens revoked", false)
        }
        StoreError::NotFound(m) => error_response(StatusCode::NOT_FOUND, "NOT_FOUND", &m, false),
        StoreError::Forbidden(m) => error_response(StatusCode::FORBIDDEN, "FORBIDDEN", &m, false),
        StoreError::BadRequest(m) => error_response(StatusCode::BAD_REQUEST, "BAD_REQUEST", &m, false),
        StoreError::Io(e) => error_response(StatusCode::INTERNAL_SERVER_ERROR, "IO_ERROR", &e.to_string(), true),
        StoreError::Json(e) => error_response(StatusCode::INTERNAL_SERVER_ERROR, "JSON_ERROR", &e.to_string(), false),
    }
}

fn extract_bearer(req: &Request<Incoming>, query: &HashMap<String, String>) -> Option<String> {
    if let Some(hdr) = req.headers().get(AUTHORIZATION).and_then(|v| v.to_str().ok())
        && let Some(token) = hdr.strip_prefix("Bearer ").or_else(|| hdr.strip_prefix("bearer "))
    {
        let trimmed = token.trim();
        if !trimmed.is_empty() {
            return Some(trimmed.to_string());
        }
    }
    query.get("token").filter(|s| !s.is_empty()).cloned()
}

fn parse_query(req: &Request<Incoming>) -> HashMap<String, String> {
    let mut map = HashMap::new();
    if let Some(q) = req.uri().query() {
        for (k, v) in url::form_urlencoded::parse(q.as_bytes()) {
            map.insert(k.into_owned(), v.into_owned());
        }
    }
    map
}

async fn read_json_body(req: Request<Incoming>) -> Result<Value, Response<BoxBody>> {
    let limited = Limited::new(req.into_body(), MAX_HTTP_BODY_BYTES);
    let collected = match limited.collect().await {
        Ok(c) => c,
        Err(err) => {
            if err
                .downcast_ref::<http_body_util::LengthLimitError>()
                .is_some()
            {
                return Err(error_response(
                    StatusCode::PAYLOAD_TOO_LARGE,
                    "BODY_TOO_LARGE",
                    "request body exceeds 256 KiB",
                    false,
                ));
            }
            return Err(error_response(
                StatusCode::BAD_REQUEST,
                "BODY_READ_ERROR",
                &err.to_string(),
                false,
            ));
        }
    };
    let bytes = collected.to_bytes();
    serde_json::from_slice(&bytes)
        .map_err(|e| error_response(StatusCode::BAD_REQUEST, "INVALID_JSON", &e.to_string(), false))
}

fn validate_ws_upgrade_headers(req: &Request<Incoming>) -> Result<String, Response<BoxBody>> {
    let Some(ws_key) = req
        .headers()
        .get(SEC_WEBSOCKET_KEY)
        .and_then(|v| v.to_str().ok())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
    else {
        return Err(error_response(
            StatusCode::BAD_REQUEST,
            "WS_UPGRADE_REQUIRED",
            "missing Sec-WebSocket-Key header",
            false,
        ));
    };
    let upgrade_ok = req
        .headers()
        .get(UPGRADE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.trim().eq_ignore_ascii_case("websocket"));
    if !upgrade_ok {
        return Err(error_response(
            StatusCode::BAD_REQUEST,
            "WS_UPGRADE_REQUIRED",
            "missing or invalid Upgrade: websocket header",
            false,
        ));
    }
    let conn_ok = req
        .headers()
        .get_all(CONNECTION)
        .iter()
        .filter_map(|v| v.to_str().ok())
        .any(|v| v.split(',').any(|tok| tok.trim().eq_ignore_ascii_case("upgrade")));
    if !conn_ok {
        return Err(error_response(
            StatusCode::BAD_REQUEST,
            "WS_UPGRADE_REQUIRED",
            "missing or invalid Connection: upgrade header",
            false,
        ));
    }
    Ok(ws_key)
}

fn prepare_ws_upgrade<F, Fut>(req: Request<Incoming>, handler: F) -> Response<BoxBody>
where
    F: FnOnce(WsStream) -> Fut + Send + 'static,
    Fut: std::future::Future<Output = ()> + Send + 'static,
{
    prepare_ws_upgrade_with_headers(req, &[], handler, || {})
}

fn prepare_ws_upgrade_with_headers<F, Fut, G>(
    req: Request<Incoming>,
    extra_headers: &[(&str, &str)],
    handler: F,
    on_upgrade_fail: G,
) -> Response<BoxBody>
where
    F: FnOnce(WsStream) -> Fut + Send + 'static,
    Fut: std::future::Future<Output = ()> + Send + 'static,
    G: FnOnce() + Send + 'static,
{
    let ws_key = match validate_ws_upgrade_headers(&req) {
        Ok(k) => k,
        Err(resp) => {
            on_upgrade_fail();
            return resp;
        }
    };
    let accept = derive_accept_key(ws_key.as_bytes());
    let on_upgrade = hyper::upgrade::on(req);
    tokio::spawn(async move {
        match on_upgrade.await {
            Ok(upgraded) => {
                let ws = WebSocketStream::from_raw_socket(
                    TokioIo::new(upgraded),
                    Role::Server,
                    Some(ws_config()),
                )
                .await;
                handler(ws).await;
            }
            Err(_) => {
                on_upgrade_fail();
            }
        }
    });
    let mut builder = Response::builder()
        .status(StatusCode::SWITCHING_PROTOCOLS)
        .header(UPGRADE, "websocket")
        .header(CONNECTION, "Upgrade")
        .header(SEC_WEBSOCKET_ACCEPT, accept);
    for (k, v) in extra_headers {
        builder = builder.header(*k, *v);
    }
    builder.body(Full::new(Bytes::new())).unwrap()
}

fn extract_client_ip(peer: SocketAddr, req: &Request<Incoming>) -> IpAddr {
    // Only trust X-Forwarded-For when the direct TCP peer is loopback (e.g. local Caddy reverse proxy).
    if peer.ip().is_loopback() {
        for raw in req
            .headers()
            .get_all("x-forwarded-for")
            .iter()
            .rev()
            .filter_map(|v| v.to_str().ok())
        {
            // Use the rightmost entry (appended by our trusted local proxy) so client-supplied prefixes cannot spoof.
            if let Some(ip) = raw
                .rsplit(',')
                .map(str::trim)
                .find_map(|part| part.parse::<IpAddr>().ok())
            {
                return ip;
            }
        }
    }
    peer.ip()
}

fn rate_limited_response(retry_after_secs: u64, code: &str, message: &str) -> Response<BoxBody> {
    let bytes = serde_json::to_vec(&json!({
        "error": {
            "code": code,
            "message": message,
            "retryable": true,
            "retryAfterSecs": retry_after_secs,
        }
    }))
    .unwrap_or_else(|_| b"{}".to_vec());
    Response::builder()
        .status(StatusCode::TOO_MANY_REQUESTS)
        .header(CONTENT_TYPE, "application/json; charset=utf-8")
        .header("retry-after", retry_after_secs.to_string())
        .body(Full::new(Bytes::from(bytes)))
        .unwrap()
}

async fn handle_http_request(
    state: Arc<RelayState>,
    peer: SocketAddr,
    req: Request<Incoming>,
) -> Result<Response<BoxBody>, std::convert::Infallible> {
    let method = req.method().clone();
    let path = req.uri().path().to_string();
    let query = parse_query(&req);

    let resp = match (method, path.as_str()) {
        (Method::GET, "/health") => json_response(
            StatusCode::OK,
            json!({
                "ok": true,
                "protocol": MLNK_PROTOCOL_LABEL,
                "version": env!("CARGO_PKG_VERSION"),
            }),
        ),
        (Method::POST, "/api/v1/auth/password/login") => handle_login(state, peer, req).await,
        (Method::POST, "/api/v1/auth/device-challenge") => handle_device_challenge(state, req).await,
        (Method::POST, "/api/v1/auth/device-verify") => handle_device_verify(state, req).await,
        (Method::POST, "/api/v1/devices/register") => handle_register(state, req, &query).await,
        (Method::POST, "/api/v1/devices/token/refresh") => handle_refresh(state, req).await,
        (Method::GET, "/api/v1/hosts") => handle_list_hosts(state, &req, &query).await,
        (Method::GET, p) if p.starts_with("/api/v1/hosts/") => {
            let host_id = p.trim_start_matches("/api/v1/hosts/");
            handle_get_host(state, &req, &query, host_id).await
        }
        (Method::GET, "/ws/v2/host") => handle_ws_host(state, req, &query).await,
        (Method::GET, "/ws/v2/connect") => handle_ws_connect(state, req, &query).await,
        (Method::GET, "/ws/v2/tunnel") => handle_ws_tunnel(state, req, &query).await,
        _ => error_response(StatusCode::NOT_FOUND, "NOT_FOUND", "route not found", false),
    };
    Ok(resp)
}

async fn handle_login(
    state: Arc<RelayState>,
    peer: SocketAddr,
    req: Request<Incoming>,
) -> Response<BoxBody> {
    let client_ip = extract_client_ip(peer, &req);
    let ip_key = IpRateKey::from_ip(client_ip);
    let now = Instant::now();
    {
        let mut limiter = state.login_limiter.lock().await;
        if let Some(retry_secs) = limiter.ips.check_locked(&ip_key, now) {
            return rate_limited_response(
                retry_secs,
                "RATE_LIMITED",
                "too many failed login attempts from this source; try again later",
            );
        }
    }

    let body = match read_json_body(req).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let email = body
        .get("email")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let normalized_email = email.trim().to_ascii_lowercase();
    if !normalized_email.is_empty() {
        let mut limiter = state.login_limiter.lock().await;
        if let Some(retry_secs) = limiter.accounts.check_locked(&normalized_email, now) {
            return rate_limited_response(
                retry_secs,
                "RATE_LIMITED",
                "too many failed password attempts for this account; try again later",
            );
        }
    }

    let password = body
        .get("password")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_string();
    let challenge = {
        let store = state.store.lock().await;
        match store.prepare_password_challenge(&email) {
            Ok(c) => c,
            Err(e) => {
                let mut limiter = state.login_limiter.lock().await;
                let fail_now = Instant::now();
                limiter
                    .ips
                    .record_failure(ip_key, LOGIN_MAX_FAILURES_PER_IP, fail_now);
                if !normalized_email.is_empty() {
                    limiter.accounts.record_failure(
                        normalized_email,
                        LOGIN_MAX_FAILURES_PER_ACCOUNT,
                        fail_now,
                    );
                }
                return map_store_error(e);
            }
        }
    };

    let Ok(_permit) = Arc::clone(&state.pbkdf2_sem).try_acquire_owned() else {
        return rate_limited_response(
            3,
            "AUTH_BUSY",
            "authentication service is busy; retry shortly",
        );
    };

    let verified = tokio::task::spawn_blocking(move || {
        if challenge.verify(&password) {
            Some(challenge.user_id().to_string())
        } else {
            None
        }
    })
    .await
    .ok()
    .flatten();
    drop(_permit);

    let Some(user_id) = verified else {
        let mut limiter = state.login_limiter.lock().await;
        let fail_now = Instant::now();
        limiter
            .ips
            .record_failure(ip_key, LOGIN_MAX_FAILURES_PER_IP, fail_now);
        if !normalized_email.is_empty() {
            limiter.accounts.record_failure(
                normalized_email,
                LOGIN_MAX_FAILURES_PER_ACCOUNT,
                fail_now,
            );
        }
        return map_store_error(StoreError::InvalidCredentials);
    };
    {
        let mut limiter = state.login_limiter.lock().await;
        limiter.ips.clear_on_success(&ip_key);
        if !normalized_email.is_empty() {
            limiter.accounts.clear_on_success(&normalized_email);
        }
    }
    let mut store = state.store.lock().await;
    match store.issue_user_session(&user_id) {
        Ok((user, session_token)) => json_response(
            StatusCode::OK,
            json!({
                "user": { "id": user.id, "email": user.email },
                "sessionToken": session_token,
            }),
        ),
        Err(e) => map_store_error(e),
    }
}

async fn handle_device_challenge(
    state: Arc<RelayState>,
    req: Request<Incoming>,
) -> Response<BoxBody> {
    let body = match read_json_body(req).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let device_id = body
        .get("deviceId")
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("")
        .to_string();
    if device_id.is_empty() {
        return error_response(
            StatusCode::BAD_REQUEST,
            "BAD_REQUEST",
            "deviceId is required",
            false,
        );
    }

    let identity_key = {
        let store = state.store.lock().await;
        match store.get_device(&device_id) {
            Some(dev) if !dev.identity_key.trim().is_empty() => dev.identity_key.clone(),
            _ => {
                return error_response(
                    StatusCode::NOT_FOUND,
                    "DEVICE_NOT_REGISTERED",
                    "device is not registered on this relay",
                    false,
                );
            }
        }
    };

    let now = Instant::now();
    let expires_at = now + DEVICE_CHALLENGE_TTL;
    let challenge_id = format!("chl_{}", random_token_b64(16));
    let mut nonce32 = [0u8; 32];
    rand::rng().fill_bytes(&mut nonce32);

    // Enforce per-device and global challenge quotas BEFORE running asymmetric Noise_N
    // and never evict other devices' unexpired in-flight challenges.
    {
        let mut challenges = state.device_challenges.lock().await;
        challenges.retain(|_, c| c.expires_at > now);
        let per_device = challenges
            .values()
            .filter(|c| c.device_id == device_id)
            .count();
        if per_device >= MAX_CHALLENGES_PER_DEVICE || challenges.len() >= MAX_DEVICE_CHALLENGES {
            return error_response(
                StatusCode::TOO_MANY_REQUESTS,
                "RATE_LIMITED",
                "too many pending device challenges, please retry shortly",
                true,
            );
        }
        let sealed_nonce = match seal_device_challenge(&identity_key, &device_id, &nonce32) {
            Ok(s) => s,
            Err(e) => {
                return error_response(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "CHALLENGE_SEAL_FAILED",
                    &e.to_string(),
                    false,
                );
            }
        };
        challenges.insert(
            challenge_id.clone(),
            DeviceChallenge {
                device_id,
                nonce32,
                expires_at,
            },
        );
        json_response(
            StatusCode::OK,
            json!({
                "challengeId": challenge_id,
                "sealedNonce": sealed_nonce,
            }),
        )
    }
}

async fn handle_device_verify(
    state: Arc<RelayState>,
    req: Request<Incoming>,
) -> Response<BoxBody> {
    let body = match read_json_body(req).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let device_id = body
        .get("deviceId")
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    let challenge_id = body
        .get("challengeId")
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    let proof = body
        .get("proof")
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    if device_id.is_empty() || challenge_id.is_empty() || proof.is_empty() {
        return error_response(
            StatusCode::BAD_REQUEST,
            "BAD_REQUEST",
            "deviceId, challengeId, and proof are required",
            false,
        );
    }

    // Single-use atomic removal prevents challenge replay.
    let entry = {
        let mut challenges = state.device_challenges.lock().await;
        challenges.remove(challenge_id)
    };
    let Some(entry) = entry else {
        return error_response(
            StatusCode::UNAUTHORIZED,
            "CHALLENGE_INVALID",
            "challenge not found or already used",
            false,
        );
    };
    if entry.expires_at < Instant::now() {
        return error_response(
            StatusCode::UNAUTHORIZED,
            "CHALLENGE_EXPIRED",
            "challenge expired",
            true,
        );
    }
    if entry.device_id != device_id {
        return error_response(
            StatusCode::UNAUTHORIZED,
            "CHALLENGE_INVALID",
            "challenge deviceId mismatch",
            false,
        );
    }
    let expected = compute_device_challenge_proof(&entry.nonce32, challenge_id, device_id);
    if !constant_time_eq(expected.as_bytes(), proof.as_bytes()) {
        return error_response(
            StatusCode::UNAUTHORIZED,
            "PROOF_INVALID",
            "device challenge proof verification failed",
            false,
        );
    }

    let mut store = state.store.lock().await;
    match store.issue_device_tokens_for_existing(device_id) {
        Ok(tokens) => json_response(StatusCode::OK, json!({ "tokens": tokens })),
        Err(e) => map_store_error(e),
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RegisterPayloadWrapper {
    device: Option<RegisterDeviceInput>,
    device_id: Option<String>,
    role: Option<String>,
    name: Option<String>,
    platform: Option<String>,
    identity_key: Option<String>,
    client_version: Option<String>,
    harness_version: Option<String>,
    direct_endpoints: Option<Vec<DirectEndpoint>>,
}

async fn handle_register(
    state: Arc<RelayState>,
    req: Request<Incoming>,
    query: &HashMap<String, String>,
) -> Response<BoxBody> {
    let Some(token) = extract_bearer(&req, query) else {
        return error_response(StatusCode::UNAUTHORIZED, "AUTH_REQUIRED", "missing bearer token", false);
    };
    let body = match read_json_body(req).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let parsed: RegisterPayloadWrapper = match serde_json::from_value(body) {
        Ok(p) => p,
        Err(e) => return error_response(StatusCode::BAD_REQUEST, "INVALID_PAYLOAD", &e.to_string(), false),
    };
    let input = if let Some(dev) = parsed.device {
        dev
    } else {
        RegisterDeviceInput {
            device_id: parsed.device_id.unwrap_or_default(),
            role: parsed.role.unwrap_or_default(),
            name: parsed.name.unwrap_or_default(),
            platform: parsed.platform.unwrap_or_default(),
            identity_key: parsed.identity_key.unwrap_or_default(),
            client_version: parsed.client_version,
            harness_version: parsed.harness_version,
            direct_endpoints: parsed.direct_endpoints,
        }
    };

    let mut store = state.store.lock().await;
    let principal = match store.authenticate_bearer(&token) {
        Ok(p) => p,
        Err(e) => return map_store_error(e),
    };
    let (record, tokens) = match store.register_device(&principal, input) {
        Ok(v) => v,
        Err(e) => return map_store_error(e),
    };
    drop(store);
    let online = state.active_hosts.lock().await.contains_key(&record.device_id);
    json_response(
        StatusCode::OK,
        json!({
            "device": device_view(&record, online),
            "tokens": tokens,
        }),
    )
}

async fn handle_refresh(state: Arc<RelayState>, req: Request<Incoming>) -> Response<BoxBody> {
    let body = match read_json_body(req).await {
        Ok(b) => b,
        Err(r) => return r,
    };
    let device_id = body.get("deviceId").and_then(Value::as_str);
    let refresh_token = body
        .get("refreshToken")
        .and_then(Value::as_str)
        .unwrap_or("");
    if refresh_token.is_empty() {
        return error_response(StatusCode::BAD_REQUEST, "BAD_REQUEST", "missing refreshToken", false);
    }
    let mut store = state.store.lock().await;
    match store.refresh_tokens(device_id, refresh_token) {
        Ok(tokens) => json_response(StatusCode::OK, json!({ "tokens": tokens })),
        Err(e) => map_store_error(e),
    }
}

async fn authenticate_http(
    state: &RelayState,
    req: &Request<Incoming>,
    query: &HashMap<String, String>,
) -> Result<AuthPrincipal, Response<BoxBody>> {
    let Some(token) = extract_bearer(req, query) else {
        return Err(error_response(
            StatusCode::UNAUTHORIZED,
            "AUTH_REQUIRED",
            "missing bearer token",
            false,
        ));
    };
    let store = state.store.lock().await;
    store.authenticate_bearer(&token).map_err(map_store_error)
}

async fn handle_list_hosts(
    state: Arc<RelayState>,
    req: &Request<Incoming>,
    query: &HashMap<String, String>,
) -> Response<BoxBody> {
    let principal = match authenticate_http(&state, req, query).await {
        Ok(p) => p,
        Err(r) => return r,
    };
    let active = state.active_hosts.lock().await;
    let store = state.store.lock().await;
    let devices = store.list_hosts_for_user(&principal.user_id, |id| active.contains_key(id));
    json_response(StatusCode::OK, json!({ "devices": devices }))
}

async fn handle_get_host(
    state: Arc<RelayState>,
    req: &Request<Incoming>,
    query: &HashMap<String, String>,
    host_device_id: &str,
) -> Response<BoxBody> {
    let principal = match authenticate_http(&state, req, query).await {
        Ok(p) => p,
        Err(r) => return r,
    };
    let online = state.active_hosts.lock().await.contains_key(host_device_id);
    let store = state.store.lock().await;
    match store.get_host_for_user(&principal.user_id, host_device_id, online) {
        Ok(device) => json_response(StatusCode::OK, json!({ "device": device })),
        Err(e) => map_store_error(e),
    }
}

async fn handle_ws_host(
    state: Arc<RelayState>,
    req: Request<Incoming>,
    query: &HashMap<String, String>,
) -> Response<BoxBody> {
    let principal = match authenticate_http(&state, &req, query).await {
        Ok(p) => p,
        Err(r) => return r,
    };
    let (Some(host_device_id), Some(role)) = (principal.device_id, principal.device_role) else {
        return error_response(
            StatusCode::FORBIDDEN,
            "DEVICE_TOKEN_REQUIRED",
            "host control WS requires a host device access token",
            false,
        );
    };
    if role != "host" {
        return error_response(
            StatusCode::FORBIDDEN,
            "HOST_ROLE_REQUIRED",
            "only host devices may connect to /ws/v2/host",
            false,
        );
    }

    prepare_ws_upgrade(req, move |ws| {
        run_host_control_ws(state, host_device_id, ws)
    })
}

async fn run_host_control_ws(state: Arc<RelayState>, host_device_id: String, ws: WsStream) {
    let generation = state.conn_gen.fetch_add(1, Ordering::Relaxed);
    let (ctrl_tx, mut ctrl_rx) = mpsc::channel::<Message>(HOST_CTRL_QUEUE_CAPACITY);
    let (mut ws_tx, mut ws_rx) = ws.split();

    {
        let mut active = state.active_hosts.lock().await;
        active.insert(
            host_device_id.clone(),
            ActiveHost {
                generation,
                ctrl_tx,
            },
        );
    }
    state.store.lock().await.touch_device(&host_device_id);

    let heartbeat = Duration::from_secs(state.config.heartbeat_interval_secs.max(5));
    let stop_notify = Arc::new(Notify::new());
    let stop_writer = Arc::clone(&stop_notify);
    let writer = tokio::spawn(async move {
        let mut tick = tokio::time::interval(heartbeat);
        tick.tick().await;
        loop {
            tokio::select! {
                _ = stop_writer.notified() => break,
                _ = tick.tick() => {
                    if ws_tx.send(Message::Ping(Bytes::new())).await.is_err() {
                        break;
                    }
                }
                msg = ctrl_rx.recv() => {
                    match msg {
                        Some(m) => {
                            if ws_tx.send(m).await.is_err() {
                                break;
                            }
                        }
                        None => break,
                    }
                }
            }
        }
        let _ = ws_tx.close().await;
    });

    while let Some(Ok(msg)) = ws_rx.next().await {
        match msg {
            Message::Text(text) => {
                if let Ok(val) = serde_json::from_str::<Value>(&text) {
                    let direct_endpoints = val
                        .get("directEndpoints")
                        .and_then(|v| serde_json::from_value::<Vec<DirectEndpoint>>(v.clone()).ok());
                    let attention_digest = val
                        .get("attentionDigest")
                        .and_then(|v| serde_json::from_value::<AttentionDigestWire>(v.clone()).ok());
                    if direct_endpoints.is_some() || attention_digest.is_some() {
                        let _ = state.store.lock().await.update_host_status(
                            &host_device_id,
                            direct_endpoints,
                            attention_digest,
                        );
                    }
                }
            }
            Message::Binary(bin) => {
                if let Ok(val) = serde_json::from_slice::<Value>(&bin) {
                    let direct_endpoints = val
                        .get("directEndpoints")
                        .and_then(|v| serde_json::from_value::<Vec<DirectEndpoint>>(v.clone()).ok());
                    let attention_digest = val
                        .get("attentionDigest")
                        .and_then(|v| serde_json::from_value::<AttentionDigestWire>(v.clone()).ok());
                    if direct_endpoints.is_some() || attention_digest.is_some() {
                        let _ = state.store.lock().await.update_host_status(
                            &host_device_id,
                            direct_endpoints,
                            attention_digest,
                        );
                    }
                }
            }
            Message::Close(_) => break,
            Message::Ping(_) | Message::Pong(_) | Message::Frame(_) => {}
        }
    }

    stop_notify.notify_waiters();
    let _ = writer.await;

    // Generation guard: a stale socket closing must not mark a freshly reconnected host offline.
    let mut active = state.active_hosts.lock().await;
    if active
        .get(&host_device_id)
        .is_some_and(|h| h.generation == generation)
    {
        active.remove(&host_device_id);
    }
}

async fn handle_ws_connect(
    state: Arc<RelayState>,
    req: Request<Incoming>,
    query: &HashMap<String, String>,
) -> Response<BoxBody> {
    let principal = match authenticate_http(&state, &req, query).await {
        Ok(p) => p,
        Err(r) => return r,
    };
    let Some(host_device_id) = query.get("hostDeviceId").filter(|s| !s.is_empty()).cloned() else {
        return error_response(
            StatusCode::BAD_REQUEST,
            "MISSING_HOST_ID",
            "hostDeviceId query parameter required",
            false,
        );
    };
    let client_device_id = principal
        .device_id
        .clone()
        .unwrap_or_else(|| format!("client_{}", Uuid::new_v4().simple()));

    {
        let store = state.store.lock().await;
        if let Err(e) = store.get_host_for_user(&principal.user_id, &host_device_id, true) {
            return map_store_error(e);
        }
    }

    if let Err(resp) = validate_ws_upgrade_headers(&req) {
        return resp;
    }

    let Some(host_ctrl_tx) = state
        .active_hosts
        .lock()
        .await
        .get(&host_device_id)
        .map(|h| h.ctrl_tx.clone())
    else {
        return error_response(
            StatusCode::SERVICE_UNAVAILABLE,
            "HOST_OFFLINE",
            "target host is not connected to relay",
            true,
        );
    };

    let connection_id = Uuid::new_v4().to_string();
    let relay_ticket = random_token_b64(32);
    let (host_ws_tx, host_ws_rx) = oneshot::channel::<WsStream>();
    {
        let mut pending = state.pending_tunnels.lock().await;
        pending.insert(
            connection_id.clone(),
            PendingTunnel {
                host_device_id: host_device_id.clone(),
                ticket: relay_ticket.clone(),
                host_ws_tx: Some(host_ws_tx),
                client_ws_tx: None,
            },
        );
    }

    let notify_msg = json!({
        "type": "tunnel.request",
        "connectionId": connection_id,
        "clientDeviceId": client_device_id,
        "hostDeviceId": host_device_id,
        "relayTicket": relay_ticket,
    });
    if host_ctrl_tx
        .send(Message::Text(notify_msg.to_string().into()))
        .await
        .is_err()
    {
        state.pending_tunnels.lock().await.remove(&connection_id);
        return error_response(
            StatusCode::SERVICE_UNAVAILABLE,
            "HOST_OFFLINE",
            "failed to notify host control socket",
            true,
        );
    }

    let pair_timeout = Duration::from_secs(state.config.tunnel_pair_timeout_secs.max(2));
    // Guarantee no PendingTunnel can ever outlive pair_timeout even if HTTP upgrade stalls.
    let reaper_state = Arc::clone(&state);
    let reaper_conn_id = connection_id.clone();
    tokio::spawn(async move {
        tokio::time::sleep(pair_timeout).await;
        reaper_state
            .pending_tunnels
            .lock()
            .await
            .remove(&reaper_conn_id);
    });

    let conn_id_header = connection_id.clone();
    let fail_state = Arc::clone(&state);
    let fail_conn_id = connection_id.clone();
    let host_id_for_tunnel = host_device_id.clone();
    let client_id_for_tunnel = client_device_id.clone();
    prepare_ws_upgrade_with_headers(
        req,
        &[("X-MLNK-Connection-Id", conn_id_header.as_str())],
        move |client_ws| async move {
            let pair_res = tokio::time::timeout(pair_timeout, host_ws_rx).await;
            state.pending_tunnels.lock().await.remove(&connection_id);
            match pair_res {
                Ok(Ok(host_ws)) => {
                    let cancel = Arc::new(Notify::new());
                    state.active_tunnels.lock().await.insert(
                        connection_id.clone(),
                        ActiveTunnelHandle {
                            host_device_id: host_id_for_tunnel,
                            client_device_id: client_id_for_tunnel,
                            cancel: Arc::clone(&cancel),
                        },
                    );
                    bridge_binary_ws(client_ws, host_ws, cancel).await;
                    state.active_tunnels.lock().await.remove(&connection_id);
                }
                _ => {
                    let (mut tx, _) = client_ws.split();
                    let _ = tx.close().await;
                }
            }
        },
        move || {
            tokio::spawn(async move {
                fail_state
                    .pending_tunnels
                    .lock()
                    .await
                    .remove(&fail_conn_id);
            });
        },
    )
}

async fn handle_ws_tunnel(
    state: Arc<RelayState>,
    req: Request<Incoming>,
    query: &HashMap<String, String>,
) -> Response<BoxBody> {
    let connection_id = query.get("connectionId").cloned().unwrap_or_default();
    let role = query.get("role").cloned().unwrap_or_default();
    let host_device_id = query.get("hostDeviceId").cloned().unwrap_or_default();
    let ticket = query.get("ticket").cloned().unwrap_or_default();

    if connection_id.is_empty() || ticket.is_empty() || (role != "host" && role != "client") {
        return error_response(
            StatusCode::BAD_REQUEST,
            "INVALID_TUNNEL_PARAMS",
            "connectionId, role (host|client), and ticket are required",
            false,
        );
    }
    if let Err(resp) = validate_ws_upgrade_headers(&req) {
        return resp;
    }

    let mut pending = state.pending_tunnels.lock().await;
    let Some(entry) = pending.get_mut(&connection_id) else {
        return error_response(
            StatusCode::NOT_FOUND,
            "TUNNEL_NOT_FOUND",
            "pending tunnel expired or unknown",
            false,
        );
    };
    if (!host_device_id.is_empty() && entry.host_device_id != host_device_id)
        || !constant_time_eq(entry.ticket.as_bytes(), ticket.as_bytes())
    {
        return error_response(
            StatusCode::FORBIDDEN,
            "INVALID_TICKET",
            "invalid tunnel ticket or hostDeviceId",
            false,
        );
    }

    if role == "host" {
        let Some(host_tx) = entry.host_ws_tx.take() else {
            return error_response(
                StatusCode::CONFLICT,
                "TICKET_CONSUMED",
                "host tunnel ticket already consumed",
                false,
            );
        };
        if entry.client_ws_tx.is_none() {
            pending.remove(&connection_id);
        }
        drop(pending);
        prepare_ws_upgrade(req, move |host_ws| async move {
            let _ = host_tx.send(host_ws);
        })
    } else {
        let Some(client_tx) = entry.client_ws_tx.take() else {
            return error_response(
                StatusCode::CONFLICT,
                "TICKET_CONSUMED",
                "client tunnel slot unavailable",
                false,
            );
        };
        if entry.host_ws_tx.is_none() {
            pending.remove(&connection_id);
        }
        drop(pending);
        prepare_ws_upgrade(req, move |client_ws| async move {
            let _ = client_tx.send(client_ws);
        })
    }
}

/// Zero-copy bidirectional raw `Message::Binary` forwarding with bounded mpsc backpressure.
/// Relay never parses or decrypts `MLNK` Noise frames.
async fn bridge_binary_ws(client_ws: WsStream, host_ws: WsStream, cancel: Arc<Notify>) {
    let (c_tx, mut c_rx) = client_ws.split();
    let (h_tx, mut h_rx) = host_ws.split();

    let (to_host_tx, mut to_host_rx) = mpsc::channel::<Message>(TUNNEL_QUEUE_CAPACITY);
    let (to_client_tx, mut to_client_rx) = mpsc::channel::<Message>(TUNNEL_QUEUE_CAPACITY);

    let mut c_writer = c_tx;
    let c_write_task = tokio::spawn(async move {
        while let Some(msg) = to_client_rx.recv().await {
            if c_writer.send(msg).await.is_err() {
                break;
            }
        }
        let _ = c_writer.close().await;
    });

    let mut h_writer = h_tx;
    let h_write_task = tokio::spawn(async move {
        while let Some(msg) = to_host_rx.recv().await {
            if h_writer.send(msg).await.is_err() {
                break;
            }
        }
        let _ = h_writer.close().await;
    });

    let c_to_h = async {
        while let Some(Ok(msg)) = c_rx.next().await {
            match msg {
                Message::Binary(bin) => {
                    if to_host_tx.send(Message::Binary(bin)).await.is_err() {
                        break;
                    }
                }
                Message::Ping(p) => {
                    let _ = to_client_tx.send(Message::Pong(p)).await;
                }
                Message::Close(_) => {
                    let _ = to_host_tx.send(Message::Close(None)).await;
                    break;
                }
                Message::Text(_) | Message::Pong(_) | Message::Frame(_) => {}
            }
        }
    };

    let h_to_c = async {
        while let Some(Ok(msg)) = h_rx.next().await {
            match msg {
                Message::Binary(bin) => {
                    if to_client_tx.send(Message::Binary(bin)).await.is_err() {
                        break;
                    }
                }
                Message::Ping(p) => {
                    let _ = to_host_tx.send(Message::Pong(p)).await;
                }
                Message::Close(_) => {
                    let _ = to_client_tx.send(Message::Close(None)).await;
                    break;
                }
                Message::Text(_) | Message::Pong(_) | Message::Frame(_) => {}
            }
        }
    };

    tokio::select! {
        _ = cancel.notified() => {
            let _ = to_client_tx.send(Message::Close(None)).await;
            let _ = to_host_tx.send(Message::Close(None)).await;
        }
        _ = c_to_h => {}
        _ = h_to_c => {}
    }

    drop(to_host_tx);
    drop(to_client_tx);
    let _ = c_write_task.await;
    let _ = h_write_task.await;
}
