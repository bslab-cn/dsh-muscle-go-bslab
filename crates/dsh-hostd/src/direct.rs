use std::collections::{HashMap, VecDeque};
use std::net::{IpAddr, Ipv6Addr, SocketAddr};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use dsh_link_proto::{
    DirectEndpoint, LAN_DISCOVERY_PACKET_LEN, MuxSession, TransportMode,
    build_lan_discovery_reply, server_handshake_stream_stealth, verify_lan_discovery_probe,
};
use socket2::{Domain, Protocol, Socket, Type};
use tokio::net::{TcpListener, UdpSocket};
use tokio::sync::{Semaphore, watch};

use crate::config::DirectScope;
use crate::daemon::wait_shutdown;
use crate::handler::HostContext;

pub const MAX_CONCURRENT_PREAUTH: usize = 16;
pub const DIRECT_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(3);
pub const RATE_LIMIT_MAX_FAILURES: usize = 8;
pub const RATE_LIMIT_WINDOW: Duration = Duration::from_secs(60);
pub const RATE_LIMIT_BAN_DURATION: Duration = Duration::from_secs(10 * 60);
pub const LAN_DISCOVERY_MAX_REPLIES_PER_SEC: usize = 30;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum RateKey {
    V4([u8; 4]),
    V6Prefix([u8; 8]),
}

impl RateKey {
    pub fn from_ip(ip: IpAddr) -> Self {
        match ip {
            IpAddr::V4(v4) => Self::V4(v4.octets()),
            IpAddr::V6(v6) => {
                if let Some(v4) = v6.to_ipv4_mapped() {
                    Self::V4(v4.octets())
                } else {
                    let octets = v6.octets();
                    let mut prefix = [0u8; 8];
                    prefix.copy_from_slice(&octets[..8]);
                    Self::V6Prefix(prefix)
                }
            }
        }
    }
}

struct RateEntry {
    failures: VecDeque<Instant>,
    banned_until: Option<Instant>,
}

/// Per-source rate limiter keyed by IPv4 `/32` or IPv6 `/64` prefix.
/// `>= 8` failed handshakes within 60s bans the source for 10 minutes.
pub struct DirectRateLimiter {
    max_failures: usize,
    window: Duration,
    ban_duration: Duration,
    entries: Mutex<HashMap<RateKey, RateEntry>>,
}

impl Default for DirectRateLimiter {
    fn default() -> Self {
        Self::new(
            RATE_LIMIT_MAX_FAILURES,
            RATE_LIMIT_WINDOW,
            RATE_LIMIT_BAN_DURATION,
        )
    }
}

impl DirectRateLimiter {
    pub fn new(max_failures: usize, window: Duration, ban_duration: Duration) -> Self {
        Self {
            max_failures,
            window,
            ban_duration,
            entries: Mutex::new(HashMap::new()),
        }
    }

    pub fn is_banned(&self, ip: IpAddr) -> bool {
        self.is_banned_at(ip, Instant::now())
    }

    pub fn is_banned_at(&self, ip: IpAddr, now: Instant) -> bool {
        let key = RateKey::from_ip(ip);
        let mut map = self.entries.lock().unwrap();
        let Some(entry) = map.get_mut(&key) else {
            return false;
        };
        if let Some(until) = entry.banned_until {
            if now < until {
                return true;
            }
            entry.banned_until = None;
            entry.failures.clear();
        }
        false
    }

    /// Records a handshake failure. Returns `true` if this failure triggered a fresh ban.
    pub fn record_failure(&self, ip: IpAddr) -> bool {
        self.record_failure_at(ip, Instant::now())
    }

    pub fn record_failure_at(&self, ip: IpAddr, now: Instant) -> bool {
        let key = RateKey::from_ip(ip);
        let mut map = self.entries.lock().unwrap();
        // Opportunistic bound to keep memory strictly capped under spoofing floods.
        if map.len() > 4096 {
            map.retain(|_, e| {
                e.banned_until.is_some_and(|u| now < u)
                    || e.failures
                        .back()
                        .is_some_and(|t| now.saturating_duration_since(*t) < self.window)
            });
        }
        let entry = map.entry(key).or_insert_with(|| RateEntry {
            failures: VecDeque::new(),
            banned_until: None,
        });
        if entry.banned_until.is_some_and(|u| now < u) {
            return false;
        }
        while let Some(&front) = entry.failures.front() {
            if now.saturating_duration_since(front) >= self.window {
                entry.failures.pop_front();
            } else {
                break;
            }
        }
        entry.failures.push_back(now);
        if entry.failures.len() >= self.max_failures {
            entry.banned_until = Some(now + self.ban_duration);
            entry.failures.clear();
            true
        } else {
            false
        }
    }

