use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Write;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use dsh_link_proto::{
    AttentionDigestWire, BlobEvent, BlobOpenPayload, BoxFuture, CAP_RESUME_V1,
    DEFAULT_QUIC_PUNCH_TTL_MS, DirectEndpoint, HandshakeInitMeta, HandshakeInitSecret,
    HandshakeRespSecret, HostQuicPunchListener, MLNK_PROTOCOL_LABEL, MuxHandler, MuxSession,
    PairingTicket, QuicPunchReq, ResumeAckPayload, ResumeBindPayload, RpcErrPayload,
    RpcReqPayload, StreamOpenPayload, StreamPayload, default_local_capabilities,
    negotiate_capabilities,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::sync::{Semaphore, mpsc, watch};
use uuid::Uuid;

use crate::audit::AuditLedger;
use crate::blob::{BlobGuard, handle_blob_request_with_audit};
use crate::config::HostdConfig;
use crate::ipc::{BridgeStreamEvent, IpcBridge};
use crate::rescue_pty::RescuePtyManager;
use crate::resume::ResumeLeaseStore;
use crate::trust::TrustStore;

const MAX_PENDING_QUIC_PUNCHES: usize = 4;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PersistedLockdown {
    locked: bool,
    updated_at: u64,
    #[serde(default)]
    reason: String,
}

fn load_lockdown(path: &Path) -> PersistedLockdown {
    let Ok(bytes) = fs::read(path) else {
        return PersistedLockdown::default();
    };
    serde_json::from_slice(&bytes).unwrap_or_default()
}

fn save_lockdown_atomic(path: &Path, state: &PersistedLockdown) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let Ok(data) = serde_json::to_vec_pretty(state) else {
        return;
    };
    let tmp = path.with_extension(format!("tmp.{}", Uuid::new_v4().simple()));
    if let Ok(mut f) = File::create(&tmp) {
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = f.set_permissions(fs::Permissions::from_mode(0o600));
        }
        let _ = f.write_all(&data);
        let _ = f.sync_all();
        drop(f);
        let _ = fs::rename(&tmp, path);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(path, fs::Permissions::from_mode(0o600));
        }
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

pub struct ActiveSessionEntry {
    pub session_uid: u64,
    pub client_device_id: String,
    pub client_name: Option<String>,
    pub route: String,
    pub remote_addr: Option<String>,
    pub connected_at_ms: u64,
    pub deflate_enabled: bool,
    pub session: MuxSession,
}

fn select_compact_pairing_endpoints(endpoints: &[DirectEndpoint]) -> Vec<DirectEndpoint> {
    let best_v4 = endpoints
        .iter()
        .find(|e| e.family == "ipv4" && e.scope == "lan")
        .or_else(|| endpoints.iter().find(|e| e.family == "ipv4"));
    let best_v6 = endpoints
        .iter()
        .find(|e| e.family == "ipv6" && e.scope == "global")
        .or_else(|| endpoints.iter().find(|e| e.family == "ipv6"));
    let mut out = Vec::with_capacity(2);
    if let Some(v4) = best_v4 {
        out.push(v4.clone());
    }
    if let Some(v6) = best_v6 {
        out.push(v6.clone());
    }
    out
}

pub struct HostContext {
    pub config: HostdConfig,
    pub trust: Arc<TrustStore>,
    pub blob_guard: BlobGuard,
    pub audit: Arc<AuditLedger>,
    pub ipc: IpcBridge,
    pub rescue_pty: RescuePtyManager,
    pub resume: ResumeLeaseStore,
    lockdown_path: PathBuf,
    locked_down: AtomicBool,
    lockdown_reason: Mutex<String>,
    quic_punch_sem: Arc<Semaphore>,
    started_at: Instant,
    endpoints_tx: watch::Sender<Vec<DirectEndpoint>>,
    direct_listen_addrs: Mutex<(Option<SocketAddr>, Option<SocketAddr>)>,
    attention_rx: watch::Receiver<Option<AttentionDigestWire>>,
    next_session_uid: AtomicU64,
    active_sessions: Mutex<HashMap<u64, ActiveSessionEntry>>,
}

