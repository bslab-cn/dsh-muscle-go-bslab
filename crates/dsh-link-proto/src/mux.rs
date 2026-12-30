use bytes::{BufMut, Bytes, BytesMut};
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::error::{LinkError, Result};

pub const INNER_HEADER_LEN: usize = 9;
pub const MAX_INNER_PAYLOAD_LEN: usize = 65510; // 65535 - 16 (tag) - 9 (inner header)
pub const MAX_REASSEMBLED_MSG_BYTES: usize = 16 * 1024 * 1024; // 16 MiB
pub const CHUNK_HEADER_LEN: usize = 10; // orig_type(1) + msg_id(4) + seq(2) + total(2) + flags(1)
pub const CHUNK_FLAG_DEFLATE: u8 = 0x01;
pub const COMPRESS_MIN_BYTES: usize = 1024;
pub const MSG_CHUNK_PAYLOAD_BYTES: usize = 48 * 1024; // 48 KiB (< MAX_INNER_PAYLOAD_LEN - CHUNK_HEADER_LEN)
pub const DEFAULT_BLOB_CHUNK_BYTES: usize = 60 * 1024; // 60 KiB (60*1024 + 8 <= MAX_INNER_PAYLOAD_LEN)
pub const BLOB_CHUNK_PREFIX_LEN: usize = 8; // u64 BE offset

pub const STREAM_SUBFLAG_JSON: u8 = 0x00;
pub const STREAM_SUBFLAG_BINARY: u8 = 0x01;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum FrameType {
    RpcReq = 0x01,
    RpcOk = 0x02,
    RpcErr = 0x03,
    StreamOpen = 0x04,
    StreamFrame = 0x05,
    StreamClose = 0x06,
    BlobOpen = 0x07,
    BlobMeta = 0x08,
    BlobChunk = 0x09,
    BlobDone = 0x0A,
    BlobError = 0x0B,
    PhonePush = 0x0C,
    PhoneAck = 0x0D,
    Ping = 0x0E,
    Pong = 0x0F,
    ResumeBind = 0x10,
    ResumeAck = 0x11,
    BlobCredit = 0x12,
    Chunk = 0x13,
}

impl FrameType {
    pub fn from_u8(value: u8) -> Result<Self> {
        match value {
            0x01 => Ok(Self::RpcReq),
            0x02 => Ok(Self::RpcOk),
            0x03 => Ok(Self::RpcErr),
            0x04 => Ok(Self::StreamOpen),
            0x05 => Ok(Self::StreamFrame),
            0x06 => Ok(Self::StreamClose),
            0x07 => Ok(Self::BlobOpen),
            0x08 => Ok(Self::BlobMeta),
            0x09 => Ok(Self::BlobChunk),
            0x0A => Ok(Self::BlobDone),
            0x0B => Ok(Self::BlobError),
            0x0C => Ok(Self::PhonePush),
            0x0D => Ok(Self::PhoneAck),
            0x0E => Ok(Self::Ping),
            0x0F => Ok(Self::Pong),
            0x10 => Ok(Self::ResumeBind),
            0x11 => Ok(Self::ResumeAck),
            0x12 => Ok(Self::BlobCredit),
            0x13 => Ok(Self::Chunk),
            other => Err(LinkError::protocol(
                "INVALID_FRAME_TYPE",
                format!("unknown MLNK inner frame type: 0x{other:02x}"),
            )),
        }
    }

