use std::collections::{BTreeMap, HashMap};
use std::future::Future;
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use std::io::{Read as _, Write as _};
use bytes::{Bytes, BytesMut};
use flate2::Compression;
use flate2::read::DeflateDecoder;
use flate2::write::DeflateEncoder;
use serde::Serialize;
use serde_json::Value;
use sha2::{Digest, Sha256};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::sync::{Semaphore, mpsc, oneshot, watch};

use crate::crypto::{NoiseTransport, hex_encode};
use crate::error::{LinkError, Result};
use crate::handshake::HandshakeOutcome;
use crate::mux::{
    BlobCreditPayload, BlobDonePayload, BlobErrorPayload, BlobMetaPayload, BlobOp, BlobOpenPayload,
    CHUNK_FLAG_DEFLATE, CHUNK_HEADER_LEN, COMPRESS_MIN_BYTES, ChunkHeader,
    DEFAULT_BLOB_CHUNK_BYTES, FrameType, MAX_INNER_PAYLOAD_LEN, MAX_REASSEMBLED_MSG_BYTES,
    MSG_CHUNK_PAYLOAD_BYTES, MuxFrame, ResumeAckPayload, ResumeBindPayload, RpcErrPayload,
    RpcReqPayload, StreamClosePayload, StreamOpenPayload, StreamPayload, decode_blob_chunk,
    decode_chunk_frame_payload, decode_inner_frame, decode_stream_payload, encode_blob_chunk,
    encode_chunk_frame_payload, encode_inner_frame, encode_stream_binary, encode_stream_json,
};
use crate::types::{CAP_COMPRESS_DEFLATE_V1, CAP_RESUME_V1, TransportMode};
use crate::wire::{PacketKind, WirePacket, read_packet, write_packet_no_flush};

pub const HIGH_QUEUE_CAPACITY: usize = 256;
pub const BULK_QUEUE_CAPACITY: usize = 32;
pub const STREAM_QUEUE_CAPACITY: usize = 256;
pub const BLOB_INITIAL_CREDIT_CHUNKS: u32 = 64;
pub const BLOB_CREDIT_REFILL_THRESHOLD: u32 = 16;
pub const MAX_BLOB_CREDIT_WINDOW: usize = 256;
pub const BLOB_RECV_QUEUE_CAPACITY: usize = 72;
pub const MAX_HIGH_STREAK_BEFORE_BULK: u32 = 16;
pub const MAX_INFLIGHT_REASSEMBLIES: usize = 32;
pub const MAX_TOTAL_REASSEMBLY_BYTES: usize = 32 * 1024 * 1024;
pub const REASSEMBLY_TTL: Duration = Duration::from_secs(30);
pub const BLOB_META_TIMEOUT: Duration = Duration::from_secs(10);

pub type BoxFuture<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

pub trait MuxHandler: Send + Sync + 'static {
    fn handle_rpc(
        &self,
        _session: MuxSession,
        _channel_id: u32,
        req: RpcReqPayload,
    ) -> BoxFuture<'static, std::result::Result<Value, RpcErrPayload>> {
        let method = req.method;
        Box::pin(async move {
            Err(RpcErrPayload {
                code: "METHOD_NOT_FOUND".into(),
                message: format!("unknown RPC method: {method}"),
                retryable: false,
            })
        })
    }

    fn handle_stream_open(
        &self,
        _session: MuxSession,
        _channel_id: u32,
        _req: StreamOpenPayload,
        _inbound: mpsc::Receiver<StreamPayload>,
    ) -> BoxFuture<'static, std::result::Result<(), RpcErrPayload>> {
        Box::pin(async move {
            Err(RpcErrPayload {
                code: "STREAM_UNSUPPORTED".into(),
                message: "stream endpoint not supported".into(),
                retryable: false,
            })
        })
    }

    fn handle_blob_open(
        &self,
        session: MuxSession,
        channel_id: u32,
        _req: BlobOpenPayload,
        _inbound: mpsc::Receiver<BlobEvent>,
    ) -> BoxFuture<'static, ()> {
        Box::pin(async move {
            let _ = session
                .send_blob_error(
                    channel_id,
                    BlobErrorPayload {
                        code: "BLOB_UNSUPPORTED".into(),
                        message: "blob transfer not supported".into(),
                        retryable: false,
                    },
                )
                .await;
        })
    }

    fn handle_phone_push(
        &self,
        _session: MuxSession,
        _channel_id: u32,
        _payload: Value,
    ) -> BoxFuture<'static, Value> {
        Box::pin(async move { serde_json::json!({ "ok": false, "error": "unsupported" }) })
    }

    fn handle_resume_bind(
        &self,
        _session: MuxSession,
        _channel_id: u32,
        req: ResumeBindPayload,
    ) -> BoxFuture<'static, ResumeAckPayload> {
        Box::pin(async move {
            ResumeAckPayload {
                resumed: false,
                server_seq: 0,
                missed_events: Vec::new(),
                session_token: req.session_token,
                message: Some("resume not enabled".into()),
            }
        })
    }

    fn on_close(&self, _connection_id: String, _reason: String) {}
}

#[derive(Default)]
pub struct NoopMuxHandler;

impl MuxHandler for NoopMuxHandler {}

#[derive(Debug)]
pub enum BlobEvent {
    Meta(BlobMetaPayload),
    Chunk { offset: u64, data: Bytes },
    Done(BlobDonePayload),
    Error(BlobErrorPayload),
}

#[derive(Debug, Clone)]
pub struct BlobDownloadSummary {
    pub meta: BlobMetaPayload,
    pub total_bytes: u64,
    pub sha256: String,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct SessionTrafficStats {
    pub tx_wire_bytes: u64,
    pub rx_wire_bytes: u64,
    pub tx_raw_bytes: u64,
    pub rx_raw_bytes: u64,
    pub tx_compressed_bytes: u64,
    pub rx_compressed_bytes: u64,
}

#[derive(Debug, Clone)]
pub struct SessionMeta {
    pub mode: TransportMode,
    pub connection_id: String,
    pub host_device_id: String,
    pub client_device_id: String,
    pub remote_static_b64: String,
    pub negotiated_capabilities: Vec<String>,
    pub peer_resume_token: Option<String>,
}

struct ReassemblyEntry {
    orig_frame_type: FrameType,
    total_chunks: u16,
    flags: u8,
    received_bytes: usize,
    chunks: BTreeMap<u16, Bytes>,
    created_at: Instant,
}

struct InnerState {
    pending_rpc: HashMap<u32, oneshot::Sender<std::result::Result<Value, RpcErrPayload>>>,
    pending_phone: HashMap<u32, oneshot::Sender<Value>>,
    pending_ping: HashMap<u32, (Instant, oneshot::Sender<Duration>)>,
    pending_resume: HashMap<u32, oneshot::Sender<ResumeAckPayload>>,
    streams: HashMap<u32, mpsc::Sender<StreamPayload>>,
    blobs: HashMap<u32, mpsc::Sender<BlobEvent>>,
    blob_send_credits: HashMap<u32, Arc<Semaphore>>,
    reassemblies: HashMap<(u32, u32), ReassemblyEntry>,
    reassembly_bytes: usize,
}

struct MuxSessionInner {
    meta: SessionMeta,
    is_initiator: bool,
    high_tx: mpsc::Sender<MuxFrame>,
    bulk_tx: mpsc::Sender<MuxFrame>,
    next_channel_id: AtomicU32,
    next_chunk_msg_id: AtomicU32,
    tx_wire_bytes: AtomicU64,
    rx_wire_bytes: AtomicU64,
    tx_plaintext_bytes: AtomicU64,
    rx_plaintext_bytes: AtomicU64,
    tx_raw_bytes: AtomicU64,
    rx_raw_bytes: AtomicU64,
    tx_compressed_bytes: AtomicU64,
    rx_compressed_bytes: AtomicU64,
    closed: AtomicBool,
    closed_tx: watch::Sender<bool>,
    closed_rx: watch::Receiver<bool>,
    shutdown_tx: watch::Sender<bool>,
    shutdown_rx: watch::Receiver<bool>,
    close_reason: Mutex<Option<String>>,
    state: Mutex<InnerState>,
}

enum PendingKind {
    Rpc,
    Phone,
    Resume,
    Ping,
    Stream,
    Blob,
}

struct ChannelCleanupGuard<'a> {
    session: &'a MuxSession,
    channel_id: u32,
    kind: PendingKind,
    active: bool,
}

impl<'a> ChannelCleanupGuard<'a> {
    fn new(session: &'a MuxSession, channel_id: u32, kind: PendingKind) -> Self {
        Self {
            session,
            channel_id,
            kind,
            active: true,
        }
    }

    fn disarm(&mut self) {
        self.active = false;
    }
}

impl Drop for ChannelCleanupGuard<'_> {
    fn drop(&mut self) {
        if !self.active {
            return;
        }
        let mut state = self.session.inner.state.lock().unwrap();
        match self.kind {
            PendingKind::Rpc => {
                state.pending_rpc.remove(&self.channel_id);
            }
            PendingKind::Phone => {
                state.pending_phone.remove(&self.channel_id);
            }
            PendingKind::Resume => {
                state.pending_resume.remove(&self.channel_id);
            }
            PendingKind::Ping => {
                state.pending_ping.remove(&self.channel_id);
            }
            PendingKind::Stream => {
                state.streams.remove(&self.channel_id);
            }
            PendingKind::Blob => {
                state.blobs.remove(&self.channel_id);
                if let Some(sem) = state.blob_send_credits.remove(&self.channel_id) {
                    sem.close();
                }
            }
        }
    }
}

#[derive(Clone)]
pub struct MuxSession {
    inner: Arc<MuxSessionInner>,
}

pub struct MuxStream {
    session: MuxSession,
    channel_id: u32,
    rx: mpsc::Receiver<StreamPayload>,
    closed: bool,
}

impl MuxStream {
    pub fn channel_id(&self) -> u32 {
        self.channel_id
    }

    pub async fn send_json(&self, value: &Value) -> Result<()> {
        self.session.send_stream_json(self.channel_id, value).await
    }

    pub async fn send_binary(&self, data: &[u8]) -> Result<()> {
        self.session.send_stream_binary(self.channel_id, data).await
    }

    pub async fn recv(&mut self) -> Option<StreamPayload> {
        self.rx.recv().await
    }

    pub async fn close(mut self, reason: impl Into<String>) -> Result<()> {
        self.closed = true;
        self.session.remove_stream(self.channel_id);
        self.session.send_stream_close(self.channel_id, reason).await
    }
}

impl Drop for MuxStream {
    fn drop(&mut self) {
        if !self.closed {
            self.session.remove_stream(self.channel_id);
        }
    }
}

pub struct BlobDownloadHandle {
    session: MuxSession,
    channel_id: u32,
    pub meta: BlobMetaPayload,
    rx: mpsc::Receiver<BlobEvent>,
    unacked_credits: u32,
    completed: bool,
}

impl BlobDownloadHandle {
    pub fn channel_id(&self) -> u32 {
        self.channel_id
    }

    pub async fn next_event(&mut self) -> Option<BlobEvent> {
        let ev = self.rx.recv().await;
        match &ev {
            Some(BlobEvent::Chunk { .. }) => {
                self.unacked_credits = self.unacked_credits.saturating_add(1);
                if self.unacked_credits >= BLOB_CREDIT_REFILL_THRESHOLD {
                    let grant = self.unacked_credits;
                    self.unacked_credits = 0;
                    let _ = self.session.send_blob_credit(self.channel_id, grant).await;
                }
            }
            Some(BlobEvent::Done(_)) | Some(BlobEvent::Error(_)) | None => {
                self.completed = true;
            }
            Some(BlobEvent::Meta(_)) => {}
        }
        ev
    }

    pub async fn read_all_into<W: AsyncWrite + Unpin>(
        mut self,
        sink: &mut W,
    ) -> Result<BlobDownloadSummary> {
        let mut hasher = Sha256::new();
        let mut received: u64 = 0;
        let expected_start = self.meta.offset;

        while let Some(ev) = self.next_event().await {
            match ev {
                BlobEvent::Chunk { offset, data } => {
                    let Some(expected_offset) = expected_start.checked_add(received) else {
                        return Err(LinkError::blob(
                            "OFFSET_OVERFLOW",
                            "blob offset overflow",
                            false,
                        ));
                    };
                    if offset != expected_offset {
                        return Err(LinkError::blob(
                            "OFFSET_MISMATCH",
                            format!("expected blob offset {expected_offset}, got {offset}"),
                            true,
                        ));
                    }
                    sink.write_all(&data).await?;
                    hasher.update(&data);
                    let Some(next_received) = received.checked_add(data.len() as u64) else {
                        return Err(LinkError::blob(
                            "OFFSET_OVERFLOW",
                            "blob received byte count overflow",
                            false,
                        ));
                    };
                    received = next_received;
                }
                BlobEvent::Done(done) => {
                    sink.flush().await?;
                    if done.total_bytes != received {
                        return Err(LinkError::blob(
                            "LENGTH_MISMATCH",
                            format!(
                                "blob done totalBytes={} != received={received}",
                                done.total_bytes
                            ),
                            true,
                        ));
                    }
                    let actual_sha = hex_encode(&hasher.finalize());
                    if actual_sha != done.sha256 {
                        return Err(LinkError::blob(
                            "CHECKSUM_MISMATCH",
                            format!("expected sha256={}, got {actual_sha}", done.sha256),
                            true,
                        ));
                    }
                    return Ok(BlobDownloadSummary {
                        meta: self.meta.clone(),
                        total_bytes: received,
                        sha256: actual_sha,
                    });
                }
                BlobEvent::Error(err) => {
                    return Err(LinkError::blob(err.code, err.message, err.retryable));
                }
                BlobEvent::Meta(_) => {}
            }
        }
        Err(LinkError::ConnectionClosed(
            "blob download stream closed before BlobDone".into(),
        ))
    }
}

