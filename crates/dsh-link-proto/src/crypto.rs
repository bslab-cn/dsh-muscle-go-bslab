use std::sync::{Arc, Mutex};

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;
use zeroize::Zeroize;

use crate::error::{LinkError, Result};
use crate::types::TransportMode;

pub const NOISE_IK_PROTOCOL: &str = "Noise_IK_25519_ChaChaPoly_SHA256";
pub const NOISE_N_PROTOCOL: &str = "Noise_N_25519_ChaChaPoly_SHA256";
pub const MAX_NOISE_MESSAGE_BYTES: usize = 65535;
pub const NOISE_TAG_BYTES: usize = 16;
pub const MAX_NOISE_PLAINTEXT_BYTES: usize = MAX_NOISE_MESSAGE_BYTES - NOISE_TAG_BYTES; // 65519

/// 32-byte Curve25519 identity keypair compatible with `dsh-core::crypto::IdentityKeyPair`.
/// Private key bytes are zeroized on drop.
#[derive(Clone)]
pub struct IdentityKeyPair {
    pub private_key: [u8; 32],
    pub public_key: [u8; 32],
}

impl std::fmt::Debug for IdentityKeyPair {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("IdentityKeyPair")
            .field("public_key", &self.public_key_b64())
            .field("fingerprint", &self.fingerprint_formatted())
            .field("private_key", &"[REDACTED]")
            .finish()
    }
}

impl Drop for IdentityKeyPair {
    fn drop(&mut self) {
        self.private_key.zeroize();
    }
}

