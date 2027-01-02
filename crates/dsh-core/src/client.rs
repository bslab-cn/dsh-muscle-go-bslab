use std::collections::{HashMap, HashSet};
use std::net::SocketAddr;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU64, Ordering};
use std::time::Duration;

use dsh_link_proto::{DirectEndpoint, LAN_DISCOVERY_PORT, MLNK_PROTOCOL_LABEL};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::sync::{RwLock, broadcast, watch};
use uuid::Uuid;

use crate::crypto::{IdentityKeyPair, format_identity_fingerprint};
use crate::error::{DshError, Result};
use crate::lan_discover::{
    discover_lan_host_with_override, discover_lan_hosts_batch_with_override, is_lan_socket_addr,
};
use crate::mlnk_client::{
    BlobFileSummary, MuscleLinkClientSession, MuscleLinkConnectParams, PairingHint,
    SessionTransportStats, merge_and_order_endpoints, parse_direct_endpoint,
};
use crate::relay::{EncryptedRelaySession, HostEvent};
use crate::rest::{
    AttentionDigest, AuthorizedPeer, DeviceDescriptor, DeviceTokenPair, RemoteServerApi,
    ServerHostListing, normalize_server_url,
};

const MAX_CACHED_LAN_ENDPOINTS: usize = 6;
const LAN_DISCOVERY_TIMEOUT: Duration = Duration::from_millis(350);
const LAN_FIRST_CONNECT_BUDGET: Duration = Duration::from_millis(900);
const CLOUD_LIST_GRACE_WHEN_LAN_ALIVE: Duration = Duration::from_millis(2500);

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
    #[serde(default)]
    pub server_protocol: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct CachedHostProfile {
    pub device_id: String,
    pub name: String,
    pub platform: String,
    pub identity_key: String,
    pub fingerprint: String,
    #[serde(default)]
    pub harness_version: Option<String>,
    #[serde(default)]
    pub last_lan_endpoints: Vec<String>,
    #[serde(default)]
    pub updated_at_ms: u64,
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

#[derive(Clone)]
enum ActiveSession {
    MuscleLink(Arc<MuscleLinkClientSession>),
    Legacy(Arc<EncryptedRelaySession>),
}

#[derive(Clone)]
enum ProtocolProbeState {
    Unprobed,
    Legacy,
    Mlnk(RemoteServerApi),
}

fn is_auth_401(err: &DshError) -> bool {
    match err {
        DshError::Api { status: Some(401), .. } => true,
        DshError::Api { code, .. } => {
            matches!(code.as_str(), "AUTH_INVALID" | "TOKEN_REVOKED" | "AUTH_REQUIRED")
        }
        _ => false,
    }
}

pub(crate) fn filter_out_failed_endpoints(
    endpoints: Vec<DirectEndpoint>,
    failed_addrs: &HashSet<SocketAddr>,
) -> Vec<DirectEndpoint> {
    if failed_addrs.is_empty() {
        return endpoints;
    }
    endpoints
        .into_iter()
        .filter(|ep| match ep.addr.parse::<SocketAddr>() {
            Ok(addr) => !failed_addrs.contains(&addr),
            Err(_) => true,
        })
        .collect()
}

async fn wait_connect_superseded(rx: &mut watch::Receiver<u64>, my_attempt: u64) {
    if *rx.borrow() != my_attempt {
        return;
    }
    while rx.changed().await.is_ok() {
        if *rx.borrow_and_update() != my_attempt {
            return;
        }
    }
    std::future::pending::<()>().await;
}

async fn run_cancellable_connect<F, T>(
    cancel_rx: &mut watch::Receiver<u64>,
    my_attempt: u64,
    fut: F,
) -> Result<T>
where
    F: std::future::Future<Output = T>,
{
    if *cancel_rx.borrow() != my_attempt {
        return Err(PocketClient::superseded_error());
    }
    tokio::select! {
        biased;
        _ = wait_connect_superseded(cancel_rx, my_attempt) => Err(PocketClient::superseded_error()),
        out = fut => Ok(out),
    }
}

/// High-level client state owned by Rust; both CLI and Kotlin/Compose UI drive this.
pub struct PocketClient {
    device_name: String,
    client_version: String,
    api: RwLock<RemoteServerApi>,
    server_protocol: RwLock<Option<String>>,
    protocol_probe: RwLock<ProtocolProbeState>,
    probe_mutex: tokio::sync::Mutex<()>,
    pairing_hint: RwLock<Option<PairingHint>>,
    resume_lease: RwLock<Option<(String, String, u64)>>,
    cached_hosts: RwLock<HashMap<String, CachedHostProfile>>,
    lan_discovery_port: AtomicU16,
    lan_discovery_target_override: RwLock<Option<SocketAddr>>,
    creds: RwLock<Option<StoredCredentials>>,
    session: RwLock<Option<ActiveSession>>,
    cached_route: Arc<std::sync::RwLock<String>>,
    cached_native_binary: Arc<AtomicBool>,
    cached_generation: Arc<AtomicU64>,
    connect_attempt: Arc<AtomicU64>,
    connect_cancel_tx: watch::Sender<u64>,
}

impl PocketClient {
    pub fn new(server_url: Option<&str>, device_name: &str, client_version: &str) -> Result<Self> {
        let origin = normalize_server_url(server_url.unwrap_or(DEFAULT_PRIMARY_RELAY))?;
        let api = RemoteServerApi::new(&origin)?;
        let (connect_cancel_tx, _) = watch::channel(0u64);
        Ok(Self {
            device_name: device_name.to_string(),
            client_version: client_version.to_string(),
            api: RwLock::new(api),
            server_protocol: RwLock::new(None),
            protocol_probe: RwLock::new(ProtocolProbeState::Unprobed),
            probe_mutex: tokio::sync::Mutex::new(()),
            pairing_hint: RwLock::new(None),
            resume_lease: RwLock::new(None),
            cached_hosts: RwLock::new(HashMap::new()),
            lan_discovery_port: AtomicU16::new(LAN_DISCOVERY_PORT),
            lan_discovery_target_override: RwLock::new(None),
            creds: RwLock::new(None),
            session: RwLock::new(None),
            cached_route: Arc::new(std::sync::RwLock::new("offline".to_string())),
            cached_native_binary: Arc::new(AtomicBool::new(false)),
            cached_generation: Arc::new(AtomicU64::new(0)),
            connect_attempt: Arc::new(AtomicU64::new(0)),
            connect_cancel_tx,
        })
    }

    pub fn current_connect_attempt(&self) -> u64 {
        self.connect_attempt.load(Ordering::SeqCst)
    }

    fn next_connect_attempt(&self) -> u64 {
        let next = self.connect_attempt.fetch_add(1, Ordering::SeqCst) + 1;
        self.connect_cancel_tx.send_replace(next);
        next
    }

    fn superseded_error() -> DshError {
        DshError::Disconnected("连接已被更新的请求取代".into())
    }

    pub async fn restore_cached_hosts(&self, hosts: Vec<CachedHostProfile>) {
        let mut map = self.cached_hosts.write().await;
        map.clear();
        for mut host in hosts {
            let id = host.device_id.trim().to_string();
            if id.is_empty() || host.identity_key.trim().is_empty() {
                continue;
            }
            host.device_id = id.clone();
            host.last_lan_endpoints.truncate(MAX_CACHED_LAN_ENDPOINTS);
            map.insert(id, host);
        }
    }

    pub async fn export_cached_hosts(&self) -> Vec<CachedHostProfile> {
        let map = self.cached_hosts.read().await;
        let mut out: Vec<CachedHostProfile> = map.values().cloned().collect();
        out.sort_by(|a, b| b.updated_at_ms.cmp(&a.updated_at_ms).then_with(|| a.device_id.cmp(&b.device_id)));
        out
    }

    pub fn set_lan_discovery_port(&self, port: u16) {
        self.lan_discovery_port.store(port, Ordering::Release);
    }

    pub async fn set_lan_discovery_target_override(&self, addr: Option<SocketAddr>) {
        *self.lan_discovery_target_override.write().await = addr;
    }

    fn prepend_lan_endpoint_str(list: &mut Vec<String>, addr: SocketAddr) {
        if !is_lan_socket_addr(&addr) {
            return;
        }
        let s = addr.to_string();
        list.retain(|item| item != &s);
        list.insert(0, s);
        list.truncate(MAX_CACHED_LAN_ENDPOINTS);
    }

    async fn record_lan_endpoint(&self, host_device_id: &str, addr: SocketAddr) {
        if !is_lan_socket_addr(&addr) {
            return;
        }
        let mut map = self.cached_hosts.write().await;
        if let Some(entry) = map.get_mut(host_device_id) {
            Self::prepend_lan_endpoint_str(&mut entry.last_lan_endpoints, addr);
            entry.updated_at_ms = crate::framing::now_ms();
        }
    }

    async fn upsert_cached_host_from_peer(
        &self,
        peer: &AuthorizedPeer,
        fingerprint: &str,
        extra_lan_addr: Option<SocketAddr>,
    ) {
        let mut map = self.cached_hosts.write().await;
        let entry = map
            .entry(peer.device_id.clone())
            .or_insert_with(|| CachedHostProfile {
                device_id: peer.device_id.clone(),
                name: peer.name.clone(),
                platform: peer.platform.clone(),
                identity_key: peer.identity_key.clone(),
                fingerprint: fingerprint.to_string(),
                harness_version: peer.harness_version.clone(),
                last_lan_endpoints: Vec::new(),
                updated_at_ms: crate::framing::now_ms(),
            });
        entry.name = peer.name.clone();
        entry.platform = peer.platform.clone();
        entry.identity_key = peer.identity_key.clone();
        entry.fingerprint = fingerprint.to_string();
        entry.harness_version = peer.harness_version.clone();
        entry.updated_at_ms = crate::framing::now_ms();
        for ep in &peer.direct_endpoints {
            if let Ok(addr) = ep.addr.parse::<SocketAddr>()
                && is_lan_socket_addr(&addr)
            {
                let s = addr.to_string();
                if !entry.last_lan_endpoints.iter().any(|x| x == &s) {
                    entry.last_lan_endpoints.push(s);
                }
            }
        }
        if let Some(addr) = extra_lan_addr {
            Self::prepend_lan_endpoint_str(&mut entry.last_lan_endpoints, addr);
        }
        entry.last_lan_endpoints.truncate(MAX_CACHED_LAN_ENDPOINTS);
    }

    fn set_cached_session_state(&self, route: &str, native_binary: bool) -> u64 {
        let generation = self.cached_generation.fetch_add(1, Ordering::SeqCst) + 1;
        *self.cached_route.write().unwrap() = route.to_string();
        self.cached_native_binary
            .store(native_binary, Ordering::Release);
        generation
    }

    fn spawn_close_watcher(&self, mut rx: broadcast::Receiver<HostEvent>, generation: u64) {
        let cached_route = Arc::clone(&self.cached_route);
        let cached_native_binary = Arc::clone(&self.cached_native_binary);
        let cached_generation = Arc::clone(&self.cached_generation);
        tokio::spawn(async move {
            loop {
                match rx.recv().await {
                    Ok(ev) if ev.event == crate::relay::DISCONNECTED_EVENT => break,
                    Ok(_) => continue,
                    Err(broadcast::error::RecvError::Lagged(_)) => continue,
                    Err(broadcast::error::RecvError::Closed) => break,
                }
            }
            if cached_generation.load(Ordering::SeqCst) == generation {
                *cached_route.write().unwrap() = "offline".to_string();
                cached_native_binary.store(false, Ordering::Release);
            }
        });
    }

    async fn clear_pairing_token_if_matches(&self, host_device_id: &str, used_token: &str) {
        let mut guard = self.pairing_hint.write().await;
        if let Some(hint) = guard.as_mut() {
            let matches_host = hint
                .host_device_id
                .as_deref()
                .is_none_or(|id| id == host_device_id);
            if matches_host && hint.pairing_token.as_deref() == Some(used_token) {
                hint.pairing_token = None;
            }
        }
    }

    pub async fn server_origin(&self) -> String {
        self.api.read().await.origin().to_string()
    }

    pub async fn server_protocol(&self) -> Option<String> {
        self.server_protocol.read().await.clone()
    }

    pub async fn set_pairing_hint(
        &self,
        host_device_id: Option<String>,
        pairing_token: Option<String>,
        direct_endpoints: Vec<String>,
    ) {
        let host = host_device_id.and_then(|s| {
            let t = s.trim().to_string();
            if t.is_empty() { None } else { Some(t) }
        });
        let token = pairing_token.and_then(|s| {
            let t = s.trim().to_string();
            if t.is_empty() { None } else { Some(t) }
        });
        let parsed_eps: Vec<_> = direct_endpoints
            .into_iter()
            .filter_map(|raw| parse_direct_endpoint(&raw))
            .collect();

        if host.is_none() && token.is_none() && parsed_eps.is_empty() {
            *self.pairing_hint.write().await = None;
            return;
        }
        *self.pairing_hint.write().await = Some(PairingHint {
            host_device_id: host,
            pairing_token: token,
            direct_endpoints: parsed_eps,
            protocol: Some(MLNK_PROTOCOL_LABEL.to_string()),
        });
    }

    pub async fn switch_server(&self, server_url: &str) -> Result<String> {
        let origin = normalize_server_url(server_url)?;
        let new_api = RemoteServerApi::new(&origin)?;
        self.disconnect().await;
        *self.api.write().await = new_api;
        *self.server_protocol.write().await = None;
        *self.protocol_probe.write().await = ProtocolProbeState::Unprobed;
        *self.pairing_hint.write().await = None;
        self.cached_hosts.write().await.clear();
        *self.creds.write().await = None;
        Ok(origin)
    }

    pub async fn check_health(&self) -> Result<()> {
        let _guard = self.probe_mutex.lock().await;
        let api = self.api.read().await.clone();
        let (proto, eff_origin) = api.detect_server_protocol().await?;
        if proto.as_deref() == Some(MLNK_PROTOCOL_LABEL) {
            let eff_api = RemoteServerApi::new(&eff_origin)?;
            *self.server_protocol.write().await = proto;
            *self.protocol_probe.write().await = ProtocolProbeState::Mlnk(eff_api);
        } else {
            *self.server_protocol.write().await = None;
            *self.protocol_probe.write().await = ProtocolProbeState::Legacy;
        }
        Ok(())
    }

    pub async fn restore_credentials(&self, creds: StoredCredentials) -> Result<()> {
        let api = RemoteServerApi::new(&creds.server_origin)?;
        let proto = creds.server_protocol.clone();
        *self.api.write().await = api;
        *self.server_protocol.write().await = proto;
        *self.protocol_probe.write().await = ProtocolProbeState::Unprobed;
        *self.creds.write().await = Some(creds);
        Ok(())
    }

    pub async fn export_credentials(&self) -> Option<StoredCredentials> {
        self.creds.read().await.clone()
    }

    async fn ensure_protocol_detected(&self) -> Result<Option<RemoteServerApi>> {
        match self.protocol_probe.read().await.clone() {
            ProtocolProbeState::Mlnk(api) => return Ok(Some(api)),
            ProtocolProbeState::Legacy => return Ok(None),
            ProtocolProbeState::Unprobed => {}
        }

        let _guard = self.probe_mutex.lock().await;
        match self.protocol_probe.read().await.clone() {
            ProtocolProbeState::Mlnk(api) => return Ok(Some(api)),
            ProtocolProbeState::Legacy => return Ok(None),
            ProtocolProbeState::Unprobed => {}
        }

        let api = self.api.read().await.clone();
        match api.detect_server_protocol().await {
            Ok((Some(proto), eff_origin)) if proto == MLNK_PROTOCOL_LABEL => {
                let eff_api = RemoteServerApi::new(&eff_origin)?;
                *self.server_protocol.write().await = Some(proto.clone());
                if let Some(c) = self.creds.write().await.as_mut() {
                    c.server_protocol = Some(proto);
                }
                *self.protocol_probe.write().await = ProtocolProbeState::Mlnk(eff_api.clone());
                Ok(Some(eff_api))
            }
            Ok((None, _))
            | Ok((Some(_), _))
            | Err(DshError::Api {
                status: Some(404), ..
            }) => {
                *self.server_protocol.write().await = None;
                *self.protocol_probe.write().await = ProtocolProbeState::Legacy;
                Ok(None)
            }
            Err(e) => {
                // Keep Unprobed on transient network/5xx errors so reconnect retries discovery.
                Err(e)
            }
        }
    }

    async fn reauthenticate_with_device_key(
        &self,
        failed_token: &str,
        mlnk_api: &RemoteServerApi,
    ) -> Result<String> {
        let mut guard = self.creds.write().await;
        let creds = guard
            .as_mut()
            .ok_or_else(|| DshError::NotAuthenticated("请先登录自建服务器".into()))?;
        // Single-flight guard: another concurrent task already replaced the failing token.
        if creds.tokens.access_token != failed_token && !creds.tokens.access_token.is_empty() {
            return Ok(creds.tokens.access_token.clone());
        }
        let kp = IdentityKeyPair::from_base64url(&creds.private_key_b64, &creds.public_key_b64)?;
        let new_tokens = mlnk_api
            .authenticate_with_device_key(&creds.device_id, &kp)
            .await?;
        creds.tokens = new_tokens;
        creds.server_protocol = Some(MLNK_PROTOCOL_LABEL.to_string());
        Ok(creds.tokens.access_token.clone())
    }

    /// Logs into the self-hosted server with email + password and registers this client device.
    /// Automatically detects `mlnk-v1` (`dsh-relayd`, including `/mlnk` subpath) vs legacy v1.
    pub async fn login_with_password(
        &self,
        email: &str,
        password: &str,
    ) -> Result<StoredCredentials> {
        let api = self.api.read().await.clone();
        let (detected_proto, eff_origin) = match api.detect_server_protocol().await {
            Ok(res) => res,
            Err(DshError::Api {
                status: Some(404), ..
            }) => (None, api.origin().to_string()),
            Err(e) => return Err(e),
        };
        let is_mlnk = detected_proto.as_deref() == Some(MLNK_PROTOCOL_LABEL);
        let target_api = if is_mlnk {
            let eff_api = RemoteServerApi::new(&eff_origin)?;
            *self.server_protocol.write().await = detected_proto.clone();
            *self.protocol_probe.write().await = ProtocolProbeState::Mlnk(eff_api.clone());
            eff_api
        } else {
            *self.server_protocol.write().await = None;
            *self.protocol_probe.write().await = ProtocolProbeState::Legacy;
            api.clone()
        };

        let login = if is_mlnk {
            target_api.login_with_password_mlnk(email, password).await?
        } else {
            target_api.login_with_password(email, password).await?
        };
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
        let tokens = if is_mlnk {
            target_api.register_device_mlnk(&desc, &login.token).await?
        } else {
            target_api.register_device(&desc, &login.token).await?
        };
        let stored = StoredCredentials {
            server_origin: api.origin().to_string(),
            account: login.account,
            device_id,
            private_key_b64: kp.private_key_b64(),
            public_key_b64: kp.public_key_b64(),
            tokens,
            server_protocol: detected_proto,
        };
        *self.creds.write().await = Some(stored.clone());
        Ok(stored)
    }

    async fn valid_access_token(
        &self,
        mlnk_api: Option<&RemoteServerApi>,
    ) -> Result<(String, StoredCredentials)> {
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
            if let Some(m_api) = mlnk_api {
                match m_api
                    .refresh_mlnk(&creds.device_id, &creds.tokens.refresh_token)
                    .await
                {
                    Ok(rotated) => {
                        creds.tokens = rotated;
                        creds.server_protocol = Some(MLNK_PROTOCOL_LABEL.to_string());
                    }
                    Err(refresh_err) if is_auth_401(&refresh_err) => {
                        let kp = IdentityKeyPair::from_base64url(
                            &creds.private_key_b64,
                            &creds.public_key_b64,
                        )?;
                        match m_api
                            .authenticate_with_device_key(&creds.device_id, &kp)
                            .await
                        {
                            Ok(new_tokens) => {
                                creds.tokens = new_tokens;
                                creds.server_protocol = Some(MLNK_PROTOCOL_LABEL.to_string());
                            }
                            Err(_) => return Err(refresh_err),
                        }
                    }
                    Err(refresh_err) => return Err(refresh_err),
                }
            } else {
                let api = self.api.read().await.clone();
                let rotated = if creds.server_protocol.as_deref() == Some(MLNK_PROTOCOL_LABEL) {
                    api.refresh_mlnk(&creds.device_id, &creds.tokens.refresh_token)
                        .await?
                } else {
                    api.refresh(&creds.device_id, &creds.tokens.refresh_token)
                        .await?
                };
                creds.tokens = rotated;
            }
        }
        Ok((creds.tokens.access_token.clone(), creds.clone()))
    }

    pub async fn list_hosts(&self) -> Result<Vec<HostSummary>> {
        let cached_snapshot: Vec<CachedHostProfile> =
            self.cached_hosts.read().await.values().cloned().collect();
        let discovery_port = self.lan_discovery_port.load(Ordering::Acquire);
        let target_override = *self.lan_discovery_target_override.read().await;

        let cloud_fut = async {
            let mlnk_api = self.ensure_protocol_detected().await?;
            let (token, _) = self.valid_access_token(mlnk_api.as_ref()).await?;
            let list: Vec<ServerHostListing> = if let Some(m_api) = mlnk_api {
                match m_api.list_hosts_mlnk(&token).await {
                    Ok(items) => items,
                    Err(ref err) if is_auth_401(err) => {
                        let new_token = self.reauthenticate_with_device_key(&token, &m_api).await?;
                        m_api.list_hosts_mlnk(&new_token).await?
                    }
                    Err(err) => return Err(err),
                }
            } else {
                let api = self.api.read().await.clone();
                api.list_hosts(&token).await?
            };
            Ok::<Vec<ServerHostListing>, DshError>(list)
        };

        let lan_fut = async {
            if cached_snapshot.is_empty() {
                HashMap::new()
            } else {
                discover_lan_hosts_batch_with_override(
                    &cached_snapshot,
                    discovery_port,
                    target_override,
                    LAN_DISCOVERY_TIMEOUT,
                )
                .await
            }
        };

        // Run cloud list and LAN UDP hash discovery in parallel. When LAN hosts reply while
        // the cloud is blackholed/slow, cap cloud wait so home Wi-Fi never stalls.
        tokio::pin!(cloud_fut);
        tokio::pin!(lan_fut);

        let (cloud_res, lan_found) = tokio::select! {
            c = &mut cloud_fut => {
                let l = lan_fut.await;
                (c, l)
            }
            l = &mut lan_fut => {
                let c = if l.is_empty() {
                    cloud_fut.await
                } else {
                    match tokio::time::timeout(CLOUD_LIST_GRACE_WHEN_LAN_ALIVE, &mut cloud_fut).await {
                        Ok(res) => res,
                        Err(_) => Err(DshError::Timeout("云端响应超时，已显示局域网在线主机".into())),
                    }
                };
                (c, l)
            }
        };

        if !lan_found.is_empty() {
            let mut map = self.cached_hosts.write().await;
            let now = crate::framing::now_ms();
            for (device_id, addr) in &lan_found {
                if let Some(entry) = map.get_mut(device_id) {
                    Self::prepend_lan_endpoint_str(&mut entry.last_lan_endpoints, *addr);
                    entry.updated_at_ms = now;
                }
            }
        }

        let cached_by_id: HashMap<String, CachedHostProfile> = self
            .cached_hosts
            .read()
            .await
            .clone();

        match cloud_res {
            Ok(list) => {
                let mut seen = std::collections::HashSet::new();
                let mut merged: Vec<HostSummary> = list
                    .into_iter()
                    .map(|h| {
                        let lan_online = lan_found.contains_key(&h.device_id);
                        seen.insert(h.device_id.clone());
                        HostSummary {
                            device_id: h.device_id,
                            name: h.name,
                            platform: h.platform,
                            online: h.online || lan_online,
                            harness_version: h.harness_version,
                            identity_key: None,
                            fingerprint: None,
                            attention_digest: h.attention_digest,
                        }
                    })
                    .collect();
                for device_id in lan_found.keys() {
                    if seen.contains(device_id) {
                        continue;
                    }
                    if let Some(c) = cached_by_id.get(device_id) {
                        merged.push(HostSummary {
                            device_id: c.device_id.clone(),
                            name: c.name.clone(),
                            platform: c.platform.clone(),
                            online: true,
                            harness_version: c.harness_version.clone(),
                            identity_key: Some(c.identity_key.clone()),
                            fingerprint: Some(c.fingerprint.clone()),
                            attention_digest: None,
                        });
                    }
                }
                Ok(merged)
            }
            Err(cloud_err) => {
                if lan_found.is_empty() {
                    return Err(cloud_err);
                }
                let mut offline_merged = Vec::new();
                for device_id in lan_found.keys() {
                    if let Some(c) = cached_by_id.get(device_id) {
                        offline_merged.push(HostSummary {
                            device_id: c.device_id.clone(),
                            name: c.name.clone(),
                            platform: c.platform.clone(),
                            online: true,
                            harness_version: c.harness_version.clone(),
                            identity_key: Some(c.identity_key.clone()),
                            fingerprint: Some(c.fingerprint.clone()),
                            attention_digest: None,
                        });
                    }
                }
                offline_merged.sort_by(|a, b| a.device_id.cmp(&b.device_id));
                Ok(offline_merged)
            }
        }
    }

    pub async fn inspect_host(&self, host_device_id: &str) -> Result<HostSummary> {
        let cached = self.cached_hosts.read().await.get(host_device_id).cloned();
        let discovery_port = self.lan_discovery_port.load(Ordering::Acquire);
        let target_override = *self.lan_discovery_target_override.read().await;

        let cloud_fut = async {
            let mlnk_api = self.ensure_protocol_detected().await?;
            let (token, _) = self.valid_access_token(mlnk_api.as_ref()).await?;
            let peer: AuthorizedPeer = if let Some(m_api) = mlnk_api {
                match m_api.get_peer_mlnk(&token, host_device_id).await {
                    Ok(p) => p,
                    Err(ref err) if is_auth_401(err) => {
                        let new_token = self.reauthenticate_with_device_key(&token, &m_api).await?;
                        m_api.get_peer_mlnk(&new_token, host_device_id).await?
                    }
                    Err(err) => return Err(err),
                }
            } else {
                let api = self.api.read().await.clone();
                api.get_peer(&token, host_device_id).await?
            };
            Ok::<AuthorizedPeer, DshError>(peer)
        };

        let lan_cached = cached.clone();
        let lan_fut = async move {
            let c = lan_cached.as_ref()?;
            let hint_ips: Vec<std::net::IpAddr> = c
                .last_lan_endpoints
                .iter()
                .filter_map(|raw| raw.parse::<SocketAddr>().ok().map(|sa| sa.ip()))
                .collect();
            discover_lan_host_with_override(
                &c.device_id,
                &c.identity_key,
                &hint_ips,
                discovery_port,
                target_override,
                LAN_DISCOVERY_TIMEOUT,
            )
            .await
        };

        tokio::pin!(cloud_fut);
        tokio::pin!(lan_fut);

        let (cloud_res, lan_addr) = tokio::select! {
            c = &mut cloud_fut => {
                let l = lan_fut.await;
                (c, l)
            }
            l = &mut lan_fut => {
                let c = if l.is_none() {
                    cloud_fut.await
                } else {
                    match tokio::time::timeout(CLOUD_LIST_GRACE_WHEN_LAN_ALIVE, &mut cloud_fut).await {
                        Ok(res) => res,
                        Err(_) => Err(DshError::Timeout("云端响应超时，已使用局域网主机信息".into())),
                    }
                };
                (c, l)
            }
        };

        match cloud_res {
            Ok(peer) => {
                let fp = format_identity_fingerprint(&peer.identity_key)?;
                self.upsert_cached_host_from_peer(&peer, &fp, lan_addr).await;
                Ok(HostSummary {
                    device_id: peer.device_id,
                    name: peer.name,
                    platform: peer.platform,
                    online: peer.online || lan_addr.is_some(),
                    harness_version: peer.harness_version,
                    identity_key: Some(peer.identity_key),
                    fingerprint: Some(fp),
                    attention_digest: peer.attention_digest,
                })
            }
            Err(cloud_err) => {
                if let (Some(c), Some(addr)) = (cached, lan_addr) {
                    self.record_lan_endpoint(&c.device_id, addr).await;
                    Ok(HostSummary {
                        device_id: c.device_id,
                        name: c.name,
                        platform: c.platform,
                        online: true,
                        harness_version: c.harness_version,
                        identity_key: Some(c.identity_key),
                        fingerprint: Some(c.fingerprint),
                        attention_digest: None,
                    })
                } else {
                    Err(cloud_err)
                }
            }
        }
    }

    async fn close_active_session(&self, old: ActiveSession, save_resume_lease: bool) {
        match old {
            ActiveSession::MuscleLink(s) => {
                if save_resume_lease
                    && let Some(tok) = s.peer_resume_token()
                {
                    *self.resume_lease.write().await = Some((
                        s.host_device_id.clone(),
                        tok.to_string(),
                        s.last_seen_seq(),
                    ));
                }
                s.close().await;
            }
            ActiveSession::Legacy(s) => s.close().await,
        }
    }

    async fn install_mlnk_session(
        &self,
        host_device_id: &str,
        session: MuscleLinkClientSession,
        my_attempt: u64,
        cancel_rx: &mut watch::Receiver<u64>,
    ) -> Result<(Vec<String>, broadcast::Receiver<HostEvent>, u64)> {
        let saved_lease = self.resume_lease.read().await.clone();
        if let Some((saved_host, saved_tok, saved_seq)) = saved_lease
            && saved_host == host_device_id
            && session.resume_supported()
        {
            match run_cancellable_connect(
                cancel_rx,
                my_attempt,
                session.resume_session(&saved_tok, saved_seq),
            )
            .await
            {
                Ok(_) => {}
                Err(err) => {
                    session.close().await;
                    return Err(err);
                }
            }
        }
        if self.connect_attempt.load(Ordering::SeqCst) != my_attempt {
            session.close().await;
            return Err(Self::superseded_error());
        }
        if let Some(new_tok) = session.peer_resume_token() {
            *self.resume_lease.write().await = Some((
                host_device_id.to_string(),
                new_tok.to_string(),
                session.last_seen_seq(),
            ));
        }
        let caps = session.capabilities.clone();
        let route = session.route.clone();
        let mut guard = self.session.write().await;
        if self.connect_attempt.load(Ordering::SeqCst) != my_attempt {
            drop(guard);
            session.close().await;
            return Err(Self::superseded_error());
        }
        let rx = session.subscribe_events();
        let watcher_rx = session.subscribe_events();
        let old = guard.replace(ActiveSession::MuscleLink(Arc::new(session)));
        let generation = self.set_cached_session_state(&route, true);
        self.spawn_close_watcher(watcher_rx, generation);
        drop(guard);
        if let Some(old_session) = old {
            self.close_active_session(old_session, false).await;
        }
        Ok((caps, rx, my_attempt))
    }

    async fn install_legacy_session(
        &self,
        session: EncryptedRelaySession,
        my_attempt: u64,
    ) -> Result<(Vec<String>, broadcast::Receiver<HostEvent>, u64)> {
        let caps = session.capabilities.clone();
        let mut guard = self.session.write().await;
        if self.connect_attempt.load(Ordering::SeqCst) != my_attempt {
            drop(guard);
            session.close().await;
            return Err(Self::superseded_error());
        }
        let rx = session.subscribe_events();
        let watcher_rx = session.subscribe_events();
        let old = guard.replace(ActiveSession::Legacy(Arc::new(session)));
        let generation = self.set_cached_session_state("relay_legacy", false);
        self.spawn_close_watcher(watcher_rx, generation);
        drop(guard);
        if let Some(old_session) = old {
            self.close_active_session(old_session, false).await;
        }
        Ok((caps, rx, my_attempt))
    }

    /// Connects an end-to-end Noise IK encrypted tunnel to `host_device_id`.
    /// When the host is locally cached with a matching fingerprint, attempts cloud-independent
    /// LAN-first discovery + `Noise_IK` handshake BEFORE making any cloud HTTP request.
    /// Falls back transparently to cloud relay / Happy Eyeballs if LAN-first does not connect.
    pub async fn connect_host(
        &self,
        host_device_id: &str,
        expected_fingerprint: Option<&str>,
    ) -> Result<Vec<String>> {
        self.connect_host_with_events(host_device_id, expected_fingerprint)
            .await
            .map(|(caps, _, _)| caps)
    }

    /// Latest-wins atomic connect that also returns a `HostEvent` receiver bound to the
    /// exact session that won installation, plus its monotonic `attempt_id`.
    pub async fn connect_host_with_events(
        &self,
        host_device_id: &str,
        expected_fingerprint: Option<&str>,
    ) -> Result<(Vec<String>, broadcast::Receiver<HostEvent>, u64)> {
        let my_attempt = self.next_connect_attempt();
        let mut cancel_rx = self.connect_cancel_tx.subscribe();

        let (hint_is_mlnk, hint_endpoints, pairing_token) = {
            let guard = self.pairing_hint.read().await;
            if let Some(hint) = guard.as_ref() {
                let matches_host = hint
                    .host_device_id
                    .as_deref()
                    .is_none_or(|id| id == host_device_id);
                if matches_host {
                    let is_mlnk = hint.protocol.as_deref() == Some(MLNK_PROTOCOL_LABEL);
                    let eps = hint.direct_endpoints.clone();
                    let tok = hint.pairing_token.clone();
                    (is_mlnk, eps, tok)
                } else {
                    (false, Vec::new(), None)
                }
            } else {
                (false, Vec::new(), None)
            }
        };

        let mut failed_lan_addrs: HashSet<SocketAddr> = HashSet::new();

        // Fast path: True cloud-independent LAN-first connect when local creds and a matching
        // cached host profile exist. Never touches valid_access_token() or any cloud endpoint!
        let local_creds = self.creds.read().await.clone();
        let cached_host = self.cached_hosts.read().await.get(host_device_id).cloned();
        if let (Some(creds), Some(cached)) = (local_creds, cached_host) {
            let fp_ok = expected_fingerprint
                .map(|exp| exp.trim().to_uppercase() == cached.fingerprint.trim().to_uppercase())
                .unwrap_or(true);
            if fp_ok
                && let Ok(local_kp) =
                    IdentityKeyPair::from_base64url(&creds.private_key_b64, &creds.public_key_b64)
            {
                let mut candidates: Vec<DirectEndpoint> = hint_endpoints.clone();
                for raw in &cached.last_lan_endpoints {
                    if let Some(ep) = parse_direct_endpoint(raw) {
                        candidates.push(ep);
                    }
                }
                let candidate_addrs: Vec<SocketAddr> = candidates
                    .iter()
                    .filter_map(|ep| ep.addr.parse::<SocketAddr>().ok())
                    .collect();
                let discovery_port = self.lan_discovery_port.load(Ordering::Acquire);
                let target_override = *self.lan_discovery_target_override.read().await;
                let legacy_origin = self.api.read().await.origin().to_string();

                let lan_res = run_cancellable_connect(
                    &mut cancel_rx,
                    my_attempt,
                    MuscleLinkClientSession::connect_direct_first(
                        &legacy_origin,
                        &creds.device_id,
                        &self.device_name,
                        &self.client_version,
                        &local_kp,
                        host_device_id,
                        &cached.identity_key,
                        candidates,
                        pairing_token.clone(),
                        discovery_port,
                        target_override,
                        LAN_FIRST_CONNECT_BUDGET,
                    ),
                )
                .await?;

                if let Ok(session) = lan_res {
                    if self.connect_attempt.load(Ordering::SeqCst) != my_attempt {
                        session.close().await;
                        return Err(Self::superseded_error());
                    }
                    if let Some(tok) = pairing_token.as_deref() {
                        self.clear_pairing_token_if_matches(host_device_id, tok)
                            .await;
                    }
                    if let Some(addr) = session.peer_addr {
                        self.record_lan_endpoint(host_device_id, addr).await;
                    }
                    return self
                        .install_mlnk_session(host_device_id, session, my_attempt, &mut cancel_rx)
                        .await;
                } else {
                    failed_lan_addrs.extend(candidate_addrs);
                }
            }
        }

        let mlnk_api = run_cancellable_connect(
            &mut cancel_rx,
            my_attempt,
            self.ensure_protocol_detected(),
        )
        .await??;
        let (mut token, creds) = run_cancellable_connect(
            &mut cancel_rx,
            my_attempt,
            self.valid_access_token(mlnk_api.as_ref()),
        )
        .await??;
        let is_server_mlnk = mlnk_api.is_some();
        let peer = if let Some(ref m_api) = mlnk_api {
            let first = run_cancellable_connect(
                &mut cancel_rx,
                my_attempt,
                m_api.get_peer_mlnk(&token, host_device_id),
            )
            .await?;
            match first {
                Ok(p) => p,
                Err(ref err) if is_auth_401(err) => {
                    token = run_cancellable_connect(
                        &mut cancel_rx,
                        my_attempt,
                        self.reauthenticate_with_device_key(&token, m_api),
                    )
                    .await??;
                    run_cancellable_connect(
                        &mut cancel_rx,
                        my_attempt,
                        m_api.get_peer_mlnk(&token, host_device_id),
                    )
                    .await??
                }
                Err(err) => return Err(err),
            }
        } else {
            let api = self.api.read().await.clone();
            run_cancellable_connect(
                &mut cancel_rx,
                my_attempt,
                api.get_peer(&token, host_device_id),
            )
            .await??
        };
        let actual_fp = format_identity_fingerprint(&peer.identity_key)?;
        self.upsert_cached_host_from_peer(&peer, &actual_fp, None).await;
        if let Some(expected) = expected_fingerprint
            && expected.trim().to_uppercase() != actual_fp
        {
            return Err(DshError::HostFingerprintMismatch {
                expected: expected.to_string(),
                actual: actual_fp,
            });
        }
        let local_kp =
            IdentityKeyPair::from_base64url(&creds.private_key_b64, &creds.public_key_b64)?;

        let use_mlnk =
            peer.protocol.as_deref() == Some(MLNK_PROTOCOL_LABEL) || hint_is_mlnk || is_server_mlnk;
        let legacy_origin = self.api.read().await.origin().to_string();
        let connect_origin = mlnk_api
            .as_ref()
            .map(|a| a.origin().to_string())
            .unwrap_or_else(|| legacy_origin.clone());

        if use_mlnk {
            let merged_eps = filter_out_failed_endpoints(
                merge_and_order_endpoints(&peer.direct_endpoints, &hint_endpoints),
                &failed_lan_addrs,
            );
            let connect_res = run_cancellable_connect(
                &mut cancel_rx,
                my_attempt,
                MuscleLinkClientSession::connect(MuscleLinkConnectParams {
                    server_origin: &connect_origin,
                    client_device_id: &creds.device_id,
                    client_name: &self.device_name,
                    client_version: &self.client_version,
                    access_token: &token,
                    local_keys: &local_kp,
                    host_device_id,
                    host_identity_key: &peer.identity_key,
                    direct_endpoints: merged_eps,
                    pairing_token: pairing_token.clone(),
                }),
            )
            .await?;
            let session = match connect_res {
                Ok(session) => {
                    if self.connect_attempt.load(Ordering::SeqCst) != my_attempt {
                        session.close().await;
                        return Err(Self::superseded_error());
                    }
                    if let Some(tok) = pairing_token.as_deref() {
                        self.clear_pairing_token_if_matches(host_device_id, tok)
                            .await;
                    }
                    if let Some(addr) = session.peer_addr {
                        self.record_lan_endpoint(host_device_id, addr).await;
                    }
                    session
                }
                Err(err) => {
                    if let DshError::Crypto { ref code, .. } = err
                        && (code == "INVALID_PAIRING_TOKEN" || code == "KEY_MISMATCH")
                        && let Some(tok) = pairing_token.as_deref()
                    {
                        self.clear_pairing_token_if_matches(host_device_id, tok)
                            .await;
                    }
                    return Err(err);
                }
            };
            self.install_mlnk_session(host_device_id, session, my_attempt, &mut cancel_rx)
                .await
        } else {
            let session = run_cancellable_connect(
                &mut cancel_rx,
                my_attempt,
                EncryptedRelaySession::connect(
                    &legacy_origin,
                    &creds.device_id,
                    &self.client_version,
                    &token,
                    &local_kp,
                    host_device_id,
                    &peer.identity_key,
                ),
            )
            .await??;
            if self.connect_attempt.load(Ordering::SeqCst) != my_attempt {
                session.close().await;
                return Err(Self::superseded_error());
            }
            if let Some(tok) = pairing_token.as_deref() {
                self.clear_pairing_token_if_matches(host_device_id, tok)
                    .await;
            }
            self.install_legacy_session(session, my_attempt).await
        }
    }

    pub async fn disconnect(&self) {
        self.next_connect_attempt();
        self.set_cached_session_state("offline", false);
        if let Some(old) = self.session.write().await.take() {
            self.close_active_session(old, true).await;
        }
    }

    pub async fn resume_session(&self, token: &str, last_seen_seq: u64) -> Result<bool> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => s.resume_session(token, last_seen_seq).await,
            ActiveSession::Legacy(_) => Ok(false),
        }
    }

    pub async fn probe_transport_stats(&self) -> SessionTransportStats {
        match self.session.read().await.clone() {
            Some(ActiveSession::MuscleLink(s)) => s.probe_transport_stats().await,
            Some(ActiveSession::Legacy(_)) => SessionTransportStats {
                route: "relay_legacy".to_string(),
                protocol: "legacy-v1".to_string(),
                deflate_enabled: false,
                rtt_ms: None,
                tx_wire_bytes: 0,
                rx_wire_bytes: 0,
                tx_raw_bytes: 0,
                rx_raw_bytes: 0,
                resume_supported: false,
                quic_punch_supported: false,
            },
            None => SessionTransportStats {
                route: "offline".to_string(),
                protocol: "offline".to_string(),
                deflate_enabled: false,
                rtt_ms: None,
                tx_wire_bytes: 0,
                rx_wire_bytes: 0,
                tx_raw_bytes: 0,
                rx_raw_bytes: 0,
                resume_supported: false,
                quic_punch_supported: false,
            },
        }
    }

    async fn active_session(&self) -> Result<ActiveSession> {
        self.session
            .read()
            .await
            .clone()
            .ok_or_else(|| DshError::Disconnected("尚未连接任何电脑主机".into()))
    }

    pub fn active_transport_route_sync(&self) -> String {
        self.cached_route.read().unwrap().clone()
    }

    pub fn supports_native_binary_transfer_sync(&self) -> bool {
        self.cached_native_binary.load(Ordering::Acquire)
    }

    pub async fn active_transport_route(&self) -> String {
        match self.session.read().await.as_ref() {
            Some(ActiveSession::MuscleLink(s)) => {
                if s.is_closed() {
                    "offline".to_string()
                } else {
                    s.route.clone()
                }
            }
            Some(ActiveSession::Legacy(_)) => "relay_legacy".to_string(),
            None => "offline".to_string(),
        }
    }

    pub async fn supports_native_binary_transfer(&self) -> bool {
        matches!(
            self.session.read().await.as_ref(),
            Some(ActiveSession::MuscleLink(s)) if !s.is_closed()
        )
    }

    pub async fn subscribe_events(&self) -> Result<broadcast::Receiver<HostEvent>> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => Ok(s.subscribe_events()),
            ActiveSession::Legacy(s) => Ok(s.subscribe_events()),
        }
    }

    /// Generic DSH Host RPC call (e.g. `session/list`, `models/catalog`, `session/send`).
    pub async fn call_endpoint(&self, endpoint: &str, args: Value) -> Result<Value> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => s.harness_call(endpoint, args).await,
            ActiveSession::Legacy(s) => s.harness_call(endpoint, args).await,
        }
    }

    /// Top-level encrypted Noise RPC call (e.g. `attention.resolveToken`, `attention.list`, `attention.ackUnread`).
    pub async fn call_rpc(&self, method: &str, params: Value) -> Result<Value> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => {
                s.rpc_call(method, params, Duration::from_secs(15)).await
            }
            ActiveSession::Legacy(s) => s.rpc_call(method, params, Duration::from_secs(15)).await,
        }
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
        self.call_endpoint(
            "session/cancel",
            json!({ "request": { "sessionId": session_id } }),
        )
        .await
        .map(|_| ())
    }

    pub async fn open_stream_with_id(
        &self,
        stream_id: &str,
        endpoint: &str,
        args: Value,
    ) -> Result<String> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => s.open_stream_with_id(stream_id, endpoint, args).await,
            ActiveSession::Legacy(s) => s.open_stream_with_id(stream_id, endpoint, args).await,
        }
    }

    pub async fn open_stream(&self, endpoint: &str, args: Value) -> Result<String> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => s.open_stream(endpoint, args).await,
            ActiveSession::Legacy(s) => s.open_stream(endpoint, args).await,
        }
    }

    pub async fn write_stream_input(&self, stream_id: &str, payload: Value) -> Result<()> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => s.write_stream_input(stream_id, payload).await,
            ActiveSession::Legacy(_) => Err(DshError::Protocol {
                code: "STREAM_INPUT_UNSUPPORTED".into(),
                message: "legacy relay session does not support raw stream input".into(),
            }),
        }
    }

    pub async fn close_stream(&self, stream_id: &str) -> Result<()> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => s.close_stream(stream_id).await,
            ActiveSession::Legacy(s) => s.close_stream(stream_id).await,
        }
    }

    pub async fn download_blob_to_path<F>(
        &self,
        remote_path: &str,
        local_path: &str,
        resume_offset: u64,
        on_progress: F,
    ) -> Result<BlobFileSummary>
    where
        F: Fn(u64, u64) + Send + Sync + 'static,
    {
        let (_tx, rx) = tokio::sync::watch::channel(false);
        self.download_blob_to_path_cancellable(remote_path, local_path, resume_offset, rx, on_progress)
            .await
    }

    pub async fn download_blob_to_path_cancellable<F>(
        &self,
        remote_path: &str,
        local_path: &str,
        resume_offset: u64,
        cancel_rx: tokio::sync::watch::Receiver<bool>,
        on_progress: F,
    ) -> Result<BlobFileSummary>
    where
        F: Fn(u64, u64) + Send + Sync + 'static,
    {
        if *cancel_rx.borrow() {
            return Err(DshError::Rpc {
                code: "CANCELLED".into(),
                message: "下载已取消".into(),
                retryable: false,
            });
        }
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => {
                s.download_blob_to_path_cancellable(
                    remote_path,
                    local_path,
                    resume_offset,
                    cancel_rx,
                    on_progress,
                )
                .await
            }
            ActiveSession::Legacy(_) => Err(DshError::Protocol {
                code: "BLOB_UNSUPPORTED".into(),
                message: "legacy relay session does not support native binary blob transfers"
                    .into(),
            }),
        }
    }

    pub async fn reply_phone_push(&self, push_id: &str, value: Value) -> Result<()> {
        match self.active_session().await? {
            ActiveSession::MuscleLink(s) => s.reply_phone_push(push_id, value),
            ActiveSession::Legacy(_) => Err(DshError::Protocol {
                code: "PHONE_PUSH_UNSUPPORTED".into(),
                message: "legacy relay session does not support phone push".into(),
            }),
        }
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
            if let Some((k, v)) = line.split_once(':')
                && k.trim().eq_ignore_ascii_case("content-length")
            {
                content_length = v.trim().parse().unwrap_or(0);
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
                server_protocol: None,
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

    #[tokio::test]
    async fn transient_subpath_502_or_offline_never_latches_legacy() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_origin = format!("http://{addr}");

        // Phase 1: `/mlnk/health` returns 502 Bad Gateway (simulating 1s relay restart behind Caddy),
        // then Phase 2: `/mlnk/health` returns 200 mlnk-v1.
        let hits = Arc::new(AtomicUsize::new(0));
        let hits_srv = hits.clone();
        let server = tokio::spawn(async move {
            loop {
                let Ok((mut stream, _)) = listener.accept().await else {
                    break;
                };
                let hits = hits_srv.clone();
                tokio::spawn(async move {
                    let (req_line, _, _) = read_http_request(&mut stream).await;
                    if req_line.starts_with("GET /mlnk/health ") {
                        let n = hits.fetch_add(1, Ordering::SeqCst) + 1;
                        if n == 1 {
                            write_json_response(
                                &mut stream,
                                "502 Bad Gateway",
                                r#"{"error":{"code":"BAD_GATEWAY","message":"restarting"}}"#,
                            )
                            .await;
                        } else {
                            write_json_response(
                                &mut stream,
                                "200 OK",
                                r#"{"ok":true,"protocol":"mlnk-v1","version":"0.1.0"}"#,
                            )
                            .await;
                        }
                    } else if req_line.starts_with("GET /mlnk/api/v1/hosts ") {
                        write_json_response(&mut stream, "200 OK", r#"{"devices":[]}"#).await;
                    } else {
                        // Legacy `/health` returns 200 {"status":"ok"}: if probe fell through on 502,
                        // it would have falsely latched Legacy!
                        write_json_response(&mut stream, "200 OK", r#"{"status":"ok"}"#).await;
                    }
                });
            }
        });

        let client = PocketClient::new(Some(&server_origin), "TestPhone", "2.4.0").unwrap();
        let now = crate::framing::now_ms();
        client
            .restore_credentials(StoredCredentials {
                server_origin,
                account: "test@example.com".into(),
                device_id: "dev-1".into(),
                private_key_b64: "priv".into(),
                public_key_b64: "pub".into(),
                tokens: DeviceTokenPair {
                    access_token: "at_valid".into(),
                    access_token_expires_at: now + 3_600_000,
                    refresh_token: "rt_valid".into(),
                    refresh_token_expires_at: now + 86_400_000,
                },
                server_protocol: None,
            })
            .await
            .unwrap();

        // Attempt 1 hits 502 on `/mlnk/health` -> must return Err without latching Legacy.
        assert!(client.list_hosts().await.is_err());
        // Attempt 2 recovers and discovers `/mlnk` (`mlnk-v1`) cleanly!
        let hosts = client.list_hosts().await.expect("second probe must discover mlnk-v1");
        assert!(hosts.is_empty());
        assert_eq!(
            client.export_credentials().await.unwrap().server_protocol.as_deref(),
            Some(MLNK_PROTOCOL_LABEL)
        );
        server.abort();
    }

    #[test]
    fn filter_out_failed_endpoints_skips_already_tried_lan_addrs() {
        let lan_a: SocketAddr = "192.168.1.10:41234".parse().unwrap();
        let lan_b: SocketAddr = "192.168.1.20:41234".parse().unwrap();
        let v6_global: SocketAddr = "[2409:8a00::1]:41234".parse().unwrap();
        let failed: HashSet<SocketAddr> = [lan_a].into_iter().collect();

        let eps = vec![
            parse_direct_endpoint(&lan_a.to_string()).unwrap(),
            parse_direct_endpoint(&lan_b.to_string()).unwrap(),
            parse_direct_endpoint(&v6_global.to_string()).unwrap(),
        ];
        let filtered = filter_out_failed_endpoints(eps, &failed);
        let addrs: Vec<String> = filtered.into_iter().map(|e| e.addr).collect();
        assert_eq!(addrs, vec![lan_b.to_string(), v6_global.to_string()]);

        let all_failed: HashSet<SocketAddr> = [lan_a, lan_b, v6_global].into_iter().collect();
        let eps2 = vec![
            parse_direct_endpoint(&lan_a.to_string()).unwrap(),
            parse_direct_endpoint(&lan_b.to_string()).unwrap(),
            parse_direct_endpoint(&v6_global.to_string()).unwrap(),
        ];
        assert!(filter_out_failed_endpoints(eps2, &all_failed).is_empty());
    }

    #[tokio::test]
    async fn concurrent_connect_host_with_events_latest_wins_and_cancels_stale() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_origin = format!("http://{addr}");

        let slow_peer_started = Arc::new(tokio::sync::Notify::new());
        let slow_peer_started_srv = slow_peer_started.clone();

        let server = tokio::spawn(async move {
            loop {
                let Ok((mut stream, _)) = listener.accept().await else {
                    break;
                };
                let slow_peer_started = slow_peer_started_srv.clone();
                tokio::spawn(async move {
                    let (req_line, _, _) = read_http_request(&mut stream).await;
                    if req_line.starts_with("GET /mlnk/health ") {
                        write_json_response(
                            &mut stream,
                            "200 OK",
                            r#"{"ok":true,"protocol":"mlnk-v1","version":"0.1.0"}"#,
                        )
                        .await;
                    } else if req_line.starts_with("GET /mlnk/api/v1/hosts/slow-host ") {
                        slow_peer_started.notify_waiters();
                        tokio::time::sleep(Duration::from_millis(500)).await;
                        write_json_response(
                            &mut stream,
                            "500 Internal Server Error",
                            r#"{"error":{"code":"SLOW_FAIL","message":"too slow"}}"#,
                        )
                        .await;
                    } else if req_line.starts_with("GET /mlnk/api/v1/hosts/fast-host ") {
                        write_json_response(
                            &mut stream,
                            "404 Not Found",
                            r#"{"error":{"code":"PEER_NOT_FOUND","message":"fast host missing"}}"#,
                        )
                        .await;
                    } else {
                        write_json_response(
                            &mut stream,
                            "404 Not Found",
                            r#"{"error":{"code":"NOT_FOUND","message":"nope"}}"#,
                        )
                        .await;
                    }
                });
            }
        });

        let client = Arc::new(PocketClient::new(Some(&server_origin), "TestPhone", "2.6.12").unwrap());
        let now = crate::framing::now_ms();
        let kp = IdentityKeyPair::generate().unwrap();
        client
            .restore_credentials(StoredCredentials {
                server_origin,
                account: "test@example.com".into(),
                device_id: "dev-1".into(),
                private_key_b64: kp.private_key_b64(),
                public_key_b64: kp.public_key_b64(),
                tokens: DeviceTokenPair {
                    access_token: "at_valid".into(),
                    access_token_expires_at: now + 3_600_000,
                    refresh_token: "rt_valid".into(),
                    refresh_token_expires_at: now + 86_400_000,
                },
                server_protocol: Some(MLNK_PROTOCOL_LABEL.to_string()),
            })
            .await
            .unwrap();

        let c1 = client.clone();
        let slow = tokio::spawn(async move { c1.connect_host_with_events("slow-host", None).await });
        slow_peer_started.notified().await;

        let fast_res = client.connect_host_with_events("fast-host", None).await;
        assert!(matches!(fast_res, Err(DshError::Api { status: Some(404), .. })));

        // Slow attempt must be aborted immediately with superseded error rather than waiting 500ms.
        let slow_res = tokio::time::timeout(Duration::from_millis(200), slow)
            .await
            .expect("stale connect must cancel immediately")
            .unwrap();
        assert!(
            matches!(slow_res, Err(DshError::Disconnected(ref msg)) if msg.contains("取代")),
            "expected superseded Disconnected error, got {slow_res:?}"
        );
        server.abort();
    }

    #[tokio::test]
    async fn disconnect_cancels_in_flight_connect_host() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_origin = format!("http://{addr}");

        let peer_started = Arc::new(tokio::sync::Notify::new());
        let peer_started_srv = peer_started.clone();

        let server = tokio::spawn(async move {
            loop {
                let Ok((mut stream, _)) = listener.accept().await else {
                    break;
                };
                let peer_started = peer_started_srv.clone();
                tokio::spawn(async move {
                    let (req_line, _, _) = read_http_request(&mut stream).await;
                    if req_line.starts_with("GET /mlnk/health ") {
                        write_json_response(
                            &mut stream,
                            "200 OK",
                            r#"{"ok":true,"protocol":"mlnk-v1","version":"0.1.0"}"#,
                        )
                        .await;
                    } else if req_line.starts_with("GET /mlnk/api/v1/hosts/hang-host ") {
                        peer_started.notify_waiters();
                        tokio::time::sleep(Duration::from_secs(2)).await;
                    } else {
                        write_json_response(
                            &mut stream,
                            "404 Not Found",
                            r#"{"error":{"code":"NOT_FOUND","message":"nope"}}"#,
                        )
                        .await;
                    }
                });
            }
        });

        let client = Arc::new(PocketClient::new(Some(&server_origin), "TestPhone", "2.6.12").unwrap());
        let now = crate::framing::now_ms();
        let kp = IdentityKeyPair::generate().unwrap();
        client
            .restore_credentials(StoredCredentials {
                server_origin,
                account: "test@example.com".into(),
                device_id: "dev-1".into(),
                private_key_b64: kp.private_key_b64(),
                public_key_b64: kp.public_key_b64(),
                tokens: DeviceTokenPair {
                    access_token: "at_valid".into(),
                    access_token_expires_at: now + 3_600_000,
                    refresh_token: "rt_valid".into(),
                    refresh_token_expires_at: now + 86_400_000,
                },
                server_protocol: Some(MLNK_PROTOCOL_LABEL.to_string()),
            })
            .await
            .unwrap();

        let c = client.clone();
        let pending = tokio::spawn(async move { c.connect_host_with_events("hang-host", None).await });
        peer_started.notified().await;

        client.disconnect().await;

        let res = tokio::time::timeout(Duration::from_millis(200), pending)
            .await
            .expect("disconnect must abort in-flight connect immediately")
            .unwrap();
        assert!(
            matches!(res, Err(DshError::Disconnected(ref msg)) if msg.contains("取代")),
            "expected superseded Disconnected error after disconnect, got {res:?}"
        );
        assert_eq!(client.active_transport_route().await, "offline");
        server.abort();
    }
}
