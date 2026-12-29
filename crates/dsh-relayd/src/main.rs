use std::io::Read;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use clap::{Args, Parser, Subcommand};
use dsh_relayd::{
    DEFAULT_PBKDF2_ITERATIONS, RelayConfig, RelayServer, RelayStore, admin_socket_path,
    send_admin_request,
};
use rand::RngCore;
use serde_json::json;

#[derive(Debug, Parser)]
#[command(name = "dsh-relayd", version, about = "BSLab Muscle Link (MLNK v1) pure-binary cloud relay")]
struct Cli {
    #[command(subcommand)]
    command: Option<Command>,

    #[command(flatten)]
    serve: ServeArgs,
}

#[derive(Debug, Args, Default)]
struct ServeArgs {
    #[arg(long)]
    bind: Option<SocketAddr>,

    #[arg(long)]
    data_dir: Option<PathBuf>,

    #[arg(long)]
    admin_email: Option<String>,

    #[arg(long)]
    admin_password: Option<String>,

    #[arg(long)]
    preseed_file: Option<PathBuf>,

    #[arg(long)]
    access_token_ttl_secs: Option<u64>,

    #[arg(long)]
    refresh_token_ttl_secs: Option<u64>,

    #[arg(long)]
    tunnel_pair_timeout_secs: Option<u64>,

    #[arg(long)]
    pbkdf2_iterations: Option<u32>,
}

#[derive(Debug, Subcommand)]
enum Command {
    /// Start the relay server (same as bare dsh-relayd)
    Serve(ServeArgs),
    /// Manage relay user accounts (live via admin.sock or offline store)
    User {
        #[command(subcommand)]
        action: UserAction,
    },
    /// Inspect registered relay devices
    Devices {
        #[command(subcommand)]
        action: DevicesAction,
    },
}

#[derive(Debug, Subcommand)]
enum UserAction {
    /// Create a new user account
    Add {
        email: String,
        #[arg(long)]
        data_dir: Option<PathBuf>,
        #[arg(long)]
        password: Option<String>,
        #[arg(long)]
        password_stdin: bool,
        #[arg(long)]
        generate: bool,
    },
    /// Update a user's password and invalidate all existing session tokens
    Passwd {
        email: String,
        #[arg(long)]
        data_dir: Option<PathBuf>,
        #[arg(long)]
        password: Option<String>,
        #[arg(long)]
        password_stdin: bool,
        #[arg(long)]
        generate: bool,
    },
    /// List all user accounts and host counts (never prints password hashes)
    List {
        #[arg(long)]
        data_dir: Option<PathBuf>,
        #[arg(long)]
        json: bool,
    },
    /// Delete a user account, its sessions, and its devices (kicks active sockets)
    Delete {
        email: String,
        #[arg(long)]
        data_dir: Option<PathBuf>,
    },
}

#[derive(Debug, Subcommand)]
enum DevicesAction {
    /// List registered devices across all users or for a single email
    List {
        #[arg(long)]
        data_dir: Option<PathBuf>,
        #[arg(long)]
        email: Option<String>,
        #[arg(long)]
        json: bool,
    },
}

fn env_str(key: &str) -> Option<String> {
    std::env::var(key).ok().filter(|v| !v.is_empty())
}

fn resolve_admin_data_dir(explicit: Option<PathBuf>) -> PathBuf {
    if let Some(d) = explicit {
        return d;
    }
    if let Some(d) = env_str("RELAY_DATA_DIR") {
        return PathBuf::from(d);
    }
    let prod = Path::new("/var/lib/dsh-relayd");
    if prod.join("admin.sock").exists() || prod.join("relay-state.json").exists() {
        return prod.to_path_buf();
    }
    PathBuf::from("./data")
}

fn generate_password() -> String {
    let mut raw = [0u8; 18];
    rand::rng().fill_bytes(&mut raw);
    URL_SAFE_NO_PAD.encode(raw)
}

fn resolve_password(
    password: Option<String>,
    password_stdin: bool,
    generate: bool,
) -> anyhow::Result<(String, bool)> {
    if generate {
        return Ok((generate_password(), true));
    }
    if password_stdin {
        let mut buf = String::new();
        std::io::stdin().read_to_string(&mut buf)?;
        let pw = buf.trim_end_matches(['\r', '\n']).to_string();
        if pw.len() < 8 {
            anyhow::bail!("password must be at least 8 characters");
        }
        return Ok((pw, false));
    }
    if let Some(pw) = password {
        if pw.len() < 8 {
            anyhow::bail!("password must be at least 8 characters");
        }
        return Ok((pw, false));
    }
    anyhow::bail!("specify --password <PW>, --password-stdin, or --generate")
}