impl IdentityKeyPair {
    pub fn generate() -> Result<Self> {
        let params: snow::params::NoiseParams = NOISE_IK_PROTOCOL
            .parse()
            .map_err(|e| LinkError::crypto("INVALID_PARAMS", format!("{e}")))?;
        let kp = snow::Builder::new(params)
            .generate_keypair()
            .map_err(|e| LinkError::crypto("KEYGEN_FAILED", format!("{e}")))?;
        let private_key: [u8; 32] = kp
            .private
            .try_into()
            .map_err(|_| LinkError::crypto("INVALID_KEY", "private key length mismatch"))?;
        let public_key: [u8; 32] = kp
            .public
            .try_into()
            .map_err(|_| LinkError::crypto("INVALID_KEY", "public key length mismatch"))?;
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

    /// Raw 12-char uppercase hex fingerprint (`ABCDEF012345`).
    pub fn fingerprint(&self) -> String {
        identity_fingerprint_bytes(&self.public_key)
    }

    /// Grouped display fingerprint (`XXXX XXXX XXXX`).
    pub fn fingerprint_formatted(&self) -> String {
        format_fingerprint(&self.fingerprint())
    }
}

pub fn decode_key32(b64url: &str, label: &str) -> Result<[u8; 32]> {
    let bytes = URL_SAFE_NO_PAD
        .decode(b64url)
        .map_err(|_| LinkError::crypto("INVALID_KEY", format!("{label} is not valid base64url")))?;
    bytes
        .try_into()
        .map_err(|_| LinkError::crypto("INVALID_KEY", format!("{label} must be 32 bytes")))
}

/// First 6 bytes of SHA-256 as 12 upper-case hex chars (`ABCDEF012345`).
pub fn identity_fingerprint_bytes(public_key: &[u8]) -> String {
    let digest = Sha256::digest(public_key);
    digest[..6]
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<String>()
}

/// Computes `XXXX XXXX XXXX` display fingerprint from a base64url identity key.
pub fn format_identity_fingerprint(public_key_b64: &str) -> Result<String> {
    let key = decode_key32(public_key_b64, "identityKey")?;
    Ok(format_fingerprint(&identity_fingerprint_bytes(&key)))
}

pub fn format_fingerprint(raw: &str) -> String {
    raw.as_bytes()
        .chunks(4)
        .map(|c| std::str::from_utf8(c).unwrap_or_default())
        .collect::<Vec<_>>()
        .join(" ")
}

/// Noise IK prologue: `b"MLNK-v1|{mode}|{connection_id}|{host_device_id}|{client_device_id}"`.
pub fn create_mlnk_prologue(
    mode: TransportMode,
    connection_id: &str,
    host_device_id: &str,
    client_device_id: &str,
) -> Result<Vec<u8>> {
    for (name, value) in [
        ("connection_id", connection_id),
        ("host_device_id", host_device_id),
        ("client_device_id", client_device_id),
    ] {
        if value.is_empty() || value.contains('|') || value.contains('\0') {
            return Err(LinkError::crypto(
                "INVALID_PROLOGUE",
                format!("{name} is invalid for MLNK prologue"),
            ));
        }
    }
    Ok(format!(
        "MLNK-v1|{}|{connection_id}|{host_device_id}|{client_device_id}",
        mode.as_str()
    )
    .into_bytes())
}

fn device_auth_prologue(device_id: &str) -> Result<Vec<u8>> {
    if device_id.is_empty() || device_id.contains('|') || device_id.contains('\0') {
        return Err(LinkError::crypto(
            "INVALID_DEVICE_ID",
            "device_id is invalid for MLNK device auth prologue",
        ));
    }
    Ok(format!("MLNK-DEVICE-AUTH-v1|{device_id}").into_bytes())
}

/// Seals a 32-byte random challenge nonce to `recipient_public_key_b64` using
/// one-way `Noise_N_25519_ChaChaPoly_SHA256` bound to `device_id`.
pub fn seal_device_challenge(
    recipient_public_key_b64: &str,
    device_id: &str,
    nonce32: &[u8; 32],
) -> Result<String> {
    let remote_static = decode_key32(recipient_public_key_b64, "device identityKey")?;
    let prologue = device_auth_prologue(device_id)?;
    let params: snow::params::NoiseParams = NOISE_N_PROTOCOL
        .parse()
        .map_err(|e| LinkError::crypto("INVALID_PARAMS", format!("{e}")))?;
    let mut hs = snow::Builder::new(params)
        .remote_public_key(&remote_static)
        .prologue(&prologue)
        .build_initiator()
        .map_err(|e| LinkError::crypto("NOISE_N_INIT_FAILED", format!("{e}")))?;
    let mut out = vec![0u8; 256];
    let len = hs
        .write_message(nonce32, &mut out)
        .map_err(|e| LinkError::crypto("NOISE_N_SEAL_FAILED", format!("{e}")))?;
    Ok(URL_SAFE_NO_PAD.encode(&out[..len]))
}

/// Decrypts a `Noise_N_25519_ChaChaPoly_SHA256` sealed challenge nonce using
/// the local device's Curve25519 identity private key.
pub fn open_device_challenge(
    local_keys: &IdentityKeyPair,
    device_id: &str,
    sealed_b64: &str,
) -> Result<[u8; 32]> {
    let sealed = URL_SAFE_NO_PAD
        .decode(sealed_b64)
        .map_err(|_| LinkError::crypto("INVALID_CHALLENGE", "sealed challenge is not valid base64url"))?;
    if sealed.len() < 32 + NOISE_TAG_BYTES || sealed.len() > 256 {
        return Err(LinkError::crypto(
            "INVALID_CHALLENGE",
            "sealed challenge length out of valid range",
        ));
    }
    let prologue = device_auth_prologue(device_id)?;
    let params: snow::params::NoiseParams = NOISE_N_PROTOCOL
        .parse()
        .map_err(|e| LinkError::crypto("INVALID_PARAMS", format!("{e}")))?;
    let mut hs = snow::Builder::new(params)
        .local_private_key(&local_keys.private_key)
        .prologue(&prologue)
        .build_responder()
        .map_err(|e| LinkError::crypto("NOISE_N_INIT_FAILED", format!("{e}")))?;
    let mut out = vec![0u8; sealed.len()];
    let len = hs
        .read_message(&sealed, &mut out)
        .map_err(|e| LinkError::crypto("NOISE_N_OPEN_FAILED", format!("{e}")))?;
    if len != 32 {
        return Err(LinkError::crypto(
            "INVALID_CHALLENGE",
            "decrypted challenge nonce must be 32 bytes",
        ));
    }
    let mut nonce = [0u8; 32];
    nonce.copy_from_slice(&out[..32]);
    out.zeroize();
    Ok(nonce)
}

/// Computes `base64url(HMAC-SHA256(nonce32, "mlnk-device-verify:{challenge_id}:{device_id}"))`.
pub fn compute_device_challenge_proof(
    nonce32: &[u8; 32],
    challenge_id: &str,
    device_id: &str,
) -> String {
    let msg = format!("mlnk-device-verify:{challenge_id}:{device_id}");
    URL_SAFE_NO_PAD.encode(hmac_sha256(nonce32, msg.as_bytes()))
}

/// Thread-safe Noise IK transport cipher wrapper.
/// Lock is held only across the synchronous ChaCha20-Poly1305 operation (never across `.await`).
#[derive(Clone)]
pub struct NoiseTransport {
    state: Arc<Mutex<snow::TransportState>>,
}

impl std::fmt::Debug for NoiseTransport {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("NoiseTransport").finish_non_exhaustive()
    }
}

