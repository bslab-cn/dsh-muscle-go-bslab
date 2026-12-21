use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use sha2::{Digest, Sha256};

use crate::error::{DshError, Result};

pub const NOISE_IK_PROTOCOL: &str = "Noise_IK_25519_ChaChaPoly_SHA256";
pub const MAX_NOISE_MESSAGE_BYTES: usize = 65535;
pub const NOISE_TAG_BYTES: usize = 16;

#[derive(Debug, Clone)]
pub struct IdentityKeyPair {
    pub private_key: [u8; 32],
    pub public_key: [u8; 32],
}

impl IdentityKeyPair {
    pub fn generate() -> Result<Self> {
        let params: snow::params::NoiseParams = NOISE_IK_PROTOCOL
            .parse()
            .map_err(|e| DshError::Crypto {
                code: "INVALID_PARAMS".into(),
                message: format!("{e}"),
            })?;
        let kp = snow::Builder::new(params)
            .generate_keypair()
            .map_err(|e| DshError::Crypto {
                code: "KEYGEN_FAILED".into(),
                message: format!("{e}"),
            })?;
        let private_key: [u8; 32] = kp.private.try_into().map_err(|_| DshError::Crypto {
            code: "INVALID_KEY".into(),
            message: "private key length mismatch".into(),
        })?;
        let public_key: [u8; 32] = kp.public.try_into().map_err(|_| DshError::Crypto {
            code: "INVALID_KEY".into(),
            message: "public key length mismatch".into(),
        })?;
        Ok(Self {
            private_key,
            public_key,
        })
    }

    pub fn from_base64url(private_b64: &str, public_b64: &str) -> Result<Self> {
        let private_key = decode_key32(private_b64, "local private key")?;
        let public_key = decode_key32(public_b64, "local public key")?;
        Ok(Self {
            private_key,
            public_key,
        })
    }

    pub fn public_key_b64(&self) -> String {
        URL_SAFE_NO_PAD.encode(self.public_key)
    }

    pub fn private_key_b64(&self) -> String {
        URL_SAFE_NO_PAD.encode(self.private_key)
    }

    pub fn fingerprint(&self) -> String {
        identity_fingerprint_bytes(&self.public_key)
    }
}

pub fn decode_key32(b64url: &str, label: &str) -> Result<[u8; 32]> {
    let bytes = URL_SAFE_NO_PAD
        .decode(b64url)
        .map_err(|_| DshError::Crypto {
            code: "INVALID_KEY".into(),
            message: format!("{label} is not valid base64url"),
        })?;
    bytes.try_into().map_err(|_| DshError::Crypto {
        code: "INVALID_KEY".into(),
        message: format!("{label} must be 32 bytes"),
    })
}

/// First 6 bytes of SHA-256 as 12 upper-case hex chars (`ABCDEF012345`).
pub fn identity_fingerprint_bytes(public_key: &[u8]) -> String {
    let digest = Sha256::digest(public_key);
    digest[..6]
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<String>()
}

/// Computes `ABCD EF01 2345` display fingerprint from a base64url identity key.
pub fn format_identity_fingerprint(public_key_b64: &str) -> Result<String> {
    let key = decode_key32(public_key_b64, "identityKey")?;
    let raw = identity_fingerprint_bytes(&key);
    Ok(format_fingerprint(&raw))
}

pub fn format_fingerprint(raw: &str) -> String {
    raw.as_bytes()
        .chunks(4)
        .map(|c| std::str::from_utf8(c).unwrap_or_default())
        .collect::<Vec<_>>()
        .join(" ")
}

