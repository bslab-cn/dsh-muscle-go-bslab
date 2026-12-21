use std::collections::HashMap;
use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use serde_json::Value;
use uuid::Uuid;

use crate::error::{DshError, Result};

pub const PROTOCOL_VERSION: u8 = 1;
pub const SECURE_FRAGMENT_CHUNK_BYTES: usize = 48 * 1024;
pub const MAX_SECURE_MESSAGE_BYTES: usize = 4 * 1024 * 1024;
pub const LARGE_SECURE_MESSAGE_BYTES: usize = 16 * 1024 * 1024;
const MAX_ASSEMBLY_BYTES: usize = 32 * 1024 * 1024;
const FRAGMENT_HEADER_BYTES: usize = 17;
const FRAGMENT_VERSION: u8 = 1;
const MAX_IN_FLIGHT_MESSAGES: usize = 8;
const FRAGMENT_MAGIC: [u8; 4] = [0x44, 0x53, 0x48, 0x46]; // "DSHF"

pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(1)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemoteMessage {
    pub v: u8,
    pub id: String,
    #[serde(rename = "type")]
    pub msg_type: String,
    pub timestamp: u64,
    pub payload: Value,
}

impl RemoteMessage {
    pub fn rpc_request(method: &str, params: Value) -> Self {
        Self {
            v: PROTOCOL_VERSION,
            id: Uuid::now_v7().to_string(),
            msg_type: "rpc.request".into(),
            timestamp: now_ms(),
            payload: serde_json::json!({
                "method": method,
                "params": params,
            }),
        }
    }

    pub fn encode(&self) -> Result<Vec<u8>> {
        serde_json::to_vec(self).map_err(|e| DshError::Protocol {
            code: "ENCODE_FAILED".into(),
            message: format!("{e}"),
        })
    }

    pub fn decode(bytes: &[u8]) -> Result<Self> {
        let msg: Self = serde_json::from_slice(bytes).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("invalid remote message JSON: {e}"),
        })?;
        if msg.v != PROTOCOL_VERSION {
            return Err(DshError::Protocol {
                code: "UNSUPPORTED_VERSION".into(),
                message: format!("unsupported remote message version {}", msg.v),
            });
        }
        Ok(msg)
    }
}

struct Assembly {
    total: u16,
    total_bytes: usize,
    buf: Vec<u8>,
}

/// DSHF fragment encoder/decoder matching `ds-harness-remote` protocol v1.
pub struct SecureMessageCodec {
    next_message_id: u32,
    limit: usize,
    assemblies: HashMap<u32, Assembly>,
}

impl Default for SecureMessageCodec {
    fn default() -> Self {
        Self {
            next_message_id: 1,
            limit: MAX_SECURE_MESSAGE_BYTES,
            assemblies: HashMap::new(),
        }
    }
}

impl SecureMessageCodec {
    pub fn enable_large_messages(&mut self) {
        self.limit = LARGE_SECURE_MESSAGE_BYTES;
    }

    pub fn encode(&mut self, message: &[u8]) -> Result<Vec<Vec<u8>>> {
        if message.len() > self.limit {
            return Err(DshError::Protocol {
                code: "FRAME_TOO_LARGE".into(),
                message: "secure message exceeds limit".into(),
            });
        }
        if message.len() <= SECURE_FRAGMENT_CHUNK_BYTES {
            return Ok(vec![message.to_vec()]);
        }
        let message_id = self.next_message_id;
        self.next_message_id = if message_id == u32::MAX {
            1
        } else {
            message_id + 1
        };
        let total = message.len().div_ceil(SECURE_FRAGMENT_CHUNK_BYTES) as u16;
        let mut frames = Vec::with_capacity(total as usize);
        for index in 0..total {
            let start = index as usize * SECURE_FRAGMENT_CHUNK_BYTES;
            let end = (start + SECURE_FRAGMENT_CHUNK_BYTES).min(message.len());
            let mut frame = Vec::with_capacity(FRAGMENT_HEADER_BYTES + (end - start));
            frame.extend_from_slice(&FRAGMENT_MAGIC);
            frame.push(FRAGMENT_VERSION);
            frame.extend_from_slice(&message_id.to_be_bytes());
            frame.extend_from_slice(&index.to_be_bytes());
            frame.extend_from_slice(&total.to_be_bytes());
            frame.extend_from_slice(&(message.len() as u32).to_be_bytes());
            frame.extend_from_slice(&message[start..end]);
            frames.push(frame);
        }
        Ok(frames)
    }

