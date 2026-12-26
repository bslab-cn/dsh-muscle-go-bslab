use std::borrow::Cow;
use std::collections::HashMap;
use std::time::{SystemTime, UNIX_EPOCH};

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use uuid::Uuid;

use crate::error::{DshError, Result};

/// Parses JSON produced by a JavaScript/Node.js peer.
///
/// JavaScript's `JSON.stringify` emits unpaired UTF-16 surrogate escapes (such as
/// `\ud83c` when a multi-byte emoji like `🎄` is sliced mid-pair by `.slice()`).
/// Rust's `serde_json` strictly rejects lone surrogates; when the fast zero-copy
/// parse fails, this helper repairs only truly unpaired `\uD800`–`\uDFFF` escapes
/// inside JSON string literals into `\ufffd` and retries once.
pub fn parse_js_json_slice<T: DeserializeOwned>(
    bytes: &[u8],
) -> std::result::Result<T, serde_json::Error> {
    match serde_json::from_slice(bytes) {
        Ok(value) => Ok(value),
        Err(first_err) => match sanitize_lone_surrogates(bytes) {
            Cow::Owned(sanitized) => serde_json::from_slice(&sanitized),
            Cow::Borrowed(_) => Err(first_err),
        },
    }
}

pub fn parse_js_json_str<T: DeserializeOwned>(
    text: &str,
) -> std::result::Result<T, serde_json::Error> {
    parse_js_json_slice(text.as_bytes())
}

fn parse_hex4(slice: &[u8]) -> Option<u16> {
    if slice.len() != 4 {
        return None;
    }
    let mut val: u16 = 0;
    for &b in slice {
        let digit = match b {
            b'0'..=b'9' => (b - b'0') as u16,
            b'a'..=b'f' => (b - b'a' + 10) as u16,
            b'A'..=b'F' => (b - b'A' + 10) as u16,
            _ => return None,
        };
        val = (val << 4) | digit;
    }
    Some(val)
}

