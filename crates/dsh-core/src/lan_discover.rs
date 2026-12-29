use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::time::Duration;

use dsh_link_proto::{
    LAN_DISCOVERY_PACKET_LEN, build_lan_discovery_probe, verify_lan_discovery_reply,
};
use tokio::net::UdpSocket;
use tokio::time::Instant;
use uuid::Uuid;

use crate::client::CachedHostProfile;

const REDISCOVERY_RESEND_AFTER: Duration = Duration::from_millis(120);

pub fn is_lan_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => v4.is_loopback() || v4.is_private() || v4.is_link_local(),
        IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                v4.is_loopback() || v4.is_private() || v4.is_link_local()
            } else {
                v6.is_loopback()
                    || (v6.segments()[0] & 0xfe00) == 0xfc00
                    || (v6.segments()[0] & 0xffc0) == 0xfe80
            }
        }
    }
}

pub fn is_lan_socket_addr(addr: &SocketAddr) -> bool {
    is_lan_ip(addr.ip()) && addr.port() > 0
}

fn random_nonce8() -> [u8; 8] {
    let bytes = *Uuid::new_v4().as_bytes();
    let mut nonce = [0u8; 8];
    nonce.copy_from_slice(&bytes[..8]);
    nonce
}

fn local_ipv4_broadcast_addrs() -> Vec<Ipv4Addr> {
    let mut out = vec![Ipv4Addr::BROADCAST];

    #[cfg(unix)]
    {
        let mut ifap: *mut libc::ifaddrs = std::ptr::null_mut();
        if unsafe { libc::getifaddrs(&mut ifap) } == 0 {
            let mut cur = ifap;
            while !cur.is_null() {
                let ifa = unsafe { &*cur };
                if !ifa.ifa_addr.is_null()
                    && !ifa.ifa_netmask.is_null()
                    && (ifa.ifa_flags & (libc::IFF_UP as u32)) != 0
                    && (ifa.ifa_flags & (libc::IFF_LOOPBACK as u32)) == 0
                {
                    let family = unsafe { (*ifa.ifa_addr).sa_family as i32 };
                    if family == libc::AF_INET {
                        let sin = unsafe { &*(ifa.ifa_addr as *const libc::sockaddr_in) };
                        let mask_sin = unsafe { &*(ifa.ifa_netmask as *const libc::sockaddr_in) };
                        let ip = Ipv4Addr::from(u32::from_be(sin.sin_addr.s_addr));
                        let mask = u32::from_be(mask_sin.sin_addr.s_addr);
                        if (ip.is_private() || ip.is_link_local()) && mask != 0 && mask != u32::MAX
                        {
                            let bcast = Ipv4Addr::from(u32::from(ip) | !mask);
                            if !out.contains(&bcast) {
                                out.push(bcast);
                            }
                        }
                    }
                }
                cur = ifa.ifa_next;
            }
            unsafe {
                libc::freeifaddrs(ifap);
            }
        }
    }

    // Fallback non-sending UDP connect() probe works on all platforms (including restricted Android/Windows).
    for probe_target in ["223.5.5.5:53", "192.0.2.1:80", "10.255.255.254:80"] {
        if let Ok(sock) = std::net::UdpSocket::bind("0.0.0.0:0")
            && sock.connect(probe_target).is_ok()
            && let Ok(SocketAddr::V4(local)) = sock.local_addr()
        {
            let ip = *local.ip();
            if ip.is_private() {
                let o = ip.octets();
                let bcast = Ipv4Addr::new(o[0], o[1], o[2], 255);
                if !out.contains(&bcast) {
                    out.push(bcast);
                }
            }
        }
    }

    out
}

fn build_probe_destinations(
    hint_ips: &[IpAddr],
    discovery_port: u16,
    target_override: Option<SocketAddr>,
    broadcasts: &[Ipv4Addr],
) -> Vec<SocketAddr> {
    if let Some(override_addr) = target_override {
        return vec![override_addr];
    }
    let mut seen = HashSet::new();
    let mut dests = Vec::new();
    for bcast in broadcasts {
        let addr = SocketAddr::V4(SocketAddrV4::new(*bcast, discovery_port));
        if seen.insert(addr) {
            dests.push(addr);
        }
    }
    for ip in hint_ips {
        if let IpAddr::V4(v4) = ip
            && (v4.is_private() || v4.is_link_local() || v4.is_loopback())
        {
            let addr = SocketAddr::V4(SocketAddrV4::new(*v4, discovery_port));
            if seen.insert(addr) {
                dests.push(addr);
            }
        }
    }
    dests
}

/// Sends a zero-leak 48-byte `MLKD` UDP discovery probe on LAN and waits up to `timeout`
/// for a cryptographically verified `MLKR` reply from the target host.
pub async fn discover_lan_host(
    host_device_id: &str,
    host_identity_key_b64: &str,
    hint_ips: &[IpAddr],
    discovery_port: u16,
    timeout: Duration,
) -> Option<SocketAddr> {
    discover_lan_host_with_override(
        host_device_id,
        host_identity_key_b64,
        hint_ips,
        discovery_port,
        None,
        timeout,
    )
    .await
}