    pub fn is_chunkable(self) -> bool {
        matches!(
            self,
            Self::RpcReq
                | Self::RpcOk
                | Self::RpcErr
                | Self::StreamFrame
                | Self::PhonePush
                | Self::PhoneAck
        )
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ChunkHeader {
    pub orig_frame_type: FrameType,
    pub msg_id: u32,
    pub seq: u16,
    pub total_chunks: u16,
    pub flags: u8,
}

pub fn encode_chunk_frame_payload(header: &ChunkHeader, data: &[u8]) -> Result<Bytes> {
    if !header.orig_frame_type.is_chunkable() {
        return Err(LinkError::protocol(
            "FRAME_NOT_CHUNKABLE",
            format!("frame type {:?} cannot be chunked", header.orig_frame_type),
        ));
    }
    if header.total_chunks == 0 || header.seq >= header.total_chunks {
        return Err(LinkError::protocol(
            "INVALID_CHUNK_HEADER",
            format!(
                "invalid chunk index {}/{}",
                header.seq, header.total_chunks
            ),
        ));
    }
    if CHUNK_HEADER_LEN + data.len() > MAX_INNER_PAYLOAD_LEN {
        return Err(LinkError::protocol(
            "FRAME_TOO_LARGE",
            format!(
                "chunk payload length {} exceeds max {}",
                data.len(),
                MAX_INNER_PAYLOAD_LEN - CHUNK_HEADER_LEN
            ),
        ));
    }
    let mut buf = BytesMut::with_capacity(CHUNK_HEADER_LEN + data.len());
    buf.put_u8(header.orig_frame_type as u8);
    buf.put_u32(header.msg_id);
    buf.put_u16(header.seq);
    buf.put_u16(header.total_chunks);
    buf.put_u8(header.flags);
    buf.put_slice(data);
    Ok(buf.freeze())
}

pub fn decode_chunk_frame_payload(payload: Bytes) -> Result<(ChunkHeader, Bytes)> {
    if payload.len() < CHUNK_HEADER_LEN {
        return Err(LinkError::protocol(
            "TRUNCATED_CHUNK_HEADER",
            format!("chunk frame shorter than {CHUNK_HEADER_LEN} bytes"),
        ));
    }
    let orig_frame_type = FrameType::from_u8(payload[0])?;
    if !orig_frame_type.is_chunkable() {
        return Err(LinkError::protocol(
            "FRAME_NOT_CHUNKABLE",
            format!("chunk orig_frame_type {:?} is not allowed", orig_frame_type),
        ));
    }
    let msg_id = u32::from_be_bytes([payload[1], payload[2], payload[3], payload[4]]);
    let seq = u16::from_be_bytes([payload[5], payload[6]]);
    let total_chunks = u16::from_be_bytes([payload[7], payload[8]]);
    let flags = payload[9];
    if flags != 0 && flags != CHUNK_FLAG_DEFLATE {
        return Err(LinkError::protocol(
            "INVALID_CHUNK_FLAGS",
            format!("unsupported chunk flags: 0x{flags:02x}"),
        ));
    }
    if total_chunks == 0 || seq >= total_chunks {
        return Err(LinkError::protocol(
            "INVALID_CHUNK_HEADER",
            format!("invalid chunk index {seq}/{total_chunks}"),
        ));
    }
    Ok((
        ChunkHeader {
            orig_frame_type,
            msg_id,
            seq,
            total_chunks,
            flags,
        },
        payload.slice(CHUNK_HEADER_LEN..),
    ))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MuxFrame {
    pub frame_type: FrameType,
    pub channel_id: u32,
    pub payload: Bytes,
}

impl MuxFrame {
    pub fn new(frame_type: FrameType, channel_id: u32, payload: impl Into<Bytes>) -> Result<Self> {
        let payload = payload.into();
        if payload.len() > MAX_INNER_PAYLOAD_LEN {
            return Err(LinkError::protocol(
                "FRAME_TOO_LARGE",
                format!(
                    "inner frame payload length {} exceeds max {MAX_INNER_PAYLOAD_LEN}",
                    payload.len()
                ),
            ));
        }
        Ok(Self {
            frame_type,
            channel_id,
            payload,
        })
    }

    pub fn json<T: Serialize>(frame_type: FrameType, channel_id: u32, value: &T) -> Result<Self> {
        let bytes = serde_json::to_vec(value)
            .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;
        Self::new(frame_type, channel_id, bytes)
    }
}

pub fn encode_inner_frame(frame: &MuxFrame) -> Result<Vec<u8>> {
    if frame.payload.len() > MAX_INNER_PAYLOAD_LEN {
        return Err(LinkError::protocol(
            "FRAME_TOO_LARGE",
            format!(
                "inner frame payload length {} exceeds max {MAX_INNER_PAYLOAD_LEN}",
                frame.payload.len()
            ),
        ));
    }
    let mut out = Vec::with_capacity(INNER_HEADER_LEN + frame.payload.len());
    out.push(frame.frame_type as u8);
    out.extend_from_slice(&frame.channel_id.to_be_bytes());
    out.extend_from_slice(&(frame.payload.len() as u32).to_be_bytes());
    out.extend_from_slice(&frame.payload);
    Ok(out)
}

pub fn decode_inner_frame(raw: &[u8]) -> Result<MuxFrame> {
    if raw.len() < INNER_HEADER_LEN {
        return Err(LinkError::protocol(
            "TRUNCATED_INNER_HEADER",
            format!("inner frame too short: {} bytes", raw.len()),
        ));
    }
    let frame_type = FrameType::from_u8(raw[0])?;
    let channel_id = u32::from_be_bytes([raw[1], raw[2], raw[3], raw[4]]);
    let payload_len = u32::from_be_bytes([raw[5], raw[6], raw[7], raw[8]]) as usize;
    if payload_len > MAX_INNER_PAYLOAD_LEN {
        return Err(LinkError::protocol(
            "FRAME_TOO_LARGE",
            format!("declared inner payload length {payload_len} exceeds max {MAX_INNER_PAYLOAD_LEN}"),
        ));
    }
    if raw.len() != INNER_HEADER_LEN + payload_len {
        return Err(LinkError::protocol(
            "INNER_LENGTH_MISMATCH",
            format!(
                "inner frame length mismatch: header={payload_len}, actual={}",
                raw.len() - INNER_HEADER_LEN
            ),
        ));
    }
    Ok(MuxFrame {
        frame_type,
        channel_id,
        payload: Bytes::copy_from_slice(&raw[INNER_HEADER_LEN..]),
    })
}

#[derive(Debug, Clone, PartialEq)]
pub enum StreamPayload {
    Json(Value),
    Binary(Bytes),
}

pub fn encode_stream_json(value: &Value) -> Result<Bytes> {
    let encoded = serde_json::to_vec(value)
        .map_err(|e| LinkError::protocol("JSON_ENCODE_ERROR", format!("{e}")))?;
    if encoded.len() + 1 > MAX_REASSEMBLED_MSG_BYTES {
        return Err(LinkError::protocol(
            "PAYLOAD_TOO_LARGE",
            format!(
                "stream JSON payload length {} exceeds max {MAX_REASSEMBLED_MSG_BYTES}",
                encoded.len() + 1
            ),
        ));
    }
    let mut buf = BytesMut::with_capacity(1 + encoded.len());
    buf.put_u8(STREAM_SUBFLAG_JSON);
    buf.put_slice(&encoded);
    Ok(buf.freeze())
}

pub fn encode_stream_binary(data: &[u8]) -> Result<Bytes> {
    if data.len() + 1 > MAX_REASSEMBLED_MSG_BYTES {
        return Err(LinkError::protocol(
            "PAYLOAD_TOO_LARGE",
            format!(
                "stream binary payload length {} exceeds max {MAX_REASSEMBLED_MSG_BYTES}",
                data.len() + 1
            ),
        ));
    }
    let mut buf = BytesMut::with_capacity(1 + data.len());
    buf.put_u8(STREAM_SUBFLAG_BINARY);
    buf.put_slice(data);
    Ok(buf.freeze())
}

pub fn decode_stream_payload(payload: Bytes) -> Result<StreamPayload> {
    if payload.is_empty() {
        return Err(LinkError::protocol(
            "EMPTY_STREAM_FRAME",
            "stream frame missing subflag byte",
        ));
    }
    match payload[0] {
        STREAM_SUBFLAG_JSON => {
            let value = serde_json::from_slice(&payload[1..])
                .map_err(|e| LinkError::protocol("JSON_DECODE_ERROR", format!("{e}")))?;
            Ok(StreamPayload::Json(value))
        }
        STREAM_SUBFLAG_BINARY => Ok(StreamPayload::Binary(payload.slice(1..))),
        other => Err(LinkError::protocol(
            "INVALID_STREAM_SUBFLAG",
            format!("unknown stream frame subflag: 0x{other:02x}"),
        )),
    }
}

pub fn encode_blob_chunk(offset: u64, data: &[u8]) -> Result<Bytes> {
    if BLOB_CHUNK_PREFIX_LEN + data.len() > MAX_INNER_PAYLOAD_LEN {
        return Err(LinkError::protocol(
            "FRAME_TOO_LARGE",
            format!(
                "blob chunk length {} exceeds max {}",
                data.len(),
                MAX_INNER_PAYLOAD_LEN - BLOB_CHUNK_PREFIX_LEN
            ),
        ));
    }
    let mut buf = BytesMut::with_capacity(BLOB_CHUNK_PREFIX_LEN + data.len());
    buf.put_u64(offset);
    buf.put_slice(data);
    Ok(buf.freeze())
}

pub fn decode_blob_chunk(payload: Bytes) -> Result<(u64, Bytes)> {
    if payload.len() < BLOB_CHUNK_PREFIX_LEN {
        return Err(LinkError::protocol(
            "INVALID_BLOB_CHUNK",
            "blob chunk shorter than 8-byte offset header",
        ));
    }
    let offset = u64::from_be_bytes(payload[..8].try_into().unwrap());
    Ok((offset, payload.slice(8..)))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RpcReqPayload {
    pub method: String,
    #[serde(default)]
    pub params: Value,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RpcErrPayload {
    pub code: String,
    pub message: String,
    #[serde(default)]
    pub retryable: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StreamOpenPayload {
    pub endpoint: String,
    #[serde(default)]
    pub args: Value,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StreamClosePayload {
    pub reason: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum BlobOp {
    Download,
    Upload,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BlobOpenPayload {
    pub op: BlobOp,
    pub path: String,
    #[serde(default)]
    pub offset: u64,
    #[serde(default)]
    pub max_bytes: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BlobMetaPayload {
    pub size: u64,
    pub offset: u64,
    pub mtime_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BlobDonePayload {
    pub total_bytes: u64,
    pub sha256: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BlobErrorPayload {
    pub code: String,
    pub message: String,
    #[serde(default)]
    pub retryable: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BlobCreditPayload {
    pub chunks: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResumeBindPayload {
    pub session_token: String,
    #[serde(default)]
    pub last_seen_seq: u64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResumeAckPayload {
    #[serde(default)]
    pub resumed: bool,
    #[serde(default)]
    pub server_seq: u64,
    #[serde(default)]
    pub missed_events: Vec<Value>,
    #[serde(default)]
    pub session_token: String,
    #[serde(default)]
    pub message: Option<String>,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inner_frame_roundtrip() {
        let payload = encode_blob_chunk(1024 * 64, b"raw-video-bytes").unwrap();
        let frame = MuxFrame::new(FrameType::BlobChunk, 7, payload).unwrap();
        let encoded = encode_inner_frame(&frame).unwrap();
        let decoded = decode_inner_frame(&encoded).unwrap();
        assert_eq!(decoded.frame_type, FrameType::BlobChunk);
        assert_eq!(decoded.channel_id, 7);
        let (offset, data) = decode_blob_chunk(decoded.payload).unwrap();
        assert_eq!(offset, 65536);
        assert_eq!(&data[..], b"raw-video-bytes");
    }

    #[test]
    fn stream_payload_roundtrip() {
        let j = encode_stream_json(&serde_json::json!({"ok": true})).unwrap();
        assert_eq!(
            decode_stream_payload(j).unwrap(),
            StreamPayload::Json(serde_json::json!({"ok": true}))
        );
        let b = encode_stream_binary(b"\x1b[32mhi\x1b[0m").unwrap();
        assert_eq!(
            decode_stream_payload(b).unwrap(),
            StreamPayload::Binary(Bytes::from_static(b"\x1b[32mhi\x1b[0m"))
        );
    }

    #[test]
    fn chunk_header_roundtrip_and_large_stream_encode() {
        let header = ChunkHeader {
            orig_frame_type: FrameType::RpcOk,
            msg_id: 0x0102_0304,
            seq: 2,
            total_chunks: 10,
            flags: 0,
        };
        let encoded = encode_chunk_frame_payload(&header, b"chunk-body").unwrap();
        let (decoded, data) = decode_chunk_frame_payload(encoded).unwrap();
        assert_eq!(decoded, header);
        assert_eq!(&data[..], b"chunk-body");

        let large_bin = vec![0x5Au8; 256 * 1024];
        let stream_bin = encode_stream_binary(&large_bin).unwrap();
        assert_eq!(stream_bin.len(), large_bin.len() + 1);
        match decode_stream_payload(stream_bin).unwrap() {
            StreamPayload::Binary(b) => assert_eq!(b.len(), 256 * 1024),
            other => panic!("expected binary stream payload, got {other:?}"),
        }
    }
}