impl Drop for BlobDownloadHandle {
    fn drop(&mut self) {
        self.session.remove_blob(self.channel_id);
        if !self.completed
            && !self.session.is_closed()
            && let Ok(frame) = MuxFrame::json(
                FrameType::BlobError,
                self.channel_id,
                &BlobErrorPayload {
                    code: "CANCELLED".into(),
                    message: "blob download cancelled by consumer".into(),
                    retryable: false,
                },
            )
        {
            self.session.try_send_high_or_spawn(frame);
        }
    }
}

enum NextTx {
    High(MuxFrame),
    Bulk(MuxFrame),
    Shutdown,
}

async fn wait_shutdown(rx: &mut watch::Receiver<bool>) {
    if *rx.borrow() {
        return;
    }
    while rx.changed().await.is_ok() {
        if *rx.borrow() {
            return;
        }
    }
}

async fn next_priority_frame(
    high_rx: &mut mpsc::Receiver<MuxFrame>,
    bulk_rx: &mut mpsc::Receiver<MuxFrame>,
    shutdown_rx: &mut watch::Receiver<bool>,
    high_streak: &mut u32,
) -> NextTx {
    // Anti-starvation: after 16 consecutive high-priority frames, let 1 ready bulk chunk through.
    if *high_streak >= MAX_HIGH_STREAK_BEFORE_BULK
        && let Ok(frame) = bulk_rx.try_recv()
    {
        *high_streak = 0;
        return NextTx::Bulk(frame);
    }

    tokio::select! {
        biased;
        _ = wait_shutdown(shutdown_rx) => NextTx::Shutdown,
        maybe_high = high_rx.recv() => {
            match maybe_high {
                Some(frame) => {
                    *high_streak = high_streak.saturating_add(1);
                    NextTx::High(frame)
                }
                None => NextTx::Shutdown,
            }
        }
        maybe_bulk = bulk_rx.recv() => {
            match maybe_bulk {
                Some(frame) => {
                    *high_streak = 0;
                    NextTx::Bulk(frame)
                }
                None => NextTx::Shutdown,
            }
        }
    }
}

fn build_session_shell(
    outcome: &HandshakeOutcome,
    is_initiator: bool,
) -> (MuxSession, mpsc::Receiver<MuxFrame>, mpsc::Receiver<MuxFrame>) {
    let (high_tx, high_rx) = mpsc::channel::<MuxFrame>(HIGH_QUEUE_CAPACITY);
    let (bulk_tx, bulk_rx) = mpsc::channel::<MuxFrame>(BULK_QUEUE_CAPACITY);
    let (closed_tx, closed_rx) = watch::channel(false);
    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let inner = Arc::new(MuxSessionInner {
        meta: SessionMeta {
            mode: outcome.meta.mode,
            connection_id: outcome.meta.connection_id.clone(),
            host_device_id: outcome.meta.host_device_id.clone(),
            client_device_id: outcome.meta.client_device_id.clone(),
            remote_static_b64: outcome.remote_static_b64.clone(),
            negotiated_capabilities: outcome.negotiated_capabilities.clone(),
            peer_resume_token: outcome.peer_resume_token.clone(),
        },
        is_initiator,
        high_tx,
        bulk_tx,
        next_channel_id: AtomicU32::new(if is_initiator { 1 } else { 2 }),
        next_chunk_msg_id: AtomicU32::new(1),
        tx_wire_bytes: AtomicU64::new(outcome.tx_wire_bytes),
        rx_wire_bytes: AtomicU64::new(outcome.rx_wire_bytes),
        tx_plaintext_bytes: AtomicU64::new(0),
        rx_plaintext_bytes: AtomicU64::new(0),
        tx_raw_bytes: AtomicU64::new(0),
        rx_raw_bytes: AtomicU64::new(0),
        tx_compressed_bytes: AtomicU64::new(0),
        rx_compressed_bytes: AtomicU64::new(0),
        closed: AtomicBool::new(false),
        closed_tx,
        closed_rx,
        shutdown_tx,
        shutdown_rx,
        close_reason: Mutex::new(None),
        state: Mutex::new(InnerState {
            pending_rpc: HashMap::new(),
            pending_phone: HashMap::new(),
            pending_ping: HashMap::new(),
            pending_resume: HashMap::new(),
            streams: HashMap::new(),
            blobs: HashMap::new(),
            blob_send_credits: HashMap::new(),
            reassemblies: HashMap::new(),
            reassembly_bytes: 0,
        }),
    });
    (MuxSession { inner }, high_rx, bulk_rx)
}

fn encrypt_frame_packet(
    transport: &NoiseTransport,
    frame: &MuxFrame,
) -> Result<WirePacket> {
    let plaintext = encode_inner_frame(frame)?;
    let ct = transport.encrypt(&plaintext)?;
    WirePacket::new(PacketKind::EncryptedFrame, ct)
}

impl MuxSession {
    /// Starts a `MuxSession` over an `AsyncRead + AsyncWrite` stream (Direct TCP IPv4/IPv6).
    /// Initiator (client) allocates odd channel IDs; responder (host) allocates even channel IDs.
    pub fn from_stream<S>(
        stream: S,
        outcome: HandshakeOutcome,
        is_initiator: bool,
        handler: Arc<dyn MuxHandler>,
    ) -> Self
    where
        S: AsyncRead + AsyncWrite + Send + 'static,
    {
        let (session, mut high_rx, mut bulk_rx) = build_session_shell(&outcome, is_initiator);
        let (rd, wr) = tokio::io::split(stream);
        let mut rd = tokio::io::BufReader::with_capacity(128 * 1024, rd);
        let mut wr = tokio::io::BufWriter::with_capacity(128 * 1024, wr);
        let tx_transport = outcome.transport.clone();
        let rx_transport = outcome.transport;

        let writer_session = session.clone();
        let writer_handler = Arc::clone(&handler);
        let mut writer_shutdown_rx = session.inner.shutdown_rx.clone();
        tokio::spawn(async move {
            let mut high_streak = 0u32;
            let close_reason = loop {
                match next_priority_frame(
                    &mut high_rx,
                    &mut bulk_rx,
                    &mut writer_shutdown_rx,
                    &mut high_streak,
                )
                .await
                {
                    NextTx::High(frame) | NextTx::Bulk(frame) => {
                        let pkt = match encrypt_frame_packet(&tx_transport, &frame) {
                            Ok(p) => p,
                            Err(e) => break format!("encrypt error: {e}"),
                        };
                        let wire_len = pkt.wire_len() as u64;
                        if let Err(e) = write_packet_no_flush(&mut wr, &pkt).await {
                            break format!("write error: {e}");
                        }
                        writer_session
                            .inner
                            .tx_wire_bytes
                            .fetch_add(wire_len, Ordering::Relaxed);
                        writer_session
                            .inner
                            .tx_plaintext_bytes
                            .fetch_add(frame.payload.len() as u64, Ordering::Relaxed);

                        if (frame.frame_type != FrameType::BlobChunk
                            || (high_rx.is_empty() && bulk_rx.is_empty()))
                            && let Err(e) = wr.flush().await
                        {
                            break format!("flush error: {e}");
                        }
                    }
                    NextTx::Shutdown => {
                        let _ = wr.flush().await;
                        let _ = wr.shutdown().await;
                        break "local shutdown".to_string();
                    }
                }
            };
            writer_session.mark_closed(close_reason, Some(&*writer_handler));
        });

        let reader_session = session.clone();
        let mut reader_shutdown_rx = session.inner.shutdown_rx.clone();
        tokio::spawn(async move {
            let close_reason = loop {
                let res = tokio::select! {
                    biased;
                    _ = wait_shutdown(&mut reader_shutdown_rx) => break "local shutdown".to_string(),
                    r = read_packet(&mut rd) => r,
                };
                match res {
                    Ok(Some(pkt)) => {
                        if let Err(e) =
                            reader_session.handle_inbound_packet(pkt, &rx_transport, &handler).await
                        {
                            break format!("inbound error: {e}");
                        }
                    }
                    Ok(None) => break "peer EOF".to_string(),
                    Err(e) => break format!("read error: {e}"),
                }
            };
            reader_session.mark_closed(close_reason, Some(&*handler));
        });

        session
    }

    /// Starts a `MuxSession` over `WirePacket` channels (for WebSocket `Message::Binary` frames).
    pub fn from_channels(
        pkt_tx: mpsc::Sender<WirePacket>,
        mut pkt_rx: mpsc::Receiver<WirePacket>,
        outcome: HandshakeOutcome,
        is_initiator: bool,
        handler: Arc<dyn MuxHandler>,
    ) -> Self {
        let (session, mut high_rx, mut bulk_rx) = build_session_shell(&outcome, is_initiator);
        let tx_transport = outcome.transport.clone();
        let rx_transport = outcome.transport;

        let writer_session = session.clone();
        let writer_handler = Arc::clone(&handler);
        let mut writer_shutdown_rx = session.inner.shutdown_rx.clone();
        tokio::spawn(async move {
            let mut high_streak = 0u32;
            let close_reason = loop {
                match next_priority_frame(
                    &mut high_rx,
                    &mut bulk_rx,
                    &mut writer_shutdown_rx,
                    &mut high_streak,
                )
                .await
                {
                    NextTx::High(frame) | NextTx::Bulk(frame) => {
                        let pkt = match encrypt_frame_packet(&tx_transport, &frame) {
                            Ok(p) => p,
                            Err(e) => break format!("encrypt error: {e}"),
                        };
                        let wire_len = pkt.wire_len() as u64;
                        if pkt_tx.send(pkt).await.is_err() {
                            break "outbound packet channel closed".to_string();
                        }
                        writer_session
                            .inner
                            .tx_wire_bytes
                            .fetch_add(wire_len, Ordering::Relaxed);
                        writer_session
                            .inner
                            .tx_plaintext_bytes
                            .fetch_add(frame.payload.len() as u64, Ordering::Relaxed);
                    }
                    NextTx::Shutdown => break "local shutdown".to_string(),
                }
            };
            writer_session.mark_closed(close_reason, Some(&*writer_handler));
        });

        let reader_session = session.clone();
        let mut reader_shutdown_rx = session.inner.shutdown_rx.clone();
        tokio::spawn(async move {
            let close_reason = loop {
                let maybe_pkt = tokio::select! {
                    biased;
                    _ = wait_shutdown(&mut reader_shutdown_rx) => break "local shutdown".to_string(),
                    p = pkt_rx.recv() => p,
                };
                match maybe_pkt {
                    Some(pkt) => {
                        if let Err(e) =
                            reader_session.handle_inbound_packet(pkt, &rx_transport, &handler).await
                        {
                            break format!("inbound error: {e}");
                        }
                    }
                    None => break "inbound packet channel closed".to_string(),
                }
            };
            reader_session.mark_closed(close_reason, Some(&*handler));
        });

        session
    }

    pub fn meta(&self) -> &SessionMeta {
        &self.inner.meta
    }

    pub fn has_capability(&self, cap: &str) -> bool {
        self.inner
            .meta
            .negotiated_capabilities
            .iter()
            .any(|c| c == cap)
    }

    pub fn deflate_enabled(&self) -> bool {
        self.has_capability(CAP_COMPRESS_DEFLATE_V1)
    }

    pub fn resume_supported(&self) -> bool {
        self.has_capability(CAP_RESUME_V1)
    }

    pub fn peer_resume_token(&self) -> Option<&str> {
        self.inner.meta.peer_resume_token.as_deref()
    }

    pub fn tx_wire_bytes(&self) -> u64 {
        self.inner.tx_wire_bytes.load(Ordering::Relaxed)
    }

    pub fn rx_wire_bytes(&self) -> u64 {
        self.inner.rx_wire_bytes.load(Ordering::Relaxed)
    }

    pub fn tx_plaintext_bytes(&self) -> u64 {
        self.inner.tx_plaintext_bytes.load(Ordering::Relaxed)
    }

    pub fn rx_plaintext_bytes(&self) -> u64 {
        self.inner.rx_plaintext_bytes.load(Ordering::Relaxed)
    }

    pub fn traffic_stats(&self) -> SessionTrafficStats {
        SessionTrafficStats {
            tx_wire_bytes: self.inner.tx_wire_bytes.load(Ordering::Relaxed),
            rx_wire_bytes: self.inner.rx_wire_bytes.load(Ordering::Relaxed),
            tx_raw_bytes: self.inner.tx_raw_bytes.load(Ordering::Relaxed),
            rx_raw_bytes: self.inner.rx_raw_bytes.load(Ordering::Relaxed),
            tx_compressed_bytes: self.inner.tx_compressed_bytes.load(Ordering::Relaxed),
            rx_compressed_bytes: self.inner.rx_compressed_bytes.load(Ordering::Relaxed),
        }
    }

    pub fn is_closed(&self) -> bool {
        self.inner.closed.load(Ordering::SeqCst)
    }

    pub fn close_reason(&self) -> Option<String> {
        self.inner.close_reason.lock().ok().and_then(|g| g.clone())
    }

    pub fn close(&self) {
        let _ = self.inner.shutdown_tx.send(true);
    }

    pub async fn closed(&self) {
        let mut rx = self.inner.closed_rx.clone();
        if *rx.borrow() {
            return;
        }
        while rx.changed().await.is_ok() {
            if *rx.borrow() {
                return;
            }
        }
    }

    fn is_valid_peer_channel(&self, channel_id: u32) -> bool {
        channel_id != 0 && (channel_id.is_multiple_of(2) == self.inner.is_initiator)
    }

    fn try_send_high_or_spawn(&self, frame: MuxFrame) {
        if self.is_closed() {
            return;
        }
        match self.inner.high_tx.try_send(frame) {
            Ok(()) | Err(mpsc::error::TrySendError::Closed(_)) => {}
            Err(mpsc::error::TrySendError::Full(frame)) => {
                let session = self.clone();
                tokio::spawn(async move {
                    let _ = session.send_high_frame(frame).await;
                });
            }
        }
    }