impl NoiseTransport {
    fn new(state: snow::TransportState) -> Self {
        Self {
            state: Arc::new(Mutex::new(state)),
        }
    }

    pub fn encrypt(&self, plaintext: &[u8]) -> Result<Vec<u8>> {
        if plaintext.len() > MAX_NOISE_PLAINTEXT_BYTES {
            return Err(LinkError::crypto(
                "NOISE_MESSAGE_TOO_LARGE",
                format!(
                    "plaintext length {} exceeds max {MAX_NOISE_PLAINTEXT_BYTES}",
                    plaintext.len()
                ),
            ));
        }
        let mut out = vec![0u8; plaintext.len() + NOISE_TAG_BYTES];
        let len = {
            let mut state = self
                .state
                .lock()
                .map_err(|_| LinkError::crypto("NOISE_LOCK_POISONED", "transport lock poisoned"))?;
            state
                .write_message(plaintext, &mut out)
                .map_err(|e| LinkError::crypto("NOISE_ENCRYPT_FAILED", format!("{e}")))?
        };
        out.truncate(len);
        Ok(out)
    }

    pub fn decrypt(&self, ciphertext: &[u8]) -> Result<Vec<u8>> {
        if ciphertext.len() < NOISE_TAG_BYTES || ciphertext.len() > MAX_NOISE_MESSAGE_BYTES {
            return Err(LinkError::crypto(
                "NOISE_CIPHERTEXT_INVALID_LEN",
                format!("ciphertext length {} out of valid range", ciphertext.len()),
            ));
        }
        let mut out = vec![0u8; ciphertext.len()];
        let len = {
            let mut state = self
                .state
                .lock()
                .map_err(|_| LinkError::crypto("NOISE_LOCK_POISONED", "transport lock poisoned"))?;
            state
                .read_message(ciphertext, &mut out)
                .map_err(|e| LinkError::crypto("NOISE_DECRYPT_FAILED", format!("{e}")))?
        };
        out.truncate(len);
        Ok(out)
    }
}

pub struct NoiseIkInitiator {
    handshake: Option<snow::HandshakeState>,
    expected_remote_static: [u8; 32],
}

impl NoiseIkInitiator {
    pub fn new(
        local: &IdentityKeyPair,
        remote_public_b64: &str,
        prologue: &[u8],
    ) -> Result<Self> {
        let remote_static = decode_key32(remote_public_b64, "host identityKey")?;
        let params: snow::params::NoiseParams = NOISE_IK_PROTOCOL
            .parse()
            .map_err(|e| LinkError::crypto("INVALID_PARAMS", format!("{e}")))?;
        let hs = snow::Builder::new(params)
            .local_private_key(&local.private_key)
            .remote_public_key(&remote_static)
            .prologue(prologue)
            .build_initiator()
            .map_err(|e| LinkError::crypto("NOISE_INIT_FAILED", format!("{e}")))?;
        Ok(Self {
            handshake: Some(hs),
            expected_remote_static: remote_static,
        })
    }

    pub fn write_handshake_msg1(&mut self, payload: &[u8]) -> Result<Vec<u8>> {
        if payload.len() > 8192 {
            return Err(LinkError::crypto(
                "HANDSHAKE_PAYLOAD_TOO_LARGE",
                "handshake msg1 payload exceeds 8192 bytes",
            ));
        }
        let hs = self
            .handshake
            .as_mut()
            .ok_or_else(|| LinkError::crypto("NOISE_ALREADY_READY", "handshake already finished"))?;
        let mut out = vec![0u8; payload.len() + 256];
        let len = hs
            .write_message(payload, &mut out)
            .map_err(|e| LinkError::crypto("NOISE_HANDSHAKE_WRITE", format!("{e}")))?;
        out.truncate(len);
        Ok(out)
    }