impl HostContext {
    pub fn new(config: HostdConfig, trust: Arc<TrustStore>) -> Self {
        let blob_guard = BlobGuard::with_readonly_roots(
            &config.allowed_roots,
            &config.readonly_download_roots,
        );
        let audit = Arc::new(AuditLedger::open(&config.data_dir));
        let lockdown_path = config.data_dir.join("lockdown.json");
        let persisted_lock = load_lockdown(&lockdown_path);
        let (attention_tx, attention_rx) = watch::channel(None);
        let (endpoints_tx, _) = watch::channel(Vec::new());
        Self {
            config,
            trust,
            blob_guard,
            audit,
            ipc: IpcBridge::new(attention_tx),
            rescue_pty: RescuePtyManager::new(),
            resume: ResumeLeaseStore::new(),
            lockdown_path,
            locked_down: AtomicBool::new(persisted_lock.locked),
            lockdown_reason: Mutex::new(persisted_lock.reason),
            quic_punch_sem: Arc::new(Semaphore::new(MAX_PENDING_QUIC_PUNCHES)),
            started_at: Instant::now(),
            endpoints_tx,
            direct_listen_addrs: Mutex::new((None, None)),
            attention_rx,
            next_session_uid: AtomicU64::new(1),
            active_sessions: Mutex::new(HashMap::new()),
        }
    }

    pub fn is_locked_down(&self) -> bool {
        self.locked_down.load(Ordering::SeqCst)
    }

    pub fn lockdown_reason(&self) -> String {
        self.lockdown_reason.lock().unwrap().clone()
    }

    pub fn set_lockdown(&self, enabled: bool, reason: &str) {
        let clean_reason = reason.trim().to_string();
        self.locked_down.store(enabled, Ordering::SeqCst);
        *self.lockdown_reason.lock().unwrap() = clean_reason.clone();
        save_lockdown_atomic(
            &self.lockdown_path,
            &PersistedLockdown {
                locked: enabled,
                updated_at: now_ms(),
                reason: clean_reason.clone(),
            },
        );
        if enabled {
            self.shutdown_all();
            self.resume.purge_all();
            self.trust.clear_pairing_tokens();
            self.audit.record(
                "lockdown.enabled",
                None,
                None,
                Some("ipc"),
                None,
                if clean_reason.is_empty() {
                    Some("panic lockdown enabled")
                } else {
                    Some(&clean_reason)
                },
            );
        } else {
            self.audit.record(
                "lockdown.disabled",
                None,
                None,
                Some("ipc"),
                None,
                if clean_reason.is_empty() {
                    Some("panic lockdown cleared")
                } else {
                    Some(&clean_reason)
                },
            );
        }
    }

    pub fn uptime_ms(&self) -> u64 {
        self.started_at.elapsed().as_millis() as u64
    }

    pub fn set_direct_endpoints(&self, endpoints: Vec<DirectEndpoint>) {
        let _ = self.endpoints_tx.send_replace(endpoints);
    }

    pub fn direct_endpoints(&self) -> Vec<DirectEndpoint> {
        self.endpoints_tx.borrow().clone()
    }

    pub fn set_direct_listen_addrs(
        &self,
        ipv4: Option<SocketAddr>,
        ipv6: Option<SocketAddr>,
    ) {
        *self.direct_listen_addrs.lock().unwrap() = (ipv4, ipv6);
    }

    pub fn direct_listen_addrs(&self) -> (Option<SocketAddr>, Option<SocketAddr>) {
        *self.direct_listen_addrs.lock().unwrap()
    }

    pub fn relay_urls(&self) -> Vec<String> {
        let mut out = Vec::new();
        if let Some(primary) = self.config.relay_url.as_deref() {
            let t = primary.trim();
            if !t.is_empty() {
                out.push(t.to_string());
            }
        }
        for extra in &self.config.extra_relay_urls {
            let t = extra.trim();
            if !t.is_empty() && !out.iter().any(|u| u == t) {
                out.push(t.to_string());
            }
        }
        out
    }

    pub fn subscribe_endpoints(&self) -> watch::Receiver<Vec<DirectEndpoint>> {
        self.endpoints_tx.subscribe()
    }

    pub fn subscribe_attention(&self) -> watch::Receiver<Option<AttentionDigestWire>> {
        self.attention_rx.clone()
    }

    pub fn next_session_uid(&self) -> u64 {
        self.next_session_uid.fetch_add(1, Ordering::Relaxed)
    }

    pub fn authorize_handshake(
        &self,
        session_uid: u64,
        meta: &HandshakeInitMeta,
        remote_pk: &str,
        secret: &HandshakeInitSecret,
    ) -> Result<HandshakeRespSecret, (String, String)> {
        self.authorize_handshake_ext(session_uid, meta, remote_pk, secret, true)
    }

