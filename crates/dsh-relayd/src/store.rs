use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use dsh_link_proto::{
    AttentionDigestWire, DirectEndpoint, MLNK_PROTOCOL_LABEL, constant_time_eq, hex_encode,
    pbkdf2_hmac_sha256, sha256_hex,
};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use thiserror::Error;
use uuid::Uuid;

use crate::config::MIN_PBKDF2_ITERATIONS;

#[derive(Debug, Error)]
pub enum StoreError {
    #[error("invalid credentials")]
    InvalidCredentials,
    #[error("token invalid or expired")]
    InvalidToken,
    #[error("refresh token replay detected; device tokens revoked")]
    TokenRevoked,
    #[error("not found: {0}")]
    NotFound(String),
    #[error("permission denied: {0}")]
    Forbidden(String),
    #[error("bad request: {0}")]
    BadRequest(String),
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
    #[error("json error: {0}")]
    Json(#[from] serde_json::Error),
}

pub type StoreResult<T> = std::result::Result<T, StoreError>;

pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

pub fn random_token_b64(num_bytes: usize) -> String {
    let mut buf = vec![0u8; num_bytes];
    rand::rng().fill_bytes(&mut buf);
    URL_SAFE_NO_PAD.encode(buf)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UserRecord {
    pub id: String,
    pub email: String,
    pub password_salt_hex: String,
    pub password_hash_hex: String,
    pub password_iterations: u32,
    pub created_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionRecord {
    pub user_id: String,
    pub token_hash: String,
    pub created_at: u64,
    pub expires_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceRecord {
    pub device_id: String,
    pub user_id: String,
    pub role: String,
    pub name: String,
    pub platform: String,
    pub identity_key: String,
    pub client_version: Option<String>,
    pub harness_version: Option<String>,
    #[serde(default)]
    pub direct_endpoints: Vec<DirectEndpoint>,
    #[serde(default)]
    pub attention_digest: Option<AttentionDigestWire>,
    pub last_seen_at: Option<u64>,
    pub access_token_hash: Option<String>,
    pub access_token_expires_at: Option<u64>,
    pub current_refresh_hash: Option<String>,
    pub refresh_token_expires_at: Option<u64>,
    pub previous_refresh_hash: Option<String>,
    #[serde(default)]
    pub revoked: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DevicePublicView {
    pub device_id: String,
    pub role: String,
    pub name: String,
    pub platform: String,
    pub identity_key: String,
    pub client_version: Option<String>,
    pub harness_version: Option<String>,
    pub online: bool,
    pub direct_endpoints: Vec<DirectEndpoint>,
    pub attention_digest: Option<AttentionDigestWire>,
    pub last_seen_at: Option<u64>,
    pub protocol: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TokenBundle {
    pub access_token: String,
    pub refresh_token: String,
    pub access_token_expires_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RegisterDeviceInput {
    pub device_id: String,
    pub role: String,
    pub name: String,
    pub platform: String,
    pub identity_key: String,
    pub client_version: Option<String>,
    pub harness_version: Option<String>,
    pub direct_endpoints: Option<Vec<DirectEndpoint>>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PreseedDevice {
    pub device_id: String,
    pub role: String,
    pub name: String,
    pub platform: String,
    pub identity_key: String,
    #[serde(default)]
    pub client_version: Option<String>,
    #[serde(default)]
    pub harness_version: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PreseedFile {
    pub email: String,
    #[serde(default)]
    pub devices: Vec<PreseedDevice>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UserSummary {
    pub id: String,
    pub email: String,
    pub created_at: u64,
    pub host_count: usize,
    pub client_count: usize,
    pub online_hosts: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AdminDeviceView {
    pub device_id: String,
    pub user_id: String,
    pub email: String,
    pub role: String,
    pub name: String,
    pub platform: String,
    pub online: bool,
    pub revoked: bool,
    pub last_seen_at: Option<u64>,
    pub direct_endpoints: Vec<DirectEndpoint>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AuthPrincipal {
    pub user_id: String,
    pub email: String,
    pub device_id: Option<String>,
    pub device_role: Option<String>,
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct PersistedState {
    users: HashMap<String, UserRecord>,
    sessions: HashMap<String, SessionRecord>,
    devices: HashMap<String, DeviceRecord>,
}

pub struct PasswordChallenge {
    user_id: String,
    salt: Vec<u8>,
    expected_hash: Vec<u8>,
    iterations: u32,
}

impl PasswordChallenge {
    /// Verifies the password using PBKDF2-HMAC-SHA256. Safe to run on `spawn_blocking`.
    pub fn verify(&self, password: &str) -> bool {
        let actual_hash = pbkdf2_hmac_sha256(password.as_bytes(), &self.salt, self.iterations);
        constant_time_eq(&actual_hash, &self.expected_hash)
    }

    pub fn user_id(&self) -> &str {
        &self.user_id
    }
}

pub struct RelayStore {
    state_path: PathBuf,
    pbkdf2_iterations: u32,
    access_token_ttl_ms: u64,
    refresh_token_ttl_ms: u64,
    state: PersistedState,
}

impl RelayStore {
    pub fn open(
        data_dir: &Path,
        pbkdf2_iterations: u32,
        access_token_ttl_secs: u64,
        refresh_token_ttl_secs: u64,
    ) -> StoreResult<Self> {
        fs::create_dir_all(data_dir)?;
        let state_path = data_dir.join("relay-state.json");
        let state: PersistedState = if state_path.exists() {
            let bytes = fs::read(&state_path)?;
            serde_json::from_slice(&bytes)?
        } else {
            PersistedState::default()
        };
        Ok(Self {
            state_path,
            pbkdf2_iterations: pbkdf2_iterations.max(MIN_PBKDF2_ITERATIONS),
            access_token_ttl_ms: access_token_ttl_secs.saturating_mul(1000),
            refresh_token_ttl_ms: refresh_token_ttl_secs.saturating_mul(1000),
            state,
        })
    }

    pub fn ensure_user(&mut self, email: &str, password: &str) -> StoreResult<UserRecord> {
        let normalized = email.trim().to_ascii_lowercase();
        if normalized.is_empty() || password.is_empty() {
            return Err(StoreError::BadRequest("email and password required".into()));
        }
        if let Some(existing) = self.state.users.values().find(|u| u.email == normalized) {
            return Ok(existing.clone());
        }
        let mut salt = [0u8; 16];
        rand::rng().fill_bytes(&mut salt);
        let iterations = self.pbkdf2_iterations;
        let hash = pbkdf2_hmac_sha256(password.as_bytes(), &salt, iterations);
        let record = UserRecord {
            id: format!("usr_{}", Uuid::new_v4().simple()),
            email: normalized,
            password_salt_hex: hex_encode(&salt),
            password_hash_hex: hex_encode(&hash),
            password_iterations: iterations,
            created_at: now_ms(),
        };
        self.state.users.insert(record.id.clone(), record.clone());
        self.persist()?;
        Ok(record)
    }

    pub fn ensure_user_without_password(&mut self, email: &str) -> StoreResult<UserRecord> {
        let normalized = email.trim().to_ascii_lowercase();
        if normalized.is_empty() {
            return Err(StoreError::BadRequest("email is required".into()));
        }
        if let Some(existing) = self.state.users.values().find(|u| u.email == normalized) {
            return Ok(existing.clone());
        }
        let random_pw = random_token_b64(32);
        self.ensure_user(&normalized, &random_pw)
    }

    pub fn create_or_update_user(
        &mut self,
        email: &str,
        password: &str,
        allow_update: bool,
    ) -> StoreResult<UserRecord> {
        let normalized = email.trim().to_ascii_lowercase();
        if normalized.is_empty() {
            return Err(StoreError::BadRequest("email is required".into()));
        }
        if password.len() < 8 {
            return Err(StoreError::BadRequest(
                "password must be at least 8 characters".into(),
            ));
        }

        if let Some(existing_id) = self
            .state
            .users
            .values()
            .find(|u| u.email == normalized)
            .map(|u| u.id.clone())
        {
            if !allow_update {
                return Err(StoreError::BadRequest(format!(
                    "user already exists: {normalized}"
                )));
            }
            let mut salt = [0u8; 16];
            rand::rng().fill_bytes(&mut salt);
            let iterations = self.pbkdf2_iterations;
            let hash = pbkdf2_hmac_sha256(password.as_bytes(), &salt, iterations);
            let user = self.state.users.get_mut(&existing_id).unwrap();
            user.password_salt_hex = hex_encode(&salt);
            user.password_hash_hex = hex_encode(&hash);
            user.password_iterations = iterations;
            let cloned = user.clone();
            self.state.sessions.retain(|_, s| s.user_id != existing_id);
            self.persist()?;
            return Ok(cloned);
        }

        let mut salt = [0u8; 16];
        rand::rng().fill_bytes(&mut salt);
        let iterations = self.pbkdf2_iterations;
        let hash = pbkdf2_hmac_sha256(password.as_bytes(), &salt, iterations);
        let record = UserRecord {
            id: format!("usr_{}", Uuid::new_v4().simple()),
            email: normalized,
            password_salt_hex: hex_encode(&salt),
            password_hash_hex: hex_encode(&hash),
            password_iterations: iterations,
            created_at: now_ms(),
        };
        self.state.users.insert(record.id.clone(), record.clone());
        self.persist()?;
        Ok(record)
    }

    pub fn update_user_password(&mut self, email: &str, password: &str) -> StoreResult<UserRecord> {
        let normalized = email.trim().to_ascii_lowercase();
        if normalized.is_empty() {
            return Err(StoreError::BadRequest("email is required".into()));
        }
        if password.len() < 8 {
            return Err(StoreError::BadRequest(
                "password must be at least 8 characters".into(),
            ));
        }
        let user_id = self
            .state
            .users
            .values()
            .find(|u| u.email == normalized)
            .map(|u| u.id.clone())
            .ok_or_else(|| StoreError::NotFound(format!("user not found: {normalized}")))?;

        let mut salt = [0u8; 16];
        rand::rng().fill_bytes(&mut salt);
        let iterations = self.pbkdf2_iterations;
        let hash = pbkdf2_hmac_sha256(password.as_bytes(), &salt, iterations);
        let user = self.state.users.get_mut(&user_id).unwrap();
        user.password_salt_hex = hex_encode(&salt);
        user.password_hash_hex = hex_encode(&hash);
        user.password_iterations = iterations;
        let cloned = user.clone();
        self.state.sessions.retain(|_, s| s.user_id != user_id);
        self.persist()?;
        Ok(cloned)
    }

    pub fn delete_user(&mut self, email: &str) -> StoreResult<(UserRecord, Vec<String>)> {
        let normalized = email.trim().to_ascii_lowercase();
        if normalized.is_empty() {
            return Err(StoreError::BadRequest("email is required".into()));
        }
        let user_id = self
            .state
            .users
            .values()
            .find(|u| u.email == normalized)
            .map(|u| u.id.clone())
            .ok_or_else(|| StoreError::NotFound(format!("user not found: {normalized}")))?;

        let user = self.state.users.remove(&user_id).unwrap();
        self.state.sessions.retain(|_, s| s.user_id != user_id);
        let removed_device_ids: Vec<String> = self
            .state
            .devices
            .iter()
            .filter(|(_, d)| d.user_id == user_id)
            .map(|(id, _)| id.clone())
            .collect();
        for id in &removed_device_ids {
            self.state.devices.remove(id);
        }
        self.persist()?;
        Ok((user, removed_device_ids))
    }

    pub fn list_users_summary(&self, is_host_online: impl Fn(&str) -> bool) -> Vec<UserSummary> {
        let mut out: Vec<UserSummary> = self
            .state
            .users
            .values()
            .map(|u| {
                let mut host_count = 0usize;
                let mut client_count = 0usize;
                let mut online_hosts = 0usize;
                for d in self.state.devices.values().filter(|d| d.user_id == u.id) {
                    if d.role == "host" {
                        host_count += 1;
                        if is_host_online(&d.device_id) {
                            online_hosts += 1;
                        }
                    } else if d.role == "client" {
                        client_count += 1;
                    }
                }
                UserSummary {
                    id: u.id.clone(),
                    email: u.email.clone(),
                    created_at: u.created_at,
                    host_count,
                    client_count,
                    online_hosts,
                }
            })
            .collect();
        out.sort_by(|a, b| a.email.cmp(&b.email));
        out
    }

    pub fn list_devices_admin(
        &self,
        email_filter: Option<&str>,
        is_host_online: impl Fn(&str) -> bool,
    ) -> Vec<AdminDeviceView> {
        let filter_norm = email_filter
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty());
        let mut out: Vec<AdminDeviceView> = self
            .state
            .devices
            .values()
            .filter_map(|d| {
                let user = self.state.users.get(&d.user_id)?;
                if let Some(ref filter) = filter_norm
                    && &user.email != filter
                {
                    return None;
                }
                Some(AdminDeviceView {
                    device_id: d.device_id.clone(),
                    user_id: d.user_id.clone(),
                    email: user.email.clone(),
                    role: d.role.clone(),
                    name: d.name.clone(),
                    platform: d.platform.clone(),
                    online: d.role == "host" && is_host_online(&d.device_id),
                    revoked: d.revoked,
                    last_seen_at: d.last_seen_at,
                    direct_endpoints: d.direct_endpoints.clone(),
                })
            })
            .collect();
        out.sort_by(|a, b| a.email.cmp(&b.email).then_with(|| a.device_id.cmp(&b.device_id)));
        out
    }

    /// Idempotently upserts pre-seeded device identities under `preseed.email` without
    /// wiping existing tokens, endpoints, or attention digests for already-registered devices.
    pub fn import_preseed(&mut self, preseed: &PreseedFile) -> StoreResult<usize> {
        let user = self.ensure_user_without_password(&preseed.email)?;
        let mut count = 0usize;
        let mut dirty = false;

        for item in &preseed.devices {
            let device_id = item.device_id.trim();
            let role = item.role.trim();
            let identity_key = item.identity_key.trim();
            if device_id.is_empty() || identity_key.is_empty() {
                return Err(StoreError::BadRequest(
                    "preseed deviceId and identityKey are required".into(),
                ));
            }
            if role != "host" && role != "client" {
                return Err(StoreError::BadRequest(
                    "preseed role must be 'host' or 'client'".into(),
                ));
            }

            if let Some(existing) = self.state.devices.get_mut(device_id) {
                if existing.user_id != user.id {
                    return Err(StoreError::Forbidden(format!(
                        "preseed deviceId {device_id} already registered to another account"
                    )));
                }
                existing.role = role.to_string();
                existing.name = item.name.clone();
                existing.platform = item.platform.clone();
                existing.identity_key = identity_key.to_string();
                if item.client_version.is_some() {
                    existing.client_version = item.client_version.clone();
                }
                if item.harness_version.is_some() {
                    existing.harness_version = item.harness_version.clone();
                }
                dirty = true;
            } else {
                self.state.devices.insert(
                    device_id.to_string(),
                    DeviceRecord {
                        device_id: device_id.to_string(),
                        user_id: user.id.clone(),
                        role: role.to_string(),
                        name: item.name.clone(),
                        platform: item.platform.clone(),
                        identity_key: identity_key.to_string(),
                        client_version: item.client_version.clone(),
                        harness_version: item.harness_version.clone(),
                        direct_endpoints: Vec::new(),
                        attention_digest: None,
                        last_seen_at: None,
                        access_token_hash: None,
                        access_token_expires_at: None,
                        current_refresh_hash: None,
                        refresh_token_expires_at: None,
                        previous_refresh_hash: None,
                        revoked: false,
                    },
                );
                dirty = true;
            }
            count += 1;
        }

        if dirty {
            self.persist()?;
        }
        Ok(count)
    }

    pub fn get_device(&self, device_id: &str) -> Option<&DeviceRecord> {
        self.state.devices.get(device_id)
    }

    /// Issues a fresh access/refresh token pair for an existing device after cryptographic
    /// proof-of-possession of its Curve25519 identity private key.
    pub fn issue_device_tokens_for_existing(&mut self, device_id: &str) -> StoreResult<TokenBundle> {
        let dev = self
            .state
            .devices
            .get_mut(device_id)
            .ok_or_else(|| StoreError::NotFound(format!("device not registered: {device_id}")))?;
        let now = now_ms();
        let access_token = format!("atk_{}", random_token_b64(32));
        let refresh_token = format!("rtk_{}", random_token_b64(32));
        let access_expires_at = now.saturating_add(self.access_token_ttl_ms);
        let refresh_expires_at = now.saturating_add(self.refresh_token_ttl_ms);

        dev.access_token_hash = Some(sha256_hex(access_token.as_bytes()));
        dev.access_token_expires_at = Some(access_expires_at);
        dev.current_refresh_hash = Some(sha256_hex(refresh_token.as_bytes()));
        dev.refresh_token_expires_at = Some(refresh_expires_at);
        dev.previous_refresh_hash = None;
        dev.revoked = false;
        dev.last_seen_at = Some(now);

        self.persist()?;
        Ok(TokenBundle {
            access_token,
            refresh_token,
            access_token_expires_at: access_expires_at,
        })
    }

    pub fn prepare_password_challenge(&self, email: &str) -> StoreResult<PasswordChallenge> {
        let normalized = email.trim().to_ascii_lowercase();
        let user = self
            .state
            .users
            .values()
            .find(|u| u.email == normalized)
            .ok_or(StoreError::InvalidCredentials)?;
        let salt = hex_decode(&user.password_salt_hex).map_err(|_| StoreError::InvalidCredentials)?;
        let expected_hash =
            hex_decode(&user.password_hash_hex).map_err(|_| StoreError::InvalidCredentials)?;
        Ok(PasswordChallenge {
            user_id: user.id.clone(),
            salt,
            expected_hash,
            iterations: user.password_iterations,
        })
    }

    pub fn issue_user_session(&mut self, user_id: &str) -> StoreResult<(UserRecord, String)> {
        let user = self
            .state
            .users
            .get(user_id)
            .cloned()
            .ok_or(StoreError::InvalidCredentials)?;
        let session_token = format!("sess_{}", random_token_b64(32));
        let token_hash = sha256_hex(session_token.as_bytes());
        let now = now_ms();
        self.state.sessions.retain(|_, s| s.expires_at >= now);
        self.state.sessions.insert(
            token_hash.clone(),
            SessionRecord {
                user_id: user.id.clone(),
                token_hash,
                created_at: now,
                expires_at: now.saturating_add(self.refresh_token_ttl_ms),
            },
        );
        self.persist()?;
        Ok((user, session_token))
    }

    pub fn login_with_password(
        &mut self,
        email: &str,
        password: &str,
    ) -> StoreResult<(UserRecord, String)> {
        let challenge = self.prepare_password_challenge(email)?;
        if !challenge.verify(password) {
            return Err(StoreError::InvalidCredentials);
        }
        self.issue_user_session(challenge.user_id())
    }

    pub fn authenticate_bearer(&self, bearer: &str) -> StoreResult<AuthPrincipal> {
        let token_hash = sha256_hex(bearer.as_bytes());
        let now = now_ms();

        if let Some(sess) = self.state.sessions.get(&token_hash) {
            if sess.expires_at < now {
                return Err(StoreError::InvalidToken);
            }
            let user = self
                .state
                .users
                .get(&sess.user_id)
                .ok_or(StoreError::InvalidToken)?;
            return Ok(AuthPrincipal {
                user_id: user.id.clone(),
                email: user.email.clone(),
                device_id: None,
                device_role: None,
            });
        }

        for dev in self.state.devices.values() {
            if dev.revoked {
                continue;
            }
            if let (Some(stored_hash), Some(exp)) =
                (&dev.access_token_hash, dev.access_token_expires_at)
                && exp >= now
                && constant_time_eq(stored_hash.as_bytes(), token_hash.as_bytes())
            {
                let user = self
                    .state
                    .users
                    .get(&dev.user_id)
                    .ok_or(StoreError::InvalidToken)?;
                return Ok(AuthPrincipal {
                    user_id: user.id.clone(),
                    email: user.email.clone(),
                    device_id: Some(dev.device_id.clone()),
                    device_role: Some(dev.role.clone()),
                });
            }
        }
        Err(StoreError::InvalidToken)
    }

    pub fn register_device(
        &mut self,
        principal: &AuthPrincipal,
        input: RegisterDeviceInput,
    ) -> StoreResult<(DeviceRecord, TokenBundle)> {
        let device_id = input.device_id.trim();
        let role = input.role.trim();
        if device_id.is_empty() || input.identity_key.trim().is_empty() {
            return Err(StoreError::BadRequest(
                "deviceId and identityKey are required".into(),
            ));
        }
        if role != "host" && role != "client" {
            return Err(StoreError::BadRequest(
                "role must be 'host' or 'client'".into(),
            ));
        }
        // Only a user sessionToken or the exact same deviceId may register/re-register.
        if let Some(caller_device_id) = principal.device_id.as_deref() {
            if caller_device_id != device_id {
                return Err(StoreError::Forbidden(
                    "device token may only re-register its own deviceId".into(),
                ));
            }
            if let Some(caller_role) = principal.device_role.as_deref()
                && caller_role != role
            {
                return Err(StoreError::Forbidden(
                    "device token may not change its device role".into(),
                ));
            }
        }
        if let Some(existing) = self.state.devices.get(device_id)
            && existing.user_id != principal.user_id
        {
            return Err(StoreError::Forbidden(
                "deviceId already registered to another account".into(),
            ));
        }

        let now = now_ms();
        let access_token = format!("atk_{}", random_token_b64(32));
        let refresh_token = format!("rtk_{}", random_token_b64(32));
        let access_expires_at = now.saturating_add(self.access_token_ttl_ms);
        let refresh_expires_at = now.saturating_add(self.refresh_token_ttl_ms);

        let existing_digest = self
            .state
            .devices
            .get(device_id)
            .and_then(|d| d.attention_digest.clone());
        let existing_eps = self
            .state
            .devices
            .get(device_id)
            .map(|d| d.direct_endpoints.clone())
            .unwrap_or_default();

        let record = DeviceRecord {
            device_id: device_id.to_string(),
            user_id: principal.user_id.clone(),
            role: role.to_string(),
            name: input.name,
            platform: input.platform,
            identity_key: input.identity_key,
            client_version: input.client_version,
            harness_version: input.harness_version,
            direct_endpoints: input.direct_endpoints.unwrap_or(existing_eps),
            attention_digest: existing_digest,
            last_seen_at: Some(now),
            access_token_hash: Some(sha256_hex(access_token.as_bytes())),
            access_token_expires_at: Some(access_expires_at),
            current_refresh_hash: Some(sha256_hex(refresh_token.as_bytes())),
            refresh_token_expires_at: Some(refresh_expires_at),
            previous_refresh_hash: None,
            revoked: false,
        };
        self.state.devices.insert(record.device_id.clone(), record.clone());
        self.persist()?;
        Ok((
            record,
            TokenBundle {
                access_token,
                refresh_token,
                access_token_expires_at: access_expires_at,
            },
        ))
    }

    /// Monotonic single-flight refresh token rotation with strict replay revocation.
    pub fn refresh_tokens(
        &mut self,
        device_id: Option<&str>,
        refresh_token: &str,
    ) -> StoreResult<TokenBundle> {
        let presented_hash = sha256_hex(refresh_token.as_bytes());
        let now = now_ms();

        let target_id = if let Some(id) = device_id.filter(|s| !s.is_empty()) {
            id.to_string()
        } else {
            self.state
                .devices
                .iter()
                .find(|(_, d)| {
                    d.current_refresh_hash
                        .as_deref()
                        .is_some_and(|h| constant_time_eq(h.as_bytes(), presented_hash.as_bytes()))
                        || d.previous_refresh_hash.as_deref().is_some_and(|h| {
                            constant_time_eq(h.as_bytes(), presented_hash.as_bytes())
                        })
                })
                .map(|(id, _)| id.clone())
                .ok_or(StoreError::InvalidToken)?
        };

        let dev = self
            .state
            .devices
            .get_mut(&target_id)
            .ok_or(StoreError::InvalidToken)?;

        if dev.revoked {
            return Err(StoreError::TokenRevoked);
        }

        // Strict replay detection: presenting an already-rotated previous token revokes the device.
        if let Some(prev_hash) = dev.previous_refresh_hash.as_deref()
            && constant_time_eq(prev_hash.as_bytes(), presented_hash.as_bytes())
        {
            dev.revoked = true;
            dev.access_token_hash = None;
            dev.access_token_expires_at = None;
            dev.current_refresh_hash = None;
            dev.previous_refresh_hash = None;
            dev.refresh_token_expires_at = None;
            self.persist()?;
            return Err(StoreError::TokenRevoked);
        }

        let current_matches = dev
            .current_refresh_hash
            .as_deref()
            .is_some_and(|h| constant_time_eq(h.as_bytes(), presented_hash.as_bytes()));
        let not_expired = dev
            .refresh_token_expires_at
            .is_some_and(|exp| exp >= now);
        if !current_matches || !not_expired {
            return Err(StoreError::InvalidToken);
        }

        let new_access = format!("atk_{}", random_token_b64(32));
        let new_refresh = format!("rtk_{}", random_token_b64(32));
        let access_expires_at = now.saturating_add(self.access_token_ttl_ms);
        let refresh_expires_at = now.saturating_add(self.refresh_token_ttl_ms);

        dev.previous_refresh_hash = dev.current_refresh_hash.take();
        dev.current_refresh_hash = Some(sha256_hex(new_refresh.as_bytes()));
        dev.access_token_hash = Some(sha256_hex(new_access.as_bytes()));
        dev.access_token_expires_at = Some(access_expires_at);
        dev.refresh_token_expires_at = Some(refresh_expires_at);
        dev.last_seen_at = Some(now);

        self.persist()?;
        Ok(TokenBundle {
            access_token: new_access,
            refresh_token: new_refresh,
            access_token_expires_at: access_expires_at,
        })
    }

    pub fn update_host_status(
        &mut self,
        device_id: &str,
        direct_endpoints: Option<Vec<DirectEndpoint>>,
        attention_digest: Option<AttentionDigestWire>,
    ) -> StoreResult<DeviceRecord> {
        let dev = self
            .state
            .devices
            .get_mut(device_id)
            .ok_or_else(|| StoreError::NotFound(device_id.into()))?;
        if let Some(eps) = direct_endpoints {
            dev.direct_endpoints = eps;
        }
        if let Some(digest) = attention_digest {
            dev.attention_digest = Some(digest);
        }
        dev.last_seen_at = Some(now_ms());
        let cloned = dev.clone();
        self.persist()?;
        Ok(cloned)
    }

    pub fn touch_device(&mut self, device_id: &str) {
        if let Some(dev) = self.state.devices.get_mut(device_id) {
            dev.last_seen_at = Some(now_ms());
        }
    }

    pub fn list_hosts_for_user(
        &self,
        user_id: &str,
        online_check: impl Fn(&str) -> bool,
    ) -> Vec<DevicePublicView> {
        let mut out: Vec<DevicePublicView> = self
            .state
            .devices
            .values()
            .filter(|d| d.user_id == user_id && d.role == "host")
            .map(|d| device_view(d, online_check(&d.device_id)))
            .collect();
        out.sort_by(|a, b| a.device_id.cmp(&b.device_id));
        out
    }

    pub fn get_host_for_user(
        &self,
        user_id: &str,
        host_device_id: &str,
        online: bool,
    ) -> StoreResult<DevicePublicView> {
        let dev = self
            .state
            .devices
            .get(host_device_id)
            .filter(|d| d.user_id == user_id && d.role == "host")
            .ok_or_else(|| StoreError::NotFound(host_device_id.into()))?;
        Ok(device_view(dev, online))
    }

    /// Crash-safe atomic persistence: write temp file -> `sync_all()` -> chmod `0600` -> `rename()`.
    fn persist(&mut self) -> StoreResult<()> {
        let now = now_ms();
        self.state.sessions.retain(|_, s| s.expires_at >= now);
        let serialized = serde_json::to_vec_pretty(&self.state)?;
        let tmp_path = self.state_path.with_extension(format!("json.tmp.{}", Uuid::new_v4().simple()));
        {
            let mut file = File::create(&tmp_path)?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                file.set_permissions(fs::Permissions::from_mode(0o600))?;
            }
            file.write_all(&serialized)?;
            file.sync_all()?;
        }
        fs::rename(&tmp_path, &self.state_path)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&self.state_path, fs::Permissions::from_mode(0o600))?;
        }
        Ok(())
    }
}

pub fn device_view(dev: &DeviceRecord, online: bool) -> DevicePublicView {
    DevicePublicView {
        device_id: dev.device_id.clone(),
        role: dev.role.clone(),
        name: dev.name.clone(),
        platform: dev.platform.clone(),
        identity_key: dev.identity_key.clone(),
        client_version: dev.client_version.clone(),
        harness_version: dev.harness_version.clone(),
        online,
        direct_endpoints: dev.direct_endpoints.clone(),
        attention_digest: dev.attention_digest.clone(),
        last_seen_at: dev.last_seen_at,
        protocol: MLNK_PROTOCOL_LABEL.to_string(),
    }
}

fn hex_decode(s: &str) -> std::result::Result<Vec<u8>, ()> {
    if !s.len().is_multiple_of(2) {
        return Err(());
    }
    let mut out = Vec::with_capacity(s.len() / 2);
    let bytes = s.as_bytes();
    for i in (0..bytes.len()).step_by(2) {
        let hi = hex_val(bytes[i])?;
        let lo = hex_val(bytes[i + 1])?;
        out.push((hi << 4) | lo);
    }
    Ok(out)
}

fn hex_val(b: u8) -> std::result::Result<u8, ()> {
    match b {
        b'0'..=b'9' => Ok(b - b'0'),
        b'a'..=b'f' => Ok(10 + b - b'a'),
        b'A'..=b'F' => Ok(10 + b - b'A'),
        _ => Err(()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn password_hash_and_refresh_replay_revocation() {
        let dir = tempfile::tempdir().unwrap();
        let mut store = RelayStore::open(dir.path(), 50_000, 3600, 86400).unwrap();
        let user = store.ensure_user("boss@bslab.local", "StrongPass!123").unwrap();
        assert!(!user.password_hash_hex.contains("StrongPass"));

        assert!(store.login_with_password("boss@bslab.local", "wrong").is_err());
        let (_u, sess) = store
            .login_with_password("boss@bslab.local", "StrongPass!123")
            .unwrap();
        let principal = store.authenticate_bearer(&sess).unwrap();

        let (_dev, tokens1) = store
            .register_device(
                &principal,
                RegisterDeviceInput {
                    device_id: "phone-1".into(),
                    role: "client".into(),
                    name: "Pixel".into(),
                    platform: "android".into(),
                    identity_key: "pub1".into(),
                    client_version: Some("1.0".into()),
                    harness_version: None,
                    direct_endpoints: None,
                },
            )
            .unwrap();

        // Legitimate rotation succeeds.
        let tokens2 = store
            .refresh_tokens(Some("phone-1"), &tokens1.refresh_token)
            .unwrap();
        assert!(store.authenticate_bearer(&tokens2.access_token).is_ok());

        // Replaying tokens1.refresh_token revokes the device immediately.
        let err = store
            .refresh_tokens(Some("phone-1"), &tokens1.refresh_token)
            .unwrap_err();
        assert!(matches!(err, StoreError::TokenRevoked));
        assert!(store.authenticate_bearer(&tokens2.access_token).is_err());
        assert!(
            store
                .refresh_tokens(Some("phone-1"), &tokens2.refresh_token)
                .is_err()
        );
    }

    #[test]
    fn preseed_upsert_preserves_existing_tokens_and_issues_device_tokens() {
        let dir = tempfile::tempdir().unwrap();
        let mut store = RelayStore::open(dir.path(), 50_000, 3600, 86400).unwrap();
        let preseed = PreseedFile {
            email: "owner@bslab.local".into(),
            devices: vec![PreseedDevice {
                device_id: "phone-pre".into(),
                role: "client".into(),
                name: "V2502A".into(),
                platform: "android".into(),
                identity_key: "pub_initial".into(),
                client_version: None,
                harness_version: None,
            }],
        };
        assert_eq!(store.import_preseed(&preseed).unwrap(), 1);
        let tokens = store.issue_device_tokens_for_existing("phone-pre").unwrap();
        assert!(store.authenticate_bearer(&tokens.access_token).is_ok());

        // Re-running preseed updates metadata without wiping existing tokens.
        let preseed2 = PreseedFile {
            email: "owner@bslab.local".into(),
            devices: vec![PreseedDevice {
                device_id: "phone-pre".into(),
                role: "client".into(),
                name: "V2502A Renamed".into(),
                platform: "android".into(),
                identity_key: "pub_initial".into(),
                client_version: Some("2.4.0".into()),
                harness_version: None,
            }],
        };
        assert_eq!(store.import_preseed(&preseed2).unwrap(), 1);
        assert!(store.authenticate_bearer(&tokens.access_token).is_ok());
        assert_eq!(store.get_device("phone-pre").unwrap().name, "V2502A Renamed");
    }
}
