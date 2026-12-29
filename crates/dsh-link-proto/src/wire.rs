use bytes::{BufMut, Bytes, BytesMut};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};

use crate::error::{LinkError, Result};

pub const MLNK_MAGIC: [u8; 4] = *b"MLNK";
pub const MLNK_VERSION: u8 = 1;
pub const OUTER_HEADER_LEN: usize = 10;
pub const MAX_OUTER_PAYLOAD_LEN: usize = 65535;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum PacketKind {
    HandshakeInit = 0x01,
    HandshakeResp = 0x02,
    EncryptedFrame = 0x03,
    HandshakeReject = 0x04,
}

impl PacketKind {
    pub fn from_u8(value: u8) -> Result<Self> {
        match value {
            0x01 => Ok(Self::HandshakeInit),
            0x02 => Ok(Self::HandshakeResp),
            0x03 => Ok(Self::EncryptedFrame),
            0x04 => Ok(Self::HandshakeReject),
            other => Err(LinkError::protocol(
                "INVALID_PACKET_KIND",
                format!("unknown MLNK packet kind: 0x{other:02x}"),
            )),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WirePacket {
    pub kind: PacketKind,
    pub payload: Bytes,
}

impl WirePacket {
    pub fn new(kind: PacketKind, payload: impl Into<Bytes>) -> Result<Self> {
        let payload = payload.into();
        if payload.len() > MAX_OUTER_PAYLOAD_LEN {
            return Err(LinkError::protocol(
                "PACKET_TOO_LARGE",
                format!(
                    "MLNK payload length {} exceeds max {MAX_OUTER_PAYLOAD_LEN}",
                    payload.len()
                ),
            ));
        }
        Ok(Self { kind, payload })
    }

    pub fn wire_len(&self) -> usize {
        OUTER_HEADER_LEN + self.payload.len()
    }
}

fn validate_header(header: &[u8; OUTER_HEADER_LEN]) -> Result<(PacketKind, usize)> {
    if header[0..4] != MLNK_MAGIC {
        return Err(LinkError::protocol(
            "INVALID_MAGIC",
            "expected MLNK wire magic",
        ));
    }
    if header[4] != MLNK_VERSION {
        return Err(LinkError::protocol(
            "UNSUPPORTED_VERSION",
            format!("unsupported MLNK version: {}", header[4]),
        ));
    }
    let kind = PacketKind::from_u8(header[5])?;
    let len = u32::from_be_bytes([header[6], header[7], header[8], header[9]]) as usize;
    if len > MAX_OUTER_PAYLOAD_LEN {
        return Err(LinkError::protocol(
            "PACKET_TOO_LARGE",
            format!("declared MLNK payload length {len} exceeds max {MAX_OUTER_PAYLOAD_LEN}"),
        ));
    }
    Ok((kind, len))
}

/// Encodes an outer `MLNK` packet into a contiguous `Bytes` buffer (for WS Binary frames).
pub fn encode_packet(packet: &WirePacket) -> Result<Bytes> {
    if packet.payload.len() > MAX_OUTER_PAYLOAD_LEN {
        return Err(LinkError::protocol(
            "PACKET_TOO_LARGE",
            format!(
                "MLNK payload length {} exceeds max {MAX_OUTER_PAYLOAD_LEN}",
                packet.payload.len()
            ),
        ));
    }
    let mut buf = BytesMut::with_capacity(OUTER_HEADER_LEN + packet.payload.len());
    buf.put_slice(&MLNK_MAGIC);
    buf.put_u8(MLNK_VERSION);
    buf.put_u8(packet.kind as u8);
    buf.put_u32(packet.payload.len() as u32);
    buf.put_slice(&packet.payload);
    Ok(buf.freeze())
}

/// Decodes one complete outer `MLNK` packet from a `Bytes` buffer (e.g. one WS Binary message).
pub fn decode_packet(buf: Bytes) -> Result<WirePacket> {
    if buf.len() < OUTER_HEADER_LEN {
        return Err(LinkError::protocol(
            "TRUNCATED_HEADER",
            format!("MLNK packet too short: {} bytes", buf.len()),
        ));
    }
    let header: [u8; OUTER_HEADER_LEN] = buf[..OUTER_HEADER_LEN].try_into().unwrap();
    let (kind, len) = validate_header(&header)?;
    if buf.len() != OUTER_HEADER_LEN + len {
        return Err(LinkError::protocol(
            "LENGTH_MISMATCH",
            format!(
                "MLNK packet length mismatch: header={len}, actual={}",
                buf.len() - OUTER_HEADER_LEN
            ),
        ));
    }
    Ok(WirePacket {
        kind,
        payload: buf.slice(OUTER_HEADER_LEN..),
    })
}

/// Reads one `MLNK` outer packet from an `AsyncRead` stream.
/// Strictly validates `len <= 65535` BEFORE allocating the payload buffer.
/// Returns `Ok(None)` on clean EOF at a packet boundary.
pub async fn read_packet<R: AsyncRead + Unpin>(reader: &mut R) -> Result<Option<WirePacket>> {
    let mut header = [0u8; OUTER_HEADER_LEN];
    let mut filled = 0usize;
    while filled < OUTER_HEADER_LEN {
        let n = reader.read(&mut header[filled..]).await?;
        if n == 0 {
            if filled == 0 {
                return Ok(None);
            }
            return Err(LinkError::ConnectionClosed(
                "unexpected EOF inside MLNK outer header".into(),
            ));
        }
        filled += n;
    }
    let (kind, len) = validate_header(&header)?;
    let mut payload = vec![0u8; len];
    if len > 0 {
        reader.read_exact(&mut payload).await.map_err(|e| {
            if e.kind() == std::io::ErrorKind::UnexpectedEof {
                LinkError::ConnectionClosed("unexpected EOF inside MLNK payload".into())
            } else {
                LinkError::Io(e)
            }
        })?;
    }
    Ok(Some(WirePacket {
        kind,
        payload: Bytes::from(payload),
    }))
}

pub async fn write_packet_no_flush<W: AsyncWrite + Unpin>(
    writer: &mut W,
    packet: &WirePacket,
) -> Result<()> {
    if packet.payload.len() > MAX_OUTER_PAYLOAD_LEN {
        return Err(LinkError::protocol(
            "PACKET_TOO_LARGE",
            format!(
                "MLNK payload length {} exceeds max {MAX_OUTER_PAYLOAD_LEN}",
                packet.payload.len()
            ),
        ));
    }
    let mut header = [0u8; OUTER_HEADER_LEN];
    header[0..4].copy_from_slice(&MLNK_MAGIC);
    header[4] = MLNK_VERSION;
    header[5] = packet.kind as u8;
    header[6..10].copy_from_slice(&(packet.payload.len() as u32).to_be_bytes());
    writer.write_all(&header).await?;
    if !packet.payload.is_empty() {
        writer.write_all(&packet.payload).await?;
    }
    Ok(())
}

pub async fn write_packet<W: AsyncWrite + Unpin>(
    writer: &mut W,
    packet: &WirePacket,
) -> Result<()> {
    write_packet_no_flush(writer, packet).await?;
    writer.flush().await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encode_decode_roundtrip_and_limits() {
        let pkt = WirePacket::new(PacketKind::EncryptedFrame, Bytes::from_static(b"abc123")).unwrap();
        let raw = encode_packet(&pkt).unwrap();
        assert_eq!(raw.len(), OUTER_HEADER_LEN + 6);
        assert_eq!(&raw[0..4], b"MLNK");
        assert_eq!(raw[4], 1);
        assert_eq!(raw[5], PacketKind::EncryptedFrame as u8);
        let decoded = decode_packet(raw).unwrap();
        assert_eq!(decoded, pkt);

        let oversized = vec![0u8; MAX_OUTER_PAYLOAD_LEN + 1];
        assert!(WirePacket::new(PacketKind::EncryptedFrame, oversized).is_err());
    }

    #[tokio::test]
    async fn async_read_rejects_oversized_before_allocating() {
        let mut raw = Vec::new();
        raw.extend_from_slice(b"MLNK");
        raw.push(1);
        raw.push(PacketKind::EncryptedFrame as u8);
        raw.extend_from_slice(&(70_000u32).to_be_bytes());
        let mut cursor = std::io::Cursor::new(raw);
        let err = read_packet(&mut cursor).await.unwrap_err();
        assert!(err.to_string().contains("PACKET_TOO_LARGE"));
    }

    #[tokio::test]
    async fn async_read_clean_eof() {
        let mut cursor = std::io::Cursor::new(Vec::<u8>::new());
        assert_eq!(read_packet(&mut cursor).await.unwrap(), None);
    }
}
