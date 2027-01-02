use std::net::SocketAddr;
use std::path::PathBuf;

use clap::{Parser, Subcommand};
use dsh_hostd::{DirectScope, HostDaemon, HostdConfig, config::default_ipc_path, enroll};

#[derive(Debug, Parser)]
#[command(name = "dsh-hostd", version, about = "BSLab Muscle Link (MLNK v1) desktop host daemon")]
struct Cli {
    #[command(subcommand)]
    command: Option<Command>,

    #[arg(long)]
    data_dir: Option<PathBuf>,

    #[arg(long)]
    device_id: Option<String>,

    #[arg(long)]
    device_name: Option<String>,

    #[arg(long)]
    ipc_socket: Option<PathBuf>,

    #[arg(long)]
    direct_ipv4: Option<SocketAddr>,

    #[arg(long)]
    direct_ipv6: Option<SocketAddr>,

    #[arg(long)]
    lan_discovery: Option<SocketAddr>,

    #[arg(long)]
    no_lan_discovery: bool,

    #[arg(long, value_parser = ["lan-only", "all"])]
    direct_scope: Option<String>,

    #[arg(long)]
    no_quic_punch: bool,

    #[arg(long = "relay-url")]
    relay_urls: Vec<String>,

    #[arg(long)]
    relay_email: Option<String>,

    #[arg(long)]
    relay_password: Option<String>,

    #[arg(long)]
    relay_session_token: Option<String>,

    #[arg(long = "allow-root")]
    allowed_roots: Vec<PathBuf>,

    #[arg(long)]
    rescue_terminal_enabled: bool,
}

#[derive(Debug, Subcommand)]
enum Command {
    /// Register this host identity with one or more relay nodes (passwordless daemon setup)
    Enroll(enroll::EnrollArgs),
}

fn env_str(key: &str) -> Option<String> {
    std::env::var(key).ok().filter(|v| !v.is_empty())
}