    pub fn alloc_channel_id(&self) -> u32 {
        self.inner.next_channel_id.fetch_add(2, Ordering::Relaxed)
    }

    pub async fn send_high_frame(&self, frame: MuxFrame) -> Result<()> {
        if self.is_closed() {
            return Err(LinkError::ConnectionClosed("session is closed".into()));
        }
        self.inner
            .high_tx
            .send(frame)
            .await
            .map_err(|_| LinkError::ConnectionClosed("session writer closed".into()))
    }

    pub async fn send_bulk_frame(&self, frame: MuxFrame) -> Result<()> {
        if self.is_closed() {
            return Err(LinkError::ConnectionClosed("session is closed".into()));
        }
        self.inner
            .bulk_tx
            .send(frame)
            .await
            .map_err(|_| LinkError::ConnectionClosed("session writer closed".into()))
    }

    pub async fn send_payload_high(
        &self,
        frame_type: FrameType,
        channel_id: u32,
        payload: Bytes,
    ) -> Result<()> {
        if payload.len() > MAX_REASSEMBLED_MSG_BYTES {
            return Err(LinkError::protocol(
                "PAYLOAD_TOO_LARGE",
                format!(
                    "payload length {} exceeds max reassembled message size {MAX_REASSEMBLED_MSG_BYTES}",
                    payload.len()
                ),
            ));
        }

        let raw_len = payload.len();
        let mut flags = 0u8;
        let mut send_bytes = payload;

        if self.deflate_enabled() && frame_type.is_chunkable() && raw_len >= COMPRESS_MIN_BYTES {
            let mut encoder = DeflateEncoder::new(Vec::new(), Compression::fast());
            if encoder.write_all(&send_bytes).is_ok()
                && let Ok(compressed) = encoder.finish()
                && compressed.len() + CHUNK_HEADER_LEN < raw_len
                && compressed.len() * 10 <= raw_len * 9
            {
                flags = CHUNK_FLAG_DEFLATE;
                send_bytes = Bytes::from(compressed);
            }
        }

        let wire_payload_len = send_bytes.len();
        if flags == 0 && wire_payload_len <= MAX_INNER_PAYLOAD_LEN {
            let res = self
                .send_high_frame(MuxFrame::new(frame_type, channel_id, send_bytes)?)
                .await;
            if res.is_ok() {
                self.inner
                    .tx_raw_bytes
                    .fetch_add(raw_len as u64, Ordering::Relaxed);
                self.inner
                    .tx_compressed_bytes
                    .fetch_add(wire_payload_len as u64, Ordering::Relaxed);
            }
            return res;
        }
        if !frame_type.is_chunkable() {
            return Err(LinkError::protocol(
                "FRAME_NOT_CHUNKABLE",
                format!("frame type {frame_type:?} cannot be chunked"),
            ));
        }
        let total_chunks = send_bytes.len().div_ceil(MSG_CHUNK_PAYLOAD_BYTES).max(1);
        if total_chunks > u16::MAX as usize {
            return Err(LinkError::protocol(
                "PAYLOAD_TOO_LARGE",
                format!("payload requires {total_chunks} chunks, exceeding protocol limit"),
            ));
        }
        let msg_id = self.inner.next_chunk_msg_id.fetch_add(1, Ordering::Relaxed);
        for (idx, slice) in send_bytes.chunks(MSG_CHUNK_PAYLOAD_BYTES).enumerate() {
            let header = ChunkHeader {
                orig_frame_type: frame_type,
                msg_id,
                seq: idx as u16,
                total_chunks: total_chunks as u16,
                flags,
            };
            let chunk_payload = encode_chunk_frame_payload(&header, slice)?;
            self.send_high_frame(MuxFrame::new(FrameType::Chunk, channel_id, chunk_payload)?)
                .await?;
        }
        self.inner
            .tx_raw_bytes
            .fetch_add(raw_len as u64, Ordering::Relaxed);
        self.inner
            .tx_compressed_bytes
            .fetch_add(wire_payload_len as u64, Ordering::Relaxed);
        Ok(())
    }

    pub async fn send_json_high<T: Serialize>(
        &self,
        frame_type: FrameType,
        channel_id: u32,
        value: &T,
    ) -> Result<()> {
        let bytes = serde_json::to_vec(value)
            .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;
        self.send_payload_high(frame_type, channel_id, Bytes::from(bytes))
            .await
    }

    pub fn reassembly_stats(&self) -> (usize, usize) {
        let state = self.inner.state.lock().unwrap();
        (state.reassemblies.len(), state.reassembly_bytes)
    }

    fn evict_expired_reassemblies_locked(state: &mut InnerState, now: Instant) {
        let expired: Vec<(u32, u32)> = state
            .reassemblies
            .iter()
            .filter(|(_, e)| now.saturating_duration_since(e.created_at) >= REASSEMBLY_TTL)
            .map(|(k, _)| *k)
            .collect();
        for key in expired {
            if let Some(entry) = state.reassemblies.remove(&key) {
                state.reassembly_bytes = state.reassembly_bytes.saturating_sub(entry.received_bytes);
            }
        }
    }

    fn remove_channel_reassemblies_locked(state: &mut InnerState, channel_id: u32) {
        let keys: Vec<(u32, u32)> = state
            .reassemblies
            .keys()
            .filter(|(ch, _)| *ch == channel_id)
            .copied()
            .collect();
        for key in keys {
            if let Some(entry) = state.reassemblies.remove(&key) {
                state.reassembly_bytes = state.reassembly_bytes.saturating_sub(entry.received_bytes);
            }
        }
    }

    pub async fn rpc_call(&self, method: &str, params: Value, timeout: Duration) -> Result<Value> {
        let channel_id = self.alloc_channel_id();
        let (tx, rx) = oneshot::channel();
        {
            let mut state = self.inner.state.lock().unwrap();
            if self.is_closed() {
                return Err(LinkError::ConnectionClosed("session is closed".into()));
            }
            state.pending_rpc.insert(channel_id, tx);
        }
        let _guard = ChannelCleanupGuard::new(self, channel_id, PendingKind::Rpc);
        let req = RpcReqPayload {
            method: method.to_string(),
            params,
        };
        self.send_json_high(FrameType::RpcReq, channel_id, &req).await?;
        match tokio::time::timeout(timeout, rx).await {
            Ok(Ok(Ok(val))) => Ok(val),
            Ok(Ok(Err(err))) => Err(LinkError::rpc(err.code, err.message, err.retryable)),
            Ok(Err(_)) => Err(LinkError::ConnectionClosed("RPC response channel dropped".into())),
            Err(_) => Err(LinkError::Timeout(format!("RPC '{method}' timed out"))),
        }
    }

    pub async fn open_stream(&self, endpoint: &str, args: Value) -> Result<MuxStream> {
        let channel_id = self.alloc_channel_id();
        let (tx, rx) = mpsc::channel(STREAM_QUEUE_CAPACITY);
        {
            let mut state = self.inner.state.lock().unwrap();
            if self.is_closed() {
                return Err(LinkError::ConnectionClosed("session is closed".into()));
            }
            state.streams.insert(channel_id, tx);
        }
        let mut guard = ChannelCleanupGuard::new(self, channel_id, PendingKind::Stream);
        let open = StreamOpenPayload {
            endpoint: endpoint.to_string(),
            args,
        };
        let frame = MuxFrame::json(FrameType::StreamOpen, channel_id, &open)?;
        self.send_high_frame(frame).await?;
        guard.disarm();
        Ok(MuxStream {
            session: self.clone(),
            channel_id,
            rx,
            closed: false,
        })
    }

    pub async fn send_stream_json(&self, channel_id: u32, value: &Value) -> Result<()> {
        let payload = encode_stream_json(value)?;
        self.send_payload_high(FrameType::StreamFrame, channel_id, payload)
            .await
    }

    pub async fn send_stream_binary(&self, channel_id: u32, data: &[u8]) -> Result<()> {
        let payload = encode_stream_binary(data)?;
        self.send_payload_high(FrameType::StreamFrame, channel_id, payload)
            .await
    }

    pub async fn send_stream_close(
        &self,
        channel_id: u32,
        reason: impl Into<String>,
    ) -> Result<()> {
        let frame = MuxFrame::json(
            FrameType::StreamClose,
            channel_id,
            &StreamClosePayload {
                reason: reason.into(),
            },
        )?;
        self.send_high_frame(frame).await
    }

    pub async fn send_blob_meta(&self, channel_id: u32, meta: BlobMetaPayload) -> Result<()> {
        let frame = MuxFrame::json(FrameType::BlobMeta, channel_id, &meta)?;
        // Must share bulk_tx with BlobChunk so BlobChunk can never overtake BlobMeta.
        self.send_bulk_frame(frame).await
    }

    pub async fn send_blob_credit(&self, channel_id: u32, chunks: u32) -> Result<()> {
        if chunks == 0 {
            return Ok(());
        }
        let frame = MuxFrame::json(FrameType::BlobCredit, channel_id, &BlobCreditPayload { chunks })?;
        self.send_high_frame(frame).await
    }

    pub async fn send_blob_chunk(&self, channel_id: u32, offset: u64, data: &[u8]) -> Result<()> {
        let credit_sem = self
            .inner
            .state
            .lock()
            .unwrap()
            .blob_send_credits
            .get(&channel_id)
            .cloned();
        let Some(sem) = credit_sem else {
            return Err(LinkError::blob(
                "CHANNEL_CLOSED",
                "blob channel is not open for sending chunks",
                false,
            ));
        };
        let permit = sem.acquire().await.map_err(|_| {
            LinkError::ConnectionClosed("blob credit window closed".into())
        })?;
        permit.forget();
        let payload = encode_blob_chunk(offset, data)?;
        self.send_bulk_frame(MuxFrame::new(FrameType::BlobChunk, channel_id, payload)?)
            .await
    }

    pub async fn send_blob_done(&self, channel_id: u32, done: BlobDonePayload) -> Result<()> {
        let frame = MuxFrame::json(FrameType::BlobDone, channel_id, &done)?;
        // Must share bulk_tx with BlobChunk so BlobDone cannot overtake in-flight chunks.
        self.send_bulk_frame(frame).await
    }

    pub async fn send_blob_error(&self, channel_id: u32, err: BlobErrorPayload) -> Result<()> {
        let frame = MuxFrame::json(FrameType::BlobError, channel_id, &err)?;
        // Must share bulk_tx with BlobChunk to preserve chunk ordering before error termination.
        self.send_bulk_frame(frame).await
    }

    /// Initiates a blob download and waits for the initial `BlobMeta` (or `BlobError`).
    /// Returns a `BlobDownloadHandle` allowing callers to stream chunks progressively
    /// or call `read_all_into(...)` with SHA-256 verification.
    pub async fn start_blob_download(
        &self,
        path: &str,
        offset: u64,
        max_bytes: Option<u64>,
    ) -> Result<BlobDownloadHandle> {
        self.start_blob_download_with_timeout(path, offset, max_bytes, BLOB_META_TIMEOUT)
            .await
    }

    pub(crate) async fn start_blob_download_with_timeout(
        &self,
        path: &str,
        offset: u64,
        max_bytes: Option<u64>,
        meta_timeout: Duration,
    ) -> Result<BlobDownloadHandle> {
        let channel_id = self.alloc_channel_id();
        let (tx, mut rx) = mpsc::channel(BLOB_RECV_QUEUE_CAPACITY);
        {
            let mut state = self.inner.state.lock().unwrap();
            if self.is_closed() {
                return Err(LinkError::ConnectionClosed("session is closed".into()));
            }
            state.blobs.insert(channel_id, tx);
        }
        let mut guard = ChannelCleanupGuard::new(self, channel_id, PendingKind::Blob);
        let open = BlobOpenPayload {
            op: BlobOp::Download,
            path: path.to_string(),
            offset,
            max_bytes,
        };
        let frame = MuxFrame::json(FrameType::BlobOpen, channel_id, &open)?;
        self.send_high_frame(frame).await?;

        let maybe_event = match tokio::time::timeout(meta_timeout, rx.recv()).await {
            Ok(ev) => ev,
            Err(_) => {
                return Err(LinkError::Timeout(
                    "等待电脑端打开文件超时，请检查电脑端文件访问权限或重试".into(),
                ));
            }
        };
        match maybe_event {
            Some(BlobEvent::Meta(meta)) => {
                guard.disarm();
                Ok(BlobDownloadHandle {
                    session: self.clone(),
                    channel_id,
                    meta,
                    rx,
                    unacked_credits: 0,
                    completed: false,
                })
            }
            Some(BlobEvent::Error(err)) => {
                Err(LinkError::blob(err.code, err.message, err.retryable))
            }
            Some(other) => Err(LinkError::protocol(
                "UNEXPECTED_BLOB_EVENT",
                format!("expected BlobMeta, got {other:?}"),
            )),
            None => Err(LinkError::ConnectionClosed(
                "blob channel closed before BlobMeta".into(),
            )),
        }
    }

    pub async fn download_blob<W: AsyncWrite + Unpin>(
        &self,
        path: &str,
        offset: u64,
        max_bytes: Option<u64>,
        sink: &mut W,
    ) -> Result<BlobDownloadSummary> {
        let handle = self.start_blob_download(path, offset, max_bytes).await?;
        handle.read_all_into(sink).await
    }

