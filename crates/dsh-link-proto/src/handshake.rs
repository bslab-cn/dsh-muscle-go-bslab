use std::time::Duration;

use bytes::{BufMut, Bytes, BytesMut};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::sync::mpsc;

use crate::crypto::{
    IdentityKeyPair, NoiseIkInitiator, NoiseIkResponder, NoiseTransport, create_mlnk_prologue,
};
use crate::error::{LinkError, Result};
use crate::types::{CAP_COMPRESS_DEFLATE_V1, CAP_RESUME_V1, TransportMode};
#[cfg(feature = "quic")]
use crate::types::CAP_DIRECT_QUIC_PUNCH_V1;
use crate::wire::{PacketKind, WirePacket, read_packet, write_packet};

pub const DEFAULT_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(5);
const MAX_INIT_META_LEN: usize = 4096;

pub fn default_local_capabilities() -> Vec<String> {
    vec![
        CAP_COMPRESS_DEFLATE_V1.to_string(),
        CAP_RESUME_V1.to_string(),
        #[cfg(feature = "quic")]
        CAP_DIRECT_QUIC_PUNCH_V1.to_string(),
    ]
}

pub fn negotiate_capabilities(local: &[String], remote: &[String]) -> Vec<String> {
    let mut out = Vec::new();
    for cap in local {
        if !cap.is_empty()
            && remote.iter().any(|r| r == cap)
            && !out.iter().any(|x| x == cap)
        {
            out.push(cap.clone());
        }
    }
    out
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HandshakeInitMeta {
    pub mode: TransportMode,
    pub connection_id: String,
    pub host_device_id: String,
    pub client_device_id: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HandshakeInitSecret {
    #[serde(default)]
    pub pairing_token: Option<String>,
    #[serde(default)]
    pub client_name: Option<String>,
    #[serde(default)]
    pub platform: Option<String>,
    #[serde(default)]
    pub client_version: Option<String>,
    #[serde(default)]
    pub capabilities: Vec<String>,
    #[serde(default)]
    pub punch_nonce: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HandshakeRespSecret {
    #[serde(default)]
    pub capabilities: Vec<String>,
    #[serde(default)]
    pub resume_token: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HandshakeRejectBody {
    pub code: String,
    pub message: String,
}

#[derive(Debug, Clone)]
pub struct HandshakeOutcome {
    pub transport: NoiseTransport,
    pub meta: HandshakeInitMeta,
    pub remote_static_b64: String,
    pub secret: HandshakeInitSecret,
    pub negotiated_capabilities: Vec<String>,
    pub peer_resume_token: Option<String>,
    pub tx_wire_bytes: u64,
    pub rx_wire_bytes: u64,
}

fn parse_resp_secret(raw: &[u8]) -> Result<HandshakeRespSecret> {
    if raw.is_empty() {
        return Ok(HandshakeRespSecret::default());
    }
    serde_json::from_slice(raw)
        .map_err(|e| LinkError::protocol("INVALID_RESP_SECRET", format!("{e}")))
}

pub fn encode_handshake_init(meta: &HandshakeInitMeta, noise_msg1: &[u8]) -> Result<WirePacket> {
    let meta_bytes = serde_json::to_vec(meta)
        .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;
    if meta_bytes.len() > MAX_INIT_META_LEN {
        return Err(LinkError::protocol(
            "HANDSHAKE_META_TOO_LARGE",
            "handshake init metadata exceeds 4096 bytes",
        ));
    }
    let mut buf = BytesMut::with_capacity(2 + meta_bytes.len() + noise_msg1.len());
    buf.put_u16(meta_bytes.len() as u16);
    buf.put_slice(&meta_bytes);
    buf.put_slice(noise_msg1);
    WirePacket::new(PacketKind::HandshakeInit, buf.freeze())
}

pub fn decode_handshake_init(payload: Bytes) -> Result<(HandshakeInitMeta, Bytes)> {
    if payload.len() < 2 {
        return Err(LinkError::protocol(
            "TRUNCATED_HANDSHAKE_INIT",
            "handshake init missing metadata length",
        ));
    }
    let meta_len = u16::from_be_bytes([payload[0], payload[1]]) as usize;
    if meta_len > MAX_INIT_META_LEN || payload.len() < 2 + meta_len {
        return Err(LinkError::protocol(
            "INVALID_HANDSHAKE_INIT",
            "invalid handshake init metadata length",
        ));
    }
    let meta: HandshakeInitMeta = serde_json::from_slice(&payload[2..2 + meta_len])
        .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
    Ok((meta, payload.slice(2 + meta_len..)))
}

fn build_reject_packet(code: &str, message: &str) -> Result<WirePacket> {
    let body = serde_json::to_vec(&HandshakeRejectBody {
        code: code.to_string(),
        message: message.to_string(),
    })
    .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;
    WirePacket::new(PacketKind::HandshakeReject, body)
}

fn parse_reject_packet(payload: &[u8]) -> LinkError {
    match serde_json::from_slice::<HandshakeRejectBody>(payload) {
        Ok(body) => LinkError::rejected(body.code, body.message),
        Err(_) => LinkError::rejected("HANDSHAKE_REJECTED", "peer rejected handshake"),
    }
}

/// Client-side Noise IK handshake over any `AsyncRead + AsyncWrite` stream.
pub async fn client_handshake_stream<S>(
    stream: &mut S,
    local: &IdentityKeyPair,
    host_public_b64: &str,
    meta: HandshakeInitMeta,
    secret: HandshakeInitSecret,
    timeout: Duration,
) -> Result<HandshakeOutcome>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let prologue = create_mlnk_prologue(
        meta.mode,
        &meta.connection_id,
        &meta.host_device_id,
        &meta.client_device_id,
    )?;
    let mut initiator = NoiseIkInitiator::new(local, host_public_b64, &prologue)?;
    let secret_bytes = serde_json::to_vec(&secret)
        .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;
    let msg1 = initiator.write_handshake_msg1(&secret_bytes)?;
    let init_pkt = encode_handshake_init(&meta, &msg1)?;
    let tx_wire_bytes = init_pkt.wire_len() as u64;

    let resp = tokio::time::timeout(timeout, async {
        write_packet(stream, &init_pkt).await?;
        read_packet(stream)
            .await?
            .ok_or_else(|| LinkError::ConnectionClosed("peer closed during handshake".into()))
    })
    .await
    .map_err(|_| LinkError::Timeout("client handshake timed out".into()))??;

    let rx_wire_bytes = resp.wire_len() as u64;
    match resp.kind {
        PacketKind::HandshakeResp => {
            let (transport, resp_raw) = initiator.read_handshake_msg2(&resp.payload)?;
            let resp_secret = parse_resp_secret(&resp_raw)?;
            let negotiated_capabilities =
                negotiate_capabilities(&secret.capabilities, &resp_secret.capabilities);
            Ok(HandshakeOutcome {
                transport,
                meta,
                remote_static_b64: host_public_b64.to_string(),
                secret,
                negotiated_capabilities,
                peer_resume_token: resp_secret.resume_token,
                tx_wire_bytes,
                rx_wire_bytes,
            })
        }
        PacketKind::HandshakeReject => Err(parse_reject_packet(&resp.payload)),
        other => Err(LinkError::protocol(
            "UNEXPECTED_HANDSHAKE_PACKET",
            format!("expected HandshakeResp or HandshakeReject, got {other:?}"),
        )),
    }
}

/// Server-side Noise IK handshake over any `AsyncRead + AsyncWrite` stream.
/// `authorize` runs AFTER decrypting msg1 (with verified remote static public key)
/// and BEFORE generating msg2.
pub async fn server_handshake_stream<S, F>(
    stream: &mut S,
    local: &IdentityKeyPair,
    timeout: Duration,
    authorize: F,
) -> Result<HandshakeOutcome>
where
    S: AsyncRead + AsyncWrite + Unpin,
    F: FnOnce(&HandshakeInitMeta, &str, &HandshakeInitSecret) -> std::result::Result<(), (String, String)>,
{
    server_handshake_stream_ext(stream, local, timeout, move |meta, pk, secret| {
        authorize(meta, pk, secret)?;
        let negotiated = negotiate_capabilities(&default_local_capabilities(), &secret.capabilities);
        Ok(HandshakeRespSecret {
            capabilities: negotiated,
            resume_token: None,
        })
    })
    .await
}

/// Extended server-side Noise IK handshake allowing the caller to supply the
/// encrypted `HandshakeRespSecret` (negotiated capabilities & optional resume token).
pub async fn server_handshake_stream_ext<S, F>(
    stream: &mut S,
    local: &IdentityKeyPair,
    timeout: Duration,
    authorize: F,
) -> Result<HandshakeOutcome>
where
    S: AsyncRead + AsyncWrite + Unpin,
    F: FnOnce(
        &HandshakeInitMeta,
        &str,
        &HandshakeInitSecret,
    ) -> std::result::Result<HandshakeRespSecret, (String, String)>,
{
    server_handshake_stream_with_options(stream, local, timeout, false, authorize).await
}

/// WireGuard-style stealth server-side Noise IK handshake: on ANY protocol error,
/// invalid magic, Noise decrypt failure, or authorization rejection, sends 0 bytes
/// and immediately returns `Err`.
pub async fn server_handshake_stream_stealth<S, F>(
    stream: &mut S,
    local: &IdentityKeyPair,
    timeout: Duration,
    authorize: F,
) -> Result<HandshakeOutcome>
where
    S: AsyncRead + AsyncWrite + Unpin,
    F: FnOnce(
        &HandshakeInitMeta,
        &str,
        &HandshakeInitSecret,
    ) -> std::result::Result<HandshakeRespSecret, (String, String)>,
{
    server_handshake_stream_with_options(stream, local, timeout, true, authorize).await
}

/// Server-side Noise IK handshake with explicit `stealth` mode control.
pub async fn server_handshake_stream_with_options<S, F>(
    stream: &mut S,
    local: &IdentityKeyPair,
    timeout: Duration,
    stealth: bool,
    authorize: F,
) -> Result<HandshakeOutcome>
where
    S: AsyncRead + AsyncWrite + Unpin,
    F: FnOnce(
        &HandshakeInitMeta,
        &str,
        &HandshakeInitSecret,
    ) -> std::result::Result<HandshakeRespSecret, (String, String)>,
{
    let init_pkt = tokio::time::timeout(timeout, async {
        read_packet(stream)
            .await?
            .ok_or_else(|| LinkError::ConnectionClosed("peer closed before handshake init".into()))
    })
    .await
    .map_err(|_| LinkError::Timeout("server handshake init timed out".into()))??;

    let rx_wire_bytes = init_pkt.wire_len() as u64;
    if init_pkt.kind != PacketKind::HandshakeInit {
        if !stealth {
            let rej = build_reject_packet("PROTOCOL_ERROR", "expected HandshakeInit")?;
            let _ = write_packet(stream, &rej).await;
        }
        return Err(LinkError::protocol(
            "UNEXPECTED_HANDSHAKE_PACKET",
            format!("expected HandshakeInit, got {:?}", init_pkt.kind),
        ));
    }

    let (meta, msg1) = match decode_handshake_init(init_pkt.payload) {
        Ok(v) => v,
        Err(e) => {
            if !stealth {
                let rej = build_reject_packet("INVALID_INIT", &e.to_string())?;
                let _ = write_packet(stream, &rej).await;
            }
            return Err(e);
        }
    };

    let prologue = match create_mlnk_prologue(
        meta.mode,
        &meta.connection_id,
        &meta.host_device_id,
        &meta.client_device_id,
    ) {
        Ok(p) => p,
        Err(e) => {
            if !stealth {
                let rej = build_reject_packet("INVALID_PROLOGUE", &e.to_string())?;
                let _ = write_packet(stream, &rej).await;
            }
            return Err(e);
        }
    };

    let mut responder = NoiseIkResponder::new(local, &prologue)?;
    let (remote_static_b64, raw_secret) = match responder.read_handshake_msg1(&msg1) {
        Ok(v) => v,
        Err(e) => {
            if !stealth {
                let rej = build_reject_packet("HANDSHAKE_FAILED", &e.to_string())?;
                let _ = write_packet(stream, &rej).await;
            }
            return Err(e);
        }
    };

    let secret: HandshakeInitSecret = if raw_secret.is_empty() {
        HandshakeInitSecret::default()
    } else {
        match serde_json::from_slice(&raw_secret) {
            Ok(s) => s,
            Err(e) => {
                if !stealth {
                    let rej = build_reject_packet("INVALID_SECRET", &format!("{e}"))?;
                    let _ = write_packet(stream, &rej).await;
                }
                return Err(LinkError::protocol("INVALID_SECRET", format!("{e}")));
            }
        }
    };

    let resp_secret = match authorize(&meta, &remote_static_b64, &secret) {
        Ok(rs) => rs,
        Err((code, message)) => {
            if !stealth {
                let rej = build_reject_packet(&code, &message)?;
                let _ = write_packet(stream, &rej).await;
            }
            return Err(LinkError::rejected(code, message));
        }
    };

    let negotiated_capabilities =
        negotiate_capabilities(&resp_secret.capabilities, &secret.capabilities);
    let peer_resume_token = resp_secret.resume_token.clone();
    let resp_bytes = serde_json::to_vec(&HandshakeRespSecret {
        capabilities: negotiated_capabilities.clone(),
        resume_token: peer_resume_token.clone(),
    })
    .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;

    let (msg2, transport) = responder.write_handshake_msg2(&resp_bytes)?;
    let resp_pkt = WirePacket::new(PacketKind::HandshakeResp, msg2)?;
    let tx_wire_bytes = resp_pkt.wire_len() as u64;
    tokio::time::timeout(timeout, write_packet(stream, &resp_pkt))
        .await
        .map_err(|_| LinkError::Timeout("server handshake resp write timed out".into()))??;

    Ok(HandshakeOutcome {
        transport,
        meta,
        remote_static_b64,
        secret,
        negotiated_capabilities,
        peer_resume_token,
        tx_wire_bytes,
        rx_wire_bytes,
    })
}

/// Client-side Noise IK handshake over packet channels (e.g. WebSocket Binary frames).
pub async fn client_handshake_channels(
    tx: &mpsc::Sender<WirePacket>,
    rx: &mut mpsc::Receiver<WirePacket>,
    local: &IdentityKeyPair,
    host_public_b64: &str,
    meta: HandshakeInitMeta,
    secret: HandshakeInitSecret,
    timeout: Duration,
) -> Result<HandshakeOutcome> {
    let prologue = create_mlnk_prologue(
        meta.mode,
        &meta.connection_id,
        &meta.host_device_id,
        &meta.client_device_id,
    )?;
    let mut initiator = NoiseIkInitiator::new(local, host_public_b64, &prologue)?;
    let secret_bytes = serde_json::to_vec(&secret)
        .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;
    let msg1 = initiator.write_handshake_msg1(&secret_bytes)?;
    let init_pkt = encode_handshake_init(&meta, &msg1)?;
    let tx_wire_bytes = init_pkt.wire_len() as u64;

    let resp = tokio::time::timeout(timeout, async {
        tx.send(init_pkt)
            .await
            .map_err(|_| LinkError::ConnectionClosed("outbound channel closed".into()))?;
        rx.recv()
            .await
            .ok_or_else(|| LinkError::ConnectionClosed("peer closed during handshake".into()))
    })
    .await
    .map_err(|_| LinkError::Timeout("client handshake timed out".into()))??;

    let rx_wire_bytes = resp.wire_len() as u64;
    match resp.kind {
        PacketKind::HandshakeResp => {
            let (transport, resp_raw) = initiator.read_handshake_msg2(&resp.payload)?;
            let resp_secret = parse_resp_secret(&resp_raw)?;
            let negotiated_capabilities =
                negotiate_capabilities(&secret.capabilities, &resp_secret.capabilities);
            Ok(HandshakeOutcome {
                transport,
                meta,
                remote_static_b64: host_public_b64.to_string(),
                secret,
                negotiated_capabilities,
                peer_resume_token: resp_secret.resume_token,
                tx_wire_bytes,
                rx_wire_bytes,
            })
        }
        PacketKind::HandshakeReject => Err(parse_reject_packet(&resp.payload)),
        other => Err(LinkError::protocol(
            "UNEXPECTED_HANDSHAKE_PACKET",
            format!("expected HandshakeResp or HandshakeReject, got {other:?}"),
        )),
    }
}

/// Server-side Noise IK handshake over packet channels (e.g. WebSocket Binary frames).
pub async fn server_handshake_channels<F>(
    tx: &mpsc::Sender<WirePacket>,
    rx: &mut mpsc::Receiver<WirePacket>,
    local: &IdentityKeyPair,
    timeout: Duration,
    authorize: F,
) -> Result<HandshakeOutcome>
where
    F: FnOnce(&HandshakeInitMeta, &str, &HandshakeInitSecret) -> std::result::Result<(), (String, String)>,
{
    server_handshake_channels_ext(tx, rx, local, timeout, move |meta, pk, secret| {
        authorize(meta, pk, secret)?;
        let negotiated = negotiate_capabilities(&default_local_capabilities(), &secret.capabilities);
        Ok(HandshakeRespSecret {
            capabilities: negotiated,
            resume_token: None,
        })
    })
    .await
}

/// Extended server-side Noise IK handshake over packet channels allowing the caller
/// to supply `HandshakeRespSecret` (negotiated capabilities & optional resume token).
pub async fn server_handshake_channels_ext<F>(
    tx: &mpsc::Sender<WirePacket>,
    rx: &mut mpsc::Receiver<WirePacket>,
    local: &IdentityKeyPair,
    timeout: Duration,
    authorize: F,
) -> Result<HandshakeOutcome>
where
    F: FnOnce(
        &HandshakeInitMeta,
        &str,
        &HandshakeInitSecret,
    ) -> std::result::Result<HandshakeRespSecret, (String, String)>,
{
    let init_pkt = tokio::time::timeout(timeout, async {
        rx.recv()
            .await
            .ok_or_else(|| LinkError::ConnectionClosed("peer closed before handshake init".into()))
    })
    .await
    .map_err(|_| LinkError::Timeout("server handshake init timed out".into()))??;

    let rx_wire_bytes = init_pkt.wire_len() as u64;
    if init_pkt.kind != PacketKind::HandshakeInit {
        if let Ok(rej) = build_reject_packet("PROTOCOL_ERROR", "expected HandshakeInit") {
            let _ = tx.send(rej).await;
        }
        return Err(LinkError::protocol(
            "UNEXPECTED_HANDSHAKE_PACKET",
            format!("expected HandshakeInit, got {:?}", init_pkt.kind),
        ));
    }

    let (meta, msg1) = match decode_handshake_init(init_pkt.payload) {
        Ok(v) => v,
        Err(e) => {
            if let Ok(rej) = build_reject_packet("INVALID_INIT", &e.to_string()) {
                let _ = tx.send(rej).await;
            }
            return Err(e);
        }
    };

    let prologue = match create_mlnk_prologue(
        meta.mode,
        &meta.connection_id,
        &meta.host_device_id,
        &meta.client_device_id,
    ) {
        Ok(p) => p,
        Err(e) => {
            if let Ok(rej) = build_reject_packet("INVALID_PROLOGUE", &e.to_string()) {
                let _ = tx.send(rej).await;
            }
            return Err(e);
        }
    };

    let mut responder = NoiseIkResponder::new(local, &prologue)?;
    let (remote_static_b64, raw_secret) = match responder.read_handshake_msg1(&msg1) {
        Ok(v) => v,
        Err(e) => {
            if let Ok(rej) = build_reject_packet("HANDSHAKE_FAILED", &e.to_string()) {
                let _ = tx.send(rej).await;
            }
            return Err(e);
        }
    };

    let secret: HandshakeInitSecret = if raw_secret.is_empty() {
        HandshakeInitSecret::default()
    } else {
        match serde_json::from_slice(&raw_secret) {
            Ok(s) => s,
            Err(e) => {
                if let Ok(rej) = build_reject_packet("INVALID_SECRET", &format!("{e}")) {
                    let _ = tx.send(rej).await;
                }
                return Err(LinkError::protocol("INVALID_SECRET", format!("{e}")));
            }
        }
    };

    let resp_secret = match authorize(&meta, &remote_static_b64, &secret) {
        Ok(rs) => rs,
        Err((code, message)) => {
            if let Ok(rej) = build_reject_packet(&code, &message) {
                let _ = tx.send(rej).await;
            }
            return Err(LinkError::rejected(code, message));
        }
    };

    let negotiated_capabilities =
        negotiate_capabilities(&resp_secret.capabilities, &secret.capabilities);
    let peer_resume_token = resp_secret.resume_token.clone();
    let resp_bytes = serde_json::to_vec(&HandshakeRespSecret {
        capabilities: negotiated_capabilities.clone(),
        resume_token: peer_resume_token.clone(),
    })
    .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;

    let (msg2, transport) = responder.write_handshake_msg2(&resp_bytes)?;
    let resp_pkt = WirePacket::new(PacketKind::HandshakeResp, msg2)?;
    let tx_wire_bytes = resp_pkt.wire_len() as u64;
    tx.send(resp_pkt)
        .await
        .map_err(|_| LinkError::ConnectionClosed("outbound channel closed".into()))?;

    Ok(HandshakeOutcome {
        transport,
        meta,
        remote_static_b64,
        secret,
        negotiated_capabilities,
        peer_resume_token,
        tx_wire_bytes,
        rx_wire_bytes,
    })
}