    pub fn authorize_handshake_ext(
        &self,
        session_uid: u64,
        meta: &HandshakeInitMeta,
        remote_pk: &str,
        secret: &HandshakeInitSecret,
        allow_pairing: bool,
    ) -> Result<HandshakeRespSecret, (String, String)> {
        if self.is_locked_down() {
            return Err((
                "HOST_LOCKED_DOWN".into(),
                "host is in panic lockdown mode".into(),
            ));
        }
        self.trust
            .authorize_peer_ext(meta, remote_pk, secret, allow_pairing)?;
        let negotiated = negotiate_capabilities(&default_local_capabilities(), &secret.capabilities);
        let resume_token = if negotiated.iter().any(|c| c == CAP_RESUME_V1) {
            Some(
                self.resume
                    .allocate_lease(&meta.client_device_id, remote_pk, session_uid),
            )
        } else {
            None
        };
        Ok(HandshakeRespSecret {
            capabilities: negotiated,
            resume_token,
        })
    }

    fn session_route_info(&self, session_uid: u64) -> (Option<String>, Option<String>) {
        self.active_sessions
            .lock()
            .unwrap()
            .get(&session_uid)
            .map(|e| (Some(e.route.clone()), e.remote_addr.clone()))
            .unwrap_or((None, None))
    }

    pub fn active_session_count(&self) -> usize {
        self.active_sessions
            .lock()
            .unwrap()
            .values()
            .filter(|e| !e.session.is_closed())
            .count()
    }

    pub fn active_sessions_info(&self) -> Vec<Value> {
        let mut entries: Vec<Value> = self
            .active_sessions
            .lock()
            .unwrap()
            .values()
            .filter(|e| !e.session.is_closed())
            .map(|e| {
                let stats = e.session.traffic_stats();
                json!({
                    "clientDeviceId": e.client_device_id,
                    "clientName": e.client_name,
                    "route": e.route,
                    "remoteAddr": e.remote_addr,
                    "connectedAt": e.connected_at_ms,
                    "deflateEnabled": e.deflate_enabled,
                    "txWireBytes": stats.tx_wire_bytes,
                    "rxWireBytes": stats.rx_wire_bytes,
                    "txRawBytes": stats.tx_raw_bytes,
                    "rxRawBytes": stats.rx_raw_bytes,
                    "txCompressedBytes": stats.tx_compressed_bytes,
                    "rxCompressedBytes": stats.rx_compressed_bytes,
                })
            })
            .collect();
        entries.sort_by_key(|v| v.get("connectedAt").and_then(Value::as_u64).unwrap_or(0));
        entries
    }

    pub fn register_session_entry(
        &self,
        session_uid: u64,
        session: MuxSession,
        client_device_id: String,
        client_name: Option<String>,
        route: String,
        remote_addr: Option<String>,
    ) {
        let deflate_enabled = session.deflate_enabled();
        let entry = ActiveSessionEntry {
            session_uid,
            client_device_id,
            client_name,
            route,
            remote_addr,
            connected_at_ms: now_ms(),
            deflate_enabled,
            session,
        };
        let count = {
            let mut sessions = self.active_sessions.lock().unwrap();
            if !entry.session.is_closed() {
                sessions.insert(session_uid, entry);
                sessions.values().filter(|e| !e.session.is_closed()).count()
            } else {
                drop(sessions);
                self.rescue_pty.close_for_session(session_uid);
                self.active_session_count()
            }
        };
        self.ipc.notify_connected_sessions(count);
    }

    pub fn remove_session(&self, session_uid: u64) {
        let count = {
            let mut sessions = self.active_sessions.lock().unwrap();
            sessions.remove(&session_uid);
            sessions.values().filter(|e| !e.session.is_closed()).count()
        };
        self.rescue_pty.close_for_session(session_uid);
        self.ipc.notify_connected_sessions(count);
    }

    /// Revokes `device_id` from trust store, purges all its resume leases, and
    /// immediately closes every active session belonging to that device.
    pub fn revoke_peer_and_kick(&self, device_id: &str) -> bool {
        let revoked = self.trust.revoke_peer(device_id);
        self.resume.purge_for_device(device_id);
        let (kicked, remaining) = {
            let mut sessions = self.active_sessions.lock().unwrap();
            let uids: Vec<u64> = sessions
                .iter()
                .filter(|(_, e)| e.client_device_id == device_id)
                .map(|(uid, _)| *uid)
                .collect();
            let mut kicked = Vec::with_capacity(uids.len());
            for uid in uids {
                if let Some(entry) = sessions.remove(&uid) {
                    kicked.push(entry);
                }
            }
            let remaining = sessions.values().filter(|e| !e.session.is_closed()).count();
            (kicked, remaining)
        };
        let had_kicked = !kicked.is_empty();
        for entry in kicked {
            self.rescue_pty.close_for_session(entry.session_uid);
            entry.session.close();
        }
        if had_kicked {
            self.ipc.notify_connected_sessions(remaining);
        }
        if revoked {
            self.audit.record(
                "peer.revoked",
                Some(device_id),
                None,
                None,
                None,
                Some("revoked and kicked active sessions"),
            );
        }
        revoked
    }

