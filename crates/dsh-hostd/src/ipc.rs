use std::collections::HashMap;
use std::fs;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use dsh_link_proto::{AttentionDigestWire, RpcErrPayload, constant_time_eq};
use serde_json::{Value, json};
use tokio::io::{AsyncBufReadExt, AsyncRead, AsyncWrite, AsyncWriteExt, BufReader};
#[cfg(unix)]
use tokio::net::{UnixListener, UnixStream};
use tokio::sync::{mpsc, oneshot, watch};
use uuid::Uuid;

use crate::daemon::wait_shutdown;
use crate::handler::HostContext;

pub const MAX_IPC_LINE_BYTES: usize = 16 * 1024 * 1024;
const IPC_OUTBOUND_QUEUE: usize = 256;

#[derive(Default)]
struct BridgeState {
    tx: Option<mpsc::Sender<String>>,
    pending_calls: HashMap<String, oneshot::Sender<Result<Value, RpcErrPayload>>>,
    streams: HashMap<String, mpsc::Sender<BridgeStreamEvent>>,
}

#[derive(Debug)]
pub enum BridgeStreamEvent {
    Frame(Value),
    Close(String),
}

pub struct IpcBridge {
    state: Mutex<BridgeState>,
    attention_tx: watch::Sender<Option<AttentionDigestWire>>,
    attention_items: Mutex<Value>,
}

impl IpcBridge {
    pub fn new(attention_tx: watch::Sender<Option<AttentionDigestWire>>) -> Self {
        Self {
            state: Mutex::new(BridgeState::default()),
            attention_tx,
            attention_items: Mutex::new(json!([])),
        }
    }

    pub fn is_connected(&self) -> bool {
        self.state.lock().unwrap().tx.is_some()
    }

    pub fn attention_digest(&self) -> Option<AttentionDigestWire> {
        self.attention_tx.borrow().clone()
    }

    pub fn attention_items(&self) -> Value {
        self.attention_items.lock().unwrap().clone()
    }

    pub fn sync_attention(&self, digest: AttentionDigestWire, items: Option<Value>) {
        if let Some(items) = items {
            *self.attention_items.lock().unwrap() = items;
        }
        let _ = self.attention_tx.send(Some(digest));
    }

