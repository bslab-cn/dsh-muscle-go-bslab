use std::net::SocketAddr;
use std::path::PathBuf;

pub const DEFAULT_PBKDF2_ITERATIONS: u32 = 60_000;
pub const MIN_PBKDF2_ITERATIONS: u32 = 50_000;

#[derive(Debug, Clone)]
pub struct RelayConfig {
    pub bind_addr: SocketAddr,
    pub data_dir: PathBuf,
    pub admin_email: Option<String>,
    pub admin_password: Option<String>,
    pub preseed_file: Option<PathBuf>,
    pub access_token_ttl_secs: u64,
    pub refresh_token_ttl_secs: u64,
    pub tunnel_pair_timeout_secs: u64,
    pub heartbeat_interval_secs: u64,
    pub pbkdf2_iterations: u32,
}

impl Default for RelayConfig {
    fn default() -> Self {
        Self {
            bind_addr: "127.0.0.1:8080".parse().unwrap(),
            data_dir: PathBuf::from("./data"),
            admin_email: None,
            admin_password: None,
            preseed_file: None,
            access_token_ttl_secs: 3600,
            refresh_token_ttl_secs: 30 * 24 * 3600,
            tunnel_pair_timeout_secs: 10,
            heartbeat_interval_secs: 25,
            pbkdf2_iterations: DEFAULT_PBKDF2_ITERATIONS,
        }
    }
}