    pub fn shutdown_all(&self) {
        let sessions: Vec<ActiveSessionEntry> = {
            let mut map = self.active_sessions.lock().unwrap();
            map.drain().map(|(_, s)| s).collect()
        };
        for entry in sessions {
            entry.session.close();
        }
        self.rescue_pty.close_all();
        self.ipc.notify_connected_sessions(0);
    }

    pub fn create_pairing_ticket(&self) -> PairingTicket {
        let eps = select_compact_pairing_endpoints(&self.direct_endpoints());
        self.trust
            .create_pairing_ticket(self.config.relay_url.clone(), &eps, &self.config.device_name)
    }

    pub async fn send_phone_push(
        &self,
        payload: Value,
        timeout: Duration,
    ) -> Result<Value, String> {
        let session = {
            let sessions = self.active_sessions.lock().unwrap();
            sessions
                .iter()
                .filter(|(_, e)| !e.session.is_closed())
                .max_by_key(|(uid, _)| *uid)
                .map(|(_, e)| e.session.clone())
        };
        let Some(session) = session else {
            return Err("no connected phone session".into());
        };
        session
            .send_phone_push(payload, timeout)
            .await
            .map_err(|e| e.to_string())
    }
}

fn should_record_resume_frame(endpoint_name: &str, val: &Value) -> bool {
    !(endpoint_name == "session/follow" && val.get("type").and_then(Value::as_str) == Some("snapshot"))
}

fn gateway_timeout_for(endpoint: &str) -> Duration {
    match endpoint {
        "speech/transcribe" => Duration::from_secs(185),
        "officeKit/render" | "officeToPdf/render" | "fileUploads/upload" => {
            Duration::from_secs(95)
        }
        _ => Duration::from_secs(70),
    }
}

pub struct HostMuxHandler {
    ctx: Arc<HostContext>,
    session_uid: u64,
}

impl HostMuxHandler {
    pub fn new(ctx: Arc<HostContext>, session_uid: u64) -> Self {
        Self { ctx, session_uid }
    }
}