    pub fn record_success(&self, ip: IpAddr) {
        let key = RateKey::from_ip(ip);
        let mut map = self.entries.lock().unwrap();
        if let Some(entry) = map.get_mut(&key)
            && entry.banned_until.is_none()
        {
            entry.failures.clear();
        }
    }
}

pub fn is_private_or_loopback(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => v4.is_loopback() || v4.is_private() || v4.is_link_local(),
        IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                v4.is_loopback() || v4.is_private() || v4.is_link_local()
            } else {
                v6.is_loopback() || is_ipv6_ula(&v6) || is_ipv6_link_local(&v6)
            }
        }
    }
}

pub struct DirectListeners {
    pub ipv4_addr: Option<SocketAddr>,
    pub ipv6_addr: Option<SocketAddr>,
    pub lan_discovery_addr: Option<SocketAddr>,
    pub endpoints: Vec<DirectEndpoint>,
    handles: Vec<tokio::task::JoinHandle<()>>,
}

impl DirectListeners {
    #[allow(clippy::too_many_arguments)]
    pub async fn bind_and_spawn(
        ipv4_bind: Option<SocketAddr>,
        ipv6_bind: Option<SocketAddr>,
        lan_discovery_bind: Option<SocketAddr>,
        direct_scope: DirectScope,
        advertise_loopback: bool,
        ctx: Arc<HostContext>,
        shutdown: watch::Receiver<bool>,
    ) -> anyhow::Result<Self> {
        let mut ipv4_addr = None;
        let mut ipv6_addr = None;
        let mut lan_discovery_addr = None;
        let mut handles = Vec::new();
        let preauth_sem = Arc::new(Semaphore::new(MAX_CONCURRENT_PREAUTH));
        let rate_limiter = Arc::new(DirectRateLimiter::default());

        if let Some(addr) = ipv4_bind {
            let listener = bind_tcp_socket(addr, false)?;
            let local = listener.local_addr()?;
            ipv4_addr = Some(local);
            let ctx_c = Arc::clone(&ctx);
            let stop_c = shutdown.clone();
            let sem_c = Arc::clone(&preauth_sem);
            let rl_c = Arc::clone(&rate_limiter);
            handles.push(tokio::spawn(accept_loop(
                listener,
                direct_scope,
                sem_c,
                rl_c,
                ctx_c,
                stop_c,
            )));

            if let Some(udp_bind) = lan_discovery_bind {
                match bind_udp_discovery_socket(udp_bind) {
                    Ok(udp_socket) => {
                        let local_udp = udp_socket.local_addr()?;
                        lan_discovery_addr = Some(local_udp);
                        let ctx_u = Arc::clone(&ctx);
                        let stop_u = shutdown.clone();
                        handles.push(tokio::spawn(lan_discovery_loop(
                            udp_socket,
                            local.port(),
                            ctx_u,
                            stop_u,
                        )));
                    }
                    Err(e) => {
                        tracing::warn!(
                            "LAN UDP discovery responder failed to bind on {udp_bind}: {e}"
                        );
                    }
                }
            }
        }

        if let Some(addr) = ipv6_bind {
            // In Zero-Trust `lan-only` mode, never bind unspecified `[::]` for permanent public IPv6 TCP.
            let skip_public_v6 =
                direct_scope == DirectScope::LanOnly && !is_private_or_loopback(addr.ip());
            if skip_public_v6 {
                tracing::info!(
                    "direct_scope=lan-only: skipping public IPv6 TCP listener on {addr} (0 permanent public ports open)"
                );
            } else {
                match bind_tcp_socket(addr, true) {
                    Ok(listener) => {
                        let local = listener.local_addr()?;
                        ipv6_addr = Some(local);
                        let ctx_c = Arc::clone(&ctx);
                        let stop_c = shutdown.clone();
                        let sem_c = Arc::clone(&preauth_sem);
                        let rl_c = Arc::clone(&rate_limiter);
                        handles.push(tokio::spawn(accept_loop(
                            listener,
                            direct_scope,
                            sem_c,
                            rl_c,
                            ctx_c,
                            stop_c,
                        )));
                    }
                    Err(e) => {
                        tracing::warn!("IPv6 direct listener failed to bind on {addr}: {e}");
                    }
                }
            }
        }

        let endpoints =
            discover_direct_endpoints_for_scope(ipv4_addr, ipv6_addr, direct_scope, advertise_loopback);
        Ok(Self {
            ipv4_addr,
            ipv6_addr,
            lan_discovery_addr,
            endpoints,
            handles,
        })
    }