    pub fn read_handshake_msg2(mut self, msg2: &[u8]) -> Result<(NoiseTransport, Vec<u8>)> {
        if msg2.len() > MAX_NOISE_MESSAGE_BYTES {
            return Err(LinkError::crypto(
                "NOISE_MESSAGE_TOO_LARGE",
                "handshake msg2 exceeds maximum Noise message size",
            ));
        }
        let mut hs = self
            .handshake
            .take()
            .ok_or_else(|| LinkError::crypto("NOISE_ALREADY_READY", "handshake already finished"))?;
        let mut payload = vec![0u8; msg2.len()];
        let len = hs
            .read_message(msg2, &mut payload)
            .map_err(|e| LinkError::crypto("NOISE_HANDSHAKE_READ", format!("{e}")))?;
        payload.truncate(len);
        match hs.get_remote_static() {
            Some(remote) if bool::from(remote.ct_eq(&self.expected_remote_static)) => {}
            _ => {
                return Err(LinkError::crypto(
                    "PEER_IDENTITY_MISMATCH",
                    "remote static key mismatch",
                ));
            }
        }
        let transport = hs
            .into_transport_mode()
            .map_err(|e| LinkError::crypto("NOISE_SPLIT_FAILED", format!("{e}")))?;
        Ok((NoiseTransport::new(transport), payload))
    }
}

pub struct NoiseIkResponder {
    handshake: Option<snow::HandshakeState>,
    remote_static_b64: Option<String>,
}

impl NoiseIkResponder {
    pub fn new(local: &IdentityKeyPair, prologue: &[u8]) -> Result<Self> {
        let params: snow::params::NoiseParams = NOISE_IK_PROTOCOL
            .parse()
            .map_err(|e| LinkError::crypto("INVALID_PARAMS", format!("{e}")))?;
        let hs = snow::Builder::new(params)
            .local_private_key(&local.private_key)
            .prologue(prologue)
            .build_responder()
            .map_err(|e| LinkError::crypto("NOISE_INIT_FAILED", format!("{e}")))?;
        Ok(Self {
            handshake: Some(hs),
            remote_static_b64: None,
        })
    }

    /// Reads Noise IK message 1, extracts the initiator's static public key (base64url),
    /// and returns the decrypted optional handshake payload so callers can authorize
    /// the peer BEFORE generating message 2.
    pub fn read_handshake_msg1(&mut self, msg1: &[u8]) -> Result<(String, Vec<u8>)> {
        if msg1.len() > MAX_NOISE_MESSAGE_BYTES {
            return Err(LinkError::crypto(
                "NOISE_MESSAGE_TOO_LARGE",
                "handshake msg1 exceeds maximum Noise message size",
            ));
        }
        let hs = self
            .handshake
            .as_mut()
            .ok_or_else(|| LinkError::crypto("NOISE_ALREADY_READY", "handshake already finished"))?;
        let mut payload = vec![0u8; msg1.len()];
        let len = hs
            .read_message(msg1, &mut payload)
            .map_err(|e| LinkError::crypto("NOISE_HANDSHAKE_READ", format!("{e}")))?;
        payload.truncate(len);

        let remote = hs
            .get_remote_static()
            .ok_or_else(|| LinkError::crypto("MISSING_REMOTE_STATIC", "initiator static key missing"))?;
        if remote.len() != 32 {
            return Err(LinkError::crypto(
                "INVALID_KEY",
                "initiator static key must be 32 bytes",
            ));
        }
        let remote_b64 = URL_SAFE_NO_PAD.encode(remote);
        self.remote_static_b64 = Some(remote_b64.clone());
        Ok((remote_b64, payload))
    }

    pub fn remote_static_public_key_b64(&self) -> Option<&str> {
        self.remote_static_b64.as_deref()
    }