    pub async fn upload_blob<R: AsyncRead + Unpin>(
        &self,
        path: &str,
        offset: u64,
        reader: &mut R,
    ) -> Result<BlobDonePayload> {
        let channel_id = self.alloc_channel_id();
        let (tx, mut rx) = mpsc::channel(BLOB_RECV_QUEUE_CAPACITY);
        {
            let mut state = self.inner.state.lock().unwrap();
            if self.is_closed() {
                return Err(LinkError::ConnectionClosed("session is closed".into()));
            }
            state.blobs.insert(channel_id, tx);
            state.blob_send_credits.insert(
                channel_id,
                Arc::new(Semaphore::new(BLOB_INITIAL_CREDIT_CHUNKS as usize)),
            );
        }
        let _guard = ChannelCleanupGuard::new(self, channel_id, PendingKind::Blob);
        let open = BlobOpenPayload {
            op: BlobOp::Upload,
            path: path.to_string(),
            offset,
            max_bytes: None,
        };
        let frame = MuxFrame::json(FrameType::BlobOpen, channel_id, &open)?;
        // Must traverse `bulk_tx` FIFO so `BlobChunk` / `BlobDone` never overtake
        // `BlobOpen(Upload)` when `high_streak >= MAX_HIGH_STREAK_BEFORE_BULK`.
        self.send_bulk_frame(frame).await?;

        let mut buf = vec![0u8; DEFAULT_BLOB_CHUNK_BYTES];
        let mut cursor = offset;
        let mut total = 0u64;
        let mut hasher = Sha256::new();
        loop {
            let n = reader.read(&mut buf).await?;
            if n == 0 {
                break;
            }
            hasher.update(&buf[..n]);
            if let Err(send_err) = self.send_blob_chunk(channel_id, cursor, &buf[..n]).await {
                if let Ok(BlobEvent::Error(err)) = rx.try_recv() {
                    return Err(LinkError::blob(err.code, err.message, err.retryable));
                }
                return Err(send_err);
            }
            cursor = cursor.checked_add(n as u64).ok_or_else(|| {
                LinkError::blob("OFFSET_OVERFLOW", "upload cursor overflow", false)
            })?;
            total = total.checked_add(n as u64).ok_or_else(|| {
                LinkError::blob("OFFSET_OVERFLOW", "upload total overflow", false)
            })?;
        }
        let done = BlobDonePayload {
            total_bytes: total,
            sha256: hex_encode(&hasher.finalize()),
        };
        if let Err(send_err) = self.send_blob_done(channel_id, done).await {
            if let Ok(BlobEvent::Error(err)) = rx.try_recv() {
                return Err(LinkError::blob(err.code, err.message, err.retryable));
            }
            return Err(send_err);
        }

        match rx.recv().await {
            Some(BlobEvent::Done(ack)) => Ok(ack),
            Some(BlobEvent::Error(err)) => {
                Err(LinkError::blob(err.code, err.message, err.retryable))
            }
            Some(other) => Err(LinkError::protocol(
                "UNEXPECTED_BLOB_EVENT",
                format!("expected BlobDone ack, got {other:?}"),
            )),
            None => Err(LinkError::ConnectionClosed(
                "upload blob channel closed before ack".into(),
            )),
        }
    }

    pub async fn send_phone_push(&self, payload: Value, timeout: Duration) -> Result<Value> {
        let channel_id = self.alloc_channel_id();
        let (tx, rx) = oneshot::channel();
        {
            let mut state = self.inner.state.lock().unwrap();
            if self.is_closed() {
                return Err(LinkError::ConnectionClosed("session is closed".into()));
            }
            state.pending_phone.insert(channel_id, tx);
        }
        let _guard = ChannelCleanupGuard::new(self, channel_id, PendingKind::Phone);
        self.send_json_high(FrameType::PhonePush, channel_id, &payload)
            .await?;
        match tokio::time::timeout(timeout, rx).await {
            Ok(Ok(val)) => Ok(val),
            Ok(Err(_)) => Err(LinkError::ConnectionClosed("phone ack channel dropped".into())),
            Err(_) => Err(LinkError::Timeout("phone push timed out".into())),
        }
    }

    pub async fn resume_bind(
        &self,
        session_token: &str,
        last_seen_seq: u64,
        timeout: Duration,
    ) -> Result<ResumeAckPayload> {
        let channel_id = self.alloc_channel_id();
        let (tx, rx) = oneshot::channel();
        {
            let mut state = self.inner.state.lock().unwrap();
            if self.is_closed() {
                return Err(LinkError::ConnectionClosed("session is closed".into()));
            }
            state.pending_resume.insert(channel_id, tx);
        }
        let _guard = ChannelCleanupGuard::new(self, channel_id, PendingKind::Resume);
        let frame = MuxFrame::json(
            FrameType::ResumeBind,
            channel_id,
            &ResumeBindPayload {
                session_token: session_token.to_string(),
                last_seen_seq,
            },
        )?;
        self.send_high_frame(frame).await?;
        match tokio::time::timeout(timeout, rx).await {
            Ok(Ok(ack)) => Ok(ack),
            Ok(Err(_)) => Err(LinkError::ConnectionClosed("resume ack dropped".into())),
            Err(_) => Err(LinkError::Timeout("resume bind timed out".into())),
        }
    }

    pub async fn ping(&self, timeout: Duration) -> Result<Duration> {
        let channel_id = self.alloc_channel_id();
        let (tx, rx) = oneshot::channel();
        let started = Instant::now();
        {
            let mut state = self.inner.state.lock().unwrap();
            if self.is_closed() {
                return Err(LinkError::ConnectionClosed("session is closed".into()));
            }
            state.pending_ping.insert(channel_id, (started, tx));
        }
        let _guard = ChannelCleanupGuard::new(self, channel_id, PendingKind::Ping);
        let ts_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_millis() as u64;
        let frame = MuxFrame::new(FrameType::Ping, channel_id, Bytes::copy_from_slice(&ts_ms.to_be_bytes()))?;
        self.send_high_frame(frame).await?;
        match tokio::time::timeout(timeout, rx).await {
            Ok(Ok(rtt)) => Ok(rtt),
            Ok(Err(_)) => Err(LinkError::ConnectionClosed("pong channel dropped".into())),
            Err(_) => Err(LinkError::Timeout("ping timed out".into())),
        }
    }

    pub fn remove_stream(&self, channel_id: u32) {
        let mut state = self.inner.state.lock().unwrap();
        state.streams.remove(&channel_id);
        Self::remove_channel_reassemblies_locked(&mut state, channel_id);
    }

    pub fn remove_blob(&self, channel_id: u32) {
        let mut state = self.inner.state.lock().unwrap();
        state.blobs.remove(&channel_id);
        if let Some(sem) = state.blob_send_credits.remove(&channel_id) {
            sem.close();
        }
    }

    async fn handle_inbound_packet(
        &self,
        pkt: WirePacket,
        transport: &NoiseTransport,
        handler: &Arc<dyn MuxHandler>,
    ) -> Result<()> {
        self.inner
            .rx_wire_bytes
            .fetch_add(pkt.wire_len() as u64, Ordering::Relaxed);
        if pkt.kind != PacketKind::EncryptedFrame {
            return Err(LinkError::protocol(
                "UNEXPECTED_PACKET_KIND",
                format!("expected EncryptedFrame post-handshake, got {:?}", pkt.kind),
            ));
        }
        let plaintext = transport.decrypt(&pkt.payload)?;
        let frame = decode_inner_frame(&plaintext)?;
        self.inner
            .rx_plaintext_bytes
            .fetch_add(frame.payload.len() as u64, Ordering::Relaxed);
        self.dispatch_frame(frame, handler)
    }

    fn dispatch_frame(&self, frame: MuxFrame, handler: &Arc<dyn MuxHandler>) -> Result<()> {
        if frame.frame_type == FrameType::Chunk {
            return self.handle_chunk_frame(frame.channel_id, frame.payload, handler);
        }
        let len = frame.payload.len() as u64;
        self.inner.rx_raw_bytes.fetch_add(len, Ordering::Relaxed);
        self.inner
            .rx_compressed_bytes
            .fetch_add(len, Ordering::Relaxed);
        self.dispatch_logical_frame(frame.frame_type, frame.channel_id, frame.payload, handler)
    }

    fn handle_chunk_frame(
        &self,
        channel_id: u32,
        payload: Bytes,
        handler: &Arc<dyn MuxHandler>,
    ) -> Result<()> {
        let (header, data) = decode_chunk_frame_payload(payload)?;
        let key = (channel_id, header.msg_id);
        let now = Instant::now();
        let assembled = {
            let mut state = self.inner.state.lock().unwrap();
            Self::evict_expired_reassemblies_locked(&mut state, now);

            if !state.reassemblies.contains_key(&key) {
                if state.reassemblies.len() >= MAX_INFLIGHT_REASSEMBLIES {
                    return Err(LinkError::protocol(
                        "TOO_MANY_REASSEMBLIES",
                        format!("in-flight reassemblies exceeded max {MAX_INFLIGHT_REASSEMBLIES}"),
                    ));
                }
                if data.len() > MAX_REASSEMBLED_MSG_BYTES {
                    return Err(LinkError::protocol(
                        "PAYLOAD_TOO_LARGE",
                        format!(
                            "chunk length {} exceeds max reassembled size {MAX_REASSEMBLED_MSG_BYTES}",
                            data.len()
                        ),
                    ));
                }
                if state.reassembly_bytes.saturating_add(data.len()) > MAX_TOTAL_REASSEMBLY_BYTES {
                    return Err(LinkError::protocol(
                        "REASSEMBLY_BUFFER_FULL",
                        format!(
                            "total reassembly buffer would exceed max {MAX_TOTAL_REASSEMBLY_BYTES}"
                        ),
                    ));
                }
                state.reassemblies.insert(
                    key,
                    ReassemblyEntry {
                        orig_frame_type: header.orig_frame_type,
                        total_chunks: header.total_chunks,
                        flags: header.flags,
                        received_bytes: 0,
                        chunks: BTreeMap::new(),
                        created_at: now,
                    },
                );
            }

            let cur_total_bytes = state.reassembly_bytes;
            let entry = state.reassemblies.get_mut(&key).unwrap();
            if entry.orig_frame_type != header.orig_frame_type
                || entry.total_chunks != header.total_chunks
                || entry.flags != header.flags
            {
                let dropped_bytes = state
                    .reassemblies
                    .remove(&key)
                    .map(|e| e.received_bytes)
                    .unwrap_or(0);
                state.reassembly_bytes = cur_total_bytes.saturating_sub(dropped_bytes);
                return Err(LinkError::protocol(
                    "CHUNK_METADATA_MISMATCH",
                    "chunk orig_frame_type, total_chunks, or flags does not match existing message",
                ));
            }
            if entry.chunks.contains_key(&header.seq) {
                let dropped_bytes = state
                    .reassemblies
                    .remove(&key)
                    .map(|e| e.received_bytes)
                    .unwrap_or(0);
                state.reassembly_bytes = cur_total_bytes.saturating_sub(dropped_bytes);
                return Err(LinkError::protocol(
                    "DUPLICATE_CHUNK_SEQ",
                    format!("duplicate chunk seq {} for msg_id {}", header.seq, header.msg_id),
                ));
            }

            let next_msg_bytes = match entry.received_bytes.checked_add(data.len()) {
                Some(n) if n <= MAX_REASSEMBLED_MSG_BYTES => n,
                _ => {
                    let dropped_bytes = state
                        .reassemblies
                        .remove(&key)
                        .map(|e| e.received_bytes)
                        .unwrap_or(0);
                    state.reassembly_bytes = cur_total_bytes.saturating_sub(dropped_bytes);
                    return Err(LinkError::protocol(
                        "PAYLOAD_TOO_LARGE",
                        format!("reassembled message exceeds max {MAX_REASSEMBLED_MSG_BYTES}"),
                    ));
                }
            };
            let next_total_bytes = match cur_total_bytes.checked_add(data.len()) {
                Some(n) if n <= MAX_TOTAL_REASSEMBLY_BYTES => n,
                _ => {
                    let dropped_bytes = state
                        .reassemblies
                        .remove(&key)
                        .map(|e| e.received_bytes)
                        .unwrap_or(0);
                    state.reassembly_bytes = cur_total_bytes.saturating_sub(dropped_bytes);
                    return Err(LinkError::protocol(
                        "REASSEMBLY_BUFFER_FULL",
                        format!(
                            "total reassembly buffer would exceed max {MAX_TOTAL_REASSEMBLY_BYTES}"
                        ),
                    ));
                }
            };

            entry.chunks.insert(header.seq, data);
            entry.received_bytes = next_msg_bytes;
            let is_complete = entry.chunks.len() == entry.total_chunks as usize;
            state.reassembly_bytes = next_total_bytes;

            if is_complete {
                let mut completed = state.reassemblies.remove(&key).unwrap();
                state.reassembly_bytes =
                    state.reassembly_bytes.saturating_sub(completed.received_bytes);
                let mut buf = BytesMut::with_capacity(completed.received_bytes);
                for seq in 0..completed.total_chunks {
                    let Some(part) = completed.chunks.remove(&seq) else {
                        return Err(LinkError::protocol(
                            "MISSING_CHUNK_SEQ",
                            format!("missing chunk seq {seq} during reassembly"),
                        ));
                    };
                    buf.extend_from_slice(&part);
                }
                let full = buf.freeze();
                if full.len() > MAX_REASSEMBLED_MSG_BYTES {
                    return Err(LinkError::protocol(
                        "PAYLOAD_TOO_LARGE",
                        format!("reassembled message exceeds max {MAX_REASSEMBLED_MSG_BYTES}"),
                    ));
                }
                Some((completed.orig_frame_type, completed.flags, full))
            } else {
                None
            }
        };

        if let Some((orig_frame_type, flags, full_payload)) = assembled {
            let compressed_len = full_payload.len() as u64;
            let logical_payload = if flags == CHUNK_FLAG_DEFLATE {
                let mut decoder = DeflateDecoder::new(&full_payload[..])
                    .take((MAX_REASSEMBLED_MSG_BYTES + 1) as u64);
                let mut out = Vec::new();
                decoder.read_to_end(&mut out).map_err(|e| {
                    LinkError::protocol("DECOMPRESS_FAILED", format!("deflate decode failed: {e}"))
                })?;
                if out.len() > MAX_REASSEMBLED_MSG_BYTES {
                    return Err(LinkError::protocol(
                        "DECOMPRESS_LIMIT_EXCEEDED",
                        format!("decompressed message exceeds max {MAX_REASSEMBLED_MSG_BYTES}"),
                    ));
                }
                Bytes::from(out)
            } else {
                full_payload
            };
            self.inner
                .rx_compressed_bytes
                .fetch_add(compressed_len, Ordering::Relaxed);
            self.inner
                .rx_raw_bytes
                .fetch_add(logical_payload.len() as u64, Ordering::Relaxed);
            return self.dispatch_logical_frame(orig_frame_type, channel_id, logical_payload, handler);
        }
        Ok(())
    }