    pub async fn wait(self) {
        for h in self.handles {
            let _ = h.await;
        }
    }
}

fn bind_udp_discovery_socket(addr: SocketAddr) -> anyhow::Result<UdpSocket> {
    if !addr.is_ipv4() {
        anyhow::bail!("LAN discovery socket must be IPv4");
    }
    let socket = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
    socket.set_reuse_address(true)?;
    socket.set_nonblocking(true)?;
    socket.bind(&addr.into())?;
    let std_socket: std::net::UdpSocket = socket.into();
    Ok(UdpSocket::from_std(std_socket)?)
}

async fn lan_discovery_loop(
    socket: UdpSocket,
    tcp_port: u16,
    ctx: Arc<HostContext>,
    mut shutdown: watch::Receiver<bool>,
) {
    let my_device_id = ctx.trust.device_id().to_string();
    let my_pubkey_b64 = ctx.trust.public_key_b64();
    let mut buf = [0u8; 256];
    let mut window_start = Instant::now();
    let mut replies_in_window: usize = 0;

    loop {
        if *shutdown.borrow() {
            break;
        }
        tokio::select! {
            _ = wait_shutdown(&mut shutdown) => break,
            res = socket.recv_from(&mut buf) => {
                let Ok((n, peer)) = res else {
                    continue;
                };
                // Zero-Trust stealth: silently drop everything during lockdown or from non-LAN peers.
                if ctx.is_locked_down() || !is_private_or_loopback(peer.ip()) {
                    continue;
                }
                if n != LAN_DISCOVERY_PACKET_LEN {
                    continue;
                }
                let Some(nonce) = verify_lan_discovery_probe(&buf[..n], &my_device_id, &my_pubkey_b64) else {
                    continue;
                };
                let now = Instant::now();
                if now.saturating_duration_since(window_start) >= Duration::from_secs(1) {
                    window_start = now;
                    replies_in_window = 0;
                }
                if replies_in_window >= LAN_DISCOVERY_MAX_REPLIES_PER_SEC {
                    continue;
                }
                replies_in_window += 1;
                let reply = build_lan_discovery_reply(&my_device_id, &my_pubkey_b64, nonce, tcp_port);
                let _ = socket.send_to(&reply, peer).await;
            }
        }
    }
}

fn bind_tcp_socket(addr: SocketAddr, ipv6_only: bool) -> anyhow::Result<TcpListener> {
    let domain = match addr {
        SocketAddr::V4(_) => Domain::IPV4,
        SocketAddr::V6(_) => Domain::IPV6,
    };
    let socket = Socket::new(domain, Type::STREAM, Some(Protocol::TCP))?;
    socket.set_reuse_address(true)?;
    let _ = socket.set_send_buffer_size(2 * 1024 * 1024);
    let _ = socket.set_recv_buffer_size(2 * 1024 * 1024);
    if ipv6_only && addr.is_ipv6() {
        socket.set_only_v6(true)?;
    }
    socket.set_nonblocking(true)?;
    socket.bind(&addr.into())?;
    socket.listen(128)?;
    let std_listener: std::net::TcpListener = socket.into();
    Ok(TcpListener::from_std(std_listener)?)
}