    /// Generates Noise IK message 2 and transitions to transport mode.
    /// Must only be called after peer authorization succeeds.
    pub fn write_handshake_msg2(mut self, payload: &[u8]) -> Result<(Vec<u8>, NoiseTransport)> {
        if self.remote_static_b64.is_none() {
            return Err(LinkError::crypto(
                "HANDSHAKE_STATE_INVALID",
                "must read handshake msg1 before writing msg2",
            ));
        }
        let mut hs = self
            .handshake
            .take()
            .ok_or_else(|| LinkError::crypto("NOISE_ALREADY_READY", "handshake already finished"))?;
        let mut out = vec![0u8; payload.len() + 256];
        let len = hs
            .write_message(payload, &mut out)
            .map_err(|e| LinkError::crypto("NOISE_HANDSHAKE_WRITE", format!("{e}")))?;
        out.truncate(len);
        let transport = hs
            .into_transport_mode()
            .map_err(|e| LinkError::crypto("NOISE_SPLIT_FAILED", format!("{e}")))?;
        Ok((out, NoiseTransport::new(transport)))
    }
}

pub fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && bool::from(a.ct_eq(b))
}

pub fn sha256_hex(data: &[u8]) -> String {
    let digest = Sha256::digest(data);
    hex_encode(&digest)
}

