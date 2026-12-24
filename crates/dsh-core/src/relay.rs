use std::collections::{HashMap, VecDeque};
use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use futures_util::stream::{SplitSink, SplitStream};
use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::net::TcpStream;
use tokio::sync::{broadcast, mpsc, oneshot};
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::{MaybeTlsStream, WebSocketStream, connect_async};
use uuid::Uuid;

use crate::crypto::{IdentityKeyPair, NoiseIkClient, create_noise_prologue};
use crate::error::{DshError, Result};
use crate::framing::{
    PROTOCOL_VERSION, RemoteMessage, SecureMessageCodec, now_ms, parse_js_json_slice,
    parse_js_json_str,
};
use crate::rest::control_ws_url;

const TRANSFER_CHUNK_BYTES: usize = 512 * 1024;
const MAX_TRANSFER_BYTES: usize = 288 * 1024 * 1024;
// Strict FIFO pipelining over the ordered Noise/WebSocket stream: keeps up to 4
// 512 KB chunks in flight simultaneously to eliminate 5G RTT stop-and-wait stalls
// while preserving exact 0..N-1 arrival order required by ds-harness-remote.
const TRANSFER_PIPELINE_DEPTH: usize = 4;

type Ws = WebSocketStream<MaybeTlsStream<TcpStream>>;
type WsWrite = SplitSink<Ws, Message>;
type WsRead = SplitStream<Ws>;

/// Emitted on the event channel when the tunnel ends, so listeners learn about
/// it even while the session object (which owns a sender) is still alive.
pub const DISCONNECTED_EVENT: &str = "pocket.disconnected";

#[derive(Debug, Clone, Serialize, Deserialize)]
struct ControlFrame {
    v: u8,
    id: String,
    #[serde(rename = "type")]
    frame_type: String,
    timestamp: u64,
    payload: Value,
}