    fn dispatch_logical_frame(
        &self,
        frame_type: FrameType,
        ch: u32,
        payload: Bytes,
        handler: &Arc<dyn MuxHandler>,
    ) -> Result<()> {
        match frame_type {
            FrameType::Chunk => {
                return Err(LinkError::protocol(
                    "NESTED_CHUNK_FRAME",
                    "nested chunk frame is not allowed",
                ));
            }
            FrameType::RpcReq => {
                if !self.is_valid_peer_channel(ch) {
                    if let Ok(f) = MuxFrame::json(
                        FrameType::RpcErr,
                        ch,
                        &RpcErrPayload {
                            code: "INVALID_CHANNEL_ID".into(),
                            message: format!("invalid peer RPC channel id: {ch}"),
                            retryable: false,
                        },
                    ) {
                        self.try_send_high_or_spawn(f);
                    }
                    return Ok(());
                }
                let req: RpcReqPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                let session = self.clone();
                let handler = Arc::clone(handler);
                tokio::spawn(async move {
                    let res = match handler.handle_rpc(session.clone(), ch, req).await {
                        Ok(val) => session.send_json_high(FrameType::RpcOk, ch, &val).await,
                        Err(err) => session.send_json_high(FrameType::RpcErr, ch, &err).await,
                    };
                    if let Err(err) = res {
                        let (code, message) = match &err {
                            LinkError::Protocol { code, message } => {
                                (code.clone(), message.clone())
                            }
                            _ => return,
                        };
                        let safe_message: String = message.chars().take(512).collect();
                        let _ = session
                            .send_json_high(
                                FrameType::RpcErr,
                                ch,
                                &RpcErrPayload {
                                    code,
                                    message: safe_message,
                                    retryable: false,
                                },
                            )
                            .await;
                    }
                });
            }
            FrameType::RpcOk => {
                let val: Value = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                if let Some(tx) = self.inner.state.lock().unwrap().pending_rpc.remove(&ch) {
                    let _ = tx.send(Ok(val));
                }
            }
            FrameType::RpcErr => {
                let err: RpcErrPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                if let Some(tx) = self.inner.state.lock().unwrap().pending_rpc.remove(&ch) {
                    let _ = tx.send(Err(err));
                }
            }
            FrameType::StreamOpen => {
                if !self.is_valid_peer_channel(ch) {
                    if let Ok(f) = MuxFrame::json(
                        FrameType::StreamClose,
                        ch,
                        &StreamClosePayload {
                            reason: "INVALID_CHANNEL_ID".into(),
                        },
                    ) {
                        self.try_send_high_or_spawn(f);
                    }
                    return Ok(());
                }
                let req: StreamOpenPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                let (tx, rx) = mpsc::channel(STREAM_QUEUE_CAPACITY);
                {
                    let mut state = self.inner.state.lock().unwrap();
                    if state.streams.contains_key(&ch) {
                        drop(state);
                        if let Ok(f) = MuxFrame::json(
                            FrameType::StreamClose,
                            ch,
                            &StreamClosePayload {
                                reason: "CHANNEL_ALREADY_OPEN".into(),
                            },
                        ) {
                            self.try_send_high_or_spawn(f);
                        }
                        return Ok(());
                    }
                    state.streams.insert(ch, tx);
                }
                let session = self.clone();
                let handler = Arc::clone(handler);
                tokio::spawn(async move {
                    if let Err(err) = handler.handle_stream_open(session.clone(), ch, req, rx).await {
                        session.remove_stream(ch);
                        let _ = session
                            .send_stream_close(ch, format!("{}: {}", err.code, err.message))
                            .await;
                    }
                });
            }
            FrameType::StreamFrame => {
                let decoded = decode_stream_payload(payload)?;
                let maybe_tx = self.inner.state.lock().unwrap().streams.get(&ch).cloned();
                if let Some(tx) = maybe_tx {
                    let _ = tx.try_send(decoded);
                }
            }
            FrameType::StreamClose => {
                self.remove_stream(ch);
            }
            FrameType::BlobOpen => {
                if !self.is_valid_peer_channel(ch) {
                    if let Ok(f) = MuxFrame::json(
                        FrameType::BlobError,
                        ch,
                        &BlobErrorPayload {
                            code: "INVALID_CHANNEL_ID".into(),
                            message: format!("invalid peer blob channel id: {ch}"),
                            retryable: false,
                        },
                    ) {
                        self.try_send_high_or_spawn(f);
                    }
                    return Ok(());
                }
                let req: BlobOpenPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                let (tx, rx) = mpsc::channel(BLOB_RECV_QUEUE_CAPACITY);
                {
                    let mut state = self.inner.state.lock().unwrap();
                    if state.blobs.contains_key(&ch) || state.blob_send_credits.contains_key(&ch) {
                        drop(state);
                        if let Ok(f) = MuxFrame::json(
                            FrameType::BlobError,
                            ch,
                            &BlobErrorPayload {
                                code: "CHANNEL_ALREADY_OPEN".into(),
                                message: format!("blob channel {ch} is already active"),
                                retryable: false,
                            },
                        ) {
                            self.try_send_high_or_spawn(f);
                        }
                        return Ok(());
                    }
                    match req.op {
                        BlobOp::Upload => {
                            state.blobs.insert(ch, tx);
                        }
                        BlobOp::Download => {
                            state.blob_send_credits.insert(
                                ch,
                                Arc::new(Semaphore::new(BLOB_INITIAL_CREDIT_CHUNKS as usize)),
                            );
                        }
                    }
                }
                let session = self.clone();
                let handler = Arc::clone(handler);
                tokio::spawn(async move {
                    handler.handle_blob_open(session.clone(), ch, req, rx).await;
                    session.remove_blob(ch);
                });
            }
            FrameType::BlobMeta => {
                let meta: BlobMetaPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                self.forward_blob_event_nonblocking(ch, BlobEvent::Meta(meta));
            }
            FrameType::BlobChunk => {
                let (offset, data) = decode_blob_chunk(payload)?;
                self.forward_blob_event_nonblocking(ch, BlobEvent::Chunk { offset, data });
            }
            FrameType::BlobCredit => {
                let credit: BlobCreditPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                if ch != 0 && credit.chunks > 0 {
                    let maybe_sem = self
                        .inner
                        .state
                        .lock()
                        .unwrap()
                        .blob_send_credits
                        .get(&ch)
                        .cloned();
                    if let Some(sem) = maybe_sem {
                        let available = sem.available_permits();
                        let allowed_add = MAX_BLOB_CREDIT_WINDOW.saturating_sub(available);
                        let add = (credit.chunks as usize).min(allowed_add);
                        if add > 0 {
                            sem.add_permits(add);
                        }
                    }
                }
            }
            FrameType::BlobDone => {
                let done: BlobDonePayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                let maybe_tx = {
                    let mut state = self.inner.state.lock().unwrap();
                    if let Some(sem) = state.blob_send_credits.remove(&ch) {
                        sem.close();
                    }
                    state.blobs.remove(&ch)
                };
                if let Some(tx) = maybe_tx {
                    let _ = tx.try_send(BlobEvent::Done(done));
                }
            }
            FrameType::BlobError => {
                let err: BlobErrorPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                let maybe_tx = {
                    let mut state = self.inner.state.lock().unwrap();
                    if let Some(sem) = state.blob_send_credits.remove(&ch) {
                        sem.close();
                    }
                    state.blobs.remove(&ch)
                };
                if let Some(tx) = maybe_tx {
                    let _ = tx.try_send(BlobEvent::Error(err));
                }
            }
            FrameType::PhonePush => {
                if !self.is_valid_peer_channel(ch) {
                    return Ok(());
                }
                let phone_payload: Value = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                let session = self.clone();
                let handler = Arc::clone(handler);
                tokio::spawn(async move {
                    let ack = handler
                        .handle_phone_push(session.clone(), ch, phone_payload)
                        .await;
                    if let Err(err) = session.send_json_high(FrameType::PhoneAck, ch, &ack).await {
                        let (code, message) = match &err {
                            LinkError::Protocol { code, message } => {
                                (code.clone(), message.clone())
                            }
                            _ => return,
                        };
                        let safe_message: String = message.chars().take(512).collect();
                        let err_ack = serde_json::json!({
                            "ok": false,
                            "error": {
                                "code": code,
                                "message": safe_message,
                            }
                        });
                        let _ = session
                            .send_json_high(FrameType::PhoneAck, ch, &err_ack)
                            .await;
                    }
                });
            }
            FrameType::PhoneAck => {
                let val: Value = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                if let Some(tx) = self.inner.state.lock().unwrap().pending_phone.remove(&ch) {
                    let _ = tx.send(val);
                }
            }
            FrameType::Ping => {
                let pong = MuxFrame::new(FrameType::Pong, ch, payload)?;
                let _ = self.inner.high_tx.try_send(pong);
            }
            FrameType::Pong => {
                if let Some((started, tx)) =
                    self.inner.state.lock().unwrap().pending_ping.remove(&ch)
                {
                    let _ = tx.send(started.elapsed());
                }
            }
            FrameType::ResumeBind => {
                if !self.is_valid_peer_channel(ch) {
                    return Ok(());
                }
                let req: ResumeBindPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                let session = self.clone();
                let handler = Arc::clone(handler);
                tokio::spawn(async move {
                    let ack = handler.handle_resume_bind(session.clone(), ch, req).await;
                    if let Ok(f) = MuxFrame::json(FrameType::ResumeAck, ch, &ack) {
                        let _ = session.send_high_frame(f).await;
                    }
                });
            }
            FrameType::ResumeAck => {
                let ack: ResumeAckPayload = serde_json::from_slice(&payload)
                    .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
                if let Some(tx) = self.inner.state.lock().unwrap().pending_resume.remove(&ch) {
                    let _ = tx.send(ack);
                }
            }
        }
        Ok(())
    }

    fn forward_blob_event_nonblocking(&self, channel_id: u32, event: BlobEvent) {
        let maybe_tx = self.inner.state.lock().unwrap().blobs.get(&channel_id).cloned();
        if let Some(tx) = maybe_tx {
            match tx.try_send(event) {
                Ok(()) => {}
                Err(mpsc::error::TrySendError::Closed(_)) => {
                    self.remove_blob(channel_id);
                }
                Err(mpsc::error::TrySendError::Full(_)) => {
                    // Peer violated advertised credit window: drop only this blob channel
                    // without ever blocking the shared MuxSession reader loop.
                    self.remove_blob(channel_id);
                    if let Ok(f) = MuxFrame::json(
                        FrameType::BlobError,
                        channel_id,
                        &BlobErrorPayload {
                            code: "FLOW_CONTROL_OVERFLOW".into(),
                            message: "blob chunk exceeded advertised credit window".into(),
                            retryable: false,
                        },
                    ) {
                        self.try_send_high_or_spawn(f);
                    }
                }
            }
        }
    }

    fn mark_closed(&self, reason: String, handler: Option<&dyn MuxHandler>) {
        let already = self.inner.closed.swap(true, Ordering::SeqCst);
        if already {
            return;
        }
        if let Ok(mut guard) = self.inner.close_reason.lock() {
            *guard = Some(reason.clone());
        }
        {
            let mut state = self.inner.state.lock().unwrap();
            for (_, sem) in state.blob_send_credits.drain() {
                sem.close();
            }
            state.pending_rpc.clear();
            state.pending_phone.clear();
            state.pending_ping.clear();
            state.pending_resume.clear();
            state.streams.clear();
            state.blobs.clear();
            state.reassemblies.clear();
            state.reassembly_bytes = 0;
        }
        let _ = self.inner.shutdown_tx.send(true);
        let _ = self.inner.closed_tx.send(true);
        if let Some(h) = handler {
            h.on_close(self.inner.meta.connection_id.clone(), reason);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::IdentityKeyPair;
    use crate::handshake::{
        DEFAULT_HANDSHAKE_TIMEOUT, HandshakeInitMeta, HandshakeInitSecret,
        client_handshake_stream, server_handshake_stream,
    };

    struct TestHandler;

    impl MuxHandler for TestHandler {
        fn handle_rpc(
            &self,
            _session: MuxSession,
            _channel_id: u32,
            req: RpcReqPayload,
        ) -> BoxFuture<'static, std::result::Result<Value, RpcErrPayload>> {
            Box::pin(async move { Ok(serde_json::json!({ "echo": req.method, "p": req.params })) })
        }

        fn handle_blob_open(
            &self,
            session: MuxSession,
            channel_id: u32,
            _req: BlobOpenPayload,
            _inbound: mpsc::Receiver<BlobEvent>,
        ) -> BoxFuture<'static, ()> {
            Box::pin(async move {
                let data = vec![0x42u8; 256 * 1024];
                let mut hasher = Sha256::new();
                hasher.update(&data);
                let _ = session
                    .send_blob_meta(
                        channel_id,
                        BlobMetaPayload {
                            size: data.len() as u64,
                            offset: 0,
                            mtime_ms: 1234,
                        },
                    )
                    .await;
                let mut off = 0u64;
                for chunk in data.chunks(DEFAULT_BLOB_CHUNK_BYTES) {
                    let _ = session.send_blob_chunk(channel_id, off, chunk).await;
                    off += chunk.len() as u64;
                }
                let _ = session
                    .send_blob_done(
                        channel_id,
                        BlobDonePayload {
                            total_bytes: data.len() as u64,
                            sha256: hex_encode(&hasher.finalize()),
                        },
                    )
                    .await;
            })
        }
    }