    pub fn ack_attention_unread(&self, item_ids: Option<&[String]>, session_id: Option<&str>) {
        let mut items_guard = self.attention_items.lock().unwrap();
        let mut changed = false;

        if let Some(arr) = items_guard.as_array_mut() {
            let before = arr.len();
            arr.retain(|item| {
                let status = item.get("status").and_then(Value::as_str).unwrap_or("");
                if status != "completed_unread" && status != "failed_unread" {
                    return true;
                }
                let id = item.get("id").and_then(Value::as_str).unwrap_or("");
                let item_id = item.get("itemId").and_then(Value::as_str).unwrap_or("");
                let sid = item.get("sessionId").and_then(Value::as_str).unwrap_or("");
                let matched = match (item_ids, session_id.filter(|s| !s.is_empty())) {
                    (Some(ids), Some(target_sid)) => {
                        ids.iter().any(|x| x == id || x == item_id || x == sid)
                            || sid == target_sid
                    }
                    (Some(ids), None) => {
                        ids.iter().any(|x| x == id || x == item_id || x == sid)
                    }
                    (None, Some(target_sid)) => sid == target_sid,
                    (None, None) => true,
                };
                !matched
            });
            changed = arr.len() != before;
        }

        let current = self.attention_tx.borrow().clone();
        if let Some(mut digest) = current {
            if let Some(arr) = items_guard.as_array() {
                let mut sorted: Vec<&Value> = arr.iter().collect();
                sorted.sort_by(|a, b| {
                    let rank = |v: &Value| match v.get("status").and_then(Value::as_str) {
                        Some("waiting_approval") => 0,
                        Some("waiting_question") => 1,
                        Some("failed_unread") => 2,
                        Some("completed_unread") => 3,
                        _ => 99,
                    };
                    let ra = rank(a);
                    let rb = rank(b);
                    if ra != rb {
                        ra.cmp(&rb)
                    } else {
                        let ua = a.get("updatedAt").and_then(Value::as_u64).unwrap_or(0);
                        let ub = b.get("updatedAt").and_then(Value::as_u64).unwrap_or(0);
                        ub.cmp(&ua)
                    }
                });

                let mut pending_approvals = 0u32;
                let mut pending_questions = 0u32;
                let mut completed_unread = 0u32;
                let mut failed_unread = 0u32;
                for item in &sorted {
                    match item.get("status").and_then(Value::as_str) {
                        Some("waiting_approval") => pending_approvals += 1,
                        Some("waiting_question") => pending_questions += 1,
                        Some("failed_unread") => failed_unread += 1,
                        Some("completed_unread") => completed_unread += 1,
                        _ => {}
                    }
                }

                let (urgent_kind, urgency) = if pending_approvals > 0 {
                    (Some("approval_needed".to_string()), "critical".to_string())
                } else if pending_questions > 0 {
                    (Some("question_needed".to_string()), "critical".to_string())
                } else if failed_unread > 0 {
                    (Some("turn_failed".to_string()), "critical".to_string())
                } else if completed_unread > 0 {
                    (Some("turn_completed".to_string()), "normal".to_string())
                } else {
                    (None, String::new())
                };

                let attention_token = sorted
                    .first()
                    .and_then(|v| v.get("attentionToken"))
                    .and_then(Value::as_str)
                    .map(ToString::to_string);

                let digest_changed = digest.pending_approvals != pending_approvals
                    || digest.pending_questions != pending_questions
                    || digest.completed_unread != completed_unread
                    || digest.urgent_kind != urgent_kind
                    || digest.urgency != urgency
                    || digest.attention_token != attention_token;

                digest.pending_approvals = pending_approvals;
                digest.pending_questions = pending_questions;
                digest.completed_unread = completed_unread;
                digest.urgent_kind = urgent_kind;
                digest.urgency = urgency;
                digest.attention_token = attention_token;
                if changed || digest_changed {
                    digest.revision = digest.revision.saturating_add(1);
                    digest.updated_at = std::time::SystemTime::now()
                        .duration_since(std::time::UNIX_EPOCH)
                        .map(|d| d.as_millis() as u64)
                        .unwrap_or(digest.updated_at);
                }
            } else {
                digest.completed_unread = 0;
                digest.urgent_kind = None;
                digest.urgency = String::new();
                digest.attention_token = None;
                digest.revision = digest.revision.saturating_add(1);
            }
            drop(items_guard);
            let _ = self.attention_tx.send(Some(digest));
        }
    }

    pub fn notify_connected_sessions(&self, count: usize) {
        let out_tx = self.state.lock().unwrap().tx.clone();
        if let Some(tx) = out_tx {
            let msg = json!({
                "type": "hostd.sessions",
                "connectedSessions": count,
            });
            let _ = tx.try_send(msg.to_string());
        }
    }

    pub async fn gateway_call(
        &self,
        method: &str,
        params: Value,
        timeout: Duration,
    ) -> Result<Value, RpcErrPayload> {
        let id = Uuid::new_v4().to_string();
        let (tx, rx) = oneshot::channel();
        let out_tx = {
            let mut st = self.state.lock().unwrap();
            let Some(out_tx) = st.tx.clone() else {
                return Err(RpcErrPayload {
                    code: "DSH_BRIDGE_OFFLINE".into(),
                    message: "DSH 桌面端未连接或正在重启，可使用应急终端排查".into(),
                    retryable: true,
                });
            };
            st.pending_calls.insert(id.clone(), tx);
            out_tx
        };

        let msg = json!({
            "type": "gateway.call",
            "id": id,
            "method": method,
            "params": params,
        });
        if out_tx.send(msg.to_string()).await.is_err() {
            self.state.lock().unwrap().pending_calls.remove(&id);
            return Err(RpcErrPayload {
                code: "DSH_BRIDGE_OFFLINE".into(),
                message: "DSH 桌面端未连接或正在重启，可使用应急终端排查".into(),
                retryable: true,
            });
        }

        match tokio::time::timeout(timeout, rx).await {
            Ok(Ok(res)) => res,
            Ok(Err(_)) => Err(RpcErrPayload {
                code: "DSH_BRIDGE_OFFLINE".into(),
                message: "DSH 桥接连接已断开".into(),
                retryable: true,
            }),
            Err(_) => {
                self.state.lock().unwrap().pending_calls.remove(&id);
                Err(RpcErrPayload {
                    code: "GATEWAY_TIMEOUT".into(),
                    message: format!("gateway call '{method}' timed out"),
                    retryable: true,
                })
            }
        }
    }