async fn accept_loop(
    listener: TcpListener,
    direct_scope: DirectScope,
    preauth_sem: Arc<Semaphore>,
    rate_limiter: Arc<DirectRateLimiter>,
    ctx: Arc<HostContext>,
    mut shutdown: watch::Receiver<bool>,
) {
    loop {
        if *shutdown.borrow() {
            break;
        }
        tokio::select! {
            _ = wait_shutdown(&mut shutdown) => break,
            res = listener.accept() => {
                let Ok((mut stream, peer)) = res else {
                    continue;
                };
                let peer_ip = peer.ip();
                let is_lan = is_private_or_loopback(peer_ip);
                // Zero-Trust: in lan-only mode silently drop non-LAN/non-loopback peers immediately.
                if direct_scope == DirectScope::LanOnly && !is_lan {
                    drop(stream);
                    continue;
                }
                // Drop banned sources BEFORE reading 1 byte or doing any Noise crypto.
                if rate_limiter.is_banned(peer_ip) {
                    drop(stream);
                    continue;
                }
                // Drop silently when pre-auth concurrency budget is exhausted.
                let Ok(permit) = preauth_sem.clone().try_acquire_owned() else {
                    drop(stream);
                    continue;
                };
                let _ = stream.set_nodelay(true);
                let sock_ref = socket2::SockRef::from(&stream);
                let _ = sock_ref.set_send_buffer_size(2 * 1024 * 1024);
                let _ = sock_ref.set_recv_buffer_size(2 * 1024 * 1024);
                let ctx_c = Arc::clone(&ctx);
                let rl_c = Arc::clone(&rate_limiter);
                tokio::spawn(async move {
                    let _permit = permit;
                    let session_uid = ctx_c.next_session_uid();
                    let ctx_auth = Arc::clone(&ctx_c);
                    let route = if peer.is_ipv6() {
                        "direct_ipv6"
                    } else {
                        "direct_lan"
                    };
                    let peer_str = peer.to_string();
                    let outcome = match server_handshake_stream_stealth(
                        &mut stream,
                        ctx_c.trust.identity(),
                        DIRECT_HANDSHAKE_TIMEOUT,
                        move |meta, remote_pk, secret| {
                            if meta.mode != TransportMode::Direct {
                                return Err((
                                    "MODE_MISMATCH".into(),
                                    "expected direct transport mode".into(),
                                ));
                            }
                            // Zero public pairing: disallow pairing tokens on non-LAN direct peers.
                            ctx_auth.authorize_handshake_ext(
                                session_uid,
                                meta,
                                remote_pk,
                                secret,
                                is_lan,
                            )
                        },
                    )
                    .await
                    {
                        Ok(o) => {
                            rl_c.record_success(peer_ip);
                            o
                        }
                        Err(e) => {
                            let newly_banned = rl_c.record_failure(peer_ip);
                            ctx_c.audit.record(
                                "handshake.denied",
                                None,
                                None,
                                Some(route),
                                Some(&peer_str),
                                Some(&e.to_string()),
                            );
                            if newly_banned {
                                ctx_c.audit.record(
                                    "rate_limit.banned",
                                    None,
                                    None,
                                    Some(route),
                                    Some(&peer_str),
                                    Some("8 failed handshakes in 60s; banned 10m"),
                                );
                            }
                            tracing::debug!("direct stealth handshake dropped: {e}");
                            return;
                        }
                    };
                    drop(_permit);
                    let client_device_id = outcome.meta.client_device_id.clone();
                    let client_name = outcome.secret.client_name.clone();
                    ctx_c.audit.record(
                        "handshake.ok",
                        Some(&client_device_id),
                        client_name.as_deref(),
                        Some(route),
                        Some(&peer_str),
                        None,
                    );
                    let handler = Arc::new(crate::handler::HostMuxHandler::new(
                        Arc::clone(&ctx_c),
                        session_uid,
                    ));
                    let session = MuxSession::from_stream(stream, outcome, false, handler);
                    ctx_c.register_session_entry(
                        session_uid,
                        session,
                        client_device_id,
                        client_name,
                        route.to_string(),
                        Some(peer_str),
                    );
                });
            }
        }
    }
}