pub fn hex_encode(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

/// RFC 2104 HMAC-SHA256 implemented purely over `sha2::Sha256`.
pub fn hmac_sha256(key: &[u8], message: &[u8]) -> [u8; 32] {
    const BLOCK_SIZE: usize = 64;
    let mut k_pad = [0u8; BLOCK_SIZE];
    if key.len() > BLOCK_SIZE {
        let hashed = Sha256::digest(key);
        k_pad[..32].copy_from_slice(&hashed);
    } else {
        k_pad[..key.len()].copy_from_slice(key);
    }

    let mut inner = Sha256::new();
    let mut ipad = [0x36u8; BLOCK_SIZE];
    for i in 0..BLOCK_SIZE {
        ipad[i] ^= k_pad[i];
    }
    inner.update(ipad);
    inner.update(message);
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    let mut opad = [0x5cu8; BLOCK_SIZE];
    for i in 0..BLOCK_SIZE {
        opad[i] ^= k_pad[i];
    }
    outer.update(opad);
    outer.update(inner_hash);
    let result = outer.finalize();
    k_pad.zeroize();
    let mut out = [0u8; 32];
    out.copy_from_slice(&result);
    out
}

/// RFC 2898 / RFC 6070 PBKDF2-HMAC-SHA256 producing a 32-byte derived key.
pub fn pbkdf2_hmac_sha256(password: &[u8], salt: &[u8], iterations: u32) -> [u8; 32] {
    assert!(iterations > 0, "PBKDF2 iterations must be >= 1");
    let mut salt_block = Vec::with_capacity(salt.len() + 4);
    salt_block.extend_from_slice(salt);
    salt_block.extend_from_slice(&1u32.to_be_bytes());

    let mut u = hmac_sha256(password, &salt_block);
    let mut t = u;
    for _ in 1..iterations {
        u = hmac_sha256(password, &u);
        for i in 0..32 {
            t[i] ^= u[i];
        }
    }
    u.zeroize();
    t
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn noise_ik_roundtrip_and_tamper_rejection() {
        let client_kp = IdentityKeyPair::generate().unwrap();
        let host_kp = IdentityKeyPair::generate().unwrap();
        let prologue =
            create_mlnk_prologue(TransportMode::Direct, "conn-1", "host-1", "client-1").unwrap();

        let mut initiator =
            NoiseIkInitiator::new(&client_kp, &host_kp.public_key_b64(), &prologue).unwrap();
        let mut responder = NoiseIkResponder::new(&host_kp, &prologue).unwrap();

        let msg1 = initiator.write_handshake_msg1(b"{\"pairingToken\":\"t1\"}").unwrap();
        let (peer_pub, payload) = responder.read_handshake_msg1(&msg1).unwrap();
        assert_eq!(peer_pub, client_kp.public_key_b64());
        assert_eq!(responder.remote_static_public_key_b64(), Some(peer_pub.as_str()));
        assert_eq!(payload, b"{\"pairingToken\":\"t1\"}");

        let (msg2, resp_t) = responder.write_handshake_msg2(b"{\"ok\":true}").unwrap();
        let (init_t, msg2_payload) = initiator.read_handshake_msg2(&msg2).unwrap();
        assert_eq!(msg2_payload, b"{\"ok\":true}");

        let ct = init_t.encrypt(b"hello mlnk").unwrap();
        assert_eq!(resp_t.decrypt(&ct).unwrap(), b"hello mlnk");

        let mut bad = ct.clone();
        bad[0] ^= 0x5a;
        assert!(resp_t.decrypt(&bad).is_err());

        let ct2 = resp_t.encrypt(b"reply from host").unwrap();
        assert_eq!(init_t.decrypt(&ct2).unwrap(), b"reply from host");
    }

    #[test]
    fn fingerprint_format_matches_dsh_core() {
        let kp = IdentityKeyPair::generate().unwrap();
        let fp = format_identity_fingerprint(&kp.public_key_b64()).unwrap();
        assert_eq!(fp.len(), 14);
        assert_eq!(fp.as_bytes()[4], b' ');
        assert_eq!(fp.as_bytes()[9], b' ');
        assert_eq!(fp, kp.fingerprint_formatted());
    }

    #[test]
    fn prologue_rejects_delimiters() {
        assert!(create_mlnk_prologue(TransportMode::Relay, "a|b", "h", "c").is_err());
        assert!(create_mlnk_prologue(TransportMode::Relay, "", "h", "c").is_err());
        assert!(create_mlnk_prologue(TransportMode::Direct, "c1", "h\0x", "c").is_err());
    }

    #[test]
    fn rfc4231_hmac_sha256_vector() {
        let mac = hmac_sha256(&[0x0bu8; 20], b"Hi There");
        assert_eq!(
            hex_encode(&mac),
            "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7"
        );
    }

    #[test]
    fn pbkdf2_sha256_vector() {
        // RFC 7914 / standard PBKDF2-HMAC-SHA256 test vector: ("password", "salt", 1)
        let dk = pbkdf2_hmac_sha256(b"password", b"salt", 1);
        assert_eq!(
            hex_encode(&dk),
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b"
        );
        let dk2 = pbkdf2_hmac_sha256(b"password", b"salt", 2);
        assert_eq!(
            hex_encode(&dk2),
            "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43"
        );
    }

    #[test]
    fn noise_n_device_challenge_roundtrip_and_rejections() {
        let device_kp = IdentityKeyPair::generate().unwrap();
        let wrong_kp = IdentityKeyPair::generate().unwrap();
        let nonce: [u8; 32] = [0x42; 32];

        let sealed =
            seal_device_challenge(&device_kp.public_key_b64(), "phone-1", &nonce).unwrap();
        let opened = open_device_challenge(&device_kp, "phone-1", &sealed).unwrap();
        assert_eq!(opened, nonce);

        // Wrong private key must fail decryption.
        assert!(open_device_challenge(&wrong_kp, "phone-1", &sealed).is_err());

        // Mismatched device_id (prologue binding) must fail decryption.
        assert!(open_device_challenge(&device_kp, "phone-2", &sealed).is_err());

        // Tampered ciphertext must fail decryption.
        let mut raw = URL_SAFE_NO_PAD.decode(&sealed).unwrap();
        raw[0] ^= 0x01;
        let tampered = URL_SAFE_NO_PAD.encode(&raw);
        assert!(open_device_challenge(&device_kp, "phone-1", &tampered).is_err());

        // Proof changes with challenge_id and device_id.
        let p1 = compute_device_challenge_proof(&opened, "chl-1", "phone-1");
        let p2 = compute_device_challenge_proof(&opened, "chl-2", "phone-1");
        let p3 = compute_device_challenge_proof(&opened, "chl-1", "phone-2");
        assert_ne!(p1, p2);
        assert_ne!(p1, p3);
        assert_eq!(p1, compute_device_challenge_proof(&nonce, "chl-1", "phone-1"));

        // Invalid device_id rejected.
        assert!(seal_device_challenge(&device_kp.public_key_b64(), "a|b", &nonce).is_err());
        assert!(open_device_challenge(&device_kp, "", &sealed).is_err());
    }
}