impl ControlFrame {
    fn new(frame_type: &str, payload: Value) -> Self {
        Self {
            v: PROTOCOL_VERSION,
            id: Uuid::now_v7().to_string(),
            frame_type: frame_type.to_string(),
            timestamp: now_ms(),
            payload,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Socket {
    Control,
    Data,
}

enum Inbound {
    Frame(Socket, ControlFrame),
    Closed(String),
}

#[derive(Debug, Clone)]
pub struct HostEvent {
    pub event: String,
    pub data: Value,
}

struct ReaderGuard(Vec<tokio::task::JoinHandle<()>>);

impl ReaderGuard {
    fn new() -> Self {
        Self(Vec::new())
    }

    fn push(&mut self, handle: tokio::task::JoinHandle<()>) {
        self.0.push(handle);
    }

    fn abort_all(&mut self) {
        for handle in self.0.drain(..) {
            handle.abort();
        }
    }
}

impl Drop for ReaderGuard {
    fn drop(&mut self) {
        self.abort_all();
    }
}

struct StreamTransferTask {
    stream_id: String,
    transfer_id: String,
    total_bytes: usize,
    total_chunks: usize,
}

/// Active encrypted Noise IK session over a self-hosted `ds-harness-remote` Relay.
pub struct EncryptedRelaySession {
    pub connection_id: String,
    pub host_device_id: String,
    pub capabilities: Vec<String>,
    pub harness_version: Option<String>,
    cmd_tx: mpsc::Sender<SessionCmd>,
    events_tx: broadcast::Sender<HostEvent>,
}

impl Drop for EncryptedRelaySession {
    fn drop(&mut self) {
        let _ = self.cmd_tx.try_send(SessionCmd::Close);
    }
}

enum SessionCmd {
    SendRpc {
        msg: RemoteMessage,
        reply: oneshot::Sender<Result<Value>>,
    },
    Forget(String),
    Close,
}

struct Writers {
    control: WsWrite,
    data: Option<WsWrite>,
}

impl Writers {
    async fn send(&mut self, socket: Socket, frame: &ControlFrame) -> Result<()> {
        match (socket, self.data.as_mut()) {
            (Socket::Data, Some(dw)) => send_frame(dw, frame).await,
            _ => send_frame(&mut self.control, frame).await,
        }
    }

    /// Ciphertext rides the dedicated data socket once the server assigned one.
    async fn send_relay(&mut self, frame: &ControlFrame) -> Result<()> {
        let socket = if self.data.is_some() { Socket::Data } else { Socket::Control };
        self.send(socket, frame).await
    }

    async fn pong(&mut self, socket: Socket, ping: &ControlFrame) {
        let pong = ControlFrame::new("pong", ping.payload.clone());
        let _ = self.send(socket, &pong).await;
    }

    async fn close(&mut self) {
        let _ = self.control.close().await;
        if let Some(dw) = self.data.as_mut() {
            let _ = dw.close().await;
        }
    }
}

impl EncryptedRelaySession {
    /// Connects to `wss://<server>/ws/v1/connect`, negotiates Relay, performs the
    /// Noise IK handshake against the pinned `host_identity_key`, then runs
    /// `harness.transport.describe`.
    pub async fn connect(
        server_origin: &str,
        client_device_id: &str,
        client_version: &str,
        access_token: &str,
        local_keys: &IdentityKeyPair,
        host_device_id: &str,
        host_identity_key: &str,
    ) -> Result<Self> {
        let ws_url = control_ws_url(server_origin)?;
        let (control_write, control_read) = open_ws(&ws_url, "中转控制通道").await?;
        let (in_tx, mut inbound) = mpsc::channel::<Inbound>(256);
        let mut readers = ReaderGuard::new();
        readers.push(spawn_reader(Socket::Control, control_read, in_tx.clone()));
        let mut writers = Writers {
            control: control_write,
            data: None,
        };

        // Resume/lease capabilities are deliberately not offered: this client
        // does not implement control leases, so the server must not expect them.
        let hello = ControlFrame::new(
            "hello",
            json!({
                "role": "client",
                "deviceId": client_device_id,
                "accessToken": access_token,
                "protocols": [PROTOCOL_VERSION],
                "capabilities": ["transport.relay", "transport.relay.attach"],
                "clientVersion": client_version,
            }),
        );
        writers.send(Socket::Control, &hello).await?;
        wait_for(&mut inbound, &mut writers, "hello.ack").await?;

        let req = ControlFrame::new(
            "connect.request",
            json!({ "hostDeviceId": host_device_id, "preferredTransports": ["relay"] }),
        );
        writers.send(Socket::Control, &req).await?;
        let accepted = wait_for(&mut inbound, &mut writers, "connect.accepted").await?;
        let connection_id = str_field(&accepted.payload, "connectionId", "connect.accepted")?;

        if let (Some(endpoint), Some(ticket)) = (
            accepted.payload.get("relayEndpoint").and_then(Value::as_str),
            accepted.payload.get("relayTicket").and_then(Value::as_str),
        ) {
            let (data_write, data_read) = open_ws(endpoint, "独立数据中继").await?;
            readers.push(spawn_reader(Socket::Data, data_read, in_tx.clone()));
            writers.data = Some(data_write);
            let attach = ControlFrame::new(
                "relay.attach",
                json!({
                    "connectionId": connection_id,
                    "deviceId": client_device_id,
                    "peerDeviceId": host_device_id,
                    "ticket": ticket,
                }),
            );
            writers.send(Socket::Data, &attach).await?;
            wait_for(&mut inbound, &mut writers, "relay.ready").await?;
        }
        drop(in_tx);

        let selected = ControlFrame::new(
            "transport.selected",
            json!({
                "connectionId": connection_id,
                "targetDeviceId": host_device_id,
                "transport": "relay",
            }),
        );
        writers.send(Socket::Control, &selected).await?;

        let prologue = create_noise_prologue(&connection_id, host_device_id, client_device_id)?;
        let mut noise = NoiseIkClient::new(local_keys, host_identity_key, &prologue)?;
        let msg1 = noise.write_handshake_msg1()?;
        let hs1 = ControlFrame::new(
            "secure.handshake",
            json!({
                "connectionId": connection_id,
                "targetDeviceId": host_device_id,
                "step": 1,
                "data": URL_SAFE_NO_PAD.encode(&msg1),
            }),
        );
        writers.send(Socket::Control, &hs1).await?;
        // The host may answer on either socket.
        let hs2 = wait_for(&mut inbound, &mut writers, "secure.handshake").await?;
        let step = hs2.payload.get("step").and_then(Value::as_u64).unwrap_or(0);
        if step != 2 {
            return Err(DshError::Crypto {
                code: "NOISE_HANDSHAKE_ORDER".into(),
                message: format!("预期握手 step 2，实际收到 {step}"),
            });
        }
        let hs2_bytes = decode_b64(&str_field(&hs2.payload, "data", "secure.handshake")?)?;
        noise.read_handshake_msg2(&hs2_bytes)?;

        let (cmd_tx, cmd_rx) = mpsc::channel::<SessionCmd>(64);
        let (events_tx, _) = broadcast::channel::<HostEvent>(512);
        let (transfer_tx, transfer_rx) = mpsc::channel::<StreamTransferTask>(16);
        let worker_handle = tokio::spawn(run_stream_transfer_worker(
            cmd_tx.downgrade(),
            events_tx.clone(),
            transfer_rx,
        ));
        readers.push(worker_handle);
        tokio::spawn(run_loop(Mux {
            noise,
            writers,
            inbound,
            cmd_rx,
            events: events_tx.clone(),
            transfer_tx,
            readers,
            pending: HashMap::new(),
            out_codec: SecureMessageCodec::default(),
            in_codec: SecureMessageCodec::default(),
            connection_id: connection_id.clone(),
            host_id: host_device_id.to_string(),
            client_id: client_device_id.to_string(),
        }));

        let mut session = Self {
            connection_id,
            host_device_id: host_device_id.to_string(),
            capabilities: Vec::new(),
            harness_version: None,
            cmd_tx,
            events_tx,
        };
        let desc = session
            .rpc_call("harness.transport.describe", json!({}), Duration::from_secs(10))
            .await?;
        session.capabilities = desc
            .get("capabilities")
            .and_then(Value::as_array)
            .map(|caps| caps.iter().filter_map(Value::as_str).map(String::from).collect())
            .unwrap_or_default();
        session.harness_version = desc
            .get("harnessVersion")
            .and_then(Value::as_str)
            .map(String::from);
        Ok(session)
    }

    pub fn subscribe_events(&self) -> broadcast::Receiver<HostEvent> {
        self.events_tx.subscribe()
    }

    async fn enqueue_rpc(
        &self,
        method: &str,
        params: Value,
    ) -> Result<(String, oneshot::Receiver<Result<Value>>)> {
        let msg = RemoteMessage::rpc_request(method, params);
        let id = msg.id.clone();
        let (tx, rx) = oneshot::channel();
        self.cmd_tx
            .send(SessionCmd::SendRpc { msg, reply: tx })
            .await
            .map_err(|_| DshError::Disconnected("会话后台已关闭".into()))?;
        Ok((id, rx))
    }

    async fn await_rpc(
        &self,
        method: &str,
        id: String,
        rx: oneshot::Receiver<Result<Value>>,
        timeout: Duration,
    ) -> Result<Value> {
        match tokio::time::timeout(timeout, rx).await {
            Ok(Ok(result)) => result,
            Ok(Err(_)) => Err(DshError::Disconnected("等待 RPC 响应时连接断开".into())),
            Err(_) => {
                let _ = self.cmd_tx.send(SessionCmd::Forget(id)).await;
                Err(DshError::Timeout(format!("RPC {method} 超时")))
            }
        }
    }

    pub async fn rpc_call(&self, method: &str, params: Value, timeout: Duration) -> Result<Value> {
        let (id, rx) = self.enqueue_rpc(method, params).await?;
        self.await_rpc(method, id, rx, timeout).await
    }

    /// Calls a DSH Host endpoint via `harness.remote.call` (or transparently
    /// via `harness.remote.transfer.*` when the serialized request exceeds
    /// 2 MiB or the response exceeds the inline frame limit) and unwraps the
    /// gateway `{ok, value | error}` envelope.
    pub async fn harness_call(&self, endpoint: &str, args: Value) -> Result<Value> {
        const DIRECT_CALL_LIMIT: usize = 2 * 1024 * 1024;
        let request = json!({ "endpoint": endpoint, "payload": { "args": args } });
        let encoded = serde_json::to_vec(&request).map_err(|e| DshError::Protocol {
            code: "SERIALIZE_FAILED".into(),
            message: format!("序列化请求失败: {e}"),
        })?;
        let supports_transfer = self
            .capabilities
            .iter()
            .any(|c| c == "harness.remote.transfer.v1");

        if encoded.len() > DIRECT_CALL_LIMIT {
            if !supports_transfer {
                return Err(DshError::Protocol {
                    code: "FRAME_TOO_LARGE".into(),
                    message: "当前请求超过 2 MB，但电脑端远程插件未启用分块传输能力".into(),
                });
            }
            let envelope = self.harness_call_transferred(endpoint, &encoded).await?;
            return unwrap_gateway(endpoint, envelope);
        }

        let timeout = if endpoint == "speech/transcribe" {
            Duration::from_secs(180)
        } else {
            Duration::from_secs(65)
        };
        match self.rpc_call("harness.remote.call", request, timeout).await {
            Ok(envelope) => unwrap_gateway(endpoint, envelope),
            Err(DshError::Rpc { ref code, .. })
                if code == "RESPONSE_TOO_LARGE" && supports_transfer =>
            {
                let envelope = self.harness_call_transferred(endpoint, &encoded).await?;
                unwrap_gateway(endpoint, envelope)
            }
            Err(e) => Err(e),
        }
    }

    async fn harness_call_transferred(&self, endpoint: &str, encoded: &[u8]) -> Result<Value> {
        if encoded.len() > MAX_TRANSFER_BYTES {
            return Err(DshError::Protocol {
                code: "FRAME_TOO_LARGE".into(),
                message: "单次传输超过 288 MB 协议上限".into(),
            });
        }
        let transfer_id = Uuid::now_v7().to_string();
        let total_chunks = encoded.len().div_ceil(TRANSFER_CHUNK_BYTES);
        let step_timeout = Duration::from_secs(65);
        let commit_timeout = if endpoint == "speech/transcribe" {
            Duration::from_secs(240)
        } else {
            Duration::from_secs(180)
        };

        let result: Result<Value> = async {
            self.rpc_call(
                "harness.remote.transfer.open",
                json!({
                    "transferId": transfer_id,
                    "totalBytes": encoded.len(),
                    "totalChunks": total_chunks,
                }),
                step_timeout,
            )
            .await?;

            // Pipelined upload chunks (strictly enqueued in index order 0..total_chunks)
            let mut upload_inflight: VecDeque<(String, oneshot::Receiver<Result<Value>>)> =
                VecDeque::with_capacity(TRANSFER_PIPELINE_DEPTH);
            for (index, slice) in encoded.chunks(TRANSFER_CHUNK_BYTES).enumerate() {
                let pending = self
                    .enqueue_rpc(
                        "harness.remote.transfer.chunk",
                        json!({
                            "transferId": transfer_id,
                            "index": index,
                            "data": STANDARD.encode(slice),
                        }),
                    )
                    .await;
                match pending {
                    Ok(item) => upload_inflight.push_back(item),
                    Err(e) => {
                        for (id, _) in upload_inflight.drain(..) {
                            let _ = self.cmd_tx.send(SessionCmd::Forget(id)).await;
                        }
                        return Err(e);
                    }
                }
                if upload_inflight.len() >= TRANSFER_PIPELINE_DEPTH {
                    if let Some((id, rx)) = upload_inflight.pop_front() {
                        if let Err(e) = self
                            .await_rpc("harness.remote.transfer.chunk", id, rx, step_timeout)
                            .await
                        {
                            for (rem_id, _) in upload_inflight.drain(..) {
                                let _ = self.cmd_tx.send(SessionCmd::Forget(rem_id)).await;
                            }
                            return Err(e);
                        }
                    }
                }
            }
            while let Some((id, rx)) = upload_inflight.pop_front() {
                if let Err(e) = self
                    .await_rpc("harness.remote.transfer.chunk", id, rx, step_timeout)
                    .await
                {
                    for (rem_id, _) in upload_inflight.drain(..) {
                        let _ = self.cmd_tx.send(SessionCmd::Forget(rem_id)).await;
                    }
                    return Err(e);
                }
            }

            let committed = self
                .rpc_call(
                    "harness.remote.transfer.commit",
                    json!({ "transferId": transfer_id }),
                    commit_timeout,
                )
                .await?;

            if committed.get("kind").and_then(Value::as_str) == Some("inline") {
                return Ok(committed.get("response").cloned().unwrap_or(Value::Null));
            }

            let total_bytes = committed
                .get("totalBytes")
                .and_then(Value::as_u64)
                .unwrap_or(0) as usize;
            let resp_chunks = committed
                .get("totalChunks")
                .and_then(Value::as_u64)
                .unwrap_or(0) as usize;
            if committed.get("kind").and_then(Value::as_str) != Some("chunked")
                || total_bytes == 0
                || total_bytes > MAX_TRANSFER_BYTES
                || resp_chunks != total_bytes.div_ceil(TRANSFER_CHUNK_BYTES)
            {
                return Err(DshError::Protocol {
                    code: "TRANSFER_INVALID".into(),
                    message: format!("{endpoint}: 分块响应描述无效"),
                });
            }

            let out = download_transfer_chunks(
                &self.cmd_tx,
                &transfer_id,
                total_bytes,
                resp_chunks,
                step_timeout,
                endpoint,
            )
            .await?;
            parse_js_json_slice(&out).map_err(|e| DshError::Protocol {
                code: "TRANSFER_JSON_INVALID".into(),
                message: format!("{endpoint}: 分块响应非合法 JSON: {e}"),
            })
        }
        .await;

        let _ = self
            .rpc_call(
                "harness.remote.transfer.close",
                json!({ "transferId": transfer_id }),
                Duration::from_secs(5),
            )
            .await;

        result
    }

    /// Opens a logical Host stream (`session/follow`, `$events`, ...). Items
    /// arrive as `harness.remote.frame` events carrying this `streamId`.
    pub async fn open_stream(&self, endpoint: &str, args: Value) -> Result<String> {
        let stream_id = Uuid::new_v4().to_string();
        let supports_stream_transfer = self
            .capabilities
            .iter()
            .any(|c| c == "harness.remote.stream.transfer.v1");
        let mut params = json!({
            "streamId": stream_id,
            "endpoint": endpoint,
            "payload": { "args": args },
        });
        if supports_stream_transfer {
            if let Some(map) = params.as_object_mut() {
                map.insert("transferFrames".into(), Value::Bool(true));
            }
        }
        self.rpc_call(
            "harness.remote.stream.open",
            params,
            Duration::from_secs(35),
        )
        .await?;
        Ok(stream_id)
    }

    pub async fn close_stream(&self, stream_id: &str) -> Result<()> {
        self.rpc_call(
            "harness.remote.stream.close",
            json!({ "streamId": stream_id }),
            Duration::from_secs(35),
        )
        .await
        .map(|_| ())
    }

    pub async fn close(&self) {
        let _ = self.cmd_tx.send(SessionCmd::Close).await;
    }
}

fn unwrap_gateway(endpoint: &str, envelope: Value) -> Result<Value> {
    match envelope.get("ok").and_then(Value::as_bool) {
        Some(true) => Ok(envelope.get("value").cloned().unwrap_or(Value::Null)),
        Some(false) => {
            let err = envelope.get("error");
            let field = |k: &str| err.and_then(|e| e.get(k)).and_then(Value::as_str);
            Err(DshError::Rpc {
                code: field("code").unwrap_or("REMOTE_ERROR").to_string(),
                message: field("message").unwrap_or("主机返回错误").to_string(),
                retryable: err
                    .and_then(|e| e.get("details"))
                    .and_then(|d| d.get("retryable"))
                    .and_then(Value::as_bool)
                    .unwrap_or(false),
            })
        }
        None => Err(DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("{endpoint}: 主机返回格式无效"),
        }),
    }
}

async fn send_rpc_on_channel(
    cmd_tx: &mpsc::Sender<SessionCmd>,
    method: &str,
    params: Value,
    timeout: Duration,
) -> Result<Value> {
    let msg = RemoteMessage::rpc_request(method, params);
    let id = msg.id.clone();
    let (tx, rx) = oneshot::channel();
    cmd_tx
        .send(SessionCmd::SendRpc { msg, reply: tx })
        .await
        .map_err(|_| DshError::Disconnected("会话后台已关闭".into()))?;
    match tokio::time::timeout(timeout, rx).await {
        Ok(Ok(result)) => result,
        Ok(Err(_)) => Err(DshError::Disconnected("等待 RPC 响应时连接断开".into())),
        Err(_) => {
            let _ = cmd_tx.send(SessionCmd::Forget(id)).await;
            Err(DshError::Timeout(format!("RPC {method} 超时")))
        }
    }
}

async fn download_transfer_chunks(
    cmd_tx: &mpsc::Sender<SessionCmd>,
    transfer_id: &str,
    total_bytes: usize,
    total_chunks: usize,
    step_timeout: Duration,
    label: &str,
) -> Result<Vec<u8>> {
    let mut out = Vec::with_capacity(total_bytes);
    let mut read_inflight: VecDeque<(String, oneshot::Receiver<Result<Value>>)> =
        VecDeque::with_capacity(TRANSFER_PIPELINE_DEPTH);
    let mut next_to_request = 0usize;

    let enqueue_chunk = |index: usize| {
        let msg = RemoteMessage::rpc_request(
            "harness.remote.transfer.read",
            json!({ "transferId": transfer_id, "index": index }),
        );
        let id = msg.id.clone();
        (id, msg)
    };

    while next_to_request < total_chunks && read_inflight.len() < TRANSFER_PIPELINE_DEPTH {
        let (id, msg) = enqueue_chunk(next_to_request);
        let (tx, rx) = oneshot::channel();
        if cmd_tx
            .send(SessionCmd::SendRpc { msg, reply: tx })
            .await
            .is_err()
        {
            for (rem_id, _) in read_inflight.drain(..) {
                let _ = cmd_tx.send(SessionCmd::Forget(rem_id)).await;
            }
            return Err(DshError::Disconnected("会话后台已关闭".into()));
        }
        read_inflight.push_back((id, rx));
        next_to_request += 1;
    }

    while let Some((id, rx)) = read_inflight.pop_front() {
        let chunk = match tokio::time::timeout(step_timeout, rx).await {
            Ok(Ok(Ok(v))) => v,
            Ok(Ok(Err(e))) => {
                for (rem_id, _) in read_inflight.drain(..) {
                    let _ = cmd_tx.send(SessionCmd::Forget(rem_id)).await;
                }
                return Err(e);
            }
            Ok(Err(_)) => {
                for (rem_id, _) in read_inflight.drain(..) {
                    let _ = cmd_tx.send(SessionCmd::Forget(rem_id)).await;
                }
                return Err(DshError::Disconnected("等待分块响应时连接断开".into()));
            }
            Err(_) => {
                let _ = cmd_tx.send(SessionCmd::Forget(id)).await;
                for (rem_id, _) in read_inflight.drain(..) {
                    let _ = cmd_tx.send(SessionCmd::Forget(rem_id)).await;
                }
                return Err(DshError::Timeout(format!(
                    "RPC harness.remote.transfer.read 超时"
                )));
            }
        };
        if next_to_request < total_chunks {
            let (next_id, msg) = enqueue_chunk(next_to_request);
            let (tx, rx) = oneshot::channel();
            if cmd_tx
                .send(SessionCmd::SendRpc { msg, reply: tx })
                .await
                .is_err()
            {
                for (rem_id, _) in read_inflight.drain(..) {
                    let _ = cmd_tx.send(SessionCmd::Forget(rem_id)).await;
                }
                return Err(DshError::Disconnected("会话后台已关闭".into()));
            }
            read_inflight.push_back((next_id, rx));
            next_to_request += 1;
        }
        let data = chunk
            .get("data")
            .and_then(Value::as_str)
            .ok_or_else(|| DshError::Protocol {
                code: "TRANSFER_CHUNK_MISSING".into(),
                message: format!("{label}: 分块响应缺少数据"),
            })?;
        let bytes = STANDARD.decode(data).map_err(|e| DshError::Protocol {
            code: "TRANSFER_CHUNK_INVALID".into(),
            message: format!("{label}: 分块响应解码失败: {e}"),
        })?;
        out.extend_from_slice(&bytes);
    }
    Ok(out)
}

fn parse_stream_transfer_task(data: &Value) -> Option<StreamTransferTask> {
    let transfer = data.get("transfer")?.as_object()?;
    if transfer.get("kind").and_then(Value::as_str) != Some("chunked") {
        return None;
    }
    let stream_id = data.get("streamId").and_then(Value::as_str)?.to_string();
    let transfer_id = transfer.get("transferId").and_then(Value::as_str)?.to_string();
    let total_bytes = transfer.get("totalBytes").and_then(Value::as_u64)? as usize;
    let total_chunks = transfer.get("totalChunks").and_then(Value::as_u64)? as usize;
    if stream_id.is_empty()
        || transfer_id.is_empty()
        || total_bytes == 0
        || total_bytes > MAX_TRANSFER_BYTES
        || total_chunks != total_bytes.div_ceil(TRANSFER_CHUNK_BYTES)
    {
        return None;
    }
    Some(StreamTransferTask {
        stream_id,
        transfer_id,
        total_bytes,
        total_chunks,
    })
}

async fn run_stream_transfer_worker(
    cmd_tx: mpsc::WeakSender<SessionCmd>,
    events_tx: broadcast::Sender<HostEvent>,
    mut rx: mpsc::Receiver<StreamTransferTask>,
) {
    let step_timeout = Duration::from_secs(65);
    while let Some(task) = rx.recv().await {
        let Some(tx) = cmd_tx.upgrade() else {
            break;
        };
        let fetched = download_transfer_chunks(
            &tx,
            &task.transfer_id,
            task.total_bytes,
            task.total_chunks,
            step_timeout,
            "harness.remote.frame",
        )
        .await;
        let _ = send_rpc_on_channel(
            &tx,
            "harness.remote.transfer.close",
            json!({ "transferId": task.transfer_id }),
            Duration::from_secs(5),
        )
        .await;
        if let Ok(bytes) = fetched {
            if let Ok(frame) = parse_js_json_slice::<Value>(&bytes) {
                let valid = frame.get("streamId").and_then(Value::as_str)
                    == Some(task.stream_id.as_str())
                    && frame.get("hasValue").and_then(Value::as_bool) == Some(true)
                    && frame.get("transfer").is_none();
                if valid {
                    let _ = events_tx.send(HostEvent {
                        event: "harness.remote.frame".to_string(),
                        data: frame,
                    });
                }
            }
        }
    }
}

struct Mux {
    noise: NoiseIkClient,
    writers: Writers,
    inbound: mpsc::Receiver<Inbound>,
    cmd_rx: mpsc::Receiver<SessionCmd>,
    events: broadcast::Sender<HostEvent>,
    transfer_tx: mpsc::Sender<StreamTransferTask>,
    readers: ReaderGuard,
    pending: HashMap<String, oneshot::Sender<Result<Value>>>,
    out_codec: SecureMessageCodec,
    in_codec: SecureMessageCodec,
    connection_id: String,
    host_id: String,
    client_id: String,
}

async fn run_loop(mut mux: Mux) {
    let reason = loop {
        tokio::select! {
            cmd = mux.cmd_rx.recv() => match cmd {
                None | Some(SessionCmd::Close) => {
                    break "客户端主动断开".to_string();
                }
                Some(SessionCmd::Forget(id)) => {
                    mux.pending.remove(&id);
                }
                Some(SessionCmd::SendRpc { msg, reply }) => {
                    if let Err(e) = mux.send_rpc(msg, reply).await {
                        break format!("发送失败: {e}");
                    }
                }
            },
            item = mux.inbound.recv() => match item {
                None => break "中转连接已关闭".to_string(),
                Some(Inbound::Closed(why)) => break why,
                Some(Inbound::Frame(socket, frame)) => match frame.frame_type.as_str() {
                    "ping" => mux.writers.pong(socket, &frame).await,
                    "relay" => {
                        if let Err(e) = mux.handle_relay(&frame) {
                            break format!("解密或解析失败: {e}");
                        }
                    }
                    "relay.detach" => break "主机已从中继断开".to_string(),
                    "error" | "connect.rejected" => {
                        break frame.payload.get("message").and_then(Value::as_str)
                            .unwrap_or("中转服务器关闭了连接").to_string();
                    }
                    _ => {}
                },
            },
        }
    };
    let _ = tokio::time::timeout(Duration::from_millis(500), mux.writers.close()).await;
    mux.readers.abort_all();
    for (_, tx) in mux.pending.drain() {
        let _ = tx.send(Err(DshError::Disconnected(reason.clone())));
    }
    let _ = mux.events.send(HostEvent {
        event: DISCONNECTED_EVENT.into(),
        data: json!({ "reason": reason }),
    });
}

impl Mux {
    async fn send_rpc(
        &mut self,
        msg: RemoteMessage,
        reply: oneshot::Sender<Result<Value>>,
    ) -> Result<()> {
        // Encoding failures only refuse this request; the channel stays up.
        let frames = match msg.encode().and_then(|b| self.out_codec.encode(&b)) {
            Ok(f) => f,
            Err(e) => {
                let _ = reply.send(Err(e));
                return Ok(());
            }
        };
        self.pending.insert(msg.id.clone(), reply);
        for fragment in frames {
            let (ct, counter) = self.noise.encrypt(&fragment)?;
            let frame = ControlFrame::new(
                "relay",
                json!({
                    "connectionId": self.connection_id,
                    "targetDeviceId": self.host_id,
                    "counter": counter,
                    "ciphertext": URL_SAFE_NO_PAD.encode(&ct),
                }),
            );
            self.writers.send_relay(&frame).await?;
        }
        Ok(())
    }

    fn handle_relay(&mut self, frame: &ControlFrame) -> Result<()> {
        let p = &frame.payload;
        if p.get("connectionId").and_then(Value::as_str) != Some(self.connection_id.as_str())
            || p.get("targetDeviceId").and_then(Value::as_str) != Some(self.client_id.as_str())
        {
            return Ok(());
        }
        let ct = decode_b64(&str_field(p, "ciphertext", "relay")?)?;
        let counter = p.get("counter").and_then(Value::as_u64);
        let pt = self.noise.decrypt(&ct, counter)?;
        let Some(complete) = self.in_codec.decode(&pt)? else {
            return Ok(());
        };
        let msg = RemoteMessage::decode(&complete)?;
        let payload = msg.payload;
        let request_id = payload.get("requestId").and_then(Value::as_str).map(String::from);
        match msg.msg_type.as_str() {
            "rpc.response" => {
                if let Some(tx) = request_id.and_then(|id| self.pending.remove(&id)) {
                    let _ = tx.send(Ok(payload.get("result").cloned().unwrap_or(Value::Null)));
                }
            }
            "rpc.error" => {
                if let Some(tx) = request_id.and_then(|id| self.pending.remove(&id)) {
                    let field = |k: &str| payload.get(k).and_then(Value::as_str);
                    let _ = tx.send(Err(DshError::Rpc {
                        code: field("code").unwrap_or("RPC_ERROR").to_string(),
                        message: field("message").unwrap_or("Host RPC error").to_string(),
                        retryable: payload.get("retryable").and_then(Value::as_bool).unwrap_or(false),
                    }));
                }
            }
            "event" => {
                let event = payload.get("event").and_then(Value::as_str).unwrap_or("unknown");
                let data = payload.get("data").cloned().unwrap_or(Value::Null);
                if event == "harness.remote.frame" {
                    if let Some(task) = parse_stream_transfer_task(&data) {
                        if self.transfer_tx.try_send(task).is_ok() {
                            return Ok(());
                        }
                    }
                }
                let _ = self.events.send(HostEvent {
                    event: event.to_string(),
                    data,
                });
            }
            _ => {}
        }
        Ok(())
    }
}

async fn open_ws(url: &str, label: &str) -> Result<(WsWrite, WsRead)> {
    let (stream, _) = tokio::time::timeout(Duration::from_secs(12), connect_async(url))
        .await
        .map_err(|_| DshError::Timeout(format!("连接{label}超时")))?
        .map_err(|e| DshError::Network(format!("连接{label}失败: {e}")))?;
    Ok(stream.split())
}

fn spawn_reader(
    socket: Socket,
    mut read: WsRead,
    tx: mpsc::Sender<Inbound>,
) -> tokio::task::JoinHandle<()> {
    tokio::spawn(async move {
        let why = loop {
            match read.next().await {
                Some(Ok(Message::Text(text))) => match parse_js_json_str::<ControlFrame>(&text) {
                    Ok(frame) => {
                        if tx.send(Inbound::Frame(socket, frame)).await.is_err() {
                            return;
                        }
                    }
                    Err(e) => break format!("收到无法解析的帧: {e}"),
                },
                Some(Ok(Message::Close(close))) => {
                    break close
                        .map(|c| format!("服务器关闭连接 ({}): {}", u16::from(c.code), c.reason))
                        .unwrap_or_else(|| "服务器关闭连接".into());
                }
                Some(Ok(_)) => {}
                Some(Err(e)) => break format!("网络中断: {e}"),
                None => break "连接已结束".into(),
            }
        };
        let _ = tx.send(Inbound::Closed(why)).await;
    })
}

async fn send_frame(sink: &mut WsWrite, frame: &ControlFrame) -> Result<()> {
    let text = serde_json::to_string(frame).map_err(|e| DshError::Protocol {
        code: "ENCODE_FAILED".into(),
        message: format!("{e}"),
    })?;
    sink.send(Message::Text(text.into()))
        .await
        .map_err(|e| DshError::Network(format!("发送帧失败: {e}")))
}

/// Waits for `expected` during setup, answering pings and failing on
/// rejections; unrelated frames are dropped.
async fn wait_for(
    inbound: &mut mpsc::Receiver<Inbound>,
    writers: &mut Writers,
    expected: &str,
) -> Result<ControlFrame> {
    let wait = async {
        loop {
            match inbound.recv().await {
                None => return Err(DshError::Disconnected(format!("等待 {expected} 时连接结束"))),
                Some(Inbound::Closed(why)) => {
                    return Err(DshError::Disconnected(format!("等待 {expected} 时{why}")));
                }
                Some(Inbound::Frame(socket, frame)) => match frame.frame_type.as_str() {
                    "ping" => writers.pong(socket, &frame).await,
                    "error" | "connect.rejected" => {
                        let field = |k: &str| frame.payload.get(k).and_then(Value::as_str);
                        return Err(DshError::Api {
                            code: field("code").unwrap_or("CONNECTION_REJECTED").to_string(),
                            message: field("message").unwrap_or("中转服务器拒绝了连接").to_string(),
                            status: None,
                            retryable: frame.payload.get("retryable").and_then(Value::as_bool).unwrap_or(false),
                        });
                    }
                    t if t == expected => return Ok(frame),
                    _ => {}
                },
            }
        }
    };
    tokio::time::timeout(Duration::from_secs(12), wait)
        .await
        .map_err(|_| DshError::Timeout(format!("等待 {expected} 超时")))?
}

fn str_field(payload: &Value, key: &str, ctx: &str) -> Result<String> {
    payload
        .get(key)
        .and_then(Value::as_str)
        .map(String::from)
        .ok_or_else(|| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("{ctx} 缺少 {key}"),
        })
}

fn decode_b64(text: &str) -> Result<Vec<u8>> {
    URL_SAFE_NO_PAD.decode(text).map_err(|_| DshError::Protocol {
        code: "INVALID_MESSAGE".into(),
        message: "非法 base64url 数据".into(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gateway_envelope_unwraps_value_and_error() {
        let ok = unwrap_gateway("session/list", json!({"ok": true, "value": {"items": [1]}})).unwrap();
        assert_eq!(ok, json!({"items": [1]}));
        let err = unwrap_gateway(
            "session/list",
            json!({"ok": false, "error": {"code": "gateway/bad-request", "message": "bad"}}),
        )
        .unwrap_err();
        assert!(matches!(err, DshError::Rpc { ref code, .. } if code == "gateway/bad-request"));
        assert!(unwrap_gateway("x", json!({"items": []})).is_err());
    }

    #[test]
    fn parses_valid_chunked_stream_transfer_descriptor() {
        let data = json!({
            "streamId": "stream-1",
            "hasValue": true,
            "transfer": {
                "kind": "chunked",
                "transferId": "tr-1",
                "totalBytes": 5 * 1024 * 1024,
                "totalChunks": 10
            }
        });
        let task = parse_stream_transfer_task(&data).expect("valid chunked descriptor");
        assert_eq!(task.stream_id, "stream-1");
        assert_eq!(task.transfer_id, "tr-1");
        assert_eq!(task.total_chunks, 10);

        // Mismatched chunk count must be rejected.
        let invalid = json!({
            "streamId": "stream-1",
            "hasValue": true,
            "transfer": {
                "kind": "chunked",
                "transferId": "tr-1",
                "totalBytes": 5 * 1024 * 1024,
                "totalChunks": 3
            }
        });
        assert!(parse_stream_transfer_task(&invalid).is_none());
    }
}