pub fn discover_direct_endpoints(
    ipv4_bound: Option<SocketAddr>,
    ipv6_bound: Option<SocketAddr>,
    advertise_loopback: bool,
) -> Vec<DirectEndpoint> {
    discover_direct_endpoints_for_scope(ipv4_bound, ipv6_bound, DirectScope::All, advertise_loopback)
}

pub fn discover_direct_endpoints_for_scope(
    ipv4_bound: Option<SocketAddr>,
    ipv6_bound: Option<SocketAddr>,
    direct_scope: DirectScope,
    advertise_loopback: bool,
) -> Vec<DirectEndpoint> {
    let mut endpoints = Vec::new();
    let if_addrs = list_interface_addrs();

    if let Some(bound) = ipv4_bound {
        let port = bound.port();
        if bound.ip().is_unspecified() {
            for ip in &if_addrs {
                if let IpAddr::V4(v4) = ip
                    && !v4.is_loopback()
                    && !v4.is_link_local()
                    && !v4.is_unspecified()
                {
                    if direct_scope == DirectScope::LanOnly && !v4.is_private() {
                        continue;
                    }
                    let scope = if v4.is_private() { "lan" } else { "global" };
                    endpoints.push(DirectEndpoint {
                        addr: format!("{v4}:{port}"),
                        family: "ipv4".into(),
                        scope: scope.into(),
                    });
                }
            }
        } else if (!bound.ip().is_loopback() || advertise_loopback)
            && (direct_scope == DirectScope::All || is_private_or_loopback(bound.ip()))
        {
            let scope = match bound.ip() {
                IpAddr::V4(v4) if v4.is_private() || v4.is_loopback() => "lan",
                _ => "global",
            };
            endpoints.push(DirectEndpoint {
                addr: format!("{}:{port}", bound.ip()),
                family: "ipv4".into(),
                scope: scope.into(),
            });
        }
    }

    if let Some(bound) = ipv6_bound {
        let port = bound.port();
        if bound.ip().is_unspecified() {
            for ip in &if_addrs {
                if let IpAddr::V6(v6) = ip
                    && !v6.is_loopback()
                    && !v6.is_unspecified()
                    && !v6.is_multicast()
                    && !is_ipv6_link_local(v6)
                {
                    if direct_scope == DirectScope::LanOnly && !is_ipv6_ula(v6) {
                        continue;
                    }
                    let scope = if is_ipv6_ula(v6) { "lan" } else { "global" };
                    endpoints.push(DirectEndpoint {
                        addr: format!("[{v6}]:{port}"),
                        family: "ipv6".into(),
                        scope: scope.into(),
                    });
                }
            }
        } else if (!bound.ip().is_loopback() || advertise_loopback)
            && (direct_scope == DirectScope::All || is_private_or_loopback(bound.ip()))
        {
            let scope = match bound.ip() {
                IpAddr::V6(v6) if v6.is_loopback() || is_ipv6_ula(&v6) => "lan",
                _ => "global",
            };
            endpoints.push(DirectEndpoint {
                addr: format!("[{}]:{port}", bound.ip()),
                family: "ipv6".into(),
                scope: scope.into(),
            });
        }
    }

    endpoints.dedup_by(|a, b| a.addr == b.addr);
    endpoints
}

fn is_ipv6_link_local(v6: &Ipv6Addr) -> bool {
    (v6.segments()[0] & 0xffc0) == 0xfe80
}

fn is_ipv6_ula(v6: &Ipv6Addr) -> bool {
    (v6.segments()[0] & 0xfe00) == 0xfc00
}

#[cfg(unix)]
fn list_interface_addrs() -> Vec<IpAddr> {
    let mut out = Vec::new();
    let mut ifap: *mut libc::ifaddrs = std::ptr::null_mut();
    if unsafe { libc::getifaddrs(&mut ifap) } != 0 {
        return out;
    }
    let mut cur = ifap;
    while !cur.is_null() {
        let ifa = unsafe { &*cur };
        if !ifa.ifa_addr.is_null() {
            let family = unsafe { (*ifa.ifa_addr).sa_family as i32 };
            if family == libc::AF_INET {
                let sin = unsafe { &*(ifa.ifa_addr as *const libc::sockaddr_in) };
                let ip = std::net::Ipv4Addr::from(u32::from_be(sin.sin_addr.s_addr));
                out.push(IpAddr::V4(ip));
            } else if family == libc::AF_INET6 {
                let sin6 = unsafe { &*(ifa.ifa_addr as *const libc::sockaddr_in6) };
                let ip = Ipv6Addr::from(sin6.sin6_addr.s6_addr);
                out.push(IpAddr::V6(ip));
            }
        }
        cur = ifa.ifa_next;
    }
    unsafe {
        libc::freeifaddrs(ifap);
    }
    out
}

