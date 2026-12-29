use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use dsh_link_proto::{DirectEndpoint, PairingTicket};
use tokio::sync::watch;

use crate::config::HostdConfig;
use crate::direct::{DirectListeners, discover_direct_endpoints_for_scope};
use crate::handler::HostContext;
use crate::ipc::start_ipc_server;
use crate::relay_agent::spawn_relay_agent;
use crate::trust::{TrustStore, TrustedPeer};

const ENDPOINT_REFRESH_INTERVAL: Duration = Duration::from_secs(15);

pub(crate) async fn wait_shutdown(rx: &mut watch::Receiver<bool>) {
    if *rx.borrow() {
        return;
    }
    while rx.changed().await.is_ok() {
        if *rx.borrow() {
            return;
        }
    }
}

pub struct HostDaemon {
    ctx: Arc<HostContext>,
    ipc_socket_path: PathBuf,
    direct_ipv4_addr: Option<SocketAddr>,
    direct_ipv6_addr: Option<SocketAddr>,
    lan_discovery_addr: Option<SocketAddr>,
    shutdown_tx: watch::Sender<bool>,
    ipc_handle: Option<tokio::task::JoinHandle<()>>,
    endpoint_watch_handle: Option<tokio::task::JoinHandle<()>>,
    relay_handles: Vec<tokio::task::JoinHandle<()>>,
}

impl HostDaemon {
    pub async fn start(config: HostdConfig) -> anyhow::Result<Self> {
        let trust = Arc::new(TrustStore::open(&config.data_dir, config.device_id.as_deref())?);
        let ipc_socket_path = config.ipc_socket_path.clone();
        let mut relay_urls: Vec<String> = Vec::new();
        if let Some(primary) = config.relay_url.clone()
            && !primary.trim().is_empty()
        {
            relay_urls.push(primary);
        }
        for extra in &config.extra_relay_urls {
            let t = extra.trim();
            if !t.is_empty() && !relay_urls.iter().any(|u| u == t) {
                relay_urls.push(t.to_string());
            }
        }
        let relay_email = config.relay_email.clone();
        let relay_password = config.relay_password.clone();
        let relay_session_token = config.relay_session_token.clone();
        let ipv4_bind = config.direct_ipv4_bind;
        let ipv6_bind = config.direct_ipv6_bind;
        let lan_discovery_bind = config.lan_discovery_bind;
        let direct_scope = config.direct_scope;
        let advertise_loopback = config.advertise_loopback;

        let ctx = Arc::new(HostContext::new(config, trust));
        let (shutdown_tx, shutdown_rx) = watch::channel(false);

        let direct = DirectListeners::bind_and_spawn(
            ipv4_bind,
            ipv6_bind,
            lan_discovery_bind,
            direct_scope,
            advertise_loopback,
            Arc::clone(&ctx),
            shutdown_rx.clone(),
        )
        .await?;
        let direct_ipv4_addr = direct.ipv4_addr;
        let direct_ipv6_addr = direct.ipv6_addr;
        let lan_discovery_addr = direct.lan_discovery_addr;
        ctx.set_direct_listen_addrs(direct_ipv4_addr, direct_ipv6_addr);
        ctx.set_direct_endpoints(direct.endpoints);

        let endpoint_watch_handle = {
            let ctx_ep = Arc::clone(&ctx);
            let mut ep_shutdown = shutdown_rx.clone();
            tokio::spawn(async move {
                let mut tick = tokio::time::interval(ENDPOINT_REFRESH_INTERVAL);
                tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
                tick.tick().await;
                loop {
                    tokio::select! {
                        _ = wait_shutdown(&mut ep_shutdown) => break,
                        _ = tick.tick() => {
                            let latest = discover_direct_endpoints_for_scope(
                                direct_ipv4_addr,
                                direct_ipv6_addr,
                                direct_scope,
                                advertise_loopback,
                            );
                            let current = ctx_ep.direct_endpoints();
                            let same = current.len() == latest.len()
                                && current.iter().zip(latest.iter()).all(|(a, b)| {
                                    a.addr == b.addr && a.family == b.family && a.scope == b.scope
                                });
                            if !same {
                                tracing::info!(
                                    "direct endpoints changed ({} -> {}), pushing update to relays",
                                    current.len(),
                                    latest.len()
                                );
                                ctx_ep.set_direct_endpoints(latest);
                            }
                        }
                    }
                }
            })
        };

        let ipc_handle = start_ipc_server(
            &ipc_socket_path,
            Arc::clone(&ctx),
            shutdown_rx.clone(),
        )
        .await?;

        let relay_handles: Vec<tokio::task::JoinHandle<()>> = relay_urls
            .into_iter()
            .map(|url| {
                spawn_relay_agent(
                    url,
                    relay_email.clone(),
                    relay_password.clone(),
                    relay_session_token.clone(),
                    Arc::clone(&ctx),
                    shutdown_rx.clone(),
                )
            })
            .collect();

        Ok(Self {
            ctx,
            ipc_socket_path,
            direct_ipv4_addr,
            direct_ipv6_addr,
            lan_discovery_addr,
            shutdown_tx,
            ipc_handle: Some(ipc_handle),
            endpoint_watch_handle: Some(endpoint_watch_handle),
            relay_handles,
        })
    }