    pub async fn open_gateway_stream(
        &self,
        endpoint: &str,
        args: Value,
    ) -> Result<(String, mpsc::Receiver<BridgeStreamEvent>), RpcErrPayload> {
        let stream_id = format!("st_{}", Uuid::new_v4().simple());
        let (ev_tx, ev_rx) = mpsc::channel(128);
        let out_tx = {
            let mut st = self.state.lock().unwrap();
            let Some(out_tx) = st.tx.clone() else {
                return Err(RpcErrPayload {
                    code: "DSH_BRIDGE_OFFLINE".into(),
                    message: "DSH 桌面端未连接或正在重启，可使用应急终端排查".into(),
                    retryable: true,
                });
            };
            st.streams.insert(stream_id.clone(), ev_tx);
            out_tx
        };

        let msg = json!({
            "type": "gateway.stream.open",
            "streamId": stream_id,
            "endpoint": endpoint,
            "args": args,
        });
        if out_tx.send(msg.to_string()).await.is_err() {
            self.state.lock().unwrap().streams.remove(&stream_id);
            return Err(RpcErrPayload {
                code: "DSH_BRIDGE_OFFLINE".into(),
                message: "DSH 桌面端未连接或正在重启，可使用应急终端排查".into(),
                retryable: true,
            });
        }
        Ok((stream_id, ev_rx))
    }

    pub async fn send_gateway_stream_input(&self, stream_id: &str, payload: Value) {
        let out_tx = self.state.lock().unwrap().tx.clone();
        if let Some(tx) = out_tx {
            let msg = json!({
                "type": "gateway.stream.input",
                "streamId": stream_id,
                "payload": payload,
            });
            let _ = tx.send(msg.to_string()).await;
        }
    }

    pub async fn close_gateway_stream(&self, stream_id: &str, reason: &str) {
        let out_tx = {
            let mut st = self.state.lock().unwrap();
            st.streams.remove(stream_id);
            st.tx.clone()
        };
        if let Some(tx) = out_tx {
            let msg = json!({
                "type": "gateway.stream.close",
                "streamId": stream_id,
                "reason": reason,
            });
            let _ = tx.send(msg.to_string()).await;
        }
    }

    fn set_active_sender(&self, tx: mpsc::Sender<String>) {
        let mut st = self.state.lock().unwrap();
        if st.tx.is_some() {
            for (_, waiter) in st.pending_calls.drain() {
                let _ = waiter.send(Err(RpcErrPayload {
                    code: "DSH_BRIDGE_OFFLINE".into(),
                    message: "DSH 桥接连接已替换".into(),
                    retryable: true,
                }));
            }
            for (_, stream_tx) in st.streams.drain() {
                let _ = stream_tx.try_send(BridgeStreamEvent::Close("bridge replaced".into()));
            }
        }
        st.tx = Some(tx);
    }

    fn clear_active_sender(&self, tx: &mpsc::Sender<String>) {
        let mut st = self.state.lock().unwrap();
        if st.tx.as_ref().is_some_and(|cur| cur.same_channel(tx)) {
            st.tx = None;
            for (_, waiter) in st.pending_calls.drain() {
                let _ = waiter.send(Err(RpcErrPayload {
                    code: "DSH_BRIDGE_OFFLINE".into(),
                    message: "DSH 桥接连接已断开".into(),
                    retryable: true,
                }));
            }
            for (_, stream_tx) in st.streams.drain() {
                let _ = stream_tx.try_send(BridgeStreamEvent::Close("bridge disconnected".into()));
            }
        }
    }
}