async fn run_serve(cli: ServeArgs) -> anyhow::Result<()> {
    let bind_addr = cli
        .bind
        .or_else(|| env_str("RELAY_BIND_ADDR").and_then(|v| v.parse().ok()))
        .unwrap_or_else(|| "0.0.0.0:8080".parse().unwrap());
    let data_dir = cli
        .data_dir
        .or_else(|| env_str("RELAY_DATA_DIR").map(PathBuf::from))
        .unwrap_or_else(|| PathBuf::from("./data"));
    let config = RelayConfig {
        bind_addr,
        data_dir,
        admin_email: cli.admin_email.or_else(|| env_str("RELAY_ADMIN_EMAIL")),
        admin_password: cli.admin_password.or_else(|| env_str("RELAY_ADMIN_PASSWORD")),
        preseed_file: cli
            .preseed_file
            .or_else(|| env_str("RELAY_PRESEED_FILE").map(PathBuf::from)),
        access_token_ttl_secs: cli
            .access_token_ttl_secs
            .or_else(|| env_str("RELAY_ACCESS_TOKEN_TTL_SECS").and_then(|v| v.parse().ok()))
            .unwrap_or(3600),
        refresh_token_ttl_secs: cli
            .refresh_token_ttl_secs
            .or_else(|| env_str("RELAY_REFRESH_TOKEN_TTL_SECS").and_then(|v| v.parse().ok()))
            .unwrap_or(2_592_000),
        tunnel_pair_timeout_secs: cli
            .tunnel_pair_timeout_secs
            .or_else(|| env_str("RELAY_TUNNEL_TIMEOUT_SECS").and_then(|v| v.parse().ok()))
            .unwrap_or(10),
        heartbeat_interval_secs: 25,
        pbkdf2_iterations: cli
            .pbkdf2_iterations
            .or_else(|| env_str("RELAY_PBKDF2_ITERATIONS").and_then(|v| v.parse().ok()))
            .unwrap_or(DEFAULT_PBKDF2_ITERATIONS),
    };

    let server = RelayServer::bind(config).await?;
    println!("dsh-relayd listening on {} (protocol: mlnk-v1)", server.local_addr());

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

    server.shutdown().await;
    Ok(())
}