    pub fn device_id(&self) -> &str {
        self.ctx.trust.device_id()
    }

    pub fn identity_key_b64(&self) -> String {
        self.ctx.trust.public_key_b64()
    }

    pub fn fingerprint(&self) -> String {
        self.ctx.trust.fingerprint()
    }

    pub fn direct_ipv4_addr(&self) -> Option<SocketAddr> {
        self.direct_ipv4_addr
    }

    pub fn direct_ipv6_addr(&self) -> Option<SocketAddr> {
        self.direct_ipv6_addr
    }

    pub fn lan_discovery_addr(&self) -> Option<SocketAddr> {
        self.lan_discovery_addr
    }

    pub fn direct_endpoints(&self) -> Vec<DirectEndpoint> {
        self.ctx.direct_endpoints()
    }

    pub fn ipc_socket_path(&self) -> &Path {
        &self.ipc_socket_path
    }

    pub fn create_pairing_ticket(&self) -> PairingTicket {
        self.ctx.create_pairing_ticket()
    }

    pub fn list_peers(&self) -> Vec<TrustedPeer> {
        self.ctx.trust.list_peers()
    }

    pub fn revoke_peer(&self, device_id: &str) -> bool {
        self.ctx.revoke_peer_and_kick(device_id)
    }

    pub fn active_session_count(&self) -> usize {
        self.ctx.active_session_count()
    }

    pub fn active_sessions_info(&self) -> Vec<serde_json::Value> {
        self.ctx.active_sessions_info()
    }

    pub fn active_rescue_ptys(&self) -> usize {
        self.ctx.rescue_pty.active_count()
    }

    pub fn is_locked_down(&self) -> bool {
        self.ctx.is_locked_down()
    }

    pub fn set_lockdown(&self, enabled: bool, reason: &str) {
        self.ctx.set_lockdown(enabled, reason);
    }

    pub fn recent_audit(&self, limit: usize) -> Vec<crate::audit::AuditEntry> {
        self.ctx.audit.recent(limit)
    }

    pub async fn shutdown(mut self) {
        let _ = self.shutdown_tx.send(true);
        self.ctx.shutdown_all();
        if let Some(h) = self.ipc_handle.take() {
            let _ = h.await;
        }
        if let Some(h) = self.endpoint_watch_handle.take() {
            let _ = h.await;
        }
        for h in self.relay_handles.drain(..) {
            let _ = h.await;
        }
    }
}

impl Drop for HostDaemon {
    fn drop(&mut self) {
        let _ = self.shutdown_tx.send(true);
        self.ctx.shutdown_all();
    }
}