#[cfg(unix)]
pub async fn start_ipc_server(
    socket_path: &Path,
    ctx: Arc<HostContext>,
    mut shutdown: watch::Receiver<bool>,
) -> anyhow::Result<tokio::task::JoinHandle<()>> {
    if let Some(parent) = socket_path.parent() {
        fs::create_dir_all(parent)?;
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(parent, fs::Permissions::from_mode(0o700))?;
    }

    if socket_path.exists() {
        // Safely unlink stale socket only if no live server responds.
        if UnixStream::connect(socket_path).await.is_ok() {
            anyhow::bail!("IPC socket already in use: {}", socket_path.display());
        }
        let _ = fs::remove_file(socket_path);
    }

    let listener = UnixListener::bind(socket_path)?;
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(socket_path, fs::Permissions::from_mode(0o600))?;
    }

    let sock_path_owned = socket_path.to_path_buf();
    let handle = tokio::spawn(async move {
        loop {
            if *shutdown.borrow() {
                break;
            }
            tokio::select! {
                _ = wait_shutdown(&mut shutdown) => break,
                accepted = listener.accept() => {
                    let Ok((stream, _addr)) = accepted else {
                        continue;
                    };
                    let cred = match stream.peer_cred() {
                        Ok(c) => c,
                        Err(e) => {
                            tracing::warn!("IPC peer_cred failed: {e}");
                            continue;
                        }
                    };
                    let expected_uid = unsafe { libc::geteuid() };
                    if cred.uid() != expected_uid {
                        tracing::warn!(
                            "IPC rejected unauthorized peer uid {} (expected {expected_uid})",
                            cred.uid()
                        );
                        continue;
                    }
                    let ctx = Arc::clone(&ctx);
                    tokio::spawn(async move {
                        handle_ipc_stream(stream, ctx, None).await;
                    });
                }
            }
        }
        let _ = fs::remove_file(&sock_path_owned);
    });
    Ok(handle)
}

#[cfg(windows)]
pub async fn start_ipc_server(
    endpoint_path: &Path,
    ctx: Arc<HostContext>,
    mut shutdown: watch::Receiver<bool>,
) -> anyhow::Result<tokio::task::JoinHandle<()>> {
    use dsh_link_proto::hex_encode;
    use rand::RngCore;

    if let Some(parent) = endpoint_path.parent() {
        fs::create_dir_all(parent)?;
    }

    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await?;
    let port = listener.local_addr()?.port();
    let mut raw_token = [0u8; 32];
    rand::rng().fill_bytes(&mut raw_token);
    let ipc_token = hex_encode(&raw_token);

    let endpoint_json = serde_json::to_vec_pretty(&json!({
        "transport": "tcp",
        "host": "127.0.0.1",
        "port": port,
        "token": ipc_token,
        "pid": std::process::id(),
    }))?;
    fs::write(endpoint_path, endpoint_json)?;

    let ep_owned = endpoint_path.to_path_buf();
    let handle = tokio::spawn(async move {
        loop {
            if *shutdown.borrow() {
                break;
            }
            tokio::select! {
                _ = wait_shutdown(&mut shutdown) => break,
                accepted = listener.accept() => {
                    let Ok((stream, _addr)) = accepted else {
                        continue;
                    };
                    let _ = stream.set_nodelay(true);
                    let ctx = Arc::clone(&ctx);
                    let tok = ipc_token.clone();
                    tokio::spawn(async move {
                        handle_ipc_stream(stream, ctx, Some(tok)).await;
                    });
                }
            }
        }
        let _ = fs::remove_file(&ep_owned);
    });
    Ok(handle)
}

async fn read_bounded_line<R: AsyncBufReadExt + Unpin>(
    reader: &mut R,
    buf: &mut Vec<u8>,
    max_bytes: usize,
) -> std::io::Result<Option<String>> {
    buf.clear();
    loop {
        let chunk = reader.fill_buf().await?;
        if chunk.is_empty() {
            if buf.is_empty() {
                return Ok(None);
            }
            let s = String::from_utf8(std::mem::take(buf))
                .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
            return Ok(Some(s));
        }
        if let Some(pos) = chunk.iter().position(|&b| b == b'\n') {
            let take = pos + 1;
            if buf.len().saturating_add(take) > max_bytes {
                reader.consume(take);
                return Err(std::io::Error::new(
                    std::io::ErrorKind::InvalidData,
                    "IPC line exceeds maximum allowed length",
                ));
            }
            buf.extend_from_slice(&chunk[..take]);
            reader.consume(take);
            let s = String::from_utf8(std::mem::take(buf))
                .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
            return Ok(Some(s));
        }
        let len = chunk.len();
        if buf.len().saturating_add(len) > max_bytes {
            reader.consume(len);
            return Err(std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                "IPC line exceeds maximum allowed length",
            ));
        }
        buf.extend_from_slice(chunk);
        reader.consume(len);
    }
}