impl MuxHandler for HostMuxHandler {
    fn handle_rpc(
        &self,
        session: MuxSession,
        _channel_id: u32,
        req: RpcReqPayload,
    ) -> BoxFuture<'static, Result<Value, RpcErrPayload>> {
        let ctx = Arc::clone(&self.ctx);
        let session_uid = self.session_uid;
        Box::pin(async move {
            match req.method.as_str() {
                "hostd.status" => Ok(json!({
                    "ok": true,
                    "protocol": MLNK_PROTOCOL_LABEL,
                    "deviceId": ctx.trust.device_id(),
                    "fingerprint": ctx.trust.fingerprint(),
                    "dshBridgeConnected": ctx.ipc.is_connected(),
                    "rescueTerminalEnabled": ctx.config.rescue_terminal_enabled,
                    "lockdown": ctx.is_locked_down(),
                    "directScope": ctx.config.direct_scope.as_str(),
                    "quicPunchEnabled": ctx.config.quic_punch_enabled,
                    "uptimeMs": ctx.uptime_ms(),
                    "directEndpoints": ctx.direct_endpoints(),
                    "activeRescuePtys": ctx.rescue_pty.active_count(),
                    "connectedSessions": ctx.active_session_count(),
                    "activeSessions": ctx.active_sessions_info(),
                })),
                "direct.quic.punch" => {
                    if ctx.is_locked_down() {
                        return Err(RpcErrPayload {
                            code: "HOST_LOCKED_DOWN".into(),
                            message: "host is in panic lockdown mode".into(),
                            retryable: false,
                        });
                    }
                    if !ctx.config.quic_punch_enabled {
                        return Err(RpcErrPayload {
                            code: "QUIC_PUNCH_DISABLED".into(),
                            message: "QUIC hole punching is disabled on this host".into(),
                            retryable: false,
                        });
                    }
                    let punch_req: QuicPunchReq =
                        serde_json::from_value(req.params).map_err(|e| RpcErrPayload {
                            code: "INVALID_PARAMS".into(),
                            message: format!("invalid direct.quic.punch request: {e}"),
                            retryable: false,
                        })?;
                    let permit = ctx
                        .quic_punch_sem
                        .clone()
                        .try_acquire_owned()
                        .map_err(|_| RpcErrPayload {
                            code: "QUIC_PUNCH_BUSY".into(),
                            message: "too many pending QUIC punch listeners".into(),
                            retryable: true,
                        })?;
                    let (listener, resp) = HostQuicPunchListener::bind(
                        punch_req.client_endpoints.clone(),
                        punch_req.punch_nonce.clone(),
                        ctx.config.advertise_loopback,
                        DEFAULT_QUIC_PUNCH_TTL_MS,
                    )
                    .map_err(|e| RpcErrPayload {
                        code: "QUIC_PUNCH_BIND_FAILED".into(),
                        message: e.to_string(),
                        retryable: true,
                    })?;

                    let caller_device_id = session.meta().client_device_id.clone();
                    let purpose = punch_req.purpose.clone();
                    let local_addr = listener.local_addr().ok().map(|a| a.to_string());
                    ctx.audit.record(
                        "quic.punch.opened",
                        Some(&caller_device_id),
                        None,
                        Some("direct_quic"),
                        local_addr.as_deref(),
                        Some(&purpose),
                    );

                    let ctx_bg = Arc::clone(&ctx);
                    tokio::spawn(async move {
                        let _permit = permit;
                        let new_uid = ctx_bg.next_session_uid();
                        let handler = Arc::new(HostMuxHandler::new(Arc::clone(&ctx_bg), new_uid));
                        let ctx_auth = Arc::clone(&ctx_bg);
                        match listener
                            .accept_one(
                                ctx_bg.trust.identity(),
                                &caller_device_id,
                                handler,
                                move |meta, remote_pk, secret| {
                                    // Ephemeral QUIC punch strictly permits already-trusted peers only.
                                    ctx_auth.authorize_handshake_ext(
                                        new_uid,
                                        meta,
                                        remote_pk,
                                        secret,
                                        false,
                                    )
                                },
                            )
                            .await
                        {
                            Ok((q_session, peer_addr, outcome)) => {
                                let route = if peer_addr.is_ipv6() {
                                    "direct_quic_ipv6"
                                } else {
                                    "direct_quic_lan"
                                };
                                let peer_str = peer_addr.to_string();
                                let client_name = outcome.secret.client_name.clone();
                                ctx_bg.audit.record(
                                    "quic.punch.connected",
                                    Some(&outcome.meta.client_device_id),
                                    client_name.as_deref(),
                                    Some(route),
                                    Some(&peer_str),
                                    Some(&purpose),
                                );
                                ctx_bg.register_session_entry(
                                    new_uid,
                                    q_session,
                                    outcome.meta.client_device_id,
                                    client_name,
                                    route.to_string(),
                                    Some(peer_str),
                                );
                            }
                            Err(e) => {
                                tracing::debug!("ephemeral QUIC punch listener ended: {e}");
                            }
                        }
                    });

                    serde_json::to_value(&resp).map_err(|e| RpcErrPayload {
                        code: "SERIALIZE_ERROR".into(),
                        message: e.to_string(),
                        retryable: false,
                    })
                }
                "attention.list" => {
                    if ctx.ipc.is_connected() {
                        return ctx
                            .ipc
                            .gateway_call(&req.method, req.params, Duration::from_secs(15))
                            .await;
                    }
                    Ok(json!({
                        "digest": ctx.ipc.attention_digest(),
                        "items": ctx.ipc.attention_items(),
                    }))
                }
                "attention.resolveToken" => {
                    if ctx.ipc.is_connected() {
                        return ctx
                            .ipc
                            .gateway_call(&req.method, req.params, Duration::from_secs(15))
                            .await;
                    }
                    let token = req
                        .params
                        .get("attentionToken")
                        .or_else(|| req.params.get("token"))
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .trim();
                    let digest = ctx.ipc.attention_digest();
                    if token.is_empty() {
                        return Ok(json!({
                            "found": false,
                            "kind": Value::Null,
                            "sessionId": Value::Null,
                            "itemId": Value::Null,
                            "digest": digest,
                            "item": Value::Null,
                        }));
                    }
                    let items = ctx.ipc.attention_items();
                    let matched_item = items.as_array().and_then(|arr| {
                        arr.iter().find(|it| {
                            it.get("attentionToken").and_then(Value::as_str) == Some(token)
                        })
                    });
                    if let Some(item) = matched_item {
                        return Ok(json!({
                            "found": true,
                            "kind": item.get("kind").cloned().unwrap_or(Value::Null),
                            "sessionId": item.get("sessionId").cloned().unwrap_or(Value::Null),
                            "itemId": item.get("itemId").or_else(|| item.get("id")).cloned().unwrap_or(Value::Null),
                            "workspaceId": item.get("workspaceId").cloned().unwrap_or(Value::Null),
                            "title": item.get("title").cloned().unwrap_or(Value::Null),
                            "status": item.get("status").cloned().unwrap_or(Value::Null),
                            "digest": digest,
                            "item": item,
                        }));
                    }
                    let matches_digest = digest
                        .as_ref()
                        .and_then(|d| d.attention_token.as_deref())
                        == Some(token);
                    Ok(json!({
                        "found": matches_digest,
                        "kind": Value::Null,
                        "sessionId": Value::Null,
                        "itemId": Value::Null,
                        "digest": digest,
                        "item": Value::Null,
                    }))
                }
                "attention.ackUnread" => {
                    if ctx.ipc.is_connected() {
                        return ctx
                            .ipc
                            .gateway_call(&req.method, req.params, Duration::from_secs(15))
                            .await;
                    }
                    let item_ids: Option<Vec<String>> = req
                        .params
                        .get("itemIds")
                        .and_then(Value::as_array)
                        .map(|arr| {
                            arr.iter()
                                .filter_map(Value::as_str)
                                .map(ToString::to_string)
                                .collect()
                        });
                    let session_id = req.params.get("sessionId").and_then(Value::as_str);
                    ctx.ipc
                        .ack_attention_unread(item_ids.as_deref(), session_id);
                    Ok(json!({
                        "ok": true,
                        "digest": ctx.ipc.attention_digest(),
                    }))
                }
                "pairing.create" => {
                    let ticket = ctx.create_pairing_ticket();
                    Ok(json!({
                        "ticket": ticket,
                        "uri": ticket.to_uri(),
                    }))
                }
                "peers.list" => Ok(json!({ "peers": ctx.trust.list_peers() })),
                "peers.revoke" => {
                    let device_id = req
                        .params
                        .get("deviceId")
                        .and_then(Value::as_str)
                        .unwrap_or("");
                    let ok = ctx.revoke_peer_and_kick(device_id);
                    Ok(json!({ "ok": ok, "deviceId": device_id }))
                }
                "rescue.terminal.open" => {
                    if !ctx.config.rescue_terminal_enabled {
                        return Err(RpcErrPayload {
                            code: "RESCUE_TERMINAL_DISABLED".into(),
                            message: "rescue terminal is disabled by host configuration".into(),
                            retryable: false,
                        });
                    }
                    let cols = req.params.get("cols").and_then(Value::as_u64).unwrap_or(80) as u16;
                    let rows = req.params.get("rows").and_then(Value::as_u64).unwrap_or(24) as u16;
                    let (out_tx, _out_rx) = mpsc::channel::<Vec<u8>>(128);
                    let pty = ctx
                        .rescue_pty
                        .spawn(session_uid, cols, rows, out_tx)
                        .map_err(|e| RpcErrPayload {
                            code: "RESCUE_PTY_FAILED".into(),
                            message: e,
                            retryable: false,
                        })?;
                    let (route, remote_addr) = ctx.session_route_info(session_uid);
                    ctx.audit.record(
                        "rescue.pty.open",
                        Some(&session.meta().client_device_id),
                        None,
                        route.as_deref(),
                        remote_addr.as_deref(),
                        Some(&pty.terminal_id),
                    );
                    Ok(json!({
                        "terminalId": pty.terminal_id,
                        "cols": cols,
                        "rows": rows,
                    }))
                }
                "rescue.terminal.write" => {
                    if !ctx.config.rescue_terminal_enabled {
                        return Err(RpcErrPayload {
                            code: "RESCUE_TERMINAL_DISABLED".into(),
                            message: "rescue terminal is disabled by host configuration".into(),
                            retryable: false,
                        });
                    }
                    let tid = req
                        .params
                        .get("terminalId")
                        .and_then(Value::as_str)
                        .unwrap_or("");
                    let data = req
                        .params
                        .get("data")
                        .and_then(Value::as_str)
                        .unwrap_or("");
                    let Some(pty) = ctx.rescue_pty.get(session_uid, tid) else {
                        return Err(RpcErrPayload {
                            code: "TERMINAL_NOT_FOUND".into(),
                            message: format!("rescue terminal not found: {tid}"),
                            retryable: false,
                        });
                    };
                    pty.write(data.as_bytes().to_vec())
                        .await
                        .map_err(|e| RpcErrPayload {
                            code: "TERMINAL_WRITE_FAILED".into(),
                            message: e,
                            retryable: false,
                        })?;
                    Ok(json!({ "ok": true }))
                }
                "rescue.terminal.resize" => {
                    if !ctx.config.rescue_terminal_enabled {
                        return Err(RpcErrPayload {
                            code: "RESCUE_TERMINAL_DISABLED".into(),
                            message: "rescue terminal is disabled by host configuration".into(),
                            retryable: false,
                        });
                    }
                    let tid = req
                        .params
                        .get("terminalId")
                        .and_then(Value::as_str)
                        .unwrap_or("");
                    let cols = req.params.get("cols").and_then(Value::as_u64).unwrap_or(80) as u16;
                    let rows = req.params.get("rows").and_then(Value::as_u64).unwrap_or(24) as u16;
                    let Some(pty) = ctx.rescue_pty.get(session_uid, tid) else {
                        return Err(RpcErrPayload {
                            code: "TERMINAL_NOT_FOUND".into(),
                            message: format!("rescue terminal not found: {tid}"),
                            retryable: false,
                        });
                    };
                    pty.resize(cols, rows).map_err(|e| RpcErrPayload {
                        code: "TERMINAL_RESIZE_FAILED".into(),
                        message: e,
                        retryable: false,
                    })?;
                    Ok(json!({ "ok": true }))
                }
                "rescue.terminal.close" => {
                    let tid = req
                        .params
                        .get("terminalId")
                        .and_then(Value::as_str)
                        .unwrap_or("");
                    let ok = ctx.rescue_pty.close(session_uid, tid);
                    Ok(json!({ "ok": ok }))
                }
                "gateway.call" | "harness.remote.call" => {
                    let inner_method = req
                        .params
                        .get("method")
                        .and_then(Value::as_str)
                        .unwrap_or("");
                    let inner_params = req.params.get("params").cloned().unwrap_or(Value::Null);
                    let default_ms = gateway_timeout_for(inner_method).as_millis() as u64;
                    let timeout_ms = req
                        .params
                        .get("timeoutMs")
                        .and_then(Value::as_u64)
                        .unwrap_or(default_ms)
                        .clamp(500, 190_000);
                    ctx.ipc
                        .gateway_call(inner_method, inner_params, Duration::from_millis(timeout_ms))
                        .await
                }
                other => {
                    let timeout = gateway_timeout_for(other);
                    ctx.ipc
                        .gateway_call(other, req.params, timeout)
                        .await
                }
            }
        })
    }

    fn handle_stream_open(
        &self,
        session: MuxSession,
        channel_id: u32,
        req: StreamOpenPayload,
        mut inbound: mpsc::Receiver<StreamPayload>,
    ) -> BoxFuture<'static, Result<(), RpcErrPayload>> {
        let ctx = Arc::clone(&self.ctx);
        let session_uid = self.session_uid;
        Box::pin(async move {
            if req.endpoint == "rescue.terminal" {
                if !ctx.config.rescue_terminal_enabled {
                    return Err(RpcErrPayload {
                        code: "RESCUE_TERMINAL_DISABLED".into(),
                        message: "rescue terminal is disabled by host configuration".into(),
                        retryable: false,
                    });
                }
                let cols = req.args.get("cols").and_then(Value::as_u64).unwrap_or(80) as u16;
                let rows = req.args.get("rows").and_then(Value::as_u64).unwrap_or(24) as u16;
                let (out_tx, mut out_rx) = mpsc::channel::<Vec<u8>>(128);
                let pty = ctx
                    .rescue_pty
                    .spawn(session_uid, cols, rows, out_tx)
                    .map_err(|e| RpcErrPayload {
                        code: "RESCUE_PTY_FAILED".into(),
                        message: e,
                        retryable: false,
                    })?;
                let tid = pty.terminal_id.clone();
                let (route, remote_addr) = ctx.session_route_info(session_uid);
                ctx.audit.record(
                    "rescue.pty.open",
                    Some(&session.meta().client_device_id),
                    None,
                    route.as_deref(),
                    remote_addr.as_deref(),
                    Some(&tid),
                );

                let _ = session
                    .send_stream_json(
                        channel_id,
                        &json!({
                            "type": "ready",
                            "terminalId": tid,
                            "cols": cols,
                            "rows": rows,
                        }),
                    )
                    .await;

                // PTY output -> encrypted stream binary frames.
                let sess_out = session.clone();
                let out_task = tokio::spawn(async move {
                    while let Some(chunk) = out_rx.recv().await {
                        if sess_out.send_stream_binary(channel_id, &chunk).await.is_err() {
                            break;
                        }
                    }
                    sess_out.remove_stream(channel_id);
                    let _ = sess_out.send_stream_close(channel_id, "pty exited").await;
                });

                // Encrypted stream input -> PTY stdin / resize / close.
                let ctx_in = Arc::clone(&ctx);
                let pty_in = Arc::clone(&pty);
                let tid_in = pty.terminal_id.clone();
                tokio::spawn(async move {
                    while let Some(item) = inbound.recv().await {
                        match item {
                            StreamPayload::Binary(bytes) => {
                                if pty_in.write(bytes.to_vec()).await.is_err() {
                                    break;
                                }
                            }
                            StreamPayload::Json(val) => {
                                match val.get("type").and_then(Value::as_str).unwrap_or("") {
                                    "write" => {
                                        if let Some(data) = val.get("data").and_then(Value::as_str)
                                            && pty_in.write(data.as_bytes().to_vec()).await.is_err()
                                        {
                                            break;
                                        }
                                    }
                                    "resize" => {
                                        let c = val.get("cols").and_then(Value::as_u64).unwrap_or(80) as u16;
                                        let r = val.get("rows").and_then(Value::as_u64).unwrap_or(24) as u16;
                                        let _ = pty_in.resize(c, r);
                                    }
                                    "close" => break,
                                    _ => {}
                                }
                            }
                        }
                    }
                    ctx_in.rescue_pty.close(session_uid, &tid_in);
                    out_task.abort();
                });

                return Ok(());
            }

            // Otherwise forward live stream over local DSH IPC bridge.
            let endpoint_name = req.endpoint.clone();
            let (stream_id, mut ev_rx) = ctx.ipc.open_gateway_stream(&req.endpoint, req.args).await?;
            let ctx_out = Arc::clone(&ctx);
            let sid_out = stream_id.clone();
            let sess_out = session.clone();
            tokio::spawn(async move {
                while let Some(ev) = ev_rx.recv().await {
                    match ev {
                        BridgeStreamEvent::Frame(val) => {
                            if should_record_resume_frame(&endpoint_name, &val) {
                                ctx_out.resume.record_stream_event(
                                    session_uid,
                                    &sid_out,
                                    &endpoint_name,
                                    &val,
                                );
                            }
                            if sess_out.send_stream_json(channel_id, &val).await.is_err() {
                                break;
                            }
                        }
                        BridgeStreamEvent::Close(reason) => {
                            sess_out.remove_stream(channel_id);
                            let _ = sess_out.send_stream_close(channel_id, reason).await;
                            return;
                        }
                    }
                }
                ctx_out.ipc.close_gateway_stream(&sid_out, "stream ended").await;
            });

            let ctx_in = Arc::clone(&ctx);
            let sid_in = stream_id;
            tokio::spawn(async move {
                while let Some(item) = inbound.recv().await {
                    if let StreamPayload::Json(val) = item {
                        ctx_in.ipc.send_gateway_stream_input(&sid_in, val).await;
                    }
                }
                ctx_in.ipc.close_gateway_stream(&sid_in, "client closed").await;
            });

            Ok(())
        })
    }

    fn handle_blob_open(
        &self,
        session: MuxSession,
        channel_id: u32,
        req: BlobOpenPayload,
        inbound: mpsc::Receiver<BlobEvent>,
    ) -> BoxFuture<'static, ()> {
        let ctx = Arc::clone(&self.ctx);
        let session_uid = self.session_uid;
        Box::pin(async move {
            let (route, remote_addr) = ctx.session_route_info(session_uid);
            handle_blob_request_with_audit(
                &ctx.blob_guard,
                Some(&ctx.audit),
                route.as_deref(),
                remote_addr.as_deref(),
                session,
                channel_id,
                req,
                inbound,
            )
            .await;
        })
    }

    fn handle_resume_bind(
        &self,
        session: MuxSession,
        _channel_id: u32,
        req: ResumeBindPayload,
    ) -> BoxFuture<'static, ResumeAckPayload> {
        let ctx = Arc::clone(&self.ctx);
        let session_uid = self.session_uid;
        Box::pin(async move {
            let meta = session.meta();
            ctx.resume.rebind(
                &req.session_token,
                &meta.client_device_id,
                &meta.remote_static_b64,
                req.last_seen_seq,
                session_uid,
            )
        })
    }

    fn on_close(&self, _connection_id: String, _reason: String) {
        self.ctx.remove_session(self.session_uid);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn skips_resume_recording_only_for_session_follow_snapshots() {
        assert!(!should_record_resume_frame(
            "session/follow",
            &json!({ "type": "snapshot", "records": [] })
        ));
        assert!(should_record_resume_frame(
            "session/follow",
            &json!({ "type": "event", "event": { "seq": 1, "type": "turn/start" } })
        ));
        assert!(should_record_resume_frame(
            "session/follow",
            &json!({ "type": "assistant-stream", "frame": { "type": "chunk" } })
        ));
        assert!(should_record_resume_frame(
            "workspace/follow",
            &json!({ "type": "snapshot", "items": [] })
        ));
    }
}