    #[tokio::test]
    async fn priority_mux_interleaves_rpc_and_blob() {
        let host_kp = IdentityKeyPair::generate().unwrap();
        let client_kp = IdentityKeyPair::generate().unwrap();
        let (mut client_io, mut server_io) = tokio::io::duplex(64 * 1024);

        let host_kp_c = host_kp.clone();
        let server_task = tokio::spawn(async move {
            let outcome = server_handshake_stream(
                &mut server_io,
                &host_kp_c,
                DEFAULT_HANDSHAKE_TIMEOUT,
                |_meta, _pk, _sec| Ok(()),
            )
            .await
            .unwrap();
            MuxSession::from_stream(server_io, outcome, false, Arc::new(TestHandler))
        });

        let client_outcome = client_handshake_stream(
            &mut client_io,
            &client_kp,
            &host_kp.public_key_b64(),
            HandshakeInitMeta {
                mode: TransportMode::Direct,
                connection_id: "c-test".into(),
                host_device_id: "h-1".into(),
                client_device_id: "c-1".into(),
            },
            HandshakeInitSecret::default(),
            DEFAULT_HANDSHAKE_TIMEOUT,
        )
        .await
        .unwrap();
        let client = MuxSession::from_stream(
            client_io,
            client_outcome,
            true,
            Arc::new(NoopMuxHandler),
        );
        let _server = server_task.await.unwrap();

        let mut sink = Vec::new();
        let blob_fut = client.download_blob("test.bin", 0, None, &mut sink);
        let rpc_fut = client.rpc_call("ping.echo", serde_json::json!({"n": 7}), Duration::from_secs(3));
        let (summary, rpc_val) = tokio::join!(blob_fut, rpc_fut);
        let summary = summary.unwrap();
        assert_eq!(summary.total_bytes, 256 * 1024);
        assert_eq!(sink.len(), 256 * 1024);
        assert_eq!(rpc_val.unwrap()["p"]["n"], 7);
        assert!(client.ping(Duration::from_secs(3)).await.is_ok());
    }

    #[tokio::test]
    async fn blob_meta_ordering_after_high_streak_saturation() {
        let host_kp = IdentityKeyPair::generate().unwrap();
        let client_kp = IdentityKeyPair::generate().unwrap();
        let (mut client_io, mut server_io) = tokio::io::duplex(256 * 1024);

        let host_kp_c = host_kp.clone();
        let server_task = tokio::spawn(async move {
            let outcome = server_handshake_stream(
                &mut server_io,
                &host_kp_c,
                DEFAULT_HANDSHAKE_TIMEOUT,
                |_meta, _pk, _sec| Ok(()),
            )
            .await
            .unwrap();
            MuxSession::from_stream(server_io, outcome, false, Arc::new(NoopMuxHandler))
        });

        let client_outcome = client_handshake_stream(
            &mut client_io,
            &client_kp,
            &host_kp.public_key_b64(),
            HandshakeInitMeta {
                mode: TransportMode::Direct,
                connection_id: "c-meta-order".into(),
                host_device_id: "h-1".into(),
                client_device_id: "c-1".into(),
            },
            HandshakeInitSecret::default(),
            DEFAULT_HANDSHAKE_TIMEOUT,
        )
        .await
        .unwrap();
        let client = MuxSession::from_stream(
            client_io,
            client_outcome,
            true,
            Arc::new(NoopMuxHandler),
        );
        let server = server_task.await.unwrap();

        // Register a receive channel on the client matching a server-initiated download test.
        let ch = server.alloc_channel_id();
        let (tx, mut rx) = mpsc::channel(BLOB_RECV_QUEUE_CAPACITY);
        client.inner.state.lock().unwrap().blobs.insert(ch, tx);
        server
            .inner
            .state
            .lock()
            .unwrap()
            .blob_send_credits
            .insert(ch, Arc::new(Semaphore::new(BLOB_INITIAL_CREDIT_CHUNKS as usize)));

        // Flood 24 consecutive high-priority frames (exceeding MAX_HIGH_STREAK_BEFORE_BULK=16)
        // immediately followed by BlobMeta + BlobChunk + BlobDone on the bulk queue.
        for i in 0..24u32 {
            let ping_ch = server.alloc_channel_id();
            let frame = MuxFrame::new(
                FrameType::Ping,
                ping_ch,
                Bytes::copy_from_slice(&(i as u64).to_be_bytes()),
            )
            .unwrap();
            server.send_high_frame(frame).await.unwrap();
        }

        let payload = vec![0xABu8; 4096];
        let mut hasher = Sha256::new();
        hasher.update(&payload);
        let sha = hex_encode(&hasher.finalize());

        server
            .send_blob_meta(
                ch,
                BlobMetaPayload {
                    size: payload.len() as u64,
                    offset: 0,
                    mtime_ms: 99,
                },
            )
            .await
            .unwrap();
        server.send_blob_chunk(ch, 0, &payload).await.unwrap();
        server
            .send_blob_done(
                ch,
                BlobDonePayload {
                    total_bytes: payload.len() as u64,
                    sha256: sha.clone(),
                },
            )
            .await
            .unwrap();

        // BlobMeta MUST arrive strictly before BlobChunk and BlobDone.
        match tokio::time::timeout(Duration::from_secs(3), rx.recv())
            .await
            .unwrap()
            .unwrap()
        {
            BlobEvent::Meta(m) => assert_eq!(m.size, payload.len() as u64),
            other => panic!("expected BlobMeta first, got {other:?}"),
        }
        match tokio::time::timeout(Duration::from_secs(3), rx.recv())
            .await
            .unwrap()
            .unwrap()
        {
            BlobEvent::Chunk { offset, data } => {
                assert_eq!(offset, 0);
                assert_eq!(&data[..], &payload[..]);
            }
            other => panic!("expected BlobChunk second, got {other:?}"),
        }
        match tokio::time::timeout(Duration::from_secs(3), rx.recv())
            .await
            .unwrap()
            .unwrap()
        {
            BlobEvent::Done(d) => assert_eq!(d.sha256, sha),
            other => panic!("expected BlobDone third, got {other:?}"),
        }
        client.close();
        server.close();
    }

    struct EchoUploadHandler;