/// Handles an IPC client stream. When `expected_token` is `Some(token)` (Windows TCP loopback mode),
/// the very first message MUST be `bridge.hello` presenting a matching `ipcToken` (constant-time compared),
/// otherwise the socket is closed immediately without registering the bridge.
pub async fn handle_ipc_stream<S>(
    stream: S,
    ctx: Arc<HostContext>,
    expected_token: Option<String>,
) where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let (rd, mut wr) = tokio::io::split(stream);
    let mut reader = BufReader::new(rd);
    let mut raw_buf = Vec::new();
    let mut authenticated = expected_token.is_none();

    let (out_tx, mut out_rx) = mpsc::channel::<String>(IPC_OUTBOUND_QUEUE);
    if authenticated {
        ctx.ipc.set_active_sender(out_tx.clone());
    }

    let writer = tokio::spawn(async move {
        while let Some(mut line) = out_rx.recv().await {
            if !line.ends_with('\n') {
                line.push('\n');
            }
            if wr.write_all(line.as_bytes()).await.is_err() {
                break;
            }
            if wr.flush().await.is_err() {
                break;
            }
        }
    });

    loop {
        let line = match read_bounded_line(&mut reader, &mut raw_buf, MAX_IPC_LINE_BYTES).await {
            Ok(Some(l)) => l,
            Ok(None) | Err(_) => break,
        };
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let Ok(msg) = serde_json::from_str::<Value>(trimmed) else {
            if !authenticated {
                break;
            }
            continue;
        };
        let msg_type = msg.get("type").and_then(Value::as_str).unwrap_or("");
        if !authenticated {
            if msg_type != "bridge.hello" {
                break;
            }
            let presented = msg.get("ipcToken").and_then(Value::as_str).unwrap_or("");
            let expected = expected_token.as_deref().unwrap_or("");
            if expected.is_empty() || !constant_time_eq(presented.as_bytes(), expected.as_bytes()) {
                tracing::warn!("IPC rejected TCP client with invalid ipcToken");
                break;
            }
            authenticated = true;
            ctx.ipc.set_active_sender(out_tx.clone());
        }
        match msg_type {
            "bridge.hello" => {
                let (ipv4, ipv6) = ctx.direct_listen_addrs();
                let _ = out_tx
                    .send(
                        json!({
                            "type": "bridge.welcome",
                            "deviceId": ctx.trust.device_id(),
                            "fingerprint": ctx.trust.fingerprint(),
                            "protocol": "mlnk-v1",
                            "connectedSessions": ctx.active_session_count(),
                            "relays": ctx.relay_urls(),
                            "directIpv4": ipv4.map(|a| a.to_string()),
                            "directIpv6": ipv6.map(|a| a.to_string()),
                            "lockdown": ctx.is_locked_down(),
                            "directScope": ctx.config.direct_scope.as_str(),
                            "quicPunchEnabled": ctx.config.quic_punch_enabled,
                        })
                        .to_string(),
                    )
                    .await;
            }
            "hostd.status" => {
                let id = msg.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let (ipv4, ipv6) = ctx.direct_listen_addrs();
                let _ = out_tx
                    .send(
                        json!({
                            "type": "hostd.status.result",
                            "id": id,
                            "ok": true,
                            "deviceId": ctx.trust.device_id(),
                            "fingerprint": ctx.trust.fingerprint(),
                            "protocol": "mlnk-v1",
                            "connectedSessions": ctx.active_session_count(),
                            "relays": ctx.relay_urls(),
                            "directIpv4": ipv4.map(|a| a.to_string()),
                            "directIpv6": ipv6.map(|a| a.to_string()),
                            "lockdown": ctx.is_locked_down(),
                            "directScope": ctx.config.direct_scope.as_str(),
                            "quicPunchEnabled": ctx.config.quic_punch_enabled,
                            "uptimeMs": ctx.uptime_ms(),
                            "directEndpoints": ctx.direct_endpoints(),
                            "activeRescuePtys": ctx.rescue_pty.active_count(),
                            "activeSessions": ctx.active_sessions_info(),
                        })
                        .to_string(),
                    )
                    .await;
            }
            "audit.recent" => {
                let id = msg.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let limit = msg
                    .get("limit")
                    .and_then(Value::as_u64)
                    .unwrap_or(50) as usize;
                let entries = ctx.audit.recent(limit);
                let _ = out_tx
                    .send(
                        json!({
                            "type": "audit.recent.result",
                            "id": id,
                            "ok": true,
                            "entries": entries,
                        })
                        .to_string(),
                    )
                    .await;
            }
            "lockdown.set" => {
                let id = msg.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let enabled = msg.get("enabled").and_then(Value::as_bool).unwrap_or(true);
                let reason = msg
                    .get("reason")
                    .and_then(Value::as_str)
                    .unwrap_or("");
                ctx.set_lockdown(enabled, reason);
                let _ = out_tx
                    .send(
                        json!({
                            "type": "lockdown.result",
                            "id": id,
                            "ok": true,
                            "lockdown": ctx.is_locked_down(),
                            "reason": ctx.lockdown_reason(),
                        })
                        .to_string(),
                    )
                    .await;
            }
            "gateway.result" => {
                let id = msg.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let ok = msg.get("ok").and_then(Value::as_bool).unwrap_or(false);
                let result = if ok {
                    Ok(msg.get("result").cloned().unwrap_or(Value::Null))
                } else {
                    let err_obj = msg.get("error").cloned().unwrap_or(Value::Null);
                    Err(RpcErrPayload {
                        code: err_obj
                            .get("code")
                            .and_then(Value::as_str)
                            .unwrap_or("GATEWAY_ERROR")
                            .to_string(),
                        message: err_obj
                            .get("message")
                            .and_then(Value::as_str)
                            .unwrap_or("gateway error")
                            .to_string(),
                        retryable: err_obj
                            .get("retryable")
                            .and_then(Value::as_bool)
                            .unwrap_or(false),
                    })
                };
                if let Some(waiter) = ctx.ipc.state.lock().unwrap().pending_calls.remove(&id) {
                    let _ = waiter.send(result);
                }
            }
            "gateway.stream.frame" => {
                let sid = msg.get("streamId").and_then(Value::as_str).unwrap_or("");
                let payload = msg.get("payload").cloned().unwrap_or(Value::Null);
                let tx = ctx.ipc.state.lock().unwrap().streams.get(sid).cloned();
                if let Some(tx) = tx {
                    let _ = tx.try_send(BridgeStreamEvent::Frame(payload));
                }
            }
            "gateway.stream.close" => {
                let sid = msg.get("streamId").and_then(Value::as_str).unwrap_or("");
                let reason = msg
                    .get("reason")
                    .and_then(Value::as_str)
                    .unwrap_or("closed")
                    .to_string();
                let tx = ctx.ipc.state.lock().unwrap().streams.remove(sid);
                if let Some(tx) = tx {
                    let _ = tx.try_send(BridgeStreamEvent::Close(reason));
                }
            }
            "attention.sync" => {
                if let Some(digest_val) = msg.get("digest")
                    && let Ok(digest) =
                        serde_json::from_value::<AttentionDigestWire>(digest_val.clone())
                {
                    let items = msg.get("items").cloned();
                    ctx.ipc.sync_attention(digest, items);
                }
            }
            "phone.command" => {
                let id = msg.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let payload = msg.get("payload").cloned().unwrap_or(Value::Null);
                let timeout_ms = msg
                    .get("timeoutMs")
                    .and_then(Value::as_u64)
                    .unwrap_or(15_000)
                    .clamp(500, 120_000);
                let ctx_c = Arc::clone(&ctx);
                let out_tx_c = out_tx.clone();
                tokio::spawn(async move {
                    let resp = match ctx_c
                        .send_phone_push(payload, Duration::from_millis(timeout_ms))
                        .await
                    {
                        Ok(result) => json!({
                            "type": "phone.result",
                            "id": id,
                            "ok": true,
                            "result": result,
                        }),
                        Err(e) => json!({
                            "type": "phone.result",
                            "id": id,
                            "ok": false,
                            "error": { "code": "PHONE_PUSH_FAILED", "message": e },
                        }),
                    };
                    let _ = out_tx_c.send(resp.to_string()).await;
                });
            }
            "pairing.create" => {
                let id = msg.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let ticket = ctx.create_pairing_ticket();
                let uri = ticket.to_uri();
                let _ = out_tx
                    .send(
                        json!({
                            "type": "pairing.created",
                            "id": id,
                            "ticket": ticket,
                            "uri": uri,
                        })
                        .to_string(),
                    )
                    .await;
            }
            "peers.list" => {
                let id = msg.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let peers = ctx.trust.list_peers();
                let _ = out_tx
                    .send(
                        json!({
                            "type": "peers.result",
                            "id": id,
                            "peers": peers,
                        })
                        .to_string(),
                    )
                    .await;
            }
            "peers.revoke" => {
                let id = msg.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let dev_id = msg.get("deviceId").and_then(Value::as_str).unwrap_or("");
                let ok = ctx.revoke_peer_and_kick(dev_id);
                let _ = out_tx
                    .send(
                        json!({
                            "type": "peers.revoked",
                            "id": id,
                            "ok": ok,
                            "deviceId": dev_id,
                        })
                        .to_string(),
                    )
                    .await;
            }
            _ => {}
        }
    }

    if authenticated {
        ctx.ipc.clear_active_sender(&out_tx);
    }
    drop(out_tx);
    let _ = writer.await;
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::HostdConfig;
    use crate::trust::TrustStore;

    #[tokio::test]
    async fn tcp_ipc_requires_valid_token_and_supports_audit_and_lockdown() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = HostdConfig::default_with_data_dir(dir.path().to_path_buf());
        let trust = Arc::new(TrustStore::open(dir.path(), Some("host-ipc")).unwrap());
        let ctx = Arc::new(HostContext::new(cfg, trust));
        let token = "deadbeef".repeat(8);

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let ctx_s = Arc::clone(&ctx);
        let tok_s = token.clone();
        let srv = tokio::spawn(async move {
            loop {
                let Ok((stream, _)) = listener.accept().await else {
                    break;
                };
                handle_ipc_stream(stream, Arc::clone(&ctx_s), Some(tok_s.clone())).await;
            }
        });

        // Wrong token closes immediately without welcome.
        {
            let mut bad = tokio::net::TcpStream::connect(addr).await.unwrap();
            bad.write_all(b"{\"type\":\"bridge.hello\",\"ipcToken\":\"wrong\"}\n")
                .await
                .unwrap();
            let mut r = BufReader::new(bad);
            let mut line = String::new();
            let n = r.read_line(&mut line).await.unwrap();
            assert_eq!(n, 0, "expected silent close on wrong ipcToken");
            assert!(!ctx.ipc.is_connected());
        }

        // Valid token succeeds, toggles lockdown, and reads audit ledger.
        {
            let mut ok_sock = tokio::net::TcpStream::connect(addr).await.unwrap();
            let hello = json!({ "type": "bridge.hello", "ipcToken": token });
            ok_sock
                .write_all(format!("{hello}\n").as_bytes())
                .await
                .unwrap();
            let (rd, mut wr) = ok_sock.into_split();
            let mut r = BufReader::new(rd);
            let mut line = String::new();
            r.read_line(&mut line).await.unwrap();
            let welcome: Value = serde_json::from_str(&line).unwrap();
            assert_eq!(welcome["type"], "bridge.welcome");
            assert_eq!(welcome["lockdown"], false);
            assert_eq!(welcome["directScope"], "lan-only");
            assert_eq!(welcome["quicPunchEnabled"], true);

            // Enable lockdown (skip async hostd.sessions notification from shutdown_all)
            wr.write_all(b"{\"type\":\"lockdown.set\",\"id\":\"l1\",\"enabled\":true,\"reason\":\"drill\"}\n")
                .await
                .unwrap();
            let locked: Value = loop {
                line.clear();
                r.read_line(&mut line).await.unwrap();
                let v: Value = serde_json::from_str(&line).unwrap();
                if v["type"] != "hostd.sessions" {
                    break v;
                }
            };
            assert_eq!(locked["type"], "lockdown.result");
            assert_eq!(locked["lockdown"], true);
            assert!(ctx.is_locked_down());
            assert!(dir.path().join("lockdown.json").exists());

            // Read audit ledger
            wr.write_all(b"{\"type\":\"audit.recent\",\"id\":\"a1\",\"limit\":10}\n")
                .await
                .unwrap();
            line.clear();
            r.read_line(&mut line).await.unwrap();
            let audit: Value = serde_json::from_str(&line).unwrap();
            assert_eq!(audit["type"], "audit.recent.result");
            assert_eq!(audit["ok"], true);
            let entries = audit["entries"].as_array().unwrap();
            assert!(entries.iter().any(|e| e["event"] == "lockdown.enabled"));
        }

        srv.abort();
    }
}
