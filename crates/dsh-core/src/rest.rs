use std::time::Duration;

use dsh_link_proto::{
    DirectEndpoint, IdentityKeyPair as LinkIdentityKeyPair, MLNK_PROTOCOL_LABEL,
    compute_device_challenge_proof, open_device_challenge,
};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use url::Url;

use crate::crypto::IdentityKeyPair;
use crate::error::{DshError, Result};

const SUBPATH_PROBE_TIMEOUT: Duration = Duration::from_secs(4);
const MLNK_SUBPATH: &str = "/mlnk";

/// Normalizes a self-hosted server URL (no trailing slash, allowing pure origin or `/mlnk` subpath).
pub fn normalize_server_url(input: &str) -> Result<String> {
    let mut text = input.trim().trim_end_matches('/').to_string();
    if text.is_empty() {
        return Err(DshError::InvalidServerUrl("服务器地址不能为空".into()));
    }
    if !text.contains("://") {
        text = format!("https://{text}");
    }
    let parsed = Url::parse(&text)
        .map_err(|e| DshError::InvalidServerUrl(format!("URL 格式无效: {e}")))?;
    let trimmed_path = parsed.path().trim_end_matches('/');
    if !parsed.username().is_empty()
        || parsed.password().is_some()
        || parsed.query().is_some()
        || parsed.fragment().is_some()
        || (!trimmed_path.is_empty() && trimmed_path != MLNK_SUBPATH)
    {
        return Err(DshError::InvalidServerUrl(
            "只支持纯域名/IP 源地址或 /mlnk 子路径（不含其他路径或参数）".into(),
        ));
    }
    let scheme = parsed.scheme();
    if scheme != "https" && scheme != "http" {
        return Err(DshError::InvalidServerUrl("仅支持 https/http 协议".into()));
    }
    let host = parsed
        .host_str()
        .ok_or_else(|| DshError::InvalidServerUrl("缺少主机名".into()))?;
    let path_suffix = if trimmed_path == MLNK_SUBPATH {
        MLNK_SUBPATH
    } else {
        ""
    };
    Ok(match parsed.port() {
        Some(port) => format!("{scheme}://{host}:{port}{path_suffix}"),
        None => format!("{scheme}://{host}{path_suffix}"),
    })
}

/// Returns the bare scheme://host[:port] origin with any trailing `/mlnk` subpath removed.
pub fn bare_server_origin(input: &str) -> Result<String> {
    let normalized = normalize_server_url(input)?;
    Ok(normalized
        .strip_suffix(MLNK_SUBPATH)
        .unwrap_or(&normalized)
        .to_string())
}

pub fn control_ws_url(server_origin: &str) -> Result<String> {
    let origin = bare_server_origin(server_origin)?;
    let ws_origin = http_origin_to_ws(&origin)?;
    Ok(format!("{ws_origin}/ws/v1/connect"))
}

pub fn relay_v2_connect_ws_url(server_origin: &str, host_device_id: &str) -> Result<String> {
    let origin = normalize_server_url(server_origin)?;
    let ws_origin = http_origin_to_ws(&origin)?;
    let mut url = Url::parse(&format!("{ws_origin}/ws/v2/connect"))
        .map_err(|e| DshError::InvalidServerUrl(format!("URL 格式无效: {e}")))?;
    url.query_pairs_mut()
        .append_pair("hostDeviceId", host_device_id);
    Ok(url.to_string())
}