/// Replaces unpaired UTF-16 surrogate escapes (`\uD800`..=`\uDFFF`) inside JSON
/// string literals with `\ufffd`, leaving valid surrogate pairs and escaped
/// backslashes (`\\ud83c`) untouched.
pub fn sanitize_lone_surrogates(bytes: &[u8]) -> Cow<'_, [u8]> {
    let mut out: Option<Vec<u8>> = None;
    let mut in_string = false;
    let mut i = 0;
    while i < bytes.len() {
        let b = bytes[i];
        if !in_string {
            if b == b'"' {
                in_string = true;
            }
            if let Some(buf) = out.as_mut() {
                buf.push(b);
            }
            i += 1;
            continue;
        }
        if b == b'"' {
            in_string = false;
            if let Some(buf) = out.as_mut() {
                buf.push(b);
            }
            i += 1;
            continue;
        }
        if b != b'\\' {
            if let Some(buf) = out.as_mut() {
                buf.push(b);
            }
            i += 1;
            continue;
        }
        // Inside a string literal starting at a backslash escape.
        if i + 6 <= bytes.len() && bytes[i + 1] == b'u' {
            if let Some(code_unit) = parse_hex4(&bytes[i + 2..i + 6]) {
                if (0xD800..=0xDBFF).contains(&code_unit) {
                    // High surrogate: check if immediately followed by a valid low surrogate.
                    let paired = i + 12 <= bytes.len()
                        && bytes[i + 6] == b'\\'
                        && bytes[i + 7] == b'u'
                        && parse_hex4(&bytes[i + 8..i + 12])
                            .is_some_and(|low| (0xDC00..=0xDFFF).contains(&low));
                    if paired {
                        if let Some(buf) = out.as_mut() {
                            buf.extend_from_slice(&bytes[i..i + 12]);
                        }
                        i += 12;
                        continue;
                    }
                    let buf = out.get_or_insert_with(|| {
                        let mut v = Vec::with_capacity(bytes.len());
                        v.extend_from_slice(&bytes[..i]);
                        v
                    });
                    buf.extend_from_slice(b"\\ufffd");
                    i += 6;
                    continue;
                }
                if (0xDC00..=0xDFFF).contains(&code_unit) {
                    // Lone low surrogate without a preceding high surrogate.
                    let buf = out.get_or_insert_with(|| {
                        let mut v = Vec::with_capacity(bytes.len());
                        v.extend_from_slice(&bytes[..i]);
                        v
                    });
                    buf.extend_from_slice(b"\\ufffd");
                    i += 6;
                    continue;
                }
            }
        }
        // Non-surrogate escape (`\\`, `\"`, `\n`, `\u0041`, etc.): consume backslash + next byte
        // so `\\ud83c` is recognized as an escaped backslash followed by literal `ud83c`.
        let step = if i + 1 < bytes.len() { 2 } else { 1 };
        if let Some(buf) = out.as_mut() {
            buf.extend_from_slice(&bytes[i..i + step]);
        }
        i += step;
    }
    match out {
        Some(buf) => Cow::Owned(buf),
        None => Cow::Borrowed(bytes),
    }
}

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
        let msg: Self = parse_js_json_slice(bytes).map_err(|e| DshError::Protocol {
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

    pub fn is_large_messages_enabled(&self) -> bool {
        self.limit == LARGE_SECURE_MESSAGE_BYTES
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

    #[test]
    fn decode_repairs_lone_utf16_surrogate_from_js_slice() {
        // Exact reproduction of JS `.slice()` splitting 🎄 (\uD83C\uDF84) in turnOutline.
        let raw = br#"{"v":1,"id":"m1","type":"event","timestamp":1,"payload":{"event":"harness.remote.frame","data":{"streamId":"s1","hasValue":true,"value":{"type":"snapshot","projections":{"values":{"turnOutline":{"turns":[{"turn":36,"response":"test - \ud83c\u2026"}]}}}}}}}"#;
        let msg = RemoteMessage::decode(raw).expect("lone leading surrogate must be sanitized");
        let resp = msg.payload["data"]["value"]["projections"]["values"]["turnOutline"]["turns"][0]
            ["response"]
            .as_str()
            .unwrap();
        assert_eq!(resp, "test - \u{FFFD}\u{2026}");
    }

    #[test]
    fn sanitize_preserves_valid_pairs_and_escaped_backslashes() {
        // Valid pair 🎄 + lone low surrogate + consecutive high before valid pair 😀 +
        // escaped literal \\ud83c + escaped quote before literal \\ud83c + escaped backslash before real lone surrogate \\\ud83c
        let raw = br#"{"ok":"\ud83c\udf84","low":"\udf84","hi_then_pair":"\ud83c\ud83d\ude00","lit":"\\ud83c","quoted":"\"\\ud83c","bs_then_lone":"\\\ud83c"}"#;
        let parsed: Value = parse_js_json_slice(raw).expect("sanitized JSON should parse");
        assert_eq!(parsed["ok"].as_str().unwrap(), "🎄");
        assert_eq!(parsed["low"].as_str().unwrap(), "\u{FFFD}");
        assert_eq!(parsed["hi_then_pair"].as_str().unwrap(), "\u{FFFD}😀");
        assert_eq!(parsed["lit"].as_str().unwrap(), "\\ud83c");
        assert_eq!(parsed["quoted"].as_str().unwrap(), "\"\\ud83c");
        assert_eq!(parsed["bs_then_lone"].as_str().unwrap(), "\\\u{FFFD}");
    }

    #[test]
    fn parse_js_json_still_rejects_broken_json() {
        let broken = br#"{"v":1,"type":}"#;
        assert!(RemoteMessage::decode(broken).is_err());
    }

    #[test]
    fn large_messages_codec_reassembles_over_4mib_dshf_fragments() {
        let mut enc = SecureMessageCodec::default();
        let mut dec = SecureMessageCodec::default();
        assert!(!enc.is_large_messages_enabled());
        assert!(!dec.is_large_messages_enabled());

        let payload_len = MAX_SECURE_MESSAGE_BYTES + 128 * 1024;
        let payload: Vec<u8> = (0..payload_len).map(|i| (i % 251) as u8).collect();
        assert!(enc.encode(&payload).is_err());

        enc.enable_large_messages();
        dec.enable_large_messages();
        assert!(enc.is_large_messages_enabled());
        assert!(dec.is_large_messages_enabled());

        let frames = enc.encode(&payload).expect("large message should fragment");
        assert!(frames.len() > 2);
        let mut assembled = None;
        for frame in &frames {
            if let Some(done) = dec.decode(frame).expect("fragment should decode") {
                assembled = Some(done);
            }
        }
        assert_eq!(assembled.expect("final fragment should finish"), payload);
    }
}