pub async fn discover_lan_host_with_override(
    host_device_id: &str,
    host_identity_key_b64: &str,
    hint_ips: &[IpAddr],
    discovery_port: u16,
    target_override: Option<SocketAddr>,
    timeout: Duration,
) -> Option<SocketAddr> {
    if host_device_id.is_empty() || host_identity_key_b64.is_empty() || discovery_port == 0 {
        return None;
    }
    let socket = UdpSocket::bind("0.0.0.0:0").await.ok()?;
    let _ = socket.set_broadcast(true);

    let nonce = random_nonce8();
    let probe = build_lan_discovery_probe(host_device_id, host_identity_key_b64, nonce);
    let broadcasts = if target_override.is_some() {
        Vec::new()
    } else {
        local_ipv4_broadcast_addrs()
    };
    let dests = build_probe_destinations(hint_ips, discovery_port, target_override, &broadcasts);
    for dest in &dests {
        let _ = socket.send_to(&probe, dest).await;
    }

    let deadline = Instant::now() + timeout;
    let mut resend_at = Some(Instant::now() + REDISCOVERY_RESEND_AFTER);
    let mut buf = [0u8; 256];

    loop {
        let now = Instant::now();
        if now >= deadline {
            return None;
        }
        let step_deadline = match resend_at {
            Some(at) if at < deadline => at,
            _ => deadline,
        };
        match tokio::time::timeout_at(step_deadline, socket.recv_from(&mut buf)).await {
            Ok(Ok((n, src))) => {
                if n != LAN_DISCOVERY_PACKET_LEN {
                    continue;
                }
                if let Some(tcp_port) = verify_lan_discovery_reply(
                    &buf[..n],
                    host_device_id,
                    host_identity_key_b64,
                    nonce,
                ) {
                    return Some(SocketAddr::new(src.ip(), tcp_port));
                }
            }
            Ok(Err(_)) => return None,
            Err(_) => {
                if let Some(at) = resend_at
                    && Instant::now() >= at
                {
                    resend_at = None;
                    for dest in &dests {
                        let _ = socket.send_to(&probe, dest).await;
                    }
                } else {
                    return None;
                }
            }
        }
    }
}

/// Concurrently probes all cached hosts over a single ephemeral UDP socket within `timeout`.
pub async fn discover_lan_hosts_batch(
    targets: &[CachedHostProfile],
    discovery_port: u16,
    timeout: Duration,
) -> HashMap<String, SocketAddr> {
    discover_lan_hosts_batch_with_override(targets, discovery_port, None, timeout).await
}

pub async fn discover_lan_hosts_batch_with_override(
    targets: &[CachedHostProfile],
    discovery_port: u16,
    target_override: Option<SocketAddr>,
    timeout: Duration,
) -> HashMap<String, SocketAddr> {
    let mut found = HashMap::new();
    if targets.is_empty() || discovery_port == 0 {
        return found;
    }

    let Ok(socket) = UdpSocket::bind("0.0.0.0:0").await else {
        return found;
    };
    let _ = socket.set_broadcast(true);

    let broadcasts = if target_override.is_some() {
        Vec::new()
    } else {
        local_ipv4_broadcast_addrs()
    };

    struct PendingTarget {
        device_id: String,
        identity_key: String,
        nonce: [u8; 8],
        probe: [u8; LAN_DISCOVERY_PACKET_LEN],
        dests: Vec<SocketAddr>,
    }

    let mut pending: Vec<PendingTarget> = targets
        .iter()
        .filter(|t| !t.device_id.is_empty() && !t.identity_key.is_empty())
        .map(|t| {
            let hint_ips: Vec<IpAddr> = t
                .last_lan_endpoints
                .iter()
                .filter_map(|raw| raw.parse::<SocketAddr>().ok().map(|sa| sa.ip()))
                .collect();
            let nonce = random_nonce8();
            let probe = build_lan_discovery_probe(&t.device_id, &t.identity_key, nonce);
            let dests =
                build_probe_destinations(&hint_ips, discovery_port, target_override, &broadcasts);
            PendingTarget {
                device_id: t.device_id.clone(),
                identity_key: t.identity_key.clone(),
                nonce,
                probe,
                dests,
            }
        })
        .collect();

    if pending.is_empty() {
        return found;
    }

    for target in &pending {
        for dest in &target.dests {
            let _ = socket.send_to(&target.probe, dest).await;
        }
    }

    let deadline = Instant::now() + timeout;
    let mut resend_at = Some(Instant::now() + REDISCOVERY_RESEND_AFTER);
    let mut buf = [0u8; 256];

    while !pending.is_empty() {
        let now = Instant::now();
        if now >= deadline {
            break;
        }
        let step_deadline = match resend_at {
            Some(at) if at < deadline => at,
            _ => deadline,
        };
        match tokio::time::timeout_at(step_deadline, socket.recv_from(&mut buf)).await {
            Ok(Ok((n, src))) => {
                if n != LAN_DISCOVERY_PACKET_LEN {
                    continue;
                }
                if let Some(pos) = pending.iter().position(|t| {
                    verify_lan_discovery_reply(&buf[..n], &t.device_id, &t.identity_key, t.nonce)
                        .is_some()
                }) {
                    let matched = pending.swap_remove(pos);
                    if let Some(tcp_port) = verify_lan_discovery_reply(
                        &buf[..n],
                        &matched.device_id,
                        &matched.identity_key,
                        matched.nonce,
                    ) {
                        found.insert(matched.device_id, SocketAddr::new(src.ip(), tcp_port));
                    }
                }
            }
            Ok(Err(_)) => break,
            Err(_) => {
                if let Some(at) = resend_at
                    && Instant::now() >= at
                {
                    resend_at = None;
                    for target in &pending {
                        for dest in &target.dests {
                            let _ = socket.send_to(&target.probe, dest).await;
                        }
                    }
                } else {
                    break;
                }
            }
        }
    }

    found
}
