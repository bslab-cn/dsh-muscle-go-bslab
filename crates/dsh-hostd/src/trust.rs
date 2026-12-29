use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use dsh_link_proto::{
    DirectEndpoint, HandshakeInitMeta, HandshakeInitSecret, IdentityKeyPair, PairingTicket,
    constant_time_eq, format_identity_fingerprint, sha256_hex,
};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use uuid::Uuid;

pub const PAIRING_TOKEN_TTL_MS: u64 = 10 * 60 * 1000; // 10 minutes
pub const MAX_ACTIVE_PAIRING_TOKENS: usize = 8;

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

fn random_token(bytes_len: usize) -> String {
    let mut buf = vec![0u8; bytes_len];
    rand::rng().fill_bytes(&mut buf);
    URL_SAFE_NO_PAD.encode(buf)
}

fn write_atomic_0600(path: &Path, data: &[u8]) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let tmp = path.with_extension(format!("tmp.{}", Uuid::new_v4().simple()));
    {
        let mut f = File::create(&tmp)?;
        #[cfg(unix)]
        file_set_mode_0600(&f)?;
        f.write_all(data)?;
        f.sync_all()?;
    }
    fs::rename(&tmp, path)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o600))?;
    }
    Ok(())
}

#[cfg(unix)]
fn file_set_mode_0600(file: &File) -> std::io::Result<()> {
    use std::os::unix::fs::PermissionsExt;
    file.set_permissions(fs::Permissions::from_mode(0o600))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PersistedIdentity {
    device_id: String,
    private_key_b64: String,
    public_key_b64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrustedPeer {
    pub device_id: String,
    pub public_key_b64: String,
    pub fingerprint: String,
    pub name: Option<String>,
    pub platform: Option<String>,
    pub client_version: Option<String>,
    pub trusted_at: u64,
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct PersistedPeers {
    peers: HashMap<String, TrustedPeer>,
}

struct PendingPairingToken {
    token_hash: String,
    expires_at: u64,
}

pub struct TrustStore {
    device_id: String,
    identity: IdentityKeyPair,
    peers_path: PathBuf,
    peers: Mutex<PersistedPeers>,
    pairing_tokens: Mutex<Vec<PendingPairingToken>>,
}

impl TrustStore {
    pub fn open(data_dir: &Path, preferred_device_id: Option<&str>) -> anyhow::Result<Self> {
        fs::create_dir_all(data_dir)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(data_dir, fs::Permissions::from_mode(0o700))?;
        }
        let identity_path = data_dir.join("host-identity.json");
        let (device_id, identity) = if identity_path.exists() {
            let bytes = fs::read(&identity_path)?;
            let persisted: PersistedIdentity = serde_json::from_slice(&bytes)?;
            let kp = IdentityKeyPair::from_base64url(
                &persisted.private_key_b64,
                &persisted.public_key_b64,
            )?;
            let id = preferred_device_id
                .filter(|s| !s.is_empty())
                .map(ToString::to_string)
                .unwrap_or(persisted.device_id);
            (id, kp)
        } else {
            let kp = IdentityKeyPair::generate()?;
            let id = preferred_device_id
                .filter(|s| !s.is_empty())
                .map(ToString::to_string)
                .unwrap_or_else(|| format!("host_{}", Uuid::new_v4().simple()));
            let persisted = PersistedIdentity {
                device_id: id.clone(),
                private_key_b64: kp.private_key_b64(),
                public_key_b64: kp.public_key_b64(),
            };
            write_atomic_0600(&identity_path, &serde_json::to_vec_pretty(&persisted)?)?;
            (id, kp)
        };

        let peers_path = data_dir.join("trusted_peers.json");
        let peers: PersistedPeers = if peers_path.exists() {
            let bytes = fs::read(&peers_path)?;
            serde_json::from_slice(&bytes)?
        } else {
            PersistedPeers::default()
        };

        Ok(Self {
            device_id,
            identity,
            peers_path,
            peers: Mutex::new(peers),
            pairing_tokens: Mutex::new(Vec::new()),
        })
    }

    pub fn device_id(&self) -> &str {
        &self.device_id
    }

    pub fn identity(&self) -> &IdentityKeyPair {
        &self.identity
    }

    pub fn public_key_b64(&self) -> String {
        self.identity.public_key_b64()
    }

    pub fn fingerprint(&self) -> String {
        self.identity.fingerprint_formatted()
    }

    pub fn create_pairing_ticket(
        &self,
        relay_url: Option<String>,
        direct_endpoints: &[DirectEndpoint],
        host_name: &str,
    ) -> PairingTicket {
        let raw_token = format!("pair_{}", random_token(24));
        let token_hash = sha256_hex(raw_token.as_bytes());
        let now = now_ms();
        {
            let mut tokens = self.pairing_tokens.lock().unwrap();
            tokens.retain(|t| t.expires_at > now);
            while tokens.len() >= MAX_ACTIVE_PAIRING_TOKENS {
                tokens.remove(0);
            }
            tokens.push(PendingPairingToken {
                token_hash,
                expires_at: now.saturating_add(PAIRING_TOKEN_TTL_MS),
            });
        }
        let mut ticket = PairingTicket::new(self.device_id.clone(), self.fingerprint());
        ticket.server = relay_url;
        ticket.direct = direct_endpoints.iter().map(|e| e.addr.clone()).collect();
        ticket.token = Some(raw_token);
        ticket.name = Some(host_name.to_string());
        ticket
    }

    /// Authorizes a client during Noise IK HandshakeInit BEFORE generating msg2.
    /// If the client presents a valid unconsumed one-time pairing token (and `allow_pairing` is true),
    /// its static public key is atomically pinned to `trusted_peers.json` and the token is consumed.
    pub fn authorize_peer(
        &self,
        meta: &HandshakeInitMeta,
        remote_static_b64: &str,
        secret: &HandshakeInitSecret,
    ) -> std::result::Result<(), (String, String)> {
        self.authorize_peer_ext(meta, remote_static_b64, secret, true)
    }

    /// Extended peer authorization supporting zero-pairing enforcement on public direct connections.
    pub fn authorize_peer_ext(
        &self,
        meta: &HandshakeInitMeta,
        remote_static_b64: &str,
        secret: &HandshakeInitSecret,
        allow_pairing: bool,
    ) -> std::result::Result<(), (String, String)> {
        if meta.host_device_id != self.device_id {
            return Err((
                "HOST_ID_MISMATCH".into(),
                "handshake targeted a different host device id".into(),
            ));
        }

        // Hold `peers` across check -> consume token -> pin so concurrent Happy Eyeballs
        // dials with the same one-time pairing token cannot race (strict lock order: peers -> pairing_tokens).
        let mut peers = self.peers.lock().unwrap();
        if let Some(existing) = peers.peers.get(&meta.client_device_id) {
            if constant_time_eq(
                existing.public_key_b64.as_bytes(),
                remote_static_b64.as_bytes(),
            ) {
                return Ok(());
            }
            return Err((
                "KEY_MISMATCH".into(),
                "client identity key does not match pinned trust record".into(),
            ));
        }

        if !allow_pairing {
            return Err((
                "PAIRING_FORBIDDEN_PUBLIC".into(),
                "first-time pairing is forbidden over public direct connections".into(),
            ));
        }

        // Otherwise require a valid unconsumed one-time pairing token.
        let Some(token) = secret.pairing_token.as_deref().filter(|s| !s.is_empty()) else {
            return Err((
                "UNTRUSTED_PEER".into(),
                "client key is not trusted; present a one-time pairing token".into(),
            ));
        };
        let presented_hash = sha256_hex(token.as_bytes());
        let now = now_ms();

        let consumed = {
            let mut tokens = self.pairing_tokens.lock().unwrap();
            tokens.retain(|t| t.expires_at > now);
            let mut matched_idx = None;
            for (idx, t) in tokens.iter().enumerate() {
                if constant_time_eq(t.token_hash.as_bytes(), presented_hash.as_bytes()) {
                    matched_idx = Some(idx);
                    break;
                }
            }
            if let Some(idx) = matched_idx {
                tokens.remove(idx);
                true
            } else {
                false
            }
        };

        if !consumed {
            return Err((
                "INVALID_PAIRING_TOKEN".into(),
                "pairing token is invalid, expired, or already used".into(),
            ));
        }

        let fp = format_identity_fingerprint(remote_static_b64)
            .unwrap_or_else(|_| "UNKNOWN".into());
        let record = TrustedPeer {
            device_id: meta.client_device_id.clone(),
            public_key_b64: remote_static_b64.to_string(),
            fingerprint: fp,
            name: secret.client_name.clone(),
            platform: secret.platform.clone(),
            client_version: secret.client_version.clone(),
            trusted_at: now,
        };

        peers.peers.insert(record.device_id.clone(), record);
        if let Ok(serialized) = serde_json::to_vec_pretty(&*peers) {
            let _ = write_atomic_0600(&self.peers_path, &serialized);
        }
        Ok(())
    }

    pub fn list_peers(&self) -> Vec<TrustedPeer> {
        let mut out: Vec<TrustedPeer> = self
            .peers
            .lock()
            .unwrap()
            .peers
            .values()
            .cloned()
            .collect();
        out.sort_by(|a, b| a.device_id.cmp(&b.device_id));
        out
    }

    pub fn revoke_peer(&self, client_device_id: &str) -> bool {
        let mut peers = self.peers.lock().unwrap();
        let removed = peers.peers.remove(client_device_id).is_some();
        if removed && let Ok(serialized) = serde_json::to_vec_pretty(&*peers) {
            let _ = write_atomic_0600(&self.peers_path, &serialized);
        }
        removed
    }

    pub fn clear_pairing_tokens(&self) -> usize {
        let mut tokens = self.pairing_tokens.lock().unwrap();
        let count = tokens.len();
        tokens.clear();
        count
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use dsh_link_proto::TransportMode;

    #[test]
    fn one_time_pairing_pins_and_blocks_reuse() {
        let dir = tempfile::tempdir().unwrap();
        let trust = TrustStore::open(dir.path(), Some("host-1")).unwrap();
        let ticket = trust.create_pairing_ticket(None, &[], "Test Mac");
        let token = ticket.token.unwrap();

        let kp1 = IdentityKeyPair::generate().unwrap();
        let kp2 = IdentityKeyPair::generate().unwrap();

        let meta1 = HandshakeInitMeta {
            mode: TransportMode::Direct,
            connection_id: "c1".into(),
            host_device_id: "host-1".into(),
            client_device_id: "phone-1".into(),
        };
        let sec1 = HandshakeInitSecret {
            pairing_token: Some(token.clone()),
            ..Default::default()
        };
        assert!(trust.authorize_peer(&meta1, &kp1.public_key_b64(), &sec1).is_ok());

        // Subsequent connection works without token via pinned trust.
        assert!(
            trust
                .authorize_peer(&meta1, &kp1.public_key_b64(), &HandshakeInitSecret::default())
                .is_ok()
        );

        // Reuse of consumed token by another keypair is rejected!
        let meta2 = HandshakeInitMeta {
            mode: TransportMode::Direct,
            connection_id: "c2".into(),
            host_device_id: "host-1".into(),
            client_device_id: "phone-2".into(),
        };
        let err = trust
            .authorize_peer(&meta2, &kp2.public_key_b64(), &sec1)
            .unwrap_err();
        assert_eq!(err.0, "INVALID_PAIRING_TOKEN");

        // Spoofed key for pinned device_id is rejected!
        let err2 = trust
            .authorize_peer(&meta1, &kp2.public_key_b64(), &HandshakeInitSecret::default())
            .unwrap_err();
        assert_eq!(err2.0, "KEY_MISMATCH");

        // Revoking removes trust.
        assert!(trust.revoke_peer("phone-1"));
        assert!(
            trust
                .authorize_peer(&meta1, &kp1.public_key_b64(), &HandshakeInitSecret::default())
                .is_err()
        );
    }

    #[test]
    fn concurrent_happy_eyeballs_authorize_same_peer_succeeds_once_pinned() {
        use std::sync::{Arc, Barrier};

        let dir = tempfile::tempdir().unwrap();
        let trust = Arc::new(TrustStore::open(dir.path(), Some("host-he")).unwrap());
        let ticket = trust.create_pairing_ticket(None, &[], "Test HE");
        let token = ticket.token.unwrap();

        let kp_same = IdentityKeyPair::generate().unwrap();
        let kp_other = IdentityKeyPair::generate().unwrap();
        let same_pub = kp_same.public_key_b64();
        let barrier = Arc::new(Barrier::new(2));

        let mut handles = Vec::new();
        for idx in 0..2 {
            let t = Arc::clone(&trust);
            let b = Arc::clone(&barrier);
            let pub_b64 = same_pub.clone();
            let tok = token.clone();
            handles.push(std::thread::spawn(move || {
                let meta = HandshakeInitMeta {
                    mode: TransportMode::Direct,
                    connection_id: format!("he-{idx}"),
                    host_device_id: "host-he".into(),
                    client_device_id: "phone-he".into(),
                };
                let sec = HandshakeInitSecret {
                    pairing_token: Some(tok),
                    ..Default::default()
                };
                b.wait();
                t.authorize_peer(&meta, &pub_b64, &sec)
            }));
        }

        for h in handles {
            assert!(h.join().unwrap().is_ok());
        }

        // A third connection from a DIFFERENT device_id with that consumed token MUST fail.
        let meta_other = HandshakeInitMeta {
            mode: TransportMode::Direct,
            connection_id: "he-other".into(),
            host_device_id: "host-he".into(),
            client_device_id: "phone-attacker".into(),
        };
        let err = trust
            .authorize_peer(
                &meta_other,
                &kp_other.public_key_b64(),
                &HandshakeInitSecret {
                    pairing_token: Some(token),
                    ..Default::default()
                },
            )
            .unwrap_err();
        assert_eq!(err.0, "INVALID_PAIRING_TOKEN");
    }
}
