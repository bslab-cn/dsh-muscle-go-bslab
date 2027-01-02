use std::collections::{HashMap, HashSet};
use std::io::SeekFrom;
use std::net::{IpAddr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use dsh_link_proto::{
    BlobEvent, BoxFuture, CAP_DIRECT_QUIC_PUNCH_V1, DEFAULT_HANDSHAKE_TIMEOUT, DirectEndpoint,
    HandshakeInitMeta, HandshakeInitSecret, IdentityKeyPair as LinkIdentityKeyPair, LinkError,
    MLNK_PROTOCOL_LABEL, MuxHandler, MuxSession, PreparedQuicClientPunch, QuicPunchReq,
    QuicPunchResp, StreamPayload, TransportMode, WirePacket, client_handshake_channels,
    client_handshake_stream, client_quic_punch_connect, decode_packet, default_local_capabilities,
    encode_packet, hex_encode,
};
use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tokio::fs::OpenOptions;
use tokio::io::{AsyncSeekExt, AsyncWriteExt};
use tokio::sync::{broadcast, mpsc, oneshot, watch};
use tokio::task::JoinSet;
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use uuid::Uuid;

use crate::crypto::IdentityKeyPair;
use crate::error::{DshError, Result};
use crate::relay::{DISCONNECTED_EVENT, HostEvent};
use crate::rest::relay_v2_connect_ws_url;

pub const PHONE_PUSH_EVENT: &str = "muscle.phone.push";
pub const HAPPY_EYEBALLS_HEADSTART: Duration = Duration::from_millis(500);
pub const RELAY_TUNNEL_PING_INTERVAL: Duration = Duration::from_secs(25);
pub const RELAY_TUNNEL_LIVENESS_TIMEOUT: Duration = Duration::from_secs(65);
pub const RELAY_TUNNEL_WRITE_TIMEOUT: Duration = Duration::from_secs(10);
const DEFAULT_PHONE_PUSH_REPLY_TIMEOUT: Duration = Duration::from_secs(75);
const BLOB_PROGRESS_THROTTLE: Duration = Duration::from_millis(60);

fn phone_push_reply_timeout(payload: &Value) -> Duration {
    match payload.get("timeoutMs").and_then(Value::as_u64) {
        Some(ms) => Duration::from_millis(ms.saturating_add(5_000).clamp(15_000, 125_000)),
        None => DEFAULT_PHONE_PUSH_REPLY_TIMEOUT,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
struct LocalBlobResumeMeta {
    size: u64,
    mtime_ms: u64,
}

fn blob_meta_sidecar_path(dest: &Path) -> PathBuf {
    let mut path_os = dest.as_os_str().to_os_string();
    path_os.push(".mlnk-meta");
    PathBuf::from(path_os)
}

async fn read_blob_resume_meta(dest: &Path) -> Option<LocalBlobResumeMeta> {
    let raw = tokio::fs::read(blob_meta_sidecar_path(dest)).await.ok()?;
    serde_json::from_slice(&raw).ok()
}

async fn write_blob_resume_meta(dest: &Path, meta: &LocalBlobResumeMeta) {
    let sidecar = blob_meta_sidecar_path(dest);
    if let Ok(bytes) = serde_json::to_vec(meta) {
        let _ = tokio::fs::write(sidecar, bytes).await;
    }
}

async fn remove_blob_resume_meta(dest: &Path) {
    let _ = tokio::fs::remove_file(blob_meta_sidecar_path(dest)).await;
}

#[derive(Default)]
struct Utf8StreamDecoder {
    carry: Vec<u8>,
}

impl Utf8StreamDecoder {
    fn push(&mut self, chunk: &[u8]) -> String {
        if chunk.is_empty() {
            return String::new();
        }
        let input = if self.carry.is_empty() {
            std::borrow::Cow::Borrowed(chunk)
        } else {
            let mut combined = std::mem::take(&mut self.carry);
            combined.extend_from_slice(chunk);
            std::borrow::Cow::Owned(combined)
        };
        let bytes = input.as_ref();
        let mut out = String::new();
        let mut cursor = 0;
        while cursor < bytes.len() {
            match std::str::from_utf8(&bytes[cursor..]) {
                Ok(valid) => {
                    out.push_str(valid);
                    break;
                }
                Err(err) => {
                    let valid_up_to = err.valid_up_to();
                    if valid_up_to > 0 {
                        out.push_str(
                            std::str::from_utf8(&bytes[cursor..cursor + valid_up_to]).unwrap(),
                        );
                        cursor += valid_up_to;
                    }
                    match err.error_len() {
                        Some(bad_len) => {
                            out.push('\u{FFFD}');
                            cursor += bad_len;
                        }
                        None => {
                            // Save incomplete trailing UTF-8 sequence (1..=3 bytes) for the next frame.
                            self.carry.extend_from_slice(&bytes[cursor..]);
                            break;
                        }
                    }
                }
            }
        }
        out
    }

    fn flush(&mut self) -> String {
        if self.carry.is_empty() {
            String::new()
        } else {
            let rest = std::mem::take(&mut self.carry);
            String::from_utf8_lossy(&rest).into_owned()
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct PairingHint {
    pub host_device_id: Option<String>,
    pub pairing_token: Option<String>,
    pub direct_endpoints: Vec<DirectEndpoint>,
    pub protocol: Option<String>,
}

#[derive(Debug, Clone)]
pub struct BlobFileSummary {
    pub total_bytes: u64,
    pub sha256: String,
    pub route: String,
    pub mtime_ms: u64,
}

#[derive(Debug, Clone, Default)]
pub struct SessionTransportStats {
    pub route: String,
    pub protocol: String,
    pub deflate_enabled: bool,
    pub rtt_ms: Option<u64>,
    pub tx_wire_bytes: u64,
    pub rx_wire_bytes: u64,
    pub tx_raw_bytes: u64,
    pub rx_raw_bytes: u64,
    pub resume_supported: bool,
    pub quic_punch_supported: bool,
}

pub fn map_link_error(err: LinkError) -> DshError {
    match err {
        LinkError::Rpc {
            code,
            message,
            retryable,
        } => DshError::Rpc {
            code,
            message,
            retryable,
        },
        LinkError::Blob {
            code,
            message,
            retryable,
        } => DshError::Rpc {
            code,
            message,
            retryable,
        },
        LinkError::HandshakeRejected { code, message } => DshError::Crypto { code, message },
        LinkError::Protocol { code, message } => DshError::Protocol { code, message },
        LinkError::Timeout(msg) => DshError::Timeout(msg),
        LinkError::ConnectionClosed(msg) => DshError::Disconnected(msg),
        LinkError::Io(e) => DshError::Network(e.to_string()),
        LinkError::InvalidArgument(msg) => DshError::Protocol {
            code: "INVALID_ARGUMENT".into(),
            message: msg,
        },
        LinkError::Crypto { code, message } => DshError::Crypto { code, message },
    }
}

pub fn parse_direct_endpoint(raw: &str) -> Option<DirectEndpoint> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let addr: SocketAddr = trimmed.parse().ok()?;
    let (family, scope) = match addr.ip() {
        IpAddr::V4(v4) => {
            let scope = if v4.is_private() || v4.is_loopback() || v4.is_link_local() {
                "lan"
            } else {
                "global"
            };
            ("ipv4", scope)
        }
        IpAddr::V6(v6) => {
            let is_ula = (v6.segments()[0] & 0xfe00) == 0xfc00;
            let scope = if v6.is_loopback() || is_ula {
                "lan"
            } else {
                "global"
            };
            ("ipv6", scope)
        }
    };
    Some(DirectEndpoint {
        addr: addr.to_string(),
        family: family.to_string(),
        scope: scope.to_string(),
    })
}

fn endpoint_priority(ep: &DirectEndpoint) -> u8 {
    match (ep.family.as_str(), ep.scope.as_str()) {
        ("ipv4", "lan") => 0,
        ("ipv6", "global") => 1,
        ("ipv6", "lan") => 2,
        ("ipv4", "global") => 3,
        _ => 4,
    }
}

/// Merge, deduplicate, and prioritize candidate direct endpoints:
/// LAN IPv4 -> Global IPv6 -> LAN IPv6 -> Global IPv4.
pub fn merge_and_order_endpoints(
    peer_endpoints: &[DirectEndpoint],
    hint_endpoints: &[DirectEndpoint],
) -> Vec<DirectEndpoint> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for ep in peer_endpoints.iter().chain(hint_endpoints.iter()) {
        let trimmed = ep.addr.trim();
        if trimmed.is_empty() {
            continue;
        }
        let Ok(parsed) = trimmed.parse::<SocketAddr>() else {
            continue;
        };
        let key = parsed.to_string();
        if seen.insert(key.clone()) {
            out.push(DirectEndpoint {
                addr: key,
                family: ep.family.clone(),
                scope: ep.scope.clone(),
            });
        }
    }
    out.sort_by_key(endpoint_priority);
    out
}

fn classify_direct_route(addr: SocketAddr) -> &'static str {
    match addr.ip() {
        IpAddr::V4(_) => "direct_lan",
        IpAddr::V6(_) => "direct_ipv6",
    }
}

fn endpoint_timeout(endpoint: &str) -> Duration {
    match endpoint {
        "speech/transcribe" => Duration::from_secs(185),
        "officeKit/render" | "officeToPdf/render" | "fileUploads/upload" => {
            Duration::from_secs(95)
        }
        _ => Duration::from_secs(65),
    }
}

struct SharedClientState {
    events_tx: broadcast::Sender<HostEvent>,
    pending_phone_pushes: Mutex<HashMap<String, oneshot::Sender<Value>>>,
}

struct ClientMuxHandler {
    shared: Arc<SharedClientState>,
}

impl MuxHandler for ClientMuxHandler {
    fn handle_phone_push(
        &self,
        _session: MuxSession,
        _channel_id: u32,
        payload: Value,
    ) -> BoxFuture<'static, Value> {
        let shared = Arc::clone(&self.shared);
        Box::pin(async move {
            let push_id = Uuid::new_v4().to_string();
            let (tx, rx) = oneshot::channel::<Value>();
            shared
                .pending_phone_pushes
                .lock()
                .unwrap()
                .insert(push_id.clone(), tx);

            let reply_timeout = phone_push_reply_timeout(&payload);
            let _ = shared.events_tx.send(HostEvent {
                event: PHONE_PUSH_EVENT.to_string(),
                data: json!({
                    "pushId": push_id,
                    "command": payload,
                }),
            });

            match tokio::time::timeout(reply_timeout, rx).await {
                Ok(Ok(val)) => val,
                Ok(Err(_)) => json!({
                    "ok": false,
                    "error": "phone_push_cancelled",
                }),
                Err(_) => {
                    shared.pending_phone_pushes.lock().unwrap().remove(&push_id);
                    json!({
                        "ok": false,
                        "error": "phone_push_timeout",
                    })
                }
            }
        })
    }

    fn on_close(&self, _connection_id: String, reason: String) {
        self.shared.pending_phone_pushes.lock().unwrap().clear();
        let _ = self.shared.events_tx.send(HostEvent {
            event: DISCONNECTED_EVENT.to_string(),
            data: json!({ "reason": reason }),
        });
    }
}

pub struct MuscleLinkClientSession {
    pub connection_id: String,
    pub host_device_id: String,
    pub route: String,
    pub peer_addr: Option<SocketAddr>,
    pub capabilities: Vec<String>,
    session: MuxSession,
    shared: Arc<SharedClientState>,
    open_streams: Arc<Mutex<HashMap<String, u32>>>,
    last_seen_seq: Arc<AtomicU64>,
    local_keys: LinkIdentityKeyPair,
    host_identity_key: String,
    client_device_id: String,
    client_name: String,
    client_version: String,
    advertise_loopback_punch: bool,
}

struct ConnectWinner {
    session: MuxSession,
    route: String,
    peer_addr: Option<SocketAddr>,
    connection_id: String,
    shared: Arc<SharedClientState>,
    adopted: bool,
}

impl ConnectWinner {
    fn new(
        session: MuxSession,
        route: String,
        peer_addr: Option<SocketAddr>,
        connection_id: String,
        shared: Arc<SharedClientState>,
    ) -> Self {
        Self {
            session,
            route,
            peer_addr,
            connection_id,
            shared,
            adopted: false,
        }
    }
}

impl Drop for ConnectWinner {
    fn drop(&mut self) {
        if !self.adopted {
            self.session.close();
        }
    }
}

pub struct MuscleLinkConnectParams<'a> {
    pub server_origin: &'a str,
    pub client_device_id: &'a str,
    pub client_name: &'a str,
    pub client_version: &'a str,
    pub access_token: &'a str,
    pub local_keys: &'a IdentityKeyPair,
    pub host_device_id: &'a str,
    pub host_identity_key: &'a str,
    pub direct_endpoints: Vec<DirectEndpoint>,
    pub pairing_token: Option<String>,
}

impl MuscleLinkClientSession {
    /// Connects to a `mlnk-v1` host using a 500ms Happy Eyeballs 3-way race:
    /// 1. All candidate direct endpoints (IPv4 LAN + IPv6 global) race concurrently.
    /// 2. If a direct Noise IK handshake completes within 500ms, it wins immediately.
    /// 3. If 500ms elapses (or every direct attempt fails sooner), the `/ws/v2/connect`
    ///    binary relay tunnel joins the race; the first winner aborts the rest.
    pub async fn connect(params: MuscleLinkConnectParams<'_>) -> Result<Self> {
        let local_kp = LinkIdentityKeyPair::from_base64url(
            &params.local_keys.private_key_b64(),
            &params.local_keys.public_key_b64(),
        )
        .map_err(map_link_error)?;

        let ordered_direct = merge_and_order_endpoints(&params.direct_endpoints, &[]);
        let mut race_set: JoinSet<Result<ConnectWinner>> = JoinSet::new();

        for ep in &ordered_direct {
            let Ok(addr) = ep.addr.parse::<SocketAddr>() else {
                continue;
            };
            let local_kp = local_kp.clone();
            let host_pub = params.host_identity_key.to_string();
            let host_id = params.host_device_id.to_string();
            let client_id = params.client_device_id.to_string();
            let client_name = params.client_name.to_string();
            let client_version = params.client_version.to_string();
            let pairing_token = params.pairing_token.clone();

            race_set.spawn(async move {
                connect_direct_one(
                    addr,
                    &local_kp,
                    &host_pub,
                    &host_id,
                    &client_id,
                    &client_name,
                    &client_version,
                    pairing_token,
                )
                .await
            });
        }

        let mut last_direct_err: Option<DshError> = None;
        let mut winner: Option<ConnectWinner> = None;

        // Phase 1: 500ms direct head-start window (skipped immediately when no direct candidates).
        if !race_set.is_empty() {
            let deadline = tokio::time::Instant::now() + HAPPY_EYEBALLS_HEADSTART;
            while !race_set.is_empty() {
                match tokio::time::timeout_at(deadline, race_set.join_next()).await {
                    Ok(Some(Ok(Ok(win)))) => {
                        winner = Some(win);
                        break;
                    }
                    Ok(Some(Ok(Err(err)))) => {
                        tracing::debug!("mlnk direct candidate failed: {err}");
                        last_direct_err = Some(err);
                    }
                    Ok(Some(Err(join_err))) => {
                        last_direct_err = Some(DshError::Network(join_err.to_string()));
                    }
                    Ok(None) => break,
                    Err(_) => break,
                }
            }
        }

        if let Some(mut win) = winner {
            win.adopted = true;
            race_set.abort_all();
            while race_set.try_join_next().is_some() {}
            return Ok(Self::from_winner(win, &params, local_kp));
        }

        // Phase 2: launch binary WebSocket relay and race against any still-in-flight direct attempts.
        let relay_origin = params.server_origin.to_string();
        let access_token = params.access_token.to_string();
        let host_pub = params.host_identity_key.to_string();
        let host_id = params.host_device_id.to_string();
        let client_id = params.client_device_id.to_string();
        let client_name = params.client_name.to_string();
        let client_version = params.client_version.to_string();
        let pairing_token = params.pairing_token.clone();
        let local_kp_relay = local_kp.clone();

        let mut relay_err: Option<DshError> = None;
        let relay_handle = race_set.spawn(async move {
            connect_relay_one(
                &relay_origin,
                &access_token,
                &local_kp_relay,
                &host_pub,
                &host_id,
                &client_id,
                &client_name,
                &client_version,
                pairing_token,
            )
            .await
        });
        let relay_task_id = relay_handle.id();

        while let Some(joined) = race_set.join_next_with_id().await {
            match joined {
                Ok((_, Ok(mut win))) => {
                    win.adopted = true;
                    race_set.abort_all();
                    while race_set.try_join_next().is_some() {}
                    return Ok(Self::from_winner(win, &params, local_kp));
                }
                Ok((id, Err(err))) => {
                    if id == relay_task_id {
                        relay_err = Some(err);
                    } else {
                        last_direct_err = Some(err);
                    }
                }
                Err(join_err) => {
                    last_direct_err = Some(DshError::Network(join_err.to_string()));
                }
            }
        }

        Err(relay_err
            .or(last_direct_err)
            .unwrap_or_else(|| DshError::Disconnected("无法建立 Muscle Link 连接".into())))
    }

    /// Cloud-independent LAN-first direct connect: races TCP `Noise_IK` against all known
    /// candidate LAN endpoints AND simultaneously sends a zero-leak UDP `MLKD` discovery probe.
    /// Any freshly discovered live `SocketAddr` joins the race immediately.
    /// Makes ZERO cloud HTTP or relay WebSocket requests.
    #[allow(clippy::too_many_arguments)]
    pub async fn connect_direct_first(
        server_origin: &str,
        client_device_id: &str,
        client_name: &str,
        client_version: &str,
        local_keys: &IdentityKeyPair,
        host_device_id: &str,
        host_identity_key: &str,
        candidate_endpoints: Vec<DirectEndpoint>,
        pairing_token: Option<String>,
        discovery_port: u16,
        discovery_target_override: Option<SocketAddr>,
        budget: Duration,
    ) -> Result<Self> {
        let local_kp = LinkIdentityKeyPair::from_base64url(
            &local_keys.private_key_b64(),
            &local_keys.public_key_b64(),
        )
        .map_err(map_link_error)?;

        let ordered_direct = merge_and_order_endpoints(&candidate_endpoints, &[]);
        let mut spawned_addrs: HashSet<SocketAddr> = HashSet::new();
        let mut hint_ips: Vec<IpAddr> = Vec::new();
        let mut race_set: JoinSet<Result<ConnectWinner>> = JoinSet::new();

        for ep in &ordered_direct {
            let Ok(addr) = ep.addr.parse::<SocketAddr>() else {
                continue;
            };
            if !hint_ips.contains(&addr.ip()) {
                hint_ips.push(addr.ip());
            }
            if !spawned_addrs.insert(addr) {
                continue;
            }
            let local_kp = local_kp.clone();
            let host_pub = host_identity_key.to_string();
            let host_id = host_device_id.to_string();
            let client_id = client_device_id.to_string();
            let client_name = client_name.to_string();
            let client_version = client_version.to_string();
            let pairing_token = pairing_token.clone();

            race_set.spawn(async move {
                connect_direct_one(
                    addr,
                    &local_kp,
                    &host_pub,
                    &host_id,
                    &client_id,
                    &client_name,
                    &client_version,
                    pairing_token,
                )
                .await
            });
        }

        let deadline = tokio::time::Instant::now() + budget;
        let discover_timeout = budget.min(Duration::from_millis(350));
        let discover_fut = crate::lan_discover::discover_lan_host_with_override(
            host_device_id,
            host_identity_key,
            &hint_ips,
            discovery_port,
            discovery_target_override,
            discover_timeout,
        );
        tokio::pin!(discover_fut);
        let mut discover_done = false;
        let mut last_err: Option<DshError> = None;

        loop {
            if race_set.is_empty() && discover_done {
                break;
            }
            tokio::select! {
                _ = tokio::time::sleep_until(deadline) => {
                    last_err.get_or_insert_with(|| DshError::Timeout("LAN direct connect timed out".into()));
                    break;
                }
                disc = &mut discover_fut, if !discover_done => {
                    discover_done = true;
                    if let Some(addr) = disc && spawned_addrs.insert(addr) {
                        let local_kp = local_kp.clone();
                        let host_pub = host_identity_key.to_string();
                        let host_id = host_device_id.to_string();
                        let client_id = client_device_id.to_string();
                        let client_name = client_name.to_string();
                        let client_version = client_version.to_string();
                        let pairing_token = pairing_token.clone();

                        race_set.spawn(async move {
                            connect_direct_one(
                                addr,
                                &local_kp,
                                &host_pub,
                                &host_id,
                                &client_id,
                                &client_name,
                                &client_version,
                                pairing_token,
                            )
                            .await
                        });
                    }
                }
                joined = race_set.join_next(), if !race_set.is_empty() => {
                    match joined {
                        Some(Ok(Ok(mut win))) => {
                            win.adopted = true;
                            race_set.abort_all();
                            while race_set.try_join_next().is_some() {}
                            let params = MuscleLinkConnectParams {
                                server_origin,
                                client_device_id,
                                client_name,
                                client_version,
                                access_token: "",
                                local_keys,
                                host_device_id,
                                host_identity_key,
                                direct_endpoints: Vec::new(),
                                pairing_token: None,
                            };
                            return Ok(Self::from_winner(win, &params, local_kp));
                        }
                        Some(Ok(Err(err))) => {
                            tracing::debug!("mlnk offline LAN candidate failed: {err}");
                            last_err = Some(err);
                        }
                        Some(Err(join_err)) => {
                            last_err = Some(DshError::Network(join_err.to_string()));
                        }
                        None => {}
                    }
                }
            }
        }

        race_set.abort_all();
        while race_set.try_join_next().is_some() {}
        Err(last_err.unwrap_or_else(|| DshError::Disconnected("未能在局域网发现目标主机".into())))
    }

    fn from_winner(
        mut win: ConnectWinner,
        params: &MuscleLinkConnectParams<'_>,
        local_keys: LinkIdentityKeyPair,
    ) -> Self {
        win.adopted = true;
        let mut capabilities = vec![
            "mlnk.v1".to_string(),
            "blob.binary.v1".to_string(),
            "phone.push.v1".to_string(),
            "rescue.terminal.v1".to_string(),
        ];
        for cap in &win.session.meta().negotiated_capabilities {
            if !capabilities.iter().any(|c| c == cap) {
                capabilities.push(cap.clone());
            }
        }
        let advertise_loopback_punch = url::Url::parse(params.server_origin)
            .ok()
            .and_then(|u| u.host_str().map(ToString::to_string))
            .is_some_and(|h| {
                h == "localhost"
                    || h == "127.0.0.1"
                    || h == "::1"
                    || h == "[::1]"
            });
        Self {
            connection_id: win.connection_id.clone(),
            host_device_id: params.host_device_id.to_string(),
            route: win.route.clone(),
            peer_addr: win.peer_addr,
            capabilities,
            session: win.session.clone(),
            shared: Arc::clone(&win.shared),
            open_streams: Arc::new(Mutex::new(HashMap::new())),
            last_seen_seq: Arc::new(AtomicU64::new(0)),
            local_keys,
            host_identity_key: params.host_identity_key.to_string(),
            client_device_id: params.client_device_id.to_string(),
            client_name: params.client_name.to_string(),
            client_version: params.client_version.to_string(),
            advertise_loopback_punch,
        }
    }

    pub fn quic_punch_supported(&self) -> bool {
        self.session.has_capability(CAP_DIRECT_QUIC_PUNCH_V1)
    }

    /// Negotiates an ephemeral bidirectional QUIC hole-punched tunnel via the active
    /// relay control session (zero permanent public host ports, pinned TLS 1.3 cert + Noise IK).
    pub async fn try_open_quic_punch(
        &self,
        purpose: &str,
        timeout: Duration,
    ) -> Result<(MuxSession, SocketAddr, String)> {
        if !self.quic_punch_supported() {
            return Err(DshError::Protocol {
                code: "QUIC_PUNCH_UNSUPPORTED".into(),
                message: "host did not negotiate direct.quic.punch.v1".into(),
            });
        }
        let prepared = PreparedQuicClientPunch::prepare(self.advertise_loopback_punch)
            .map_err(map_link_error)?;
        let punch_nonce = dsh_link_proto::quic_punch::generate_punch_nonce();
        let req = QuicPunchReq {
            client_endpoints: prepared.client_endpoints.clone(),
            punch_nonce: punch_nonce.clone(),
            purpose: purpose.to_string(),
        };
        let req_val = serde_json::to_value(&req).map_err(|e| DshError::Protocol {
            code: "JSON_ENCODE_ERROR".into(),
            message: e.to_string(),
        })?;
        let resp_val = self
            .session
            .rpc_call("direct.quic.punch", req_val, timeout.max(Duration::from_secs(2)))
            .await
            .map_err(map_link_error)?;
        let resp: QuicPunchResp =
            serde_json::from_value(resp_val).map_err(|e| DshError::Protocol {
                code: "INVALID_QUIC_PUNCH_RESP".into(),
                message: e.to_string(),
            })?;
        let handler = Arc::new(ClientMuxHandler {
            shared: Arc::clone(&self.shared),
        });
        let (q_session, peer_addr) = client_quic_punch_connect(
            prepared,
            &resp.host_endpoints,
            &resp.server_cert_sha256,
            &punch_nonce,
            &self.local_keys,
            &self.host_identity_key,
            &self.host_device_id,
            &self.client_device_id,
            &self.client_name,
            &self.client_version,
            None,
            timeout,
            handler,
        )
        .await
        .map_err(map_link_error)?;
        let route = if peer_addr.is_ipv6() {
            "direct_quic_ipv6".to_string()
        } else {
            "direct_quic_lan".to_string()
        };
        Ok((q_session, peer_addr, route))
    }

    /// Non-blocking convenience probe returning whether a direct QUIC punch succeeds.
    pub async fn try_upgrade_session_quic(&self) -> Result<String> {
        let (q_session, _addr, route) = self
            .try_open_quic_punch("probe", Duration::from_millis(1600))
            .await?;
        q_session.close();
        Ok(route)
    }

    pub fn peer_resume_token(&self) -> Option<&str> {
        self.session.peer_resume_token()
    }

    pub fn last_seen_seq(&self) -> u64 {
        self.last_seen_seq.load(Ordering::Relaxed)
    }

    pub fn deflate_enabled(&self) -> bool {
        self.session.deflate_enabled()
    }

    pub fn resume_supported(&self) -> bool {
        self.session.resume_supported()
    }

    pub async fn resume_session(&self, token: &str, last_seen_seq: u64) -> Result<bool> {
        let ack = self
            .session
            .resume_bind(token, last_seen_seq, Duration::from_secs(5))
            .await
            .map_err(map_link_error)?;
        if !ack.resumed {
            return Ok(false);
        }
        for ev in ack.missed_events {
            if let Some(seq) = ev.get("seq").and_then(Value::as_u64) {
                self.last_seen_seq.fetch_max(seq, Ordering::Relaxed);
            }
            let stream_id = ev
                .get("streamId")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string();
            let value = ev.get("value").cloned().unwrap_or(Value::Null);
            let _ = self.shared.events_tx.send(HostEvent {
                event: "harness.remote.frame".to_string(),
                data: json!({
                    "streamId": stream_id,
                    "hasValue": true,
                    "value": value,
                    "seq": ev.get("seq").cloned().unwrap_or(Value::Null),
                    "replayed": true,
                }),
            });
        }
        self.last_seen_seq
            .fetch_max(ack.server_seq, Ordering::Relaxed);
        Ok(true)
    }

    pub async fn probe_transport_stats(&self) -> SessionTransportStats {
        let closed = self.session.is_closed();
        let rtt_ms = if closed {
            None
        } else {
            self.session
                .ping(Duration::from_secs(3))
                .await
                .ok()
                .map(|d| d.as_millis() as u64)
        };
        let stats = self.session.traffic_stats();
        SessionTransportStats {
            route: if closed {
                "offline".to_string()
            } else {
                self.route.clone()
            },
            protocol: MLNK_PROTOCOL_LABEL.to_string(),
            deflate_enabled: self.session.deflate_enabled(),
            rtt_ms,
            tx_wire_bytes: stats.tx_wire_bytes,
            rx_wire_bytes: stats.rx_wire_bytes,
            tx_raw_bytes: stats.tx_raw_bytes,
            rx_raw_bytes: stats.rx_raw_bytes,
            resume_supported: self.session.resume_supported(),
            quic_punch_supported: self.quic_punch_supported(),
        }
    }

    pub fn subscribe_events(&self) -> broadcast::Receiver<HostEvent> {
        self.shared.events_tx.subscribe()
    }

    pub fn is_closed(&self) -> bool {
        self.session.is_closed()
    }

    pub async fn close(&self) {
        self.session.close();
    }

    pub async fn rpc_call(&self, method: &str, params: Value, timeout: Duration) -> Result<Value> {
        self.session
            .rpc_call(method, params, timeout)
            .await
            .map_err(map_link_error)
    }

    pub async fn harness_call(&self, endpoint: &str, args: Value) -> Result<Value> {
        let timeout = endpoint_timeout(endpoint);
        self.rpc_call(endpoint, args, timeout).await
    }

    pub async fn open_stream_with_id(
        &self,
        stream_id: &str,
        endpoint: &str,
        args: Value,
    ) -> Result<String> {
        let sid = stream_id.trim();
        if sid.is_empty() {
            return Err(DshError::Protocol {
                code: "INVALID_STREAM_ID".into(),
                message: "stream_id 不能为空".into(),
            });
        }
        let mut stream = self
            .session
            .open_stream(endpoint, args)
            .await
            .map_err(map_link_error)?;
        let channel_id = stream.channel_id();
        self.open_streams
            .lock()
            .unwrap()
            .insert(sid.to_string(), channel_id);

        let sid_owned = sid.to_string();
        let is_gateway_stream = endpoint != "rescue.terminal";
        let events_tx = self.shared.events_tx.clone();
        let open_streams = Arc::clone(&self.open_streams);
        let last_seen_seq = Arc::clone(&self.last_seen_seq);
        tokio::spawn(async move {
            let mut utf8_decoder = Utf8StreamDecoder::default();
            while let Some(item) = stream.recv().await {
                let mut frame_seq: Option<u64> = None;
                let value = match item {
                    StreamPayload::Json(val) => {
                        if is_gateway_stream {
                            let next = last_seen_seq.fetch_add(1, Ordering::Relaxed) + 1;
                            frame_seq = Some(next);
                        }
                        val
                    }
                    StreamPayload::Binary(bytes) => {
                        let text = utf8_decoder.push(&bytes);
                        if text.is_empty() {
                            continue;
                        }
                        json!({
                            "type": "pty",
                            "data": text,
                        })
                    }
                };
                let mut ev_data = json!({
                    "streamId": sid_owned,
                    "hasValue": true,
                    "value": value,
                });
                if let Some(seq) = frame_seq
                    && let Some(obj) = ev_data.as_object_mut()
                {
                    obj.insert("seq".into(), json!(seq));
                }
                let _ = events_tx.send(HostEvent {
                    event: "harness.remote.frame".to_string(),
                    data: ev_data,
                });
            }
            let tail = utf8_decoder.flush();
            if !tail.is_empty() {
                let _ = events_tx.send(HostEvent {
                    event: "harness.remote.frame".to_string(),
                    data: json!({
                        "streamId": sid_owned,
                        "hasValue": true,
                        "value": json!({
                            "type": "pty",
                            "data": tail,
                        }),
                    }),
                });
            }
            {
                let mut map = open_streams.lock().unwrap();
                if map.get(&sid_owned) == Some(&channel_id) {
                    map.remove(&sid_owned);
                }
            }
            let _ = events_tx.send(HostEvent {
                event: "harness.remote.stream.closed".to_string(),
                data: json!({
                    "streamId": sid_owned,
                    "reason": "stream ended",
                }),
            });
        });

        Ok(sid.to_string())
    }

    pub async fn open_stream(&self, endpoint: &str, args: Value) -> Result<String> {
        let stream_id = Uuid::new_v4().to_string();
        self.open_stream_with_id(&stream_id, endpoint, args).await
    }

    pub async fn write_stream_input(&self, stream_id: &str, payload: Value) -> Result<()> {
        let channel_id = self
            .open_streams
            .lock()
            .unwrap()
            .get(stream_id)
            .copied()
            .ok_or_else(|| DshError::Protocol {
                code: "STREAM_NOT_FOUND".into(),
                message: format!("stream not open: {stream_id}"),
            })?;
        self.session
            .send_stream_json(channel_id, &payload)
            .await
            .map_err(map_link_error)
    }

    pub async fn close_stream(&self, stream_id: &str) -> Result<()> {
        let channel_id = self.open_streams.lock().unwrap().remove(stream_id);
        if let Some(cid) = channel_id {
            self.session.remove_stream(cid);
            let _ = self.session.send_stream_close(cid, "client closed").await;
        }
        Ok(())
    }

    pub fn reply_phone_push(&self, push_id: &str, value: Value) -> Result<()> {
        let tx = self
            .shared
            .pending_phone_pushes
            .lock()
            .unwrap()
            .remove(push_id)
            .ok_or_else(|| DshError::Protocol {
                code: "PHONE_PUSH_NOT_FOUND".into(),
                message: format!("unknown or expired phone push id: {push_id}"),
            })?;
        tx.send(value).map_err(|_| DshError::Disconnected("phone push waiter dropped".into()))
    }

    /// Zero-Base64 binary file download directly to disk with offset resume and SHA-256 verification.
    /// When currently on `relay_mlnk` and the host negotiated `direct.quic.punch.v1`, tries an
    /// ephemeral QUIC hole-punched direct tunnel first (0 cloud bandwidth!), transparently falling
    /// back to `relay_mlnk` on any error or timeout.
    pub async fn download_blob_to_path<F>(
        &self,
        remote_path: &str,
        local_path: &str,
        resume_offset: u64,
        on_progress: F,
    ) -> Result<BlobFileSummary>
    where
        F: Fn(u64, u64) + Send + Sync + 'static,
    {
        let (_tx, rx) = watch::channel(false);
        self.download_blob_to_path_cancellable(remote_path, local_path, resume_offset, rx, on_progress)
            .await
    }

    pub async fn download_blob_to_path_cancellable<F>(
        &self,
        remote_path: &str,
        local_path: &str,
        resume_offset: u64,
        mut cancel_rx: watch::Receiver<bool>,
        on_progress: F,
    ) -> Result<BlobFileSummary>
    where
        F: Fn(u64, u64) + Send + Sync + 'static,
    {
        if *cancel_rx.borrow() {
            return Err(blob_cancelled_error());
        }

        let mut ephemeral_quic: Option<(MuxSession, String)> = None;
        if self.route == "relay_mlnk" && self.quic_punch_supported() {
            let quic_res = tokio::select! {
                biased;
                _ = wait_blob_cancelled(&mut cancel_rx) => {
                    return Err(blob_cancelled_error());
                }
                res = self.try_open_quic_punch("blob", Duration::from_millis(1600)) => res,
            };
            if let Ok((q_sess, _peer, q_route)) = quic_res {
                ephemeral_quic = Some((q_sess, q_route));
            }
        }

        let (active_session, active_route) = match &ephemeral_quic {
            Some((q_sess, q_route)) => (q_sess, q_route.as_str()),
            None => (&self.session, self.route.as_str()),
        };

        let result = download_blob_over_session(
            active_session,
            active_route,
            remote_path,
            local_path,
            resume_offset,
            &mut cancel_rx,
            on_progress,
        )
        .await;

        if let Some((q_sess, _)) = ephemeral_quic {
            q_sess.close();
        }
        result
    }
}

fn blob_cancelled_error() -> DshError {
    DshError::Rpc {
        code: "CANCELLED".into(),
        message: "下载已取消".into(),
        retryable: false,
    }
}

async fn wait_blob_cancelled(rx: &mut watch::Receiver<bool>) {
    if *rx.borrow() {
        return;
    }
    while rx.changed().await.is_ok() {
        if *rx.borrow_and_update() {
            return;
        }
    }
    std::future::pending::<()>().await;
}

async fn start_blob_download_cancellable(
    session: &MuxSession,
    remote_path: &str,
    offset: u64,
    cancel_rx: &mut watch::Receiver<bool>,
) -> std::result::Result<std::result::Result<dsh_link_proto::BlobDownloadHandle, LinkError>, DshError> {
    if *cancel_rx.borrow() {
        return Err(blob_cancelled_error());
    }
    tokio::select! {
        biased;
        _ = wait_blob_cancelled(cancel_rx) => Err(blob_cancelled_error()),
        res = session.start_blob_download(remote_path, offset, None) => Ok(res),
    }
}

async fn download_blob_over_session<F>(
    session: &MuxSession,
    route: &str,
    remote_path: &str,
    local_path: &str,
    resume_offset: u64,
    cancel_rx: &mut watch::Receiver<bool>,
    on_progress: F,
) -> Result<BlobFileSummary>
where
    F: Fn(u64, u64) + Send + Sync + 'static,
{
    if *cancel_rx.borrow() {
        return Err(blob_cancelled_error());
    }
    let dest = Path::new(local_path);
        if let Some(parent) = dest.parent()
            && !parent.as_os_str().is_empty()
        {
            tokio::fs::create_dir_all(parent)
                .await
                .map_err(|e| DshError::Network(format!("创建目标目录失败: {e}")))?;
        }

        let mut effective_offset = resume_offset;
        let saved_meta = if effective_offset > 0 {
            read_blob_resume_meta(dest).await
        } else {
            None
        };
        if effective_offset > 0 && saved_meta.is_none() {
            effective_offset = 0;
        }

        let mut file = if effective_offset == 0 {
            remove_blob_resume_meta(dest).await;
            OpenOptions::new()
                .create(true)
                .truncate(true)
                .write(true)
                .open(dest)
                .await
                .map_err(|e| DshError::Network(format!("打开本地目标文件失败: {e}")))?
        } else {
            let mut f = match OpenOptions::new().write(true).open(dest).await {
                Ok(f) => f,
                Err(_) => {
                    effective_offset = 0;
                    remove_blob_resume_meta(dest).await;
                    OpenOptions::new()
                        .create(true)
                        .truncate(true)
                        .write(true)
                        .open(dest)
                        .await
                        .map_err(|e| DshError::Network(format!("打开本地目标文件失败: {e}")))?
                }
            };
            if effective_offset > 0 {
                let meta = f
                    .metadata()
                    .await
                    .map_err(|e| DshError::Network(format!("读取续传文件信息失败: {e}")))?;
                if meta.len() < effective_offset {
                    effective_offset = 0;
                    remove_blob_resume_meta(dest).await;
                    f.seek(SeekFrom::Start(0))
                        .await
                        .map_err(|e| DshError::Network(format!("重置本地文件指针失败: {e}")))?;
                    f.set_len(0)
                        .await
                        .map_err(|e| DshError::Network(format!("截断本地文件失败: {e}")))?;
                } else {
                    f.seek(SeekFrom::Start(effective_offset))
                        .await
                        .map_err(|e| DshError::Network(format!("定位续传偏移失败: {e}")))?;
                    f.set_len(effective_offset)
                        .await
                        .map_err(|e| DshError::Network(format!("截断续传尾部失败: {e}")))?;
                }
            }
            f
        };

        let mut handle = if effective_offset > 0 {
            let expected = saved_meta.as_ref().unwrap();
            match start_blob_download_cancellable(session, remote_path, effective_offset, cancel_rx).await? {
                Ok(h)
                    if h.meta.offset == effective_offset
                        && h.meta.size == expected.size
                        && h.meta.mtime_ms == expected.mtime_ms =>
                {
                    h
                }
                Ok(h) => {
                    // Remote file changed in place (size or mtime_ms mismatch): abort and restart cleanly from 0.
                    drop(h);
                    effective_offset = 0;
                    remove_blob_resume_meta(dest).await;
                    file.seek(SeekFrom::Start(0))
                        .await
                        .map_err(|e| DshError::Network(format!("重置本地文件指针失败: {e}")))?;
                    file.set_len(0)
                        .await
                        .map_err(|e| DshError::Network(format!("截断本地文件失败: {e}")))?;
                    start_blob_download_cancellable(session, remote_path, 0, cancel_rx)
                        .await?
                        .map_err(map_link_error)?
                }
                Err(LinkError::Blob { ref code, .. })
                    if matches!(
                        code.as_str(),
                        "OFFSET_OUT_OF_RANGE" | "RESUME_OFFSET_INVALID" | "OFFSET_MISMATCH"
                    ) =>
                {
                    effective_offset = 0;
                    remove_blob_resume_meta(dest).await;
                    file.seek(SeekFrom::Start(0))
                        .await
                        .map_err(|e| DshError::Network(format!("重置本地文件指针失败: {e}")))?;
                    file.set_len(0)
                        .await
                        .map_err(|e| DshError::Network(format!("截断本地文件失败: {e}")))?;
                    start_blob_download_cancellable(session, remote_path, 0, cancel_rx)
                        .await?
                        .map_err(map_link_error)?
                }
                Err(err) => return Err(map_link_error(err)),
            }
        } else {
            start_blob_download_cancellable(session, remote_path, 0, cancel_rx)
                .await?
                .map_err(map_link_error)?
        };

        let total_file_size = handle.meta.size;
        let remote_mtime_ms = handle.meta.mtime_ms;
        if handle.meta.offset != effective_offset {
            return Err(DshError::Protocol {
                code: "OFFSET_MISMATCH".into(),
                message: format!(
                    "expected blob meta offset {effective_offset}, got {}",
                    handle.meta.offset
                ),
            });
        }
        write_blob_resume_meta(
            dest,
            &LocalBlobResumeMeta {
                size: total_file_size,
                mtime_ms: remote_mtime_ms,
            },
        )
        .await;

        let mut writer = tokio::io::BufWriter::with_capacity(256 * 1024, file);
        let mut hasher = Sha256::new();
        let mut written_this_run = 0u64;
        let mut last_emit = Instant::now() - BLOB_PROGRESS_THROTTLE;

        loop {
            let next_ev = tokio::select! {
                biased;
                _ = wait_blob_cancelled(cancel_rx) => {
                    drop(handle);
                    drop(writer);
                    return Err(blob_cancelled_error());
                }
                ev = handle.next_event() => ev,
            };
            let Some(ev) = next_ev else {
                break;
            };
            match ev {
                BlobEvent::Chunk { offset, data } => {
                    let expected = effective_offset
                        .checked_add(written_this_run)
                        .ok_or_else(|| DshError::Protocol {
                            code: "OFFSET_OVERFLOW".into(),
                            message: "blob offset overflow".into(),
                        })?;
                    if offset != expected {
                        let _ = writer.flush().await;
                        return Err(DshError::Protocol {
                            code: "OFFSET_MISMATCH".into(),
                            message: format!("expected chunk offset {expected}, got {offset}"),
                        });
                    }
                    writer
                        .write_all(&data)
                        .await
                        .map_err(|e| DshError::Network(format!("写入文件失败: {e}")))?;
                    hasher.update(&data);
                    written_this_run = written_this_run
                        .checked_add(data.len() as u64)
                        .ok_or_else(|| DshError::Protocol {
                            code: "OFFSET_OVERFLOW".into(),
                            message: "blob byte count overflow".into(),
                        })?;
                    let current_pos = effective_offset + written_this_run;
                    if last_emit.elapsed() >= BLOB_PROGRESS_THROTTLE
                        || current_pos >= total_file_size
                    {
                        last_emit = Instant::now();
                        on_progress(current_pos, total_file_size);
                    }
                }
                BlobEvent::Done(done) => {
                    writer
                        .flush()
                        .await
                        .map_err(|e| DshError::Network(format!("刷新文件缓冲失败: {e}")))?;
                    writer
                        .get_ref()
                        .sync_all()
                        .await
                        .map_err(|e| DshError::Network(format!("同步文件到磁盘失败: {e}")))?;
                    if done.total_bytes != written_this_run {
                        return Err(DshError::Protocol {
                            code: "LENGTH_MISMATCH".into(),
                            message: format!(
                                "blob done totalBytes={} != written={written_this_run}",
                                done.total_bytes
                            ),
                        });
                    }
                    let actual_sha = hex_encode(&hasher.finalize());
                    if actual_sha != done.sha256 {
                        return Err(DshError::Protocol {
                            code: "CHECKSUM_MISMATCH".into(),
                            message: format!(
                                "SHA-256 校验不一致: expected={}, actual={actual_sha}",
                                done.sha256
                            ),
                        });
                    }
                    remove_blob_resume_meta(dest).await;
                    on_progress(effective_offset + written_this_run, total_file_size);
                    return Ok(BlobFileSummary {
                        total_bytes: total_file_size,
                        sha256: actual_sha,
                        route: route.to_string(),
                        mtime_ms: remote_mtime_ms,
                    });
                }
                BlobEvent::Error(err) => {
                    let _ = writer.flush().await;
                    return Err(DshError::Rpc {
                        code: err.code,
                        message: err.message,
                        retryable: err.retryable,
                    });
                }
                BlobEvent::Meta(_) => {}
            }
        }

        let _ = writer.flush().await;
        Err(DshError::Disconnected(
            "blob download stream closed before BlobDone".into(),
        ))
}

#[allow(clippy::too_many_arguments)]
async fn connect_direct_one(
    addr: SocketAddr,
    local_kp: &LinkIdentityKeyPair,
    host_pub_b64: &str,
    host_device_id: &str,
    client_device_id: &str,
    client_name: &str,
    client_version: &str,
    pairing_token: Option<String>,
) -> Result<ConnectWinner> {
    let tcp_sock = match addr {
        SocketAddr::V4(_) => tokio::net::TcpSocket::new_v4(),
        SocketAddr::V6(_) => tokio::net::TcpSocket::new_v6(),
    }
    .map_err(|e| DshError::Network(format!("direct socket create {addr} failed: {e}")))?;
    let _ = tcp_sock.set_send_buffer_size(2 * 1024 * 1024);
    let _ = tcp_sock.set_recv_buffer_size(2 * 1024 * 1024);
    let mut stream = tokio::time::timeout(Duration::from_secs(5), tcp_sock.connect(addr))
        .await
        .map_err(|_| DshError::Timeout(format!("direct connect {addr} timed out")))?
        .map_err(|e| DshError::Network(format!("direct connect {addr} failed: {e}")))?;
    let _ = stream.set_nodelay(true);

    let connection_id = Uuid::new_v4().to_string();
    let outcome = client_handshake_stream(
        &mut stream,
        local_kp,
        host_pub_b64,
        HandshakeInitMeta {
            mode: TransportMode::Direct,
            connection_id: connection_id.clone(),
            host_device_id: host_device_id.to_string(),
            client_device_id: client_device_id.to_string(),
        },
        HandshakeInitSecret {
            pairing_token,
            client_name: Some(client_name.to_string()),
            platform: Some("dsh-pocket-android".into()),
            client_version: Some(client_version.to_string()),
            capabilities: default_local_capabilities(),
            punch_nonce: None,
        },
        DEFAULT_HANDSHAKE_TIMEOUT,
    )
    .await
    .map_err(map_link_error)?;

    let (events_tx, _) = broadcast::channel::<HostEvent>(2048);
    let shared = Arc::new(SharedClientState {
        events_tx,
        pending_phone_pushes: Mutex::new(HashMap::new()),
    });
    let handler = Arc::new(ClientMuxHandler {
        shared: Arc::clone(&shared),
    });
    let session = MuxSession::from_stream(stream, outcome, true, handler);
    Ok(ConnectWinner::new(
        session,
        classify_direct_route(addr).to_string(),
        Some(addr),
        connection_id,
        shared,
    ))
}

async fn wait_tunnel_stop(rx: &mut watch::Receiver<bool>) {
    if *rx.borrow() {
        return;
    }
    while rx.changed().await.is_ok() {
        if *rx.borrow_and_update() {
            return;
        }
    }
    std::future::pending::<()>().await;
}

/// Drives bidirectional WebSocket relay framing with active Ping/Pong keepalive,
/// bounded send timeouts, and silent-blackhole liveness teardown.
pub(crate) fn spawn_relay_ws_tunnel<S>(
    ws_stream: S,
    mut out_rx: mpsc::Receiver<WirePacket>,
    in_tx: mpsc::Sender<WirePacket>,
    ping_interval: Duration,
    liveness_timeout: Duration,
    write_timeout: Duration,
) where
    S: futures_util::Stream<
            Item = std::result::Result<Message, tokio_tungstenite::tungstenite::Error>,
        > + futures_util::Sink<Message, Error = tokio_tungstenite::tungstenite::Error>
        + Unpin
        + Send
        + 'static,
{
    let (mut ws_tx, mut ws_rx) = ws_stream.split();
    let started = Instant::now();
    let last_rx_ms = Arc::new(AtomicU64::new(0));
    let liveness_timeout_ms = liveness_timeout.as_millis().min(u64::MAX as u128) as u64;
    let (pong_tx, mut pong_rx) = mpsc::channel::<tokio_tungstenite::tungstenite::Bytes>(8);
    let (stop_tx, mut stop_rx_w) = watch::channel(false);
    let mut stop_rx_r = stop_tx.subscribe();

    let last_rx_w = Arc::clone(&last_rx_ms);
    let stop_tx_w = stop_tx.clone();
    tokio::spawn(async move {
        let mut ping_ticker = tokio::time::interval(ping_interval);
        ping_ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        // Consume the immediate first tick so ping fires after one full interval.
        ping_ticker.tick().await;

        loop {
            tokio::select! {
                biased;
                _ = wait_tunnel_stop(&mut stop_rx_w) => break,
                maybe_pong = pong_rx.recv() => {
                    if let Some(payload) = maybe_pong {
                        match tokio::time::timeout(write_timeout, ws_tx.send(Message::Pong(payload))).await {
                            Ok(Ok(())) => {}
                            _ => break,
                        }
                    }
                }
                _ = ping_ticker.tick() => {
                    let now_ms = started.elapsed().as_millis() as u64;
                    let last_ms = last_rx_w.load(Ordering::Relaxed);
                    if now_ms.saturating_sub(last_ms) >= liveness_timeout_ms {
                        tracing::debug!(
                            elapsed_ms = now_ms.saturating_sub(last_ms),
                            timeout_ms = liveness_timeout_ms,
                            "relay ws tunnel liveness timeout; closing"
                        );
                        break;
                    }
                    let ping_msg = Message::Ping(tokio_tungstenite::tungstenite::Bytes::new());
                    match tokio::time::timeout(write_timeout, ws_tx.send(ping_msg)).await {
                        Ok(Ok(())) => {}
                        _ => break,
                    }
                }
                maybe_pkt = out_rx.recv() => {
                    let Some(pkt) = maybe_pkt else {
                        break;
                    };
                    let Ok(raw) = encode_packet(&pkt) else {
                        break;
                    };
                    match tokio::time::timeout(write_timeout, ws_tx.send(Message::Binary(raw))).await {
                        Ok(Ok(())) => {}
                        _ => break,
                    }
                }
            }
        }
        let _ = stop_tx_w.send(true);
        let _ = tokio::time::timeout(write_timeout.min(Duration::from_secs(2)), ws_tx.close()).await;
    });

    let last_rx_r = Arc::clone(&last_rx_ms);
    tokio::spawn(async move {
        loop {
            tokio::select! {
                biased;
                _ = wait_tunnel_stop(&mut stop_rx_r) => break,
                next = ws_rx.next() => {
                    match next {
                        Some(Ok(Message::Binary(raw))) => {
                            last_rx_r.store(started.elapsed().as_millis() as u64, Ordering::Relaxed);
                            match decode_packet(raw) {
                                Ok(pkt) => {
                                    if in_tx.send(pkt).await.is_err() {
                                        break;
                                    }
                                }
                                Err(_) => break,
                            }
                        }
                        Some(Ok(Message::Ping(payload))) => {
                            last_rx_r.store(started.elapsed().as_millis() as u64, Ordering::Relaxed);
                            let _ = pong_tx.try_send(payload);
                        }
                        Some(Ok(Message::Pong(_))) => {
                            last_rx_r.store(started.elapsed().as_millis() as u64, Ordering::Relaxed);
                        }
                        Some(Ok(Message::Close(_))) | Some(Err(_)) | None => break,
                        Some(Ok(_)) => {}
                    }
                }
            }
        }
        let _ = stop_tx.send(true);
    });
}

#[allow(clippy::too_many_arguments)]
async fn connect_relay_one(
    server_origin: &str,
    access_token: &str,
    local_kp: &LinkIdentityKeyPair,
    host_pub_b64: &str,
    host_device_id: &str,
    client_device_id: &str,
    client_name: &str,
    client_version: &str,
    pairing_token: Option<String>,
) -> Result<ConnectWinner> {
    let ws_url = relay_v2_connect_ws_url(server_origin, host_device_id)?;
    let mut req = ws_url
        .into_client_request()
        .map_err(|e| DshError::InvalidServerUrl(format!("invalid ws request: {e}")))?;
    req.headers_mut().insert(
        "Authorization",
        format!("Bearer {access_token}")
            .parse()
            .map_err(|e| DshError::Protocol {
                code: "INVALID_HEADER".into(),
                message: format!("{e}"),
            })?,
    );

    let (ws_stream, upgrade_resp) = tokio::time::timeout(
        Duration::from_secs(10),
        tokio_tungstenite::connect_async(req),
    )
    .await
    .map_err(|_| DshError::Timeout("relay v2 websocket connect timed out".into()))?
    .map_err(|e| DshError::Network(format!("relay v2 websocket connect failed: {e}")))?;

    let connection_id = upgrade_resp
        .headers()
        .get("x-mlnk-connection-id")
        .and_then(|v| v.to_str().ok())
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .ok_or_else(|| DshError::Protocol {
            code: "MISSING_CONNECTION_ID".into(),
            message: "relay WS upgrade missing X-MLNK-Connection-Id header".into(),
        })?;

    let (out_tx, out_rx) = mpsc::channel::<WirePacket>(64);
    let (in_tx, mut in_rx) = mpsc::channel::<WirePacket>(64);

    spawn_relay_ws_tunnel(
        ws_stream,
        out_rx,
        in_tx,
        RELAY_TUNNEL_PING_INTERVAL,
        RELAY_TUNNEL_LIVENESS_TIMEOUT,
        RELAY_TUNNEL_WRITE_TIMEOUT,
    );

    let outcome = client_handshake_channels(
        &out_tx,
        &mut in_rx,
        local_kp,
        host_pub_b64,
        HandshakeInitMeta {
            mode: TransportMode::Relay,
            connection_id: connection_id.clone(),
            host_device_id: host_device_id.to_string(),
            client_device_id: client_device_id.to_string(),
        },
        HandshakeInitSecret {
            pairing_token,
            client_name: Some(client_name.to_string()),
            platform: Some("dsh-pocket-android".into()),
            client_version: Some(client_version.to_string()),
            capabilities: default_local_capabilities(),
            punch_nonce: None,
        },
        DEFAULT_HANDSHAKE_TIMEOUT,
    )
    .await
    .map_err(map_link_error)?;

    let (events_tx, _) = broadcast::channel::<HostEvent>(2048);
    let shared = Arc::new(SharedClientState {
        events_tx,
        pending_phone_pushes: Mutex::new(HashMap::new()),
    });
    let handler = Arc::new(ClientMuxHandler {
        shared: Arc::clone(&shared),
    });
    let session = MuxSession::from_channels(out_tx, in_rx, outcome, true, handler);
    Ok(ConnectWinner::new(
        session,
        "relay_mlnk".to_string(),
        None,
        connection_id,
        shared,
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn utf8_stream_decoder_preserves_split_cjk_and_emoji() {
        let sample = "女儿视频剪辑 🐋 完成!";
        let bytes = sample.as_bytes();
        // Split right inside 3-byte CJK "女" (byte 1) and 4-byte emoji "🐋" (byte 2).
        let cjk_pos = sample.find('女').unwrap();
        let emoji_pos = sample.find('🐋').unwrap();

        let mut dec = Utf8StreamDecoder::default();
        let mut combined = String::new();
        combined.push_str(&dec.push(&bytes[..cjk_pos + 1]));
        combined.push_str(&dec.push(&bytes[cjk_pos + 1..emoji_pos + 2]));
        combined.push_str(&dec.push(&bytes[emoji_pos + 2..]));
        combined.push_str(&dec.flush());

        assert_eq!(combined, sample);
        assert!(!combined.contains('\u{FFFD}'));

        // Byte-by-byte decoding must also produce exact text with zero replacement chars.
        let mut dec2 = Utf8StreamDecoder::default();
        let mut by_byte = String::new();
        for b in bytes {
            by_byte.push_str(&dec2.push(std::slice::from_ref(b)));
        }
        by_byte.push_str(&dec2.flush());
        assert_eq!(by_byte, sample);
    }

    #[test]
    fn utf8_stream_decoder_replaces_invalid_bytes_and_flushes_tail() {
        let mut dec = Utf8StreamDecoder::default();
        let out1 = dec.push(&[b'A', 0xFF, b'B', 0xE5, 0xA5]); // incomplete 3-byte seq
        let out2 = dec.push(&[0xB3, b'C', 0xF0, 0x9F]); // completes "女", leaves incomplete emoji
        let tail = dec.flush();

        assert_eq!(out1, "A\u{FFFD}B");
        assert_eq!(out2, "女C");
        assert_eq!(tail, "\u{FFFD}");
    }

    #[test]
    fn phone_push_reply_timeout_defaults_to_75s_and_clamps_payload_timeout() {
        assert_eq!(
            phone_push_reply_timeout(&json!({ "type": "observe" })),
            Duration::from_secs(75)
        );
        assert_eq!(
            phone_push_reply_timeout(&json!({ "timeoutMs": 1_000 })),
            Duration::from_secs(15)
        );
        assert_eq!(
            phone_push_reply_timeout(&json!({ "timeoutMs": 60_000 })),
            Duration::from_secs(65)
        );
        assert_eq!(
            phone_push_reply_timeout(&json!({ "timeoutMs": 200_000 })),
            Duration::from_secs(125)
        );
    }

    #[test]
    fn blob_meta_sidecar_path_appends_suffix_without_dropping_extension() {
        let p = Path::new("/tmp/downloads/video.part");
        assert_eq!(
            blob_meta_sidecar_path(p),
            PathBuf::from("/tmp/downloads/video.part.mlnk-meta")
        );
    }

    #[tokio::test]
    async fn relay_ws_tunnel_stays_alive_with_pong_and_replies_to_ping() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (server_pong_tx, server_pong_rx) = oneshot::channel::<Vec<u8>>();

        let server = tokio::spawn(async move {
            let (tcp, _) = listener.accept().await.unwrap();
            let ws = tokio_tungstenite::accept_async(tcp).await.unwrap();
            let (mut tx, mut rx) = ws.split();
            let mut ping_count = 0usize;
            let mut sent_ping = false;
            let mut pong_tx = Some(server_pong_tx);
            while let Some(Ok(msg)) = rx.next().await {
                match msg {
                    Message::Ping(p) => {
                        ping_count += 1;
                        tx.send(Message::Pong(p)).await.unwrap();
                        if !sent_ping {
                            sent_ping = true;
                            tx.send(Message::Ping(tokio_tungstenite::tungstenite::Bytes::from_static(b"srv")))
                                .await
                                .unwrap();
                        }
                    }
                    Message::Pong(p) => {
                        if let Some(ch) = pong_tx.take() {
                            let _ = ch.send(p.to_vec());
                        }
                    }
                    Message::Close(_) => break,
                    _ => {}
                }
            }
            ping_count
        });

        let (ws, _) = tokio_tungstenite::connect_async(format!("ws://{addr}")).await.unwrap();
        let (_out_tx, out_rx) = mpsc::channel::<WirePacket>(8);
        let (in_tx, mut in_rx) = mpsc::channel::<WirePacket>(8);

        spawn_relay_ws_tunnel(
            ws,
            out_rx,
            in_tx,
            Duration::from_millis(40),
            Duration::from_millis(160),
            Duration::from_millis(500),
        );

        let echoed = tokio::time::timeout(Duration::from_secs(2), server_pong_rx)
            .await
            .expect("client must reply pong to server ping")
            .unwrap();
        assert_eq!(echoed, b"srv");

        // Keep alive well beyond liveness_timeout because server answers pings with pongs.
        tokio::time::sleep(Duration::from_millis(260)).await;
        assert!(
            in_rx.try_recv().is_err(),
            "tunnel should stay open while pongs arrive"
        );
        drop(_out_tx);
        let pings = tokio::time::timeout(Duration::from_secs(2), server)
            .await
            .expect("server task should terminate cleanly")
            .unwrap();
        assert!(pings >= 3, "expected periodic keepalive pings, got {pings}");
    }

    #[tokio::test]
    async fn relay_ws_tunnel_closes_on_silent_blackhole() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let server = tokio::spawn(async move {
            let (tcp, _) = listener.accept().await.unwrap();
            let ws = tokio_tungstenite::accept_async(tcp).await.unwrap();
            // Do not poll ws so tungstenite never auto-replies Pong (simulates a 5G NAT blackhole).
            let _keep_open = ws;
            tokio::time::sleep(Duration::from_secs(5)).await;
        });

        let (ws, _) = tokio_tungstenite::connect_async(format!("ws://{addr}")).await.unwrap();
        let (out_tx, out_rx) = mpsc::channel::<WirePacket>(8);
        let (in_tx, mut in_rx) = mpsc::channel::<WirePacket>(8);

        spawn_relay_ws_tunnel(
            ws,
            out_rx,
            in_tx,
            Duration::from_millis(35),
            Duration::from_millis(120),
            Duration::from_millis(500),
        );

        let closed = tokio::time::timeout(Duration::from_secs(2), in_rx.recv()).await;
        assert!(
            matches!(closed, Ok(None)),
            "tunnel must close in_rx on silent blackhole, got {closed:?}"
        );
        assert!(out_tx.is_closed(), "writer task must exit and close out_rx");
        server.abort();
    }
}
