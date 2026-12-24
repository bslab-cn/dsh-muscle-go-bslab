use std::time::Duration;

use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use url::Url;

use crate::error::{DshError, Result};

/// Normalizes a self-hosted server origin (no trailing slash, no path/query).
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
    if !parsed.username().is_empty()
        || parsed.password().is_some()
        || parsed.query().is_some()
        || parsed.fragment().is_some()
        || (parsed.path() != "" && parsed.path() != "/")
    {
        return Err(DshError::InvalidServerUrl(
            "只支持纯域名或 IP 源地址（不含路径或参数）".into(),
        ));
    }
    let scheme = parsed.scheme();
    if scheme != "https" && scheme != "http" {
        return Err(DshError::InvalidServerUrl("仅支持 https/http 协议".into()));
    }
    let host = parsed
        .host_str()
        .ok_or_else(|| DshError::InvalidServerUrl("缺少主机名".into()))?;
    Ok(match parsed.port() {
        Some(port) => format!("{scheme}://{host}:{port}"),
        None => format!("{scheme}://{host}"),
    })
}

pub fn control_ws_url(server_origin: &str) -> Result<String> {
    let origin = normalize_server_url(server_origin)?;
    let ws_origin = if let Some(rest) = origin.strip_prefix("https://") {
        format!("wss://{rest}")
    } else if let Some(rest) = origin.strip_prefix("http://") {
        format!("ws://{rest}")
    } else {
        return Err(DshError::InvalidServerUrl(origin));
    };
    Ok(format!("{ws_origin}/ws/v1/connect"))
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
    pub refresh_token_expires_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ServerHostListing {
    pub device_id: String,
    pub name: String,
    pub platform: String,
    pub membership_id: String,
    #[serde(default)]
    pub online: bool,
    pub client_version: Option<String>,
    pub harness_version: Option<String>,
    pub last_seen_at: Option<u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AuthorizedPeer {
    pub device_id: String,
    pub name: String,
    pub role: String,
    pub platform: String,
    pub identity_key: String,
    pub membership_id: String,
    pub online: bool,
    pub last_seen_at: Option<u64>,
    pub client_version: Option<String>,
    pub harness_version: Option<String>,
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

    async fn request_json(
        &self,
        method: reqwest::Method,
        path: &str,
        bearer: Option<&str>,
        body: Option<Value>,
    ) -> Result<Value> {
        let url = format!("{}{path}", self.server_origin);
        let mut req = self.http.request(method, &url);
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

    pub async fn health(&self) -> Result<()> {
        let body = self
            .request_json(reqwest::Method::GET, "/health", None, None)
            .await?;
        if body.get("status").and_then(Value::as_str) != Some("ok") {
            return Err(DshError::Api {
                code: "HEALTH_FAILED".into(),
                message: format!("健康检查异常: {body}"),
                status: None,
                retryable: true,
            });
        }
        Ok(())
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
        assert!(normalize_server_url("https://203.0.113.10/bad/path").is_err());
    }
}