#[cfg(windows)]
fn list_interface_addrs() -> Vec<IpAddr> {
    // Non-sending UDP connect() probes return exact kernel-chosen local LAN IPv4
    // and global IPv6 source addresses with zero C FFI dependencies.
    let mut out = Vec::new();
    let probes = [
        ("0.0.0.0:0", "192.0.2.1:80"),
        ("0.0.0.0:0", "10.255.255.254:80"),
        ("[::]:0", "[2001:db8::1]:80"),
        ("[::]:0", "[2400:3200::1]:53"),
    ];
    for (bind_addr, target) in probes {
        if let Ok(sock) = std::net::UdpSocket::bind(bind_addr)
            && sock.connect(target).is_ok()
            && let Ok(local) = sock.local_addr()
        {
            let ip = local.ip();
            if !ip.is_unspecified() && !out.contains(&ip) {
                out.push(ip);
            }
        }
    }
    out
}

#[cfg(not(any(unix, windows)))]
fn list_interface_addrs() -> Vec<IpAddr> {
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rate_limiter_bans_ipv4_and_ipv6_slash_64_prefix() {
        let rl = DirectRateLimiter::new(8, Duration::from_secs(60), Duration::from_secs(600));
        let start = Instant::now();
        let v6_a: IpAddr = "240e:3b0:1234:5678::1".parse().unwrap();
        let v6_b: IpAddr = "240e:3b0:1234:5678:aaaa:bbbb:cccc:dddd".parse().unwrap();
        let v6_other: IpAddr = "240e:3b0:1234:9999::1".parse().unwrap();

        for i in 0..7 {
            let ip = if i % 2 == 0 { v6_a } else { v6_b };
            assert!(!rl.record_failure_at(ip, start + Duration::from_secs(i)));
            assert!(!rl.is_banned_at(v6_a, start + Duration::from_secs(i)));
        }
        // 8th failure from the same /64 bans the entire /64 prefix for 10 minutes.
        assert!(rl.record_failure_at(v6_b, start + Duration::from_secs(8)));
        assert!(rl.is_banned_at(v6_a, start + Duration::from_secs(30)));
        assert!(rl.is_banned_at(v6_b, start + Duration::from_secs(599)));
        assert!(!rl.is_banned_at(v6_other, start + Duration::from_secs(30)));
        // Ban expires after 10 minutes.
        assert!(!rl.is_banned_at(v6_a, start + Duration::from_secs(609)));

        // IPv4-mapped IPv6 maps to the exact same RateKey as IPv4.
        let v4: IpAddr = "203.0.113.42".parse().unwrap();
        let v4_mapped: IpAddr = "::ffff:203.0.113.42".parse().unwrap();
        assert_eq!(RateKey::from_ip(v4), RateKey::from_ip(v4_mapped));
    }

    #[test]
    fn lan_only_scope_classifies_private_and_public_ips() {
        assert!(is_private_or_loopback("127.0.0.1".parse().unwrap()));
        assert!(is_private_or_loopback("192.168.1.5".parse().unwrap()));
        assert!(is_private_or_loopback("10.0.0.2".parse().unwrap()));
        assert!(is_private_or_loopback("::1".parse().unwrap()));
        assert!(is_private_or_loopback("fd00::1".parse().unwrap()));
        assert!(!is_private_or_loopback("240e:3b0::1".parse().unwrap()));
        assert!(!is_private_or_loopback("203.0.113.5".parse().unwrap()));
        assert!(!is_private_or_loopback("::ffff:203.0.113.5".parse().unwrap()));
    }
}