async fn run_user_action(action: UserAction) -> anyhow::Result<()> {
    match action {
        UserAction::Add {
            email,
            data_dir,
            password,
            password_stdin,
            generate,
        } => {
            let dir = resolve_admin_data_dir(data_dir);
            let (pw, generated) = resolve_password(password, password_stdin, generate)?;
            let sock = admin_socket_path(&dir);
            let req = json!({ "op": "user.add", "email": email, "password": pw });
            let (id, norm_email, mode) = match send_admin_request(&sock, &req).await {
                Ok(Ok(resp)) => (
                    resp.pointer("/user/id")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string(),
                    resp.pointer("/user/email")
                        .and_then(|v| v.as_str())
                        .unwrap_or(&email)
                        .to_string(),
                    "live",
                ),
                Ok(Err(msg)) => anyhow::bail!("{msg}"),
                Err(_) => {
                    let mut store = RelayStore::open(&dir, DEFAULT_PBKDF2_ITERATIONS, 3600, 2_592_000)?;
                    let user = store.create_or_update_user(&email, &pw, false)?;
                    (user.id, user.email, "offline")
                }
            };
            println!("user added ({mode}): {norm_email} ({id})");
            if generated {
                println!("generated password: {pw}");
            }
            Ok(())
        }
        UserAction::Passwd {
            email,
            data_dir,
            password,
            password_stdin,
            generate,
        } => {
            let dir = resolve_admin_data_dir(data_dir);
            let (pw, generated) = resolve_password(password, password_stdin, generate)?;
            let sock = admin_socket_path(&dir);
            let req = json!({ "op": "user.passwd", "email": email, "password": pw });
            let (norm_email, mode) = match send_admin_request(&sock, &req).await {
                Ok(Ok(resp)) => (
                    resp.pointer("/user/email")
                        .and_then(|v| v.as_str())
                        .unwrap_or(&email)
                        .to_string(),
                    "live",
                ),
                Ok(Err(msg)) => anyhow::bail!("{msg}"),
                Err(_) => {
                    let mut store = RelayStore::open(&dir, DEFAULT_PBKDF2_ITERATIONS, 3600, 2_592_000)?;
                    let user = store.update_user_password(&email, &pw)?;
                    (user.email, "offline")
                }
            };
            println!("password updated ({mode}): {norm_email} (existing sessions revoked)");
            if generated {
                println!("generated password: {pw}");
            }
            Ok(())
        }
        UserAction::List { data_dir, json: as_json } => {
            let dir = resolve_admin_data_dir(data_dir);
            let sock = admin_socket_path(&dir);
            let req = json!({ "op": "user.list" });
            let users_val = match send_admin_request(&sock, &req).await {
                Ok(Ok(resp)) => resp.get("users").cloned().unwrap_or_else(|| json!([])),
                Ok(Err(msg)) => anyhow::bail!("{msg}"),
                Err(_) => {
                    let store = RelayStore::open(&dir, DEFAULT_PBKDF2_ITERATIONS, 3600, 2_592_000)?;
                    serde_json::to_value(store.list_users_summary(|_| false))?
                }
            };
            if as_json {
                println!("{}", serde_json::to_string_pretty(&users_val)?);
            } else if let Some(arr) = users_val.as_array() {
                if arr.is_empty() {
                    println!("(no users)");
                } else {
                    for u in arr {
                        let email = u.get("email").and_then(|v| v.as_str()).unwrap_or("");
                        let id = u.get("id").and_then(|v| v.as_str()).unwrap_or("");
                        let hosts = u.get("hostCount").and_then(|v| v.as_u64()).unwrap_or(0);
                        let online = u.get("onlineHosts").and_then(|v| v.as_u64()).unwrap_or(0);
                        let clients = u.get("clientCount").and_then(|v| v.as_u64()).unwrap_or(0);
                        println!("{email}  id={id}  hosts={hosts} (online={online})  clients={clients}");
                    }
                }
            }
            Ok(())
        }
        UserAction::Delete { email, data_dir } => {
            let dir = resolve_admin_data_dir(data_dir);
            let sock = admin_socket_path(&dir);
            let req = json!({ "op": "user.delete", "email": email });
            let (norm_email, removed_count, mode) = match send_admin_request(&sock, &req).await {
                Ok(Ok(resp)) => (
                    resp.pointer("/user/email")
                        .and_then(|v| v.as_str())
                        .unwrap_or(&email)
                        .to_string(),
                    resp.get("removedDevices")
                        .and_then(|v| v.as_array())
                        .map(|a| a.len())
                        .unwrap_or(0),
                    "live",
                ),
                Ok(Err(msg)) => anyhow::bail!("{msg}"),
                Err(_) => {
                    let mut store = RelayStore::open(&dir, DEFAULT_PBKDF2_ITERATIONS, 3600, 2_592_000)?;
                    let (user, removed) = store.delete_user(&email)?;
                    (user.email, removed.len(), "offline")
                }
            };
            println!("user deleted ({mode}): {norm_email} (removedDevices={removed_count})");
            Ok(())
        }
    }
}

async fn run_devices_action(action: DevicesAction) -> anyhow::Result<()> {
    match action {
        DevicesAction::List {
            data_dir,
            email,
            json: as_json,
        } => {
            let dir = resolve_admin_data_dir(data_dir);
            let sock = admin_socket_path(&dir);
            let req = json!({ "op": "devices.list", "email": email });
            let devices_val = match send_admin_request(&sock, &req).await {
                Ok(Ok(resp)) => resp.get("devices").cloned().unwrap_or_else(|| json!([])),
                Ok(Err(msg)) => anyhow::bail!("{msg}"),
                Err(_) => {
                    let store = RelayStore::open(&dir, DEFAULT_PBKDF2_ITERATIONS, 3600, 2_592_000)?;
                    serde_json::to_value(store.list_devices_admin(email.as_deref(), |_| false))?
                }
            };
            if as_json {
                println!("{}", serde_json::to_string_pretty(&devices_val)?);
            } else if let Some(arr) = devices_val.as_array() {
                if arr.is_empty() {
                    println!("(no devices)");
                } else {
                    for d in arr {
                        let email = d.get("email").and_then(|v| v.as_str()).unwrap_or("");
                        let id = d.get("deviceId").and_then(|v| v.as_str()).unwrap_or("");
                        let role = d.get("role").and_then(|v| v.as_str()).unwrap_or("");
                        let name = d.get("name").and_then(|v| v.as_str()).unwrap_or("");
                        let online = d.get("online").and_then(|v| v.as_bool()).unwrap_or(false);
                        let state = if online { "online" } else { "offline" };
                        println!("{email}  {role}  {id}  name=\"{name}\"  {state}");
                    }
                }
            }
            Ok(())
        }
    }
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let cli = Cli::parse();
    match cli.command {
        None => run_serve(cli.serve).await,
        Some(Command::Serve(args)) => run_serve(args).await,
        Some(Command::User { action }) => run_user_action(action).await,
        Some(Command::Devices { action }) => run_devices_action(action).await,
    }
}
