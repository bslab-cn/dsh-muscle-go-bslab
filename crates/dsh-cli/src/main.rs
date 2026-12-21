use std::env;

use dsh_core::{DEFAULT_PRIMARY_RELAY, DEFAULT_STANDBY_RELAY, PocketClient};

#[tokio::main]
async fn main() {
    let args: Vec<String> = env::args().collect();
    let cmd = args.get(1).map(String::as_str).unwrap_or("health");

    match cmd {
        "health" => {
            let url = args
                .get(2)
                .map(String::as_str)
                .unwrap_or(DEFAULT_PRIMARY_RELAY);
            let client = PocketClient::new(Some(url), "dsh-pocket-cli", "0.1.0").unwrap();
            match client.check_health().await {
                Ok(()) => println!("OK: {} 健康检查通过", client.server_origin().await),
                Err(e) => {
                    eprintln!("FAIL: {e}");
                    std::process::exit(1);
                }
            }
        }
        "health-all" => {
            for (name, url) in [
                ("主力节点", DEFAULT_PRIMARY_RELAY),
                ("备用节点", DEFAULT_STANDBY_RELAY),
            ] {
                let client = PocketClient::new(Some(url), "dsh-pocket-cli", "0.1.0").unwrap();
                match client.check_health().await {
                    Ok(()) => println!("OK  [{name}] {url}"),
                    Err(e) => {
                        eprintln!("ERR [{name}] {url}: {e}");
                        std::process::exit(1);
                    }
                }
            }
        }
        "probe" => {
            // Usage: dsh-pocket-cli probe <email> <password> [server_url]
            let Some(email) = args.get(2) else {
                eprintln!("用法: dsh-pocket-cli probe <email> <password> [server_url]");
                std::process::exit(2);
            };
            let Some(password) = args.get(3) else {
                eprintln!("用法: dsh-pocket-cli probe <email> <password> [server_url]");
                std::process::exit(2);
            };
            let url = args
                .get(4)
                .map(String::as_str)
                .unwrap_or(DEFAULT_PRIMARY_RELAY);
            let client = PocketClient::new(Some(url), "dsh-pocket-cli", "0.1.0").unwrap();
            let creds = client
                .login_with_password(email, password)
                .await
                .expect("登录失败");
            println!("登录成功: 账号={} 设备ID={}", creds.account, creds.device_id);

            let hosts = client.list_hosts().await.expect("拉取主机列表失败");
            println!("发现 {} 台电脑主机:", hosts.len());
            for h in &hosts {
                println!(
                    "  - {} ({}) [{}] online={}",
                    h.name, h.device_id, h.platform, h.online
                );
            }
            if let Some(online) = hosts.iter().find(|h| h.online) {
                let detail = client.inspect_host(&online.device_id).await.unwrap();
                println!(
                    "正在连接在线主机 {} (指纹: {})...",
                    detail.name,
                    detail.fingerprint.as_deref().unwrap_or("-")
                );
                let caps = client
                    .connect_host(&online.device_id, detail.fingerprint.as_deref())
                    .await
                    .expect("建立 Noise IK 加密隧道失败");
                println!("Noise IK 握手成功，主机能力数: {}", caps.len());
                let sessions = client.list_sessions().await.expect("拉取会话列表失败");
                let count = sessions
                    .get("items")
                    .and_then(|s| s.as_array())
                    .map(|a| a.len())
                    .unwrap_or(0);
                println!("成功通过加密隧道读取会话列表，共 {count} 条会话");
                client.disconnect().await;
            }
        }
        _ => {
            println!("dsh-pocket-cli 用法:");
            println!("  dsh-pocket-cli health [server_url]");
            println!("  dsh-pocket-cli health-all");
            println!("  dsh-pocket-cli probe <email> <password> [server_url]");
        }
    }
}