/// UTF-8 `DSH-REMOTE\0v=1\0connection=<id>\0host=<id>\0client=<id>`
pub fn create_noise_prologue(
    connection_id: &str,
    host_device_id: &str,
    client_device_id: &str,
) -> Result<Vec<u8>> {
    for (name, value) in [
        ("connectionId", connection_id),
        ("hostDeviceId", host_device_id),
        ("clientDeviceId", client_device_id),
    ] {
        if value.is_empty() || value.contains('\0') {
            return Err(DshError::Crypto {
                code: "INVALID_PROLOGUE".into(),
                message: format!("{name} is invalid for Noise prologue"),
            });
        }
    }
    Ok(format!(
        "DSH-REMOTE\0v=1\0connection={connection_id}\0host={host_device_id}\0client={client_device_id}"
    )
    .into_bytes())
}

pub struct NoiseIkClient {
    handshake: Option<snow::HandshakeState>,
    transport: Option<snow::TransportState>,
    send_nonce: u64,
    recv_nonce: u64,
    expected_remote_static: [u8; 32],
}

impl NoiseIkClient {
    pub fn new(
        local: &IdentityKeyPair,
        remote_public_b64: &str,
        prologue: &[u8],
    ) -> Result<Self> {
        let remote_static = decode_key32(remote_public_b64, "host identityKey")?;
        let params: snow::params::NoiseParams = NOISE_IK_PROTOCOL
            .parse()
            .map_err(|e| DshError::Crypto {
                code: "INVALID_PARAMS".into(),
                message: format!("{e}"),
            })?;
        let hs = snow::Builder::new(params)
            .local_private_key(&local.private_key)
            .remote_public_key(&remote_static)
            .prologue(prologue)
            .build_initiator()
            .map_err(|e| DshError::Crypto {
                code: "NOISE_INIT_FAILED".into(),
                message: format!("{e}"),
            })?;
        Ok(Self {
            handshake: Some(hs),
            transport: None,
            send_nonce: 0,
            recv_nonce: 0,
            expected_remote_static: remote_static,
        })
    }

    pub fn write_handshake_msg1(&mut self) -> Result<Vec<u8>> {
        let hs = self.handshake.as_mut().ok_or_else(|| DshError::Crypto {
            code: "NOISE_ALREADY_READY".into(),
            message: "handshake already completed".into(),
        })?;
        let mut out = vec![0u8; 1024];
        let len = hs.write_message(&[], &mut out).map_err(|e| DshError::Crypto {
            code: "NOISE_HANDSHAKE_WRITE".into(),
            message: format!("{e}"),
        })?;
        out.truncate(len);
        Ok(out)
    }

    pub fn read_handshake_msg2(&mut self, msg2: &[u8]) -> Result<()> {
        let mut hs = self.handshake.take().ok_or_else(|| DshError::Crypto {
            code: "NOISE_ALREADY_READY".into(),
            message: "handshake already completed".into(),
        })?;
        let mut payload = vec![0u8; msg2.len()];
        hs.read_message(msg2, &mut payload).map_err(|e| DshError::Crypto {
            code: "NOISE_HANDSHAKE_READ".into(),
            message: format!("{e}"),
        })?;
        if let Some(remote) = hs.get_remote_static() {
            if remote != self.expected_remote_static {
                return Err(DshError::Crypto {
                    code: "PEER_IDENTITY_MISMATCH".into(),
                    message: "remote static key mismatch".into(),
                });
            }
        }
        let transport = hs.into_transport_mode().map_err(|e| DshError::Crypto {
            code: "NOISE_SPLIT_FAILED".into(),
            message: format!("{e}"),
        })?;
        self.transport = Some(transport);
        Ok(())
    }

    pub fn is_ready(&self) -> bool {
        self.transport.is_some()
    }

    pub fn send_nonce(&self) -> u64 {
        self.send_nonce
    }

    pub fn recv_nonce(&self) -> u64 {
        self.recv_nonce
    }