    impl MuxHandler for EchoUploadHandler {
        fn handle_blob_open(
            &self,
            session: MuxSession,
            channel_id: u32,
            req: BlobOpenPayload,
            mut inbound: mpsc::Receiver<BlobEvent>,
        ) -> BoxFuture<'static, ()> {
            Box::pin(async move {
                assert_eq!(req.op, BlobOp::Upload);
                let mut cursor = req.offset;
                let mut hasher = Sha256::new();
                let mut unacked = 0u32;
                while let Some(ev) = inbound.recv().await {
                    match ev {
                        BlobEvent::Chunk { offset, data } => {
                            if offset != cursor {
                                let _ = session
                                    .send_blob_error(
                                        channel_id,
                                        BlobErrorPayload {
                                            code: "OFFSET_MISMATCH".into(),
                                            message: "out-of-order upload chunk".into(),
                                            retryable: false,
                                        },
                                    )
                                    .await;
                                return;
                            }
                            hasher.update(&data);
                            cursor += data.len() as u64;
                            unacked += 1;
                            if unacked >= BLOB_CREDIT_REFILL_THRESHOLD {
                                let _ = session.send_blob_credit(channel_id, unacked).await;
                                unacked = 0;
                            }
                        }
                        BlobEvent::Done(done) => {
                            let actual = hex_encode(&hasher.finalize());
                            assert_eq!(actual, done.sha256);
                            let _ = session.send_blob_done(channel_id, done).await;
                            return;
                        }
                        other => panic!("unexpected upload event: {other:?}"),
                    }
                }
            })
        }
    }

    #[tokio::test]
    async fn upload_blob_ordering_after_high_streak_saturation() {
        let host_kp = IdentityKeyPair::generate().unwrap();
        let client_kp = IdentityKeyPair::generate().unwrap();
        let (mut client_io, mut server_io) = tokio::io::duplex(256 * 1024);

        let host_kp_c = host_kp.clone();
        let server_task = tokio::spawn(async move {
            let outcome = server_handshake_stream(
                &mut server_io,
                &host_kp_c,
                DEFAULT_HANDSHAKE_TIMEOUT,
                |_meta, _pk, _sec| Ok(()),
            )
            .await
            .unwrap();
            MuxSession::from_stream(server_io, outcome, false, Arc::new(EchoUploadHandler))
        });

        let client_outcome = client_handshake_stream(
            &mut client_io,
            &client_kp,
            &host_kp.public_key_b64(),
            HandshakeInitMeta {
                mode: TransportMode::Direct,
                connection_id: "c-upload-order".into(),
                host_device_id: "h-1".into(),
                client_device_id: "c-1".into(),
            },
            HandshakeInitSecret::default(),
            DEFAULT_HANDSHAKE_TIMEOUT,
        )
        .await
        .unwrap();
        let client = MuxSession::from_stream(
            client_io,
            client_outcome,
            true,
            Arc::new(NoopMuxHandler),
        );
        let server = server_task.await.unwrap();

        // Saturate high_streak (>= 16) immediately before upload_blob (both 0-byte and multi-chunk).
        for i in 0..24u32 {
            let ping_ch = client.alloc_channel_id();
            let frame = MuxFrame::new(
                FrameType::Ping,
                ping_ch,
                Bytes::copy_from_slice(&(i as u64).to_be_bytes()),
            )
            .unwrap();
            client.send_high_frame(frame).await.unwrap();
        }
        let mut empty: &[u8] = &[];
        let ack0 = tokio::time::timeout(
            Duration::from_secs(3),
            client.upload_blob("empty.bin", 0, &mut empty),
        )
        .await
        .expect("0-byte upload must not deadlock")
        .unwrap();
        assert_eq!(ack0.total_bytes, 0);

        for i in 0..24u32 {
            let ping_ch = client.alloc_channel_id();
            let frame = MuxFrame::new(
                FrameType::Ping,
                ping_ch,
                Bytes::copy_from_slice(&(i as u64).to_be_bytes()),
            )
            .unwrap();
            client.send_high_frame(frame).await.unwrap();
        }
        let payload = vec![0x5Au8; 96 * 1024];
        let mut slice: &[u8] = &payload;
        let ack1 = tokio::time::timeout(
            Duration::from_secs(3),
            client.upload_blob("multi.bin", 0, &mut slice),
        )
        .await
        .expect("multi-chunk upload must not fail with OFFSET_MISMATCH")
        .unwrap();
        assert_eq!(ack1.total_bytes, payload.len() as u64);

        client.close();
        server.close();
    }

    struct ChunkTestHandler;

    impl MuxHandler for ChunkTestHandler {
        fn handle_rpc(
            &self,
            _session: MuxSession,
            _channel_id: u32,
            req: RpcReqPayload,
        ) -> BoxFuture<'static, std::result::Result<Value, RpcErrPayload>> {
            Box::pin(async move {
                match req.method.as_str() {
                    "session/list_big" => {
                        let count = req.params["count"].as_u64().unwrap_or(600);
                        let items: Vec<Value> = (0..count)
                            .map(|i| {
                                serde_json::json!({
                                    "id": format!("sess-{i:04}"),
                                    "title": format!("测试历史会话 #{i} — 宝世项目进度与排期"),
                                    "summary": "x".repeat(650),
                                })
                            })
                            .collect();
                        Ok(serde_json::json!({ "sessions": items }))
                    }
                    "prompt/echo" => {
                        let data_len = req.params["imageBase64"].as_str().map(|s| s.len()).unwrap_or(0);
                        Ok(serde_json::json!({ "receivedBytes": data_len }))
                    }
                    "rpc/too_large" => {
                        Ok(serde_json::json!({ "blob": "A".repeat(MAX_REASSEMBLED_MSG_BYTES + 1024) }))
                    }
                    "ping/fast" => Ok(serde_json::json!({ "ok": true, "n": req.params["n"] })),
                    _ => Err(RpcErrPayload {
                        code: "METHOD_NOT_FOUND".into(),
                        message: req.method,
                        retryable: false,
                    }),
                }
            })
        }

        fn handle_stream_open(
            &self,
            session: MuxSession,
            channel_id: u32,
            req: StreamOpenPayload,
            _inbound: mpsc::Receiver<StreamPayload>,
        ) -> BoxFuture<'static, std::result::Result<(), RpcErrPayload>> {
            Box::pin(async move {
                if req.endpoint == "session/follow_big" {
                    let big = serde_json::json!({
                        "type": "snapshot",
                        "body": "B".repeat(1536 * 1024),
                    });
                    let _ = session.send_stream_json(channel_id, &big).await;
                    let _ = session.send_stream_close(channel_id, "done").await;
                    return Ok(());
                }
                Err(RpcErrPayload {
                    code: "STREAM_UNSUPPORTED".into(),
                    message: req.endpoint,
                    retryable: false,
                })
            })
        }

        fn handle_phone_push(
            &self,
            _session: MuxSession,
            _channel_id: u32,
            payload: Value,
        ) -> BoxFuture<'static, Value> {
            Box::pin(async move {
                if payload["kind"] == "too_large" {
                    return serde_json::json!({ "ok": true, "huge": "Z".repeat(MAX_REASSEMBLED_MSG_BYTES + 256) });
                }
                serde_json::json!({
                    "ok": true,
                    "data": {
                        "screenshotBase64": "J".repeat(300 * 1024),
                    }
                })
            })
        }
    }

    async fn make_test_pair(server_handler: Arc<dyn MuxHandler>) -> (MuxSession, MuxSession) {
        let host_kp = IdentityKeyPair::generate().unwrap();
        let client_kp = IdentityKeyPair::generate().unwrap();
        let (mut client_io, mut server_io) = tokio::io::duplex(256 * 1024);

        let host_kp_c = host_kp.clone();
        let server_task = tokio::spawn(async move {
            let outcome = server_handshake_stream(
                &mut server_io,
                &host_kp_c,
                DEFAULT_HANDSHAKE_TIMEOUT,
                |_meta, _pk, _sec| Ok(()),
            )
            .await
            .unwrap();
            MuxSession::from_stream(server_io, outcome, false, server_handler)
        });

        let client_outcome = client_handshake_stream(
            &mut client_io,
            &client_kp,
            &host_kp.public_key_b64(),
            HandshakeInitMeta {
                mode: TransportMode::Direct,
                connection_id: "c-chunk-test".into(),
                host_device_id: "h-1".into(),
                client_device_id: "c-1".into(),
            },
            HandshakeInitSecret::default(),
            DEFAULT_HANDSHAKE_TIMEOUT,
        )
        .await
        .unwrap();
        let client = MuxSession::from_stream(
            client_io,
            client_outcome,
            true,
            Arc::new(NoopMuxHandler),
        );
        let server = server_task.await.unwrap();
        (client, server)
    }

    #[tokio::test]
    async fn chunked_large_rpc_stream_phone_and_concurrent_ping() {
        let (client, server) = make_test_pair(Arc::new(ChunkTestHandler)).await;
        let (phone_client, phone_server) = make_test_pair(Arc::new(ChunkTestHandler)).await;

        // 1. ~450 KB RpcOk (600 sessions) concurrently with Ping and small RpcReq.
        let big_rpc = client.rpc_call(
            "session/list_big",
            serde_json::json!({ "count": 600 }),
            Duration::from_secs(10),
        );
        let ping_fut = client.ping(Duration::from_secs(5));
        let fast_rpc = client.rpc_call(
            "ping/fast",
            serde_json::json!({ "n": 42 }),
            Duration::from_secs(5),
        );
        let (big_res, ping_res, fast_res) = tokio::join!(big_rpc, ping_fut, fast_rpc);
        let list_val = big_res.unwrap();
        let sessions = list_val["sessions"].as_array().unwrap();
        assert_eq!(sessions.len(), 600);
        assert!(serde_json::to_vec(&list_val).unwrap().len() > 400_000);
        assert!(ping_res.is_ok());
        assert_eq!(fast_res.unwrap()["n"], 42);

        // 2. 250 KB RpcReq (simulating image prompt attachment).
        let req_echo = client
            .rpc_call(
                "prompt/echo",
                serde_json::json!({ "imageBase64": "I".repeat(250 * 1024) }),
                Duration::from_secs(10),
            )
            .await
            .unwrap();
        assert_eq!(req_echo["receivedBytes"], 250 * 1024);

        // 3. 1.5 MB StreamFrame JSON snapshot.
        let mut st = client
            .open_stream("session/follow_big", serde_json::json!({}))
            .await
            .unwrap();
        match tokio::time::timeout(Duration::from_secs(10), st.recv())
            .await
            .unwrap()
            .unwrap()
        {
            StreamPayload::Json(v) => {
                assert_eq!(v["type"], "snapshot");
                assert_eq!(v["body"].as_str().unwrap().len(), 1536 * 1024);
            }
            other => panic!("expected large JSON stream frame, got {other:?}"),
        }

        // 4. 300 KB PhoneAck (simulating phone_observe JPEG).
        let phone_ack = phone_client
            .send_phone_push(serde_json::json!({ "kind": "observe" }), Duration::from_secs(10))
            .await
            .unwrap();
        assert_eq!(phone_ack["data"]["screenshotBase64"].as_str().unwrap().len(), 300 * 1024);

        // 5. Oversized (> 16 MiB) RPC response returns PAYLOAD_TOO_LARGE promptly instead of hanging.
        let err = tokio::time::timeout(
            Duration::from_secs(5),
            client.rpc_call("rpc/too_large", serde_json::json!({}), Duration::from_secs(10)),
        )
        .await
        .expect("oversized RPC must fail promptly")
        .unwrap_err();
        match err {
            LinkError::Rpc { code, .. } => assert_eq!(code, "PAYLOAD_TOO_LARGE"),
            other => panic!("expected Rpc PAYLOAD_TOO_LARGE, got {other:?}"),
        }

        // 6. Oversized (> 16 MiB) PhoneAck returns compact error JSON instead of hanging.
        let huge_ack = tokio::time::timeout(
            Duration::from_secs(5),
            phone_client.send_phone_push(
                serde_json::json!({ "kind": "too_large" }),
                Duration::from_secs(10),
            ),
        )
        .await
        .expect("oversized PhoneAck must fail promptly")
        .unwrap();
        assert_eq!(huge_ack["ok"], false);
        assert_eq!(huge_ack["error"]["code"], "PAYLOAD_TOO_LARGE");

        assert_eq!(client.reassembly_stats(), (0, 0));
        assert_eq!(server.reassembly_stats(), (0, 0));
        assert_eq!(phone_client.reassembly_stats(), (0, 0));
        assert_eq!(phone_server.reassembly_stats(), (0, 0));

        client.close();
        server.close();
        phone_client.close();
        phone_server.close();
    }

    #[tokio::test]
    async fn chunk_reassembly_rejects_malformed_duplicate_and_mismatched_without_leaks() {
        let handler: Arc<dyn MuxHandler> = Arc::new(NoopMuxHandler);

        // A. Disallowed orig_frame_type (Ping)
        {
            let (client, server) = make_test_pair(Arc::clone(&handler)).await;
            let mut bad = BytesMut::new();
            bad.extend_from_slice(&[FrameType::Ping as u8, 0, 0, 0, 1, 0, 0, 0, 2, 0]);
            bad.extend_from_slice(b"hi");
            let err = client
                .dispatch_frame(
                    MuxFrame::new(FrameType::Chunk, 2, bad.freeze()).unwrap(),
                    &handler,
                )
                .unwrap_err();
            assert!(format!("{err}").contains("FRAME_NOT_CHUNKABLE"));
            assert_eq!(client.reassembly_stats(), (0, 0));
            client.close();
            server.close();
        }

        // B. Out-of-range seq >= total_chunks
        {
            let (client, server) = make_test_pair(Arc::clone(&handler)).await;
            let mut bad = BytesMut::new();
            bad.extend_from_slice(&[FrameType::RpcOk as u8, 0, 0, 0, 2, 0, 2, 0, 2, 0]);
            bad.extend_from_slice(b"xx");
            let err = client
                .dispatch_frame(
                    MuxFrame::new(FrameType::Chunk, 1, bad.freeze()).unwrap(),
                    &handler,
                )
                .unwrap_err();
            assert!(format!("{err}").contains("INVALID_CHUNK_HEADER"));
            assert_eq!(client.reassembly_stats(), (0, 0));
            client.close();
            server.close();
        }

        // C. Duplicate seq cleans up entry and byte counter
        {
            let (client, server) = make_test_pair(Arc::clone(&handler)).await;
            let h = ChunkHeader {
                orig_frame_type: FrameType::RpcOk,
                msg_id: 9,
                seq: 0,
                total_chunks: 2,
                flags: 0,
            };
            let p = encode_chunk_frame_payload(&h, b"abcde").unwrap();
            client
                .dispatch_frame(MuxFrame::new(FrameType::Chunk, 1, p.clone()).unwrap(), &handler)
                .unwrap();
            assert_eq!(client.reassembly_stats(), (1, 5));
            let err = client
                .dispatch_frame(MuxFrame::new(FrameType::Chunk, 1, p).unwrap(), &handler)
                .unwrap_err();
            assert!(format!("{err}").contains("DUPLICATE_CHUNK_SEQ"));
            assert_eq!(client.reassembly_stats(), (0, 0));
            client.close();
            server.close();
        }

        // D. Mismatched total_chunks cleans up entry and byte counter
        {
            let (client, server) = make_test_pair(Arc::clone(&handler)).await;
            let h1 = ChunkHeader {
                orig_frame_type: FrameType::RpcOk,
                msg_id: 10,
                seq: 0,
                total_chunks: 2,
                flags: 0,
            };
            let h2 = ChunkHeader {
                orig_frame_type: FrameType::RpcOk,
                msg_id: 10,
                seq: 1,
                total_chunks: 3,
                flags: 0,
            };
            client
                .dispatch_frame(
                    MuxFrame::new(
                        FrameType::Chunk,
                        1,
                        encode_chunk_frame_payload(&h1, b"1234").unwrap(),
                    )
                    .unwrap(),
                    &handler,
                )
                .unwrap();
            assert_eq!(client.reassembly_stats(), (1, 4));
            let err = client
                .dispatch_frame(
                    MuxFrame::new(
                        FrameType::Chunk,
                        1,
                        encode_chunk_frame_payload(&h2, b"5678").unwrap(),
                    )
                    .unwrap(),
                    &handler,
                )
                .unwrap_err();
            assert!(format!("{err}").contains("CHUNK_METADATA_MISMATCH"));
            assert_eq!(client.reassembly_stats(), (0, 0));
            client.close();
            server.close();
        }

        // E. remove_stream drops partial chunks and reclaims bytes
        {
            let (client, server) = make_test_pair(Arc::clone(&handler)).await;
            let h = ChunkHeader {
                orig_frame_type: FrameType::StreamFrame,
                msg_id: 11,
                seq: 0,
                total_chunks: 2,
                flags: 0,
            };
            client
                .dispatch_frame(
                    MuxFrame::new(
                        FrameType::Chunk,
                        7,
                        encode_chunk_frame_payload(&h, b"partial").unwrap(),
                    )
                    .unwrap(),
                    &handler,
                )
                .unwrap();
            assert_eq!(client.reassembly_stats(), (1, 7));
            client.remove_stream(7);
            assert_eq!(client.reassembly_stats(), (0, 0));
            client.close();
            server.close();
        }

        // F. mark_closed clears partial chunks and resets byte counter
        {
            let (client, server) = make_test_pair(Arc::clone(&handler)).await;
            let h = ChunkHeader {
                orig_frame_type: FrameType::RpcOk,
                msg_id: 12,
                seq: 0,
                total_chunks: 2,
                flags: 0,
            };
            client
                .dispatch_frame(
                    MuxFrame::new(
                        FrameType::Chunk,
                        1,
                        encode_chunk_frame_payload(&h, b"hello").unwrap(),
                    )
                    .unwrap(),
                    &handler,
                )
                .unwrap();
            assert_eq!(client.reassembly_stats(), (1, 5));
            client.mark_closed("test close".into(), None);
            assert_eq!(client.reassembly_stats(), (0, 0));
            server.close();
        }
    }

    async fn make_cap_pair(
        client_caps: Vec<String>,
        server_caps: Vec<String>,
        server_handler: Arc<dyn MuxHandler>,
    ) -> (MuxSession, MuxSession) {
        use crate::handshake::{HandshakeRespSecret, server_handshake_stream_ext};

        let host_kp = IdentityKeyPair::generate().unwrap();
        let client_kp = IdentityKeyPair::generate().unwrap();
        let (mut client_io, mut server_io) = tokio::io::duplex(512 * 1024);

        let host_kp_c = host_kp.clone();
        let server_task = tokio::spawn(async move {
            let outcome = server_handshake_stream_ext(
                &mut server_io,
                &host_kp_c,
                DEFAULT_HANDSHAKE_TIMEOUT,
                move |_meta, _pk, _sec| {
                    Ok(HandshakeRespSecret {
                        capabilities: server_caps,
                        resume_token: Some("rsm_test_tok".into()),
                    })
                },
            )
            .await
            .unwrap();
            MuxSession::from_stream(server_io, outcome, false, server_handler)
        });

        let client_outcome = client_handshake_stream(
            &mut client_io,
            &client_kp,
            &host_kp.public_key_b64(),
            HandshakeInitMeta {
                mode: TransportMode::Direct,
                connection_id: "c-deflate-test".into(),
                host_device_id: "h-1".into(),
                client_device_id: "c-1".into(),
            },
            HandshakeInitSecret {
                capabilities: client_caps,
                ..Default::default()
            },
            DEFAULT_HANDSHAKE_TIMEOUT,
        )
        .await
        .unwrap();
        let client = MuxSession::from_stream(
            client_io,
            client_outcome,
            true,
            Arc::new(NoopMuxHandler),
        );
        let server = server_task.await.unwrap();
        (client, server)
    }

    struct DeflateTestHandler;

    impl MuxHandler for DeflateTestHandler {
        fn handle_rpc(
            &self,
            _session: MuxSession,
            _channel_id: u32,
            req: RpcReqPayload,
        ) -> BoxFuture<'static, std::result::Result<Value, RpcErrPayload>> {
            Box::pin(async move {
                match req.method.as_str() {
                    "session/list_350k" => {
                        let items: Vec<Value> = (0..2000)
                            .map(|i| {
                                serde_json::json!({
                                    "id": format!("sess-{i:04}"),
                                    "title": format!("Muscle Link v2.5.0 session #{i}"),
                                    "status": "idle",
                                    "workspace": "/Users/demo/project",
                                    "summary": "Repetitive structured JSON payload for compression testing.",
                                })
                            })
                            .collect();
                        Ok(serde_json::json!({ "sessions": items }))
                    }
                    "stream/echo_bin" => Ok(serde_json::json!({
                        "len": req.params["hex"].as_str().map(|s| s.len()).unwrap_or(0)
                    })),
                    _ => Err(RpcErrPayload {
                        code: "METHOD_NOT_FOUND".into(),
                        message: req.method,
                        retryable: false,
                    }),
                }
            })
        }

        fn handle_stream_open(
            &self,
            session: MuxSession,
            channel_id: u32,
            req: StreamOpenPayload,
            _inbound: mpsc::Receiver<StreamPayload>,
        ) -> BoxFuture<'static, std::result::Result<(), RpcErrPayload>> {
            Box::pin(async move {
                if req.endpoint == "stream/2mb_json" {
                    let big = serde_json::json!({
                        "type": "snapshot",
                        "entries": (0..2000).map(|i| {
                            serde_json::json!({
                                "idx": i,
                                "kind": "assistant.delta",
                                "text": "x".repeat(1000),
                            })
                        }).collect::<Vec<_>>(),
                    });
                    let _ = session.send_stream_json(channel_id, &big).await;
                    let _ = session.send_stream_close(channel_id, "done").await;
                    return Ok(());
                }
                Err(RpcErrPayload {
                    code: "STREAM_UNSUPPORTED".into(),
                    message: req.endpoint,
                    retryable: false,
                })
            })
        }
    }

    #[tokio::test]
    async fn deflate_compresses_350k_json_and_2mb_stream_with_negotiation() {
        use crate::handshake::default_local_capabilities;

        let caps = default_local_capabilities();
        let (client, server) =
            make_cap_pair(caps.clone(), caps, Arc::new(DeflateTestHandler)).await;
        assert!(client.deflate_enabled());
        assert!(server.deflate_enabled());
        assert!(client.resume_supported());
        assert_eq!(client.peer_resume_token(), Some("rsm_test_tok"));

        // 1. ~350 KB JSON session/list compresses > 5x and arrives intact.
        let list_val = client
            .rpc_call(
                "session/list_350k",
                serde_json::json!({}),
                Duration::from_secs(10),
            )
            .await
            .unwrap();
        let raw_json_len = serde_json::to_vec(&list_val).unwrap().len() as u64;
        assert!(raw_json_len > 250_000, "expected >250KB JSON, got {raw_json_len}");
        let srv_stats = server.traffic_stats();
        assert!(
            srv_stats.tx_raw_bytes >= raw_json_len,
            "expected server tx_raw_bytes >= {raw_json_len}, got {}",
            srv_stats.tx_raw_bytes
        );
        assert!(
            srv_stats.tx_compressed_bytes * 5 < srv_stats.tx_raw_bytes,
            "expected >5x compression ratio: raw={} compressed={}",
            srv_stats.tx_raw_bytes,
            srv_stats.tx_compressed_bytes
        );
        let cli_stats = client.traffic_stats();
        assert!(cli_stats.rx_raw_bytes >= raw_json_len);
        assert!(cli_stats.rx_compressed_bytes < cli_stats.rx_raw_bytes / 5);

        // 2. 2 MB repetitive JSON stream snapshot compresses & round-trips across chunks.
        let mut st = client
            .open_stream("stream/2mb_json", serde_json::json!({}))
            .await
            .unwrap();
        match tokio::time::timeout(Duration::from_secs(10), st.recv())
            .await
            .unwrap()
            .unwrap()
        {
            StreamPayload::Json(v) => {
                assert_eq!(v["type"], "snapshot");
                let entries = v["entries"].as_array().unwrap();
                assert_eq!(entries.len(), 2000);
            }
            other => panic!("expected large JSON stream frame, got {other:?}"),
        }

        // 3. Incompressible pseudo-random bytes skip compression (tx_compressed == tx_raw).
        let mut prng: u64 = 0x9e37_79b9_7f4a_7c15;
        let mut random_bytes = vec![0u8; 8192];
        for b in &mut random_bytes {
            prng ^= prng << 13;
            prng ^= prng >> 7;
            prng ^= prng << 17;
            *b = prng as u8;
        }
        let before = client.traffic_stats();
        let ch = client.alloc_channel_id();
        client
            .send_payload_high(FrameType::StreamFrame, ch, Bytes::from(random_bytes.clone()))
            .await
            .unwrap();
        let after = client.traffic_stats();
        let delta_raw = after.tx_raw_bytes - before.tx_raw_bytes;
        let delta_comp = after.tx_compressed_bytes - before.tx_compressed_bytes;
        assert_eq!(delta_raw, random_bytes.len() as u64);
        assert_eq!(delta_comp, delta_raw, "incompressible data must skip deflate");

        client.close();
        server.close();
    }

    #[tokio::test]
    async fn deflate_single_chunk_flag_and_zip_bomb_and_flags_mismatch() {
        let handler: Arc<dyn MuxHandler> = Arc::new(NoopMuxHandler);
        let (client, server) = make_test_pair(Arc::clone(&handler)).await;

        // A. Tiny zip-bomb decompressing to 17 MiB zeros is rejected cleanly.
        let bomb_raw = vec![0u8; MAX_REASSEMBLED_MSG_BYTES + 1024 * 1024];
        let mut enc = DeflateEncoder::new(Vec::new(), Compression::best());
        enc.write_all(&bomb_raw).unwrap();
        let bomb_deflated = enc.finish().unwrap();
        assert!(
            bomb_deflated.len() <= MSG_CHUNK_PAYLOAD_BYTES,
            "expected zip bomb to fit in one chunk, got {} bytes",
            bomb_deflated.len()
        );

        let h = ChunkHeader {
            orig_frame_type: FrameType::RpcOk,
            msg_id: 9001,
            seq: 0,
            total_chunks: 1,
            flags: CHUNK_FLAG_DEFLATE,
        };
        let err = client
            .dispatch_frame(
                MuxFrame::new(
                    FrameType::Chunk,
                    1,
                    encode_chunk_frame_payload(&h, &bomb_deflated).unwrap(),
                )
                .unwrap(),
                &handler,
            )
            .unwrap_err();
        assert!(format!("{err}").contains("DECOMPRESS_LIMIT_EXCEEDED"));
        assert_eq!(client.reassembly_stats(), (0, 0));

        // B. Corrupt deflate payload returns DECOMPRESS_FAILED.
        let h_bad = ChunkHeader {
            orig_frame_type: FrameType::RpcOk,
            msg_id: 9002,
            seq: 0,
            total_chunks: 1,
            flags: CHUNK_FLAG_DEFLATE,
        };
        let err = client
            .dispatch_frame(
                MuxFrame::new(
                    FrameType::Chunk,
                    1,
                    encode_chunk_frame_payload(&h_bad, b"not-valid-deflate").unwrap(),
                )
                .unwrap(),
                &handler,
            )
            .unwrap_err();
        assert!(format!("{err}").contains("DECOMPRESS_FAILED"));
        assert_eq!(client.reassembly_stats(), (0, 0));

        // C. Mismatched flags across chunks returns CHUNK_METADATA_MISMATCH and reclaims bytes.
        let hf1 = ChunkHeader {
            orig_frame_type: FrameType::RpcOk,
            msg_id: 9003,
            seq: 0,
            total_chunks: 2,
            flags: CHUNK_FLAG_DEFLATE,
        };
        let hf2 = ChunkHeader {
            orig_frame_type: FrameType::RpcOk,
            msg_id: 9003,
            seq: 1,
            total_chunks: 2,
            flags: 0,
        };
        client
            .dispatch_frame(
                MuxFrame::new(
                    FrameType::Chunk,
                    1,
                    encode_chunk_frame_payload(&hf1, b"1234").unwrap(),
                )
                .unwrap(),
                &handler,
            )
            .unwrap();
        assert_eq!(client.reassembly_stats(), (1, 4));
        let err = client
            .dispatch_frame(
                MuxFrame::new(
                    FrameType::Chunk,
                    1,
                    encode_chunk_frame_payload(&hf2, b"5678").unwrap(),
                )
                .unwrap(),
                &handler,
            )
            .unwrap_err();
        assert!(format!("{err}").contains("CHUNK_METADATA_MISMATCH"));
        assert_eq!(client.reassembly_stats(), (0, 0));

        // D. Unknown chunk flag bit rejected.
        let mut unknown = BytesMut::new();
        unknown.extend_from_slice(&[FrameType::RpcOk as u8, 0, 0, 0, 9, 0, 0, 0, 1, 0x02]);
        unknown.extend_from_slice(b"abc");
        let err = client
            .dispatch_frame(
                MuxFrame::new(FrameType::Chunk, 1, unknown.freeze()).unwrap(),
                &handler,
            )
            .unwrap_err();
        assert!(format!("{err}").contains("INVALID_CHUNK_FLAGS"));

        client.close();
        server.close();
    }

    #[tokio::test]
    async fn deflate_disabled_when_peer_omits_capability_backward_compat() {
        use crate::handshake::default_local_capabilities;

        // Legacy v2.4.1 client sends empty capabilities to v2.5.0 host.
        let (client, server) =
            make_cap_pair(Vec::new(), default_local_capabilities(), Arc::new(DeflateTestHandler))
                .await;
        assert!(!client.deflate_enabled());
        assert!(!server.deflate_enabled());

        let list_val = client
            .rpc_call(
                "session/list_350k",
                serde_json::json!({}),
                Duration::from_secs(10),
            )
            .await
            .unwrap();
        let raw_len = serde_json::to_vec(&list_val).unwrap().len() as u64;
        let srv_stats = server.traffic_stats();
        assert_eq!(srv_stats.tx_raw_bytes, srv_stats.tx_compressed_bytes);
        assert!(srv_stats.tx_raw_bytes >= raw_len);

        client.close();
        server.close();
    }

    #[tokio::test]
    async fn start_blob_download_times_out_waiting_for_meta_and_cleans_up_channel() {
        struct SilentBlobHandler;
        impl MuxHandler for SilentBlobHandler {
            fn handle_blob_open(
                &self,
                _session: MuxSession,
                _channel_id: u32,
                _req: BlobOpenPayload,
                mut inbound: mpsc::Receiver<BlobEvent>,
            ) -> BoxFuture<'static, ()> {
                Box::pin(async move {
                    // Hold channel open silently without sending BlobMeta or BlobError.
                    let _ = inbound.recv().await;
                })
            }
        }

        let (client, server) =
            make_cap_pair(Vec::new(), Vec::new(), Arc::new(SilentBlobHandler)).await;
        let err = match client
            .start_blob_download_with_timeout("slow.bin", 0, None, Duration::from_millis(80))
            .await
        {
            Ok(_) => panic!("expected timeout waiting for BlobMeta"),
            Err(e) => e,
        };
        match err {
            LinkError::Timeout(msg) => assert!(msg.contains("超时")),
            other => panic!("expected LinkError::Timeout, got {other:?}"),
        }
        assert!(client.inner.state.lock().unwrap().blobs.is_empty());

        client.close();
        server.close();
    }

    #[tokio::test]
    async fn buffered_stream_transfers_4mib_blob_with_concurrent_rpc_and_ping() {
        const TOTAL_BYTES: usize = 4 * 1024 * 1024;

        struct LargeBlobHandler {
            data: Arc<Vec<u8>>,
        }

        impl MuxHandler for LargeBlobHandler {
            fn handle_rpc(
                &self,
                _session: MuxSession,
                _channel_id: u32,
                req: RpcReqPayload,
            ) -> BoxFuture<'static, std::result::Result<Value, RpcErrPayload>> {
                Box::pin(async move {
                    Ok(serde_json::json!({ "method": req.method, "params": req.params }))
                })
            }

            fn handle_blob_open(
                &self,
                session: MuxSession,
                channel_id: u32,
                _req: BlobOpenPayload,
                _inbound: mpsc::Receiver<BlobEvent>,
            ) -> BoxFuture<'static, ()> {
                let data = Arc::clone(&self.data);
                Box::pin(async move {
                    let mut hasher = Sha256::new();
                    hasher.update(&data[..]);
                    let _ = session
                        .send_blob_meta(
                            channel_id,
                            BlobMetaPayload {
                                size: data.len() as u64,
                                offset: 0,
                                mtime_ms: 4242,
                            },
                        )
                        .await;
                    let mut off = 0u64;
                    for chunk in data.chunks(DEFAULT_BLOB_CHUNK_BYTES) {
                        if session
                            .send_blob_chunk(channel_id, off, chunk)
                            .await
                            .is_err()
                        {
                            return;
                        }
                        off += chunk.len() as u64;
                    }
                    let _ = session
                        .send_blob_done(
                            channel_id,
                            BlobDonePayload {
                                total_bytes: data.len() as u64,
                                sha256: hex_encode(&hasher.finalize()),
                            },
                        )
                        .await;
                })
            }
        }

        assert!(DEFAULT_BLOB_CHUNK_BYTES + crate::mux::BLOB_CHUNK_PREFIX_LEN <= MAX_INNER_PAYLOAD_LEN);
        let payload: Vec<u8> = (0..TOTAL_BYTES)
            .map(|i| ((i * 31 + 7) & 0xff) as u8)
            .collect();
        let mut expected_hasher = Sha256::new();
        expected_hasher.update(&payload);
        let expected_sha = hex_encode(&expected_hasher.finalize());

        let (client, server) = make_test_pair(Arc::new(LargeBlobHandler {
            data: Arc::new(payload),
        }))
        .await;

        let mut sink = Vec::with_capacity(TOTAL_BYTES);
        let blob_fut = client.download_blob("large-4mib.bin", 0, None, &mut sink);
        let rpc_fut = client.rpc_call(
            "speed.check",
            serde_json::json!({ "seq": 99 }),
            Duration::from_secs(5),
        );
        let ping_fut = client.ping(Duration::from_secs(5));
        let (summary_res, rpc_res, ping_res) = tokio::join!(blob_fut, rpc_fut, ping_fut);

        let summary = summary_res.unwrap();
        assert_eq!(summary.total_bytes, TOTAL_BYTES as u64);
        assert_eq!(sink.len(), TOTAL_BYTES);
        assert_eq!(summary.sha256, expected_sha);
        assert_eq!(rpc_res.unwrap()["params"]["seq"], 99);
        assert!(ping_res.is_ok());

        client.close();
        server.close();
    }
}
