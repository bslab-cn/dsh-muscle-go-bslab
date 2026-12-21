use std::sync::Arc;

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::sync::{RwLock, broadcast};
use uuid::Uuid;

use crate::crypto::{IdentityKeyPair, format_identity_fingerprint};
use crate::error::{DshError, Result};
use crate::relay::{EncryptedRelaySession, HostEvent};
use crate::rest::{
    AuthorizedPeer, DeviceDescriptor, DeviceTokenPair, RemoteServerApi, ServerHostListing,
    normalize_server_url,
};

/// Default placeholder relay URL (users configure their own self-hosted relay on first launch).
pub const DEFAULT_PRIMARY_RELAY: &str = "https://relay.example.com";
/// Placeholder standby relay URL for tests and documentation.
pub const DEFAULT_STANDBY_RELAY: &str = "https://standby.example.com";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StoredCredentials {
    pub server_origin: String,
    pub account: String,
    pub device_id: String,
    pub private_key_b64: String,
    pub public_key_b64: String,
    pub tokens: DeviceTokenPair,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HostSummary {
    pub device_id: String,
    pub name: String,
    pub platform: String,
    pub online: bool,
    pub harness_version: Option<String>,
    pub identity_key: Option<String>,
    pub fingerprint: Option<String>,
}

/// High-level client state owned by Rust; both CLI and Kotlin/Compose UI drive this.
pub struct PocketClient {
    device_name: String,
    client_version: String,
    api: RwLock<RemoteServerApi>,
    creds: RwLock<Option<StoredCredentials>>,
    session: RwLock<Option<Arc<EncryptedRelaySession>>>,
}

impl PocketClient {
    pub fn new(server_url: Option<&str>, device_name: &str, client_version: &str) -> Result<Self> {
        let origin = normalize_server_url(server_url.unwrap_or(DEFAULT_PRIMARY_RELAY))?;
        let api = RemoteServerApi::new(&origin)?;
        Ok(Self {
            device_name: device_name.to_string(),
            client_version: client_version.to_string(),
            api: RwLock::new(api),
            creds: RwLock::new(None),
            session: RwLock::new(None),
        })
    }

    pub async fn server_origin(&self) -> String {
        self.api.read().await.origin().to_string()
    }

    pub async fn switch_server(&self, server_url: &str) -> Result<String> {
        let origin = normalize_server_url(server_url)?;
        let new_api = RemoteServerApi::new(&origin)?;
        self.disconnect().await;
        *self.api.write().await = new_api;
        *self.creds.write().await = None;
        Ok(origin)
    }

    pub async fn check_health(&self) -> Result<()> {
        let api = self.api.read().await.clone();
        api.health().await
    }

    pub async fn restore_credentials(&self, creds: StoredCredentials) -> Result<()> {
        let api = RemoteServerApi::new(&creds.server_origin)?;
        *self.api.write().await = api;
        *self.creds.write().await = Some(creds);
        Ok(())
    }

    pub async fn export_credentials(&self) -> Option<StoredCredentials> {
        self.creds.read().await.clone()
    }

    /// Logs into the self-hosted server with email + password and registers this client device.
    pub async fn login_with_password(
        &self,
        email: &str,
        password: &str,
    ) -> Result<StoredCredentials> {
        let api = self.api.read().await.clone();
        let login = api.login_with_password(email, password).await?;
        let kp = IdentityKeyPair::generate()?;
        let device_id = Uuid::new_v4().to_string();
        let desc = DeviceDescriptor {
            device_id: device_id.clone(),
            name: self.device_name.clone(),
            role: "client".into(),
            platform: "dsh-pocket-android".into(),
            identity_key: kp.public_key_b64(),
            client_version: self.client_version.clone(),
        };
        let tokens = api.register_device(&desc, &login.token).await?;
        let stored = StoredCredentials {
            server_origin: api.origin().to_string(),
            account: login.account,
            device_id,
            private_key_b64: kp.private_key_b64(),
            public_key_b64: kp.public_key_b64(),
            tokens,
        };
        *self.creds.write().await = Some(stored.clone());
        Ok(stored)
    }

    async fn valid_access_token(&self) -> Result<(String, StoredCredentials)> {
        let mut guard = self.creds.write().await;
        let creds = guard
            .as_mut()
            .ok_or_else(|| DshError::NotAuthenticated("请先登录自建服务器".into()))?;
        let now = crate::framing::now_ms();
        // Refresh if within 60 seconds of expiry
        if creds.tokens.access_token_expires_at <= now + 60_000 {
            let api = self.api.read().await.clone();
            let rotated = api
                .refresh(&creds.device_id, &creds.tokens.refresh_token)
                .await?;
            creds.tokens = rotated;
        }
        Ok((creds.tokens.access_token.clone(), creds.clone()))
    }

    pub async fn list_hosts(&self) -> Result<Vec<HostSummary>> {
        let (token, _) = self.valid_access_token().await?;
        let api = self.api.read().await.clone();
        let list: Vec<ServerHostListing> = api.list_hosts(&token).await?;
        Ok(list
            .into_iter()
            .map(|h| HostSummary {
                device_id: h.device_id,
                name: h.name,
                platform: h.platform,
                online: h.online,
                harness_version: h.harness_version,
                identity_key: None,
                fingerprint: None,
            })
            .collect())
    }

    pub async fn inspect_host(&self, host_device_id: &str) -> Result<HostSummary> {
        let (token, _) = self.valid_access_token().await?;
        let api = self.api.read().await.clone();
        let peer: AuthorizedPeer = api.get_peer(&token, host_device_id).await?;
        let fp = format_identity_fingerprint(&peer.identity_key)?;
        Ok(HostSummary {
            device_id: peer.device_id,
            name: peer.name,
            platform: peer.platform,
            online: peer.online,
            harness_version: peer.harness_version,
            identity_key: Some(peer.identity_key),
            fingerprint: Some(fp),
        })
    }

    /// Connects an end-to-end Noise IK encrypted tunnel to `host_device_id`.
    /// If `expected_fingerprint` is supplied, verifies it before completing connection.
    pub async fn connect_host(
        &self,
        host_device_id: &str,
        expected_fingerprint: Option<&str>,
    ) -> Result<Vec<String>> {
        let (token, creds) = self.valid_access_token().await?;
        let api = self.api.read().await.clone();
        let peer = api.get_peer(&token, host_device_id).await?;
        let actual_fp = format_identity_fingerprint(&peer.identity_key)?;
        if let Some(expected) = expected_fingerprint {
            if expected.trim().to_uppercase() != actual_fp {
                return Err(DshError::HostFingerprintMismatch {
                    expected: expected.to_string(),
                    actual: actual_fp,
                });
            }
        }
        let local_kp =
            IdentityKeyPair::from_base64url(&creds.private_key_b64, &creds.public_key_b64)?;
        // One control socket per device: the server would replace the old one anyway.
        self.disconnect().await;
        let session = EncryptedRelaySession::connect(
            api.origin(),
            &creds.device_id,
            &self.client_version,
            &token,
            &local_kp,
            host_device_id,
            &peer.identity_key,
        )
        .await?;
        let caps = session.capabilities.clone();
        *self.session.write().await = Some(Arc::new(session));
        Ok(caps)
    }

    pub async fn disconnect(&self) {
        if let Some(old) = self.session.write().await.take() {
            old.close().await;
        }
    }

    async fn active_session(&self) -> Result<Arc<EncryptedRelaySession>> {
        self.session
            .read()
            .await
            .clone()
            .ok_or_else(|| DshError::Disconnected("尚未连接任何电脑主机".into()))
    }

    pub async fn subscribe_events(&self) -> Result<broadcast::Receiver<HostEvent>> {
        Ok(self.active_session().await?.subscribe_events())
    }

    /// Generic DSH Host RPC call (e.g. `session/list`, `models/catalog`, `session/send`).
    pub async fn call_endpoint(&self, endpoint: &str, args: Value) -> Result<Value> {
        self.active_session()
            .await?
            .harness_call(endpoint, args)
            .await
    }

    pub async fn list_sessions(&self) -> Result<Value> {
        self.call_endpoint("session/list", json!({ "_request": {} }))
            .await
    }

    /// `session/prompt` (queued); returns the request id echoed on the user message.
    pub async fn prompt(&self, session_id: &str, text: &str) -> Result<String> {
        let request_id = Uuid::new_v4().to_string();
        self.call_endpoint(
            "session/prompt",
            json!({ "request": {
                "requestId": request_id,
                "sessionId": session_id,
                "mode": "queue",
                "content": [{ "type": "text", "text": text }],
            }}),
        )
        .await?;
        Ok(request_id)
    }

    pub async fn cancel_turn(&self, session_id: &str) -> Result<()> {
        self.call_endpoint("session/cancel", json!({ "request": { "sessionId": session_id } }))
            .await
            .map(|_| ())
    }

    pub async fn open_stream(&self, endpoint: &str, args: Value) -> Result<String> {
        self.active_session().await?.open_stream(endpoint, args).await
    }

    pub async fn close_stream(&self, stream_id: &str) -> Result<()> {
        self.active_session().await?.close_stream(stream_id).await
    }
}