    pub fn encrypt(&mut self, plaintext: &[u8]) -> Result<(Vec<u8>, u64)> {
        let transport = self.transport.as_mut().ok_or_else(|| DshError::Crypto {
            code: "NOISE_NOT_READY".into(),
            message: "Noise transport not ready".into(),
        })?;
        if plaintext.len() + NOISE_TAG_BYTES > MAX_NOISE_MESSAGE_BYTES {
            return Err(DshError::Crypto {
                code: "NOISE_MESSAGE_TOO_LARGE".into(),
                message: "plaintext exceeds Noise 65535-byte limit".into(),
            });
        }
        let mut out = vec![0u8; plaintext.len() + NOISE_TAG_BYTES];
        let len = transport
            .write_message(plaintext, &mut out)
            .map_err(|e| DshError::Crypto {
                code: "NOISE_ENCRYPT_FAILED".into(),
                message: format!("{e}"),
            })?;
        out.truncate(len);
        let counter = self.send_nonce;
        self.send_nonce += 1;
        Ok((out, counter))
    }

    pub fn decrypt(&mut self, ciphertext: &[u8], counter: Option<u64>) -> Result<Vec<u8>> {
        let transport = self.transport.as_mut().ok_or_else(|| DshError::Crypto {
            code: "NOISE_NOT_READY".into(),
            message: "Noise transport not ready".into(),
        })?;
        if let Some(c) = counter {
            if c != self.recv_nonce {
                return Err(DshError::Protocol {
                    code: "COUNTER_MISMATCH".into(),
                    message: format!("expected counter {}, got {c}", self.recv_nonce),
                });
            }
        }
        let mut out = vec![0u8; ciphertext.len()];
        let len = transport
            .read_message(ciphertext, &mut out)
            .map_err(|e| DshError::Crypto {
                code: "NOISE_DECRYPT_FAILED".into(),
                message: format!("{e}"),
            })?;
        out.truncate(len);
        self.recv_nonce += 1;
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn noise_ik_roundtrip_with_prologue() {
        let client_kp = IdentityKeyPair::generate().unwrap();
        let host_kp = IdentityKeyPair::generate().unwrap();
        let prologue = create_noise_prologue("conn-1", "host-1", "client-1").unwrap();

        let mut client =
            NoiseIkClient::new(&client_kp, &host_kp.public_key_b64(), &prologue).unwrap();

        let params: snow::params::NoiseParams = NOISE_IK_PROTOCOL.parse().unwrap();
        let mut responder = snow::Builder::new(params)
            .local_private_key(&host_kp.private_key)
            .prologue(&prologue)
            .build_responder()
            .unwrap();

        let msg1 = client.write_handshake_msg1().unwrap();
        let mut buf = vec![0u8; 1024];
        responder.read_message(&msg1, &mut buf).unwrap();
        let len2 = responder.write_message(&[], &mut buf).unwrap();
        let msg2 = &buf[..len2];
        let mut resp_transport = responder.into_transport_mode().unwrap();

        client.read_handshake_msg2(msg2).unwrap();
        assert!(client.is_ready());

        // Client -> Host
        let (ct, counter) = client.encrypt(b"hello dsh-pocket").unwrap();
        assert_eq!(counter, 0);
        let mut pt = vec![0u8; 1024];
        let pt_len = resp_transport.read_message(&ct, &mut pt).unwrap();
        assert_eq!(&pt[..pt_len], b"hello dsh-pocket");

        // Host -> Client
        let ct_len = resp_transport.write_message(b"pong from host", &mut pt).unwrap();
        let decrypted = client.decrypt(&pt[..ct_len], Some(0)).unwrap();
        assert_eq!(decrypted, b"pong from host");
    }

    #[test]
    fn fingerprint_format_is_grouped_hex() {
        let kp = IdentityKeyPair::generate().unwrap();
        let formatted = format_identity_fingerprint(&kp.public_key_b64()).unwrap();
        assert_eq!(formatted.len(), 14); // "XXXX XXXX XXXX"
        assert_eq!(formatted.chars().nth(4), Some(' '));
        assert_eq!(formatted.chars().nth(9), Some(' '));
    }
}