    pub fn decode(&mut self, frame: &[u8]) -> Result<Option<Vec<u8>>> {
        if frame.len() < 4 || frame[..4] != FRAGMENT_MAGIC {
            if frame.len() > self.limit {
                return Err(DshError::Protocol {
                    code: "FRAME_TOO_LARGE".into(),
                    message: "secure message exceeds limit".into(),
                });
            }
            return Ok(Some(frame.to_vec()));
        }
        if frame.len() < FRAGMENT_HEADER_BYTES || frame[4] != FRAGMENT_VERSION {
            return Err(DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "invalid DSHF fragment header".into(),
            });
        }
        let message_id = u32::from_be_bytes(frame[5..9].try_into().unwrap());
        let index = u16::from_be_bytes(frame[9..11].try_into().unwrap());
        let total = u16::from_be_bytes(frame[11..13].try_into().unwrap());
        let total_bytes = u32::from_be_bytes(frame[13..17].try_into().unwrap()) as usize;
        if message_id == 0
            || total < 2
            || index >= total
            || total_bytes <= SECURE_FRAGMENT_CHUNK_BYTES
            || total_bytes > self.limit
            || total as usize != total_bytes.div_ceil(SECURE_FRAGMENT_CHUNK_BYTES)
        {
            return Err(DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "invalid DSHF fragment metadata".into(),
            });
        }
        let remaining = total_bytes - (index as usize) * SECURE_FRAGMENT_CHUNK_BYTES;
        let expected = remaining.min(SECURE_FRAGMENT_CHUNK_BYTES);
        let chunk = &frame[FRAGMENT_HEADER_BYTES..];
        if chunk.len() != expected {
            return Err(DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "invalid DSHF fragment length".into(),
            });
        }

        if !self.assemblies.contains_key(&message_id) {
            let reserved: usize = self
                .assemblies
                .values()
                .map(|a| a.total_bytes)
                .sum::<usize>()
                + total_bytes;
            if index != 0
                || self.assemblies.len() >= MAX_IN_FLIGHT_MESSAGES
                || reserved > MAX_ASSEMBLY_BYTES
            {
                return Err(DshError::Protocol {
                    code: "INVALID_MESSAGE".into(),
                    message: "invalid DSHF fragment sequence".into(),
                });
            }
            self.assemblies.insert(
                message_id,
                Assembly {
                    total,
                    total_bytes,
                    buf: Vec::with_capacity(total_bytes),
                },
            );
        }

        let assembly = self.assemblies.get_mut(&message_id).unwrap();
        let chunks_so_far = if assembly.buf.is_empty() {
            0
        } else {
            assembly.buf.len().div_ceil(SECURE_FRAGMENT_CHUNK_BYTES)
        };
        if assembly.total != total
            || assembly.total_bytes != total_bytes
            || index as usize != chunks_so_far
        {
            self.assemblies.remove(&message_id);
            return Err(DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "out-of-order DSHF fragment".into(),
            });
        }
        assembly.buf.extend_from_slice(chunk);
        if index + 1 < total {
            return Ok(None);
        }
        let done = self.assemblies.remove(&message_id).unwrap();
        if done.buf.len() != done.total_bytes {
            return Err(DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "reassembled DSHF length mismatch".into(),
            });
        }
        Ok(Some(done.buf))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn small_message_passes_through_unfragmented() {
        let mut enc = SecureMessageCodec::default();
        let mut dec = SecureMessageCodec::default();
        let payload = b"hello world";
        let frames = enc.encode(payload).unwrap();
        assert_eq!(frames.len(), 1);
        assert_eq!(dec.decode(&frames[0]).unwrap().unwrap(), payload);
    }

    #[test]
    fn large_message_fragments_and_reassembles() {
        let mut enc = SecureMessageCodec::default();
        let mut dec = SecureMessageCodec::default();
        let payload: Vec<u8> = (0..(SECURE_FRAGMENT_CHUNK_BYTES * 2 + 1234))
            .map(|i| (i % 251) as u8)
            .collect();
        let frames = enc.encode(&payload).unwrap();
        assert_eq!(frames.len(), 3);
        assert!(dec.decode(&frames[0]).unwrap().is_none());
        assert!(dec.decode(&frames[1]).unwrap().is_none());
        let out = dec.decode(&frames[2]).unwrap().unwrap();
        assert_eq!(out, payload);
    }
}