fn http_origin_to_ws(origin: &str) -> Result<String> {
    if let Some(rest) = origin.strip_prefix("https://") {
        Ok(format!("wss://{rest}"))
    } else if let Some(rest) = origin.strip_prefix("http://") {
        Ok(format!("ws://{rest}"))
    } else {
        Err(DshError::InvalidServerUrl(origin.to_string()))
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AccountLogin {
    pub token: String,
    pub account: String,
    pub expires_at: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceDescriptor {
    pub device_id: String,
    pub name: String,
    pub role: String,
    pub platform: String,
    pub identity_key: String,
    pub client_version: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceTokenPair {
    pub access_token: String,
    pub access_token_expires_at: u64,
    pub refresh_token: String,
    #[serde(default)]
    pub refresh_token_expires_at: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AttentionDigest {
    pub revision: u64,
    #[serde(default)]
    pub pending_approvals: u32,
    #[serde(default)]
    pub pending_questions: u32,
    #[serde(default)]
    pub running_sessions: u32,
    #[serde(default)]
    pub completed_unread: u32,
    #[serde(default)]
    pub urgent_kind: Option<String>,
    #[serde(default)]
    pub urgency: String,
    #[serde(default)]
    pub attention_token: Option<String>,
    #[serde(default)]
    pub updated_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ServerHostListing {
    pub device_id: String,
    pub name: String,
    pub platform: String,
    #[serde(default)]
    pub membership_id: String,
    #[serde(default)]
    pub online: bool,
    pub client_version: Option<String>,
    pub harness_version: Option<String>,
    pub last_seen_at: Option<u64>,
    #[serde(default)]
    pub attention_digest: Option<AttentionDigest>,
    #[serde(default)]
    pub protocol: Option<String>,
    #[serde(default)]
    pub direct_endpoints: Vec<DirectEndpoint>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AuthorizedPeer {
    pub device_id: String,
    pub name: String,
    pub role: String,
    pub platform: String,
    pub identity_key: String,
    #[serde(default)]
    pub membership_id: String,
    #[serde(default)]
    pub online: bool,
    pub last_seen_at: Option<u64>,
    pub client_version: Option<String>,
    pub harness_version: Option<String>,
    #[serde(default)]
    pub attention_digest: Option<AttentionDigest>,
    #[serde(default)]
    pub protocol: Option<String>,
    #[serde(default)]
    pub direct_endpoints: Vec<DirectEndpoint>,
}

#[derive(Debug, Clone)]
pub struct RemoteServerApi {
    server_origin: String,
    http: Client,
}

impl RemoteServerApi {
    pub fn new(server_url: &str) -> Result<Self> {
        let server_origin = normalize_server_url(server_url)?;
        let http = Client::builder()
            .timeout(Duration::from_secs(12))
            .connect_timeout(Duration::from_secs(8))
            .build()
            .map_err(|e| DshError::Network(format!("初始化 HTTP 客户端失败: {e}")))?;
        Ok(Self {
            server_origin,
            http,
        })
    }

    pub fn origin(&self) -> &str {
        &self.server_origin
    }

    async fn request_json_with_timeout(
        &self,
        method: reqwest::Method,
        path: &str,
        bearer: Option<&str>,
        body: Option<Value>,
        timeout: Option<Duration>,
    ) -> Result<Value> {
        let url = format!("{}{path}", self.server_origin);
        let mut req = self.http.request(method, &url);
        if let Some(t) = timeout {
            req = req.timeout(t);
        }
        if let Some(token) = bearer {
            req = req.bearer_auth(token);
        }
        if let Some(b) = body {
            req = req.json(&b);
        }
        let resp = req
            .send()
            .await
            .map_err(|e| DshError::Network(format!("请求 {url} 失败: {e}")))?;
        let status = resp.status();
        let text = resp
            .text()
            .await
            .map_err(|e| DshError::Network(format!("读取响应失败: {e}")))?;
        let json: Value = crate::framing::parse_js_json_str(&text).unwrap_or(Value::Null);
        if !status.is_success() {
            let err_obj = json.get("error").and_then(Value::as_object);
            let code = err_obj
                .and_then(|o| o.get("code"))
                .and_then(Value::as_str)
                .unwrap_or(match status.as_u16() {
                    401 => "AUTH_INVALID",
                    403 => "PERMISSION_DENIED",
                    404 => "NOT_FOUND",
                    429 => "RATE_LIMITED",
                    _ => "REQUEST_FAILED",
                })
                .to_string();
            let message = err_obj
                .and_then(|o| o.get("message"))
                .and_then(Value::as_str)
                .map(ToString::to_string)
                .unwrap_or_else(|| format!("HTTP {} {}", status.as_u16(), text.trim()));
            let retryable = err_obj
                .and_then(|o| o.get("retryable"))
                .and_then(Value::as_bool)
                .unwrap_or(status.is_server_error() || status.as_u16() == 429);
            return Err(DshError::Api {
                code,
                message,
                status: Some(status.as_u16()),
                retryable,
            });
        }
        Ok(json)
    }

    async fn request_json(
        &self,
        method: reqwest::Method,
        path: &str,
        bearer: Option<&str>,
        body: Option<Value>,
    ) -> Result<Value> {
        self.request_json_with_timeout(method, path, bearer, body, None)
            .await
    }

    async fn health_protocol_at(&self, path: &str, timeout: Option<Duration>) -> Result<Option<String>> {
        let body = self
            .request_json_with_timeout(reqwest::Method::GET, path, None, None, timeout)
            .await?;
        let proto = body
            .get("protocol")
            .and_then(Value::as_str)
            .map(ToString::to_string);
        let ok = body.get("ok").and_then(Value::as_bool) == Some(true)
            || body.get("status").and_then(Value::as_str) == Some("ok");
        if !ok {
            return Err(DshError::Api {
                code: "HEALTH_FAILED".into(),
                message: format!("健康检查异常: {body}"),
                status: None,
                retryable: true,
            });
        }
        Ok(proto.filter(|p| p == MLNK_PROTOCOL_LABEL))
    }

    pub async fn health_protocol(&self) -> Result<Option<String>> {
        self.health_protocol_at("/health", None).await
    }

    /// Detects `mlnk-v1` vs Legacy v1 protocol and returns `(protocol, effective_mlnk_origin)`.
    /// For bare origins (e.g. `https://relay.example.com`), probes `/mlnk/health` FIRST with a fast 4s timeout
    /// so Caddy subpath coexistence works transparently without changing the user-visible server URL.
    pub async fn detect_server_protocol(&self) -> Result<(Option<String>, String)> {
        if self.server_origin.ends_with(MLNK_SUBPATH) {
            let proto = self
                .health_protocol_at("/health", Some(SUBPATH_PROBE_TIMEOUT))
                .await?;
            if proto.as_deref() == Some(MLNK_PROTOCOL_LABEL) {
                return Ok((proto, self.server_origin.clone()));
            }
            let bare = bare_server_origin(&self.server_origin)?;
            return Ok((None, bare));
        }

        match self
            .health_protocol_at("/mlnk/health", Some(SUBPATH_PROBE_TIMEOUT))
            .await
        {
            Ok(Some(proto)) if proto == MLNK_PROTOCOL_LABEL => {
                return Ok((
                    Some(MLNK_PROTOCOL_LABEL.to_string()),
                    format!("{}{}", self.server_origin, MLNK_SUBPATH),
                ));
            }
            Ok(_)
            | Err(DshError::Api {
                status: Some(400 | 401 | 403 | 404 | 405),
                ..
            }) => {}
            Err(DshError::Api {
                ref code,
                status: None,
                ..
            }) if code == "HEALTH_FAILED" => {}
            Err(transient_err) => return Err(transient_err),
        }

        let proto = self.health_protocol_at("/health", None).await?;
        Ok((proto, self.server_origin.clone()))
    }

    /// Authenticates an already-registered/pre-seeded device using its local Curve25519
    /// identity private key via one-way `Noise_N` challenge/verify (zero password required).
    pub async fn authenticate_with_device_key(
        &self,
        device_id: &str,
        kp: &IdentityKeyPair,
    ) -> Result<DeviceTokenPair> {
        let ch_body = self
            .request_json(
                reqwest::Method::POST,
                "/api/v1/auth/device-challenge",
                None,
                Some(serde_json::json!({ "deviceId": device_id })),
            )
            .await?;
        let challenge_id = ch_body
            .get("challengeId")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
            .ok_or_else(|| DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "device-challenge 响应缺少 challengeId".into(),
            })?;
        let sealed_nonce = ch_body
            .get("sealedNonce")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
            .ok_or_else(|| DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "device-challenge 响应缺少 sealedNonce".into(),
            })?;

        let link_kp = LinkIdentityKeyPair::from_base64url(
            &kp.private_key_b64(),
            &kp.public_key_b64(),
        )
        .map_err(|e| DshError::Crypto {
            code: "INVALID_KEY".into(),
            message: e.to_string(),
        })?;
        let nonce32 = open_device_challenge(&link_kp, device_id, sealed_nonce).map_err(|e| {
            DshError::Crypto {
                code: "CHALLENGE_OPEN_FAILED".into(),
                message: e.to_string(),
            }
        })?;
        let proof = compute_device_challenge_proof(&nonce32, challenge_id, device_id);

        let verify_body = self
            .request_json(
                reqwest::Method::POST,
                "/api/v1/auth/device-verify",
                None,
                Some(serde_json::json!({
                    "deviceId": device_id,
                    "challengeId": challenge_id,
                    "proof": proof,
                })),
            )
            .await?;
        let tokens = verify_body.get("tokens").cloned().unwrap_or(verify_body);
        serde_json::from_value(tokens).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("解析设备密钥认证响应失败: {e}"),
        })
    }

    pub async fn health(&self) -> Result<()> {
        self.detect_server_protocol().await.map(|_| ())
    }

    pub async fn login_with_password_mlnk(
        &self,
        email: &str,
        password: &str,
    ) -> Result<AccountLogin> {
        let body = self
            .request_json(
                reqwest::Method::POST,
                "/api/v1/auth/password/login",
                None,
                Some(serde_json::json!({
                    "email": email.trim(),
                    "password": password,
                })),
            )
            .await?;
        let token = body
            .get("sessionToken")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
            .ok_or_else(|| DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "mlnk 登录响应缺少 sessionToken".into(),
            })?
            .to_string();
        let account = body
            .get("user")
            .and_then(|u| u.get("email"))
            .and_then(Value::as_str)
            .unwrap_or_else(|| email.trim())
            .to_string();
        Ok(AccountLogin {
            token,
            account,
            expires_at: None,
        })
    }

    pub async fn register_device_mlnk(
        &self,
        device: &DeviceDescriptor,
        account_token: &str,
    ) -> Result<DeviceTokenPair> {
        let body = self
            .request_json(
                reqwest::Method::POST,
                "/api/v1/devices/register",
                Some(account_token),
                Some(serde_json::json!({
                    "device": device,
                })),
            )
            .await?;
        let tokens = body.get("tokens").cloned().unwrap_or(body);
        serde_json::from_value(tokens).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("解析 mlnk 设备注册响应失败: {e}"),
        })
    }

    pub async fn refresh_mlnk(
        &self,
        device_id: &str,
        refresh_token: &str,
    ) -> Result<DeviceTokenPair> {
        let body = self
            .request_json(
                reqwest::Method::POST,
                "/api/v1/devices/token/refresh",
                None,
                Some(serde_json::json!({
                    "deviceId": device_id,
                    "refreshToken": refresh_token,
                })),
            )
            .await?;
        let tokens = body.get("tokens").cloned().unwrap_or(body);
        serde_json::from_value(tokens).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("解析 mlnk 续期响应失败: {e}"),
        })
    }

    pub async fn list_hosts_mlnk(&self, access_token: &str) -> Result<Vec<ServerHostListing>> {
        let body = self
            .request_json(reqwest::Method::GET, "/api/v1/hosts", Some(access_token), None)
            .await?;
        let items = body
            .get("devices")
            .or_else(|| body.get("items"))
            .and_then(Value::as_array)
            .ok_or_else(|| DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "主机列表缺少 devices 字段".into(),
            })?;
        let mut hosts = Vec::new();
        for item in items {
            if let Ok(listing) = serde_json::from_value::<ServerHostListing>(item.clone()) {
                hosts.push(listing);
            }
        }
        Ok(hosts)
    }

    pub async fn get_peer_mlnk(
        &self,
        access_token: &str,
        host_device_id: &str,
    ) -> Result<AuthorizedPeer> {
        let path = format!("/api/v1/hosts/{host_device_id}");
        let body = self
            .request_json(reqwest::Method::GET, &path, Some(access_token), None)
            .await?;
        let item = body.get("device").cloned().unwrap_or(body);
        serde_json::from_value(item).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("解析 mlnk 主机详情失败: {e}"),
        })
    }

    pub async fn login_with_password(&self, email: &str, password: &str) -> Result<AccountLogin> {
        let body = self
            .request_json(
                reqwest::Method::POST,
                "/api/v1/auth/login",
                None,
                Some(serde_json::json!({
                    "email": email.trim(),
                    "password": password,
                })),
            )
            .await?;
        serde_json::from_value(body).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("解析登录响应失败: {e}"),
        })
    }

    pub async fn register_device(
        &self,
        device: &DeviceDescriptor,
        account_token: &str,
    ) -> Result<DeviceTokenPair> {
        let body = self
            .request_json(
                reqwest::Method::POST,
                "/api/v1/devices/register",
                Some(account_token),
                Some(serde_json::json!({
                    "v": 1,
                    "device": device,
                })),
            )
            .await?;
        serde_json::from_value(body).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("解析设备注册响应失败: {e}"),
        })
    }

    pub async fn refresh(&self, device_id: &str, refresh_token: &str) -> Result<DeviceTokenPair> {
        let body = self
            .request_json(
                reqwest::Method::POST,
                "/api/v1/auth/refresh",
                None,
                Some(serde_json::json!({
                    "deviceId": device_id,
                    "refreshToken": refresh_token,
                })),
            )
            .await?;
        serde_json::from_value(body).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("解析续期响应失败: {e}"),
        })
    }

    pub async fn list_hosts(&self, access_token: &str) -> Result<Vec<ServerHostListing>> {
        let body = self
            .request_json(reqwest::Method::GET, "/api/v1/devices", Some(access_token), None)
            .await?;
        let items = body
            .get("items")
            .and_then(Value::as_array)
            .ok_or_else(|| DshError::Protocol {
                code: "INVALID_MESSAGE".into(),
                message: "设备列表缺少 items 字段".into(),
            })?;
        let mut hosts = Vec::new();
        for item in items {
            if item.get("role").and_then(Value::as_str) != Some("host") {
                continue;
            }
            if let Ok(listing) = serde_json::from_value::<ServerHostListing>(item.clone()) {
                hosts.push(listing);
            }
        }
        Ok(hosts)
    }

    pub async fn get_peer(&self, access_token: &str, host_device_id: &str) -> Result<AuthorizedPeer> {
        let path = format!("/api/v1/devices/{host_device_id}");
        let mut item = self
            .request_json(reqwest::Method::GET, &path, Some(access_token), None)
            .await?;
        if item.get("online").and_then(Value::as_bool).is_none() {
            let presence_path = format!("/api/v1/devices/{host_device_id}/presence");
            let presence = self
                .request_json(reqwest::Method::GET, &presence_path, Some(access_token), None)
                .await?;
            if let Some(obj) = item.as_object_mut() {
                obj.insert(
                    "online".into(),
                    presence.get("online").cloned().unwrap_or(Value::Bool(false)),
                );
                if let Some(ls) = presence.get("lastSeenAt") {
                    obj.insert("lastSeenAt".into(), ls.clone());
                }
            }
        }
        serde_json::from_value(item).map_err(|e| DshError::Protocol {
            code: "INVALID_MESSAGE".into(),
            message: format!("解析主机详情失败: {e}"),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_urls_work() {
        assert_eq!(
            normalize_server_url("203.0.113.10/").unwrap(),
            "https://203.0.113.10"
        );
        assert_eq!(
            normalize_server_url("https://198.51.100.20///").unwrap(),
            "https://198.51.100.20"
        );
        assert_eq!(
            control_ws_url("https://203.0.113.10").unwrap(),
            "wss://203.0.113.10/ws/v1/connect"
        );
        assert_eq!(
            normalize_server_url("https://203.0.113.10/mlnk/").unwrap(),
            "https://203.0.113.10/mlnk"
        );
        assert_eq!(
            bare_server_origin("https://203.0.113.10/mlnk").unwrap(),
            "https://203.0.113.10"
        );
        assert_eq!(
            relay_v2_connect_ws_url("https://203.0.113.10/mlnk", "host-1").unwrap(),
            "wss://203.0.113.10/mlnk/ws/v2/connect?hostDeviceId=host-1"
        );
        assert_eq!(
            relay_v2_connect_ws_url("https://203.0.113.10", "host-1").unwrap(),
            "wss://203.0.113.10/ws/v2/connect?hostDeviceId=host-1"
        );
        assert!(normalize_server_url("https://203.0.113.10/bad/path").is_err());
        assert!(normalize_server_url("https://203.0.113.10/mlnk/extra").is_err());
    }

    #[test]
    fn deserialize_host_listing_and_peer_with_and_without_attention_digest() {
        let with_digest = serde_json::json!({
            "deviceId": "host-1",
            "name": "Mac Studio",
            "platform": "darwin",
            "membershipId": "mem-1",
            "online": true,
            "clientVersion": "1.0.0",
            "harnessVersion": "2.0.0",
            "lastSeenAt": 1798339852911u64,
            "attentionDigest": {
                "revision": 268,
                "pendingApprovals": 2,
                "pendingQuestions": 1,
                "runningSessions": 3,
                "completedUnread": 17,
                "urgentKind": "approval_needed",
                "urgency": "critical",
                "attentionToken": "0123456789abcdef0123456789abcdef",
                "updatedAt": 1798339852911u64
            }
        });
        let listing: ServerHostListing = serde_json::from_value(with_digest).unwrap();
        assert_eq!(
            listing.attention_digest,
            Some(AttentionDigest {
                revision: 268,
                pending_approvals: 2,
                pending_questions: 1,
                running_sessions: 3,
                completed_unread: 17,
                urgent_kind: Some("approval_needed".into()),
                urgency: "critical".into(),
                attention_token: Some("0123456789abcdef0123456789abcdef".into()),
                updated_at: 1798339852911,
            })
        );

        let without_digest = serde_json::json!({
            "deviceId": "host-2",
            "name": "Old Relay Host",
            "platform": "linux",
            "membershipId": "mem-2",
            "online": false
        });
        let legacy_listing: ServerHostListing = serde_json::from_value(without_digest).unwrap();
        assert_eq!(legacy_listing.attention_digest, None);

        let peer_with_minimal_digest = serde_json::json!({
            "deviceId": "host-3",
            "name": "Work PC",
            "role": "host",
            "platform": "win32",
            "identityKey": "pk",
            "membershipId": "mem-3",
            "online": true,
            "lastSeenAt": null,
            "clientVersion": null,
            "harnessVersion": null,
            "attentionDigest": {
                "revision": 7
            }
        });
        let peer: AuthorizedPeer = serde_json::from_value(peer_with_minimal_digest).unwrap();
        assert_eq!(
            peer.attention_digest,
            Some(AttentionDigest {
                revision: 7,
                pending_approvals: 0,
                pending_questions: 0,
                running_sessions: 0,
                completed_unread: 0,
                urgent_kind: None,
                urgency: String::new(),
                attention_token: None,
                updated_at: 0,
            })
        );

        let legacy_peer_json = serde_json::json!({
            "deviceId": "host-4",
            "name": "Legacy Peer",
            "role": "host",
            "platform": "darwin",
            "identityKey": "pk",
            "membershipId": "mem-4",
            "online": true,
            "lastSeenAt": null,
            "clientVersion": null,
            "harnessVersion": null
        });
        let legacy_peer: AuthorizedPeer = serde_json::from_value(legacy_peer_json).unwrap();
        assert_eq!(legacy_peer.attention_digest, None);
        assert_eq!(legacy_peer.protocol, None);
        assert!(legacy_peer.direct_endpoints.is_empty());

        let mlnk_peer_json = serde_json::json!({
            "deviceId": "host-5",
            "name": "MLNK Host",
            "role": "host",
            "platform": "darwin",
            "identityKey": "pk",
            "online": true,
            "protocol": "mlnk-v1",
            "directEndpoints": [
                { "addr": "192.168.1.20:9443", "family": "ipv4", "scope": "lan" },
                { "addr": "[240e::1]:9443", "family": "ipv6", "scope": "global" }
            ]
        });
        let mlnk_peer: AuthorizedPeer = serde_json::from_value(mlnk_peer_json).unwrap();
        assert_eq!(mlnk_peer.protocol.as_deref(), Some("mlnk-v1"));
        assert_eq!(mlnk_peer.direct_endpoints.len(), 2);
        assert_eq!(mlnk_peer.direct_endpoints[0].addr, "192.168.1.20:9443");
        assert_eq!(mlnk_peer.direct_endpoints[1].family, "ipv6");
    }
}
