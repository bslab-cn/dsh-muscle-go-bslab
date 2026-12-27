use std::sync::Arc;

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::sync::{RwLock, broadcast};
use uuid::Uuid;

use crate::crypto::{IdentityKeyPair, format_identity_fingerprint};
use crate::error::{DshError, Result};
use crate::relay::{EncryptedRelaySession, HostEvent};
use crate::rest::{
    AttentionDigest, AuthorizedPeer, DeviceDescriptor, DeviceTokenPair, RemoteServerApi,
    ServerHostListing, normalize_server_url,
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
    pub attention_digest: Option<AttentionDigest>,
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
        {
            let guard = self.creds.read().await;
            let creds = guard
                .as_ref()
                .ok_or_else(|| DshError::NotAuthenticated("请先登录自建服务器".into()))?;
            let now = crate::framing::now_ms();
            // Fast path: reuse valid token under shared read lock (refresh if within 60s of expiry).
            if creds.tokens.access_token_expires_at > now.saturating_add(60_000) {
                return Ok((creds.tokens.access_token.clone(), creds.clone()));
            }
        }

        // Single-flight rotation under exclusive write lock with double-checked expiry.
        let mut guard = self.creds.write().await;
        let creds = guard
            .as_mut()
            .ok_or_else(|| DshError::NotAuthenticated("请先登录自建服务器".into()))?;
        let now = crate::framing::now_ms();
        if creds.tokens.access_token_expires_at <= now.saturating_add(60_000) {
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
                attention_digest: h.attention_digest,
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
            attention_digest: peer.attention_digest,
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

    /// Top-level encrypted Noise RPC call (e.g. `attention.resolveToken`, `attention.list`, `attention.ackUnread`).
    pub async fn call_rpc(&self, method: &str, params: Value) -> Result<Value> {
        self.active_session()
            .await?
            .rpc_call(method, params, std::time::Duration::from_secs(15))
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

    pub async fn open_stream_with_id(
        &self,
        stream_id: &str,
        endpoint: &str,
        args: Value,
    ) -> Result<String> {
        self.active_session()
            .await?
            .open_stream_with_id(stream_id, endpoint, args)
            .await
    }

    pub async fn open_stream(&self, endpoint: &str, args: Value) -> Result<String> {
        self.active_session().await?.open_stream(endpoint, args).await
    }

    pub async fn close_stream(&self, stream_id: &str) -> Result<()> {
        self.active_session().await?.close_stream(stream_id).await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::time::Duration;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    async fn read_http_request(stream: &mut tokio::net::TcpStream) -> (String, String, Vec<u8>) {
        let mut buf = Vec::with_capacity(4096);
        let mut chunk = [0u8; 2048];
        let header_end = loop {
            let n = stream.read(&mut chunk).await.expect("read request headers");
            assert!(n > 0, "unexpected EOF while reading headers");
            buf.extend_from_slice(&chunk[..n]);
            if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
                break pos + 4;
            }
        };
        let header_str = String::from_utf8_lossy(&buf[..header_end]).to_string();
        let mut lines = header_str.split("\r\n");
        let request_line = lines.next().unwrap_or_default().to_string();
        let mut content_length = 0usize;
        for line in lines {
            if let Some((k, v)) = line.split_once(':') {
                if k.trim().eq_ignore_ascii_case("content-length") {
                    content_length = v.trim().parse().unwrap_or(0);
                }
            }
        }
        let mut body = buf[header_end..].to_vec();
        while body.len() < content_length {
            let n = stream.read(&mut chunk).await.expect("read request body");
            assert!(n > 0, "unexpected EOF while reading body");
            body.extend_from_slice(&chunk[..n]);
        }
        body.truncate(content_length);
        (request_line, header_str, body)
    }

    async fn write_json_response(
        stream: &mut tokio::net::TcpStream,
        status_line: &str,
        body: &str,
    ) {
        let resp = format!(
            "HTTP/1.1 {status_line}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
            body.len()
        );
        stream.write_all(resp.as_bytes()).await.expect("write response");
        let _ = stream.shutdown().await;
    }

    #[tokio::test]
    async fn concurrent_requests_single_flight_refresh_and_use_fast_path() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_origin = format!("http://{addr}");

        let refresh_hits = Arc::new(AtomicUsize::new(0));
        let hosts_hits = Arc::new(AtomicUsize::new(0));
        let refresh_hits_srv = refresh_hits.clone();
        let hosts_hits_srv = hosts_hits.clone();

        let server = tokio::spawn(async move {
            loop {
                let Ok((mut stream, _)) = listener.accept().await else {
                    break;
                };
                let refresh_hits = refresh_hits_srv.clone();
                let hosts_hits = hosts_hits_srv.clone();
                tokio::spawn(async move {
                    let (req_line, headers, body) = read_http_request(&mut stream).await;
                    if req_line.starts_with("POST /api/v1/auth/refresh ") {
                        let parsed: Value = serde_json::from_slice(&body).unwrap_or(Value::Null);
                        let rt = parsed
                            .get("refreshToken")
                            .and_then(Value::as_str)
                            .unwrap_or("");
                        let hit = refresh_hits.fetch_add(1, Ordering::SeqCst) + 1;
                        if hit == 1 && rt == "rt_initial" {
                            tokio::time::sleep(Duration::from_millis(25)).await;
                            let now = crate::framing::now_ms();
                            let payload = json!({
                                "accessToken": "at_rotated",
                                "accessTokenExpiresAt": now + 3_600_000,
                                "refreshToken": "rt_rotated",
                                "refreshTokenExpiresAt": now + 86_400_000,
                            })
                            .to_string();
                            write_json_response(&mut stream, "200 OK", &payload).await;
                        } else {
                            let err = json!({
                                "error": {
                                    "code": "AUTH_INVALID",
                                    "message": "refresh token replayed or revoked"
                                }
                            })
                            .to_string();
                            write_json_response(&mut stream, "401 Unauthorized", &err).await;
                        }
                    } else if req_line.starts_with("GET /api/v1/devices ") {
                        assert!(
                            headers
                                .lines()
                                .any(|l| l.eq_ignore_ascii_case("authorization: Bearer at_rotated")),
                            "expected rotated bearer token, got headers: {headers}"
                        );
                        hosts_hits.fetch_add(1, Ordering::SeqCst);
                        let payload = json!({ "items": [] }).to_string();
                        write_json_response(&mut stream, "200 OK", &payload).await;
                    } else {
                        let err = json!({
                            "error": { "code": "NOT_FOUND", "message": req_line }
                        })
                        .to_string();
                        write_json_response(&mut stream, "404 Not Found", &err).await;
                    }
                });
            }
        });

        let client = Arc::new(PocketClient::new(Some(&server_origin), "TestPhone", "2.0.2").unwrap());
        let now = crate::framing::now_ms();
        client
            .restore_credentials(StoredCredentials {
                server_origin,
                account: "test@example.com".into(),
                device_id: "dev-1".into(),
                private_key_b64: "priv".into(),
                public_key_b64: "pub".into(),
                tokens: DeviceTokenPair {
                    access_token: "at_expiring".into(),
                    access_token_expires_at: now + 5_000,
                    refresh_token: "rt_initial".into(),
                    refresh_token_expires_at: now + 86_400_000,
                },
            })
            .await
            .unwrap();

        let mut wave1 = Vec::with_capacity(16);
        for _ in 0..16 {
            let c = client.clone();
            wave1.push(tokio::spawn(async move { c.list_hosts().await }));
        }
        for handle in wave1 {
            let hosts = handle.await.unwrap().expect("list_hosts wave1 should succeed");
            assert!(hosts.is_empty());
        }
        assert_eq!(refresh_hits.load(Ordering::SeqCst), 1);
        assert_eq!(hosts_hits.load(Ordering::SeqCst), 16);
        let exported = client.export_credentials().await.unwrap();
        assert_eq!(exported.tokens.refresh_token, "rt_rotated");
        assert_eq!(exported.tokens.access_token, "at_rotated");

        let mut wave2 = Vec::with_capacity(8);
        for _ in 0..8 {
            let c = client.clone();
            wave2.push(tokio::spawn(async move { c.list_hosts().await }));
        }
        for handle in wave2 {
            let hosts = handle.await.unwrap().expect("list_hosts wave2 should succeed");
            assert!(hosts.is_empty());
        }
        assert_eq!(refresh_hits.load(Ordering::SeqCst), 1);
        assert_eq!(hosts_hits.load(Ordering::SeqCst), 24);

        server.abort();
    }
}