fn default_data_dir() -> PathBuf {
    std::env::var_os("HOME")
        .or_else(|| std::env::var_os("USERPROFILE"))
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."))
        .join(".dsh")
        .join("muscle-link")
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let cli = Cli::parse();
    if let Some(Command::Enroll(args)) = cli.command {
        return enroll::run_enroll(args, default_data_dir()).await;
    }
    let data_dir = cli
        .data_dir
        .or_else(|| env_str("HOSTD_DATA_DIR").map(PathBuf::from))
        .unwrap_or_else(default_data_dir);
    let ipc_socket_path = cli
        .ipc_socket
        .or_else(|| env_str("HOSTD_IPC_SOCKET").map(PathBuf::from))
        .unwrap_or_else(|| default_ipc_path(&data_dir));
    let allowed_roots = if !cli.allowed_roots.is_empty() {
        cli.allowed_roots
    } else if let Some(val) = env_str("HOSTD_ALLOWED_ROOTS").or_else(|| env_str("HOSTD_ALLOW_ROOTS")) {
        std::env::split_paths(&val)
            .filter(|p| !p.as_os_str().is_empty())
            .collect()
    } else if let Some(home) = env_str("HOME").or_else(|| env_str("USERPROFILE")) {
        vec![PathBuf::from(home)]
    } else {
        Vec::new()
    };
    let direct_scope = cli
        .direct_scope
        .as_deref()
        .and_then(DirectScope::parse_str)
        .or_else(|| env_str("HOSTD_DIRECT_SCOPE").and_then(|v| DirectScope::parse_str(&v)))
        .unwrap_or(DirectScope::LanOnly);
    let quic_punch_enabled = if cli.no_quic_punch {
        false
    } else if let Some(v) = env_str("HOSTD_QUIC_PUNCH_ENABLED") {
        !matches!(v.to_ascii_lowercase().as_str(), "0" | "false" | "no")
    } else {
        true
    };
    let rescue_terminal_enabled = cli.rescue_terminal_enabled
        || env_str("HOSTD_RESCUE_TERMINAL_ENABLED")
            .is_some_and(|v| matches!(v.to_ascii_lowercase().as_str(), "1" | "true" | "yes"));
    let mut all_relays: Vec<String> = Vec::new();
    for item in &cli.relay_urls {
        for part in item.split(',') {
            let t = part.trim();
            if !t.is_empty() && !all_relays.iter().any(|x| x == t) {
                all_relays.push(t.to_string());
            }
        }
    }
    if all_relays.is_empty()
        && let Some(env_val) = env_str("HOSTD_RELAY_URL")
    {
        for part in env_val.split(',') {
            let t = part.trim();
            if !t.is_empty() && !all_relays.iter().any(|x| x == t) {
                all_relays.push(t.to_string());
            }
        }
    }
    let primary_relay = all_relays.first().cloned();
    let extra_relays = if all_relays.len() > 1 {
        all_relays[1..].to_vec()
    } else {
        Vec::new()
    };

    let lan_discovery_bind = if cli.no_lan_discovery
        || env_str("HOSTD_LAN_DISCOVERY_ENABLED")
            .is_some_and(|v| matches!(v.to_ascii_lowercase().as_str(), "0" | "false" | "no"))
    {
        None
    } else {
        cli.lan_discovery
            .or_else(|| env_str("HOSTD_LAN_DISCOVERY").and_then(|v| v.parse().ok()))
            .or_else(|| Some("0.0.0.0:9444".parse().unwrap()))
    };

    let config = HostdConfig {
        data_dir,
        device_id: cli.device_id.or_else(|| env_str("HOSTD_DEVICE_ID")),
        device_name: cli
            .device_name
            .or_else(|| env_str("HOSTD_DEVICE_NAME"))
            .unwrap_or_else(|| "DSH Host".into()),
        platform: std::env::consts::OS.to_string(),
        client_version: env!("CARGO_PKG_VERSION").to_string(),
        harness_version: None,
        ipc_socket_path,
        direct_ipv4_bind: cli
            .direct_ipv4
            .or_else(|| env_str("HOSTD_DIRECT_IPV4").and_then(|v| v.parse().ok()))
            .or_else(|| Some("0.0.0.0:9443".parse().unwrap())),
        direct_ipv6_bind: cli
            .direct_ipv6
            .or_else(|| env_str("HOSTD_DIRECT_IPV6").and_then(|v| v.parse().ok()))
            .or_else(|| Some("[::]:9443".parse().unwrap())),
        lan_discovery_bind,
        direct_scope,
        quic_punch_enabled,
        relay_url: primary_relay,
        extra_relay_urls: extra_relays,
        relay_email: cli.relay_email.or_else(|| env_str("HOSTD_RELAY_EMAIL")),
        relay_password: cli.relay_password.or_else(|| env_str("HOSTD_RELAY_PASSWORD")),
        relay_session_token: cli
            .relay_session_token
            .or_else(|| env_str("HOSTD_RELAY_SESSION_TOKEN")),
        allowed_roots,
        readonly_download_roots: dsh_hostd::blob::default_readonly_download_roots(),
        rescue_terminal_enabled,
        advertise_loopback: false,
    };

    let daemon = HostDaemon::start(config).await?;
    println!("dsh-hostd started");
    println!("  deviceId:    {}", daemon.device_id());
    println!("  fingerprint: {}", daemon.fingerprint());
    println!("  ipcSocket:   {}", daemon.ipc_socket_path().display());
    if let Some(v4) = daemon.direct_ipv4_addr() {
        println!("  directIPv4:  {v4}");
    }
    if let Some(v6) = daemon.direct_ipv6_addr() {
        println!("  directIPv6:  {v6}");
    }
    if let Some(udp) = daemon.lan_discovery_addr() {
        println!("  lanDiscovery: {udp}");
    }
    println!("  relays:      {}", all_relays.join(", "));

    #[cfg(unix)]
    {
        let mut sigterm = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())?;
        tokio::select! {
            _ = tokio::signal::ctrl_c() => {}
            _ = sigterm.recv() => {}
        }
    }
    #[cfg(not(unix))]
    {
        tokio::signal::ctrl_c().await?;
    }

    daemon.shutdown().await;
    Ok(())
}
