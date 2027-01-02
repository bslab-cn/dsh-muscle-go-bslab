use std::net::SocketAddr;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum DirectScope {
    /// Default Zero-Trust mode: bind/accept TCP direct strictly on private LAN / loopback.
    /// Zero permanent public IPv6 TCP ports open.
    #[default]
    LanOnly,
    /// Allow TCP direct connections from all interfaces (still guarded by stealth Noise IK,
    /// `/64` rate limiter, concurrency cap, and zero public pairing).
    All,
}

impl DirectScope {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::LanOnly => "lan-only",
            Self::All => "all",
        }
    }

    pub fn parse_str(value: &str) -> Option<Self> {
        match value.trim().to_ascii_lowercase().as_str() {
            "lan-only" | "lan" | "lanonly" => Some(Self::LanOnly),
            "all" | "public" => Some(Self::All),
            _ => None,
        }
    }
}

pub fn default_ipc_path(data_dir: &Path) -> PathBuf {
    #[cfg(windows)]
    {
        data_dir.join("ipc-endpoint.json")
    }
    #[cfg(not(windows))]
    {
        data_dir.join("hostd.sock")
    }
}

#[derive(Debug, Clone)]
pub struct HostdConfig {
    pub data_dir: PathBuf,
    pub device_id: Option<String>,
    pub device_name: String,
    pub platform: String,
    pub client_version: String,
    pub harness_version: Option<String>,
    pub ipc_socket_path: PathBuf,
    pub direct_ipv4_bind: Option<SocketAddr>,
    pub direct_ipv6_bind: Option<SocketAddr>,
    /// Optional IPv4 UDP bind for zero-leak LAN discovery (default `None` in tests, `0.0.0.0:9444` in `main.rs`).
    pub lan_discovery_bind: Option<SocketAddr>,
    pub direct_scope: DirectScope,
    pub quic_punch_enabled: bool,
    pub relay_url: Option<String>,
    pub extra_relay_urls: Vec<String>,
    pub relay_email: Option<String>,
    pub relay_password: Option<String>,
    pub relay_session_token: Option<String>,
    pub allowed_roots: Vec<PathBuf>,
    pub readonly_download_roots: Vec<PathBuf>,
    /// Strictly disabled by default; must be explicitly enabled by operator.
    pub rescue_terminal_enabled: bool,
    /// When true, include loopback endpoints in advertised `directEndpoints` (used in loopback tests).
    pub advertise_loopback: bool,
}

impl HostdConfig {
    pub fn default_with_data_dir(data_dir: PathBuf) -> Self {
        let ipc_socket_path = default_ipc_path(&data_dir);
        Self {
            data_dir,
            device_id: None,
            device_name: "DSH Host".into(),
            platform: std::env::consts::OS.to_string(),
            client_version: env!("CARGO_PKG_VERSION").to_string(),
            harness_version: None,
            ipc_socket_path,
            direct_ipv4_bind: Some("0.0.0.0:9443".parse().unwrap()),
            direct_ipv6_bind: Some("[::]:9443".parse().unwrap()),
            lan_discovery_bind: None,
            direct_scope: DirectScope::LanOnly,
            quic_punch_enabled: true,
            relay_url: None,
            extra_relay_urls: Vec::new(),
            relay_email: None,
            relay_password: None,
            relay_session_token: None,
            allowed_roots: Vec::new(),
            readonly_download_roots: Vec::new(),
            rescue_terminal_enabled: false,
            advertise_loopback: false,
        }
    }
}
