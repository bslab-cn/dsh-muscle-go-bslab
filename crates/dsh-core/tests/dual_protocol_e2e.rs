use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

use dsh_core::mlnk_client::PHONE_PUSH_EVENT;
use dsh_core::{IdentityKeyPair, PocketClient};
use dsh_hostd::{HostDaemon, HostdConfig};
use dsh_link_proto::hex_encode;
use dsh_relayd::{RelayConfig, RelayServer};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, UnixStream};

const FOUR_MIB: usize = 4 * 1024 * 1024;
const ONE_AND_HALF_MIB: usize = 3 * 512 * 1024;

fn generate_test_bytes(len: usize) -> (Vec<u8>, String) {
    let mut data = vec![0u8; len];
    let mut state: u64 = 0xdead_beef_cafe_babe;
    for chunk in data.as_chunks_mut::<8>().0 {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        chunk.copy_from_slice(&state.to_le_bytes());
    }
    let mut hasher = Sha256::new();
    hasher.update(&data);
    (data, hex_encode(&hasher.finalize()))
}

fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex_encode(&hasher.finalize())
}

async fn wait_host_online(client: &PocketClient, host_id: &str) {
    for _ in 0..80 {
        if let Ok(info) = client.inspect_host(host_id).await
            && info.online
        {
            return;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    panic!("host {host_id} did not come online in time");
}

#[tokio::test]
async fn pocket_client_direct_win_blob_resume_phone_push_and_rescue_pty() {
    let relay_dir = tempfile::tempdir().unwrap();
    let host_dir = tempfile::tempdir().unwrap();
    let media_dir = tempfile::tempdir().unwrap();
    let download_dir = tempfile::tempdir().unwrap();

    let (blob_bytes, full_sha) = generate_test_bytes(FOUR_MIB);
    let tail_sha = sha256_hex(&blob_bytes[ONE_AND_HALF_MIB..]);
    std::fs::write(media_dir.path().join("sample_4mb.bin"), &blob_bytes).unwrap();

    let relay = RelayServer::bind(RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: relay_dir.path().to_path_buf(),
        admin_email: Some("owner@bslab.local".into()),
        admin_password: Some("MuscleLink#2026".into()),
        pbkdf2_iterations: 50_000,
        ..RelayConfig::default()
    })
    .await
    .unwrap();
    let relay_origin = relay.http_origin();

    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-direct-e2e".into());
    host_cfg.device_name = "Mac Studio Direct".into();
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = Some("[::1]:0".parse().unwrap());
    host_cfg.advertise_loopback = true;
    host_cfg.relay_url = Some(relay_origin.clone());
    host_cfg.relay_email = Some("owner@bslab.local".into());
    host_cfg.relay_password = Some("MuscleLink#2026".into());
    host_cfg.allowed_roots = vec![media_dir.path().to_path_buf()];
    host_cfg.rescue_terminal_enabled = true;
    let host = HostDaemon::start(host_cfg).await.unwrap();
    let host_id = host.device_id().to_string();
    let ticket = host.create_pairing_ticket();

    let client = PocketClient::new(Some(&relay_origin), "TestPhone", "2.3.0").unwrap();
    client.check_health().await.unwrap();
    assert_eq!(client.server_protocol().await.as_deref(), Some("mlnk-v1"));

    let creds = client
        .login_with_password("owner@bslab.local", "MuscleLink#2026")
        .await
        .unwrap();
    assert_eq!(creds.server_protocol.as_deref(), Some("mlnk-v1"));

    wait_host_online(&client, &host_id).await;

    let inspected = client.inspect_host(&host_id).await.unwrap();
    let fp = inspected.fingerprint.clone().unwrap();

    // Direct IPv4 + IPv6 race should pick a direct endpoint well under 200ms.
    client
        .set_pairing_hint(Some(host_id.clone()), ticket.token.clone(), ticket.direct.clone())
        .await;
    let t0 = Instant::now();
    let caps = client.connect_host(&host_id, Some(&fp)).await.unwrap();
    let elapsed = t0.elapsed();
    let route = client.active_transport_route().await;
    assert!(
        route == "direct_lan" || route == "direct_ipv6",
        "expected direct route, got {route}"
    );
    assert!(
        elapsed < Duration::from_millis(200),
        "expected direct handshake < 200ms, got {elapsed:?}"
    );
    assert!(caps.iter().any(|c| c == "mlnk.v1"));
    assert!(client.supports_native_binary_transfer().await);

    // Full 4 MiB download directly to disk.
    let dest_full = download_dir.path().join("full.bin");
    let progress_calls = Arc::new(AtomicU64::new(0));
    let pc = Arc::clone(&progress_calls);
    let summary = client
        .download_blob_to_path(
            "sample_4mb.bin",
            dest_full.to_str().unwrap(),
            0,
            move |got, total| {
                assert!(got <= total);
                pc.fetch_add(1, Ordering::Relaxed);
            },
        )
        .await
        .unwrap();
    assert_eq!(summary.total_bytes, FOUR_MIB as u64);
    assert_eq!(summary.sha256, full_sha);
    assert_eq!(summary.route, route);
    assert!(progress_calls.load(Ordering::Relaxed) > 0);
    assert_eq!(std::fs::read(&dest_full).unwrap(), blob_bytes);

    // Resume from offset = 1.5 MiB with matching .mlnk-meta sidecar.
    let dest_resume = download_dir.path().join("resume.bin");
    std::fs::write(&dest_resume, &blob_bytes[..ONE_AND_HALF_MIB]).unwrap();
    let resume_sidecar = format!("{}.mlnk-meta", dest_resume.display());
    std::fs::write(
        &resume_sidecar,
        serde_json::to_vec(&json!({
            "size": summary.total_bytes,
            "mtimeMs": summary.mtime_ms,
        }))
        .unwrap(),
    )
    .unwrap();
    let resume_summary = client
        .download_blob_to_path(
            "sample_4mb.bin",
            dest_resume.to_str().unwrap(),
            ONE_AND_HALF_MIB as u64,
            |_, _| {},
        )
        .await
        .unwrap();
    assert_eq!(resume_summary.total_bytes, FOUR_MIB as u64);
    assert_eq!(resume_summary.sha256, tail_sha);
    assert_eq!(std::fs::read(&dest_resume).unwrap(), blob_bytes);
    assert!(!std::path::Path::new(&resume_sidecar).exists());

    // Resume with stale/mismatched mtimeMs sidecar resets cleanly to offset 0 and never mixes bytes.
    let dest_modified = download_dir.path().join("modified.bin");
    std::fs::write(&dest_modified, vec![0xAA; ONE_AND_HALF_MIB]).unwrap();
    let modified_sidecar = format!("{}.mlnk-meta", dest_modified.display());
    std::fs::write(
        &modified_sidecar,
        serde_json::to_vec(&json!({
            "size": summary.total_bytes,
            "mtimeMs": summary.mtime_ms.wrapping_add(1234),
        }))
        .unwrap(),
    )
    .unwrap();
    let modified_summary = client
        .download_blob_to_path(
            "sample_4mb.bin",
            dest_modified.to_str().unwrap(),
            ONE_AND_HALF_MIB as u64,
            |_, _| {},
        )
        .await
        .unwrap();
    assert_eq!(modified_summary.total_bytes, FOUR_MIB as u64);
    assert_eq!(modified_summary.sha256, full_sha);
    assert_eq!(std::fs::read(&dest_modified).unwrap(), blob_bytes);
    assert!(!std::path::Path::new(&modified_sidecar).exists());

    // Verify synchronous getters reflect active MLNK route without Tokio block_on.
    assert_eq!(client.active_transport_route_sync(), route);
    assert!(client.supports_native_binary_transfer_sync());

    // Out-of-band Rescue Terminal works while hostd.sock bridge is offline.
    let mut events = client.subscribe_events().await.unwrap();
    let stream_id = "rescue-e2e-1";
    client
        .open_stream_with_id(stream_id, "rescue.terminal", json!({ "cols": 80, "rows": 24 }))
        .await
        .unwrap();
    client
        .write_stream_input(
            stream_id,
            json!({ "type": "write", "data": "printf 'STAGE3_OK_%d\\n' $((20+22))\n" }),
        )
        .await
        .unwrap();
    let mut captured = String::new();
    let pty_deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < pty_deadline {
        match tokio::time::timeout(Duration::from_millis(500), events.recv()).await {
            Ok(Ok(ev)) if ev.event == "harness.remote.frame" && ev.data["streamId"] == stream_id => {
                if let Some(d) = ev.data["value"]["data"].as_str() {
                    captured.push_str(d);
                    if captured.contains("STAGE3_OK_42") {
                        break;
                    }
                }
            }
            Ok(Ok(_)) => {}
            _ => {}
        }
    }
    assert!(
        captured.contains("STAGE3_OK_42"),
        "expected STAGE3_OK_42 in rescue PTY output, got: {captured}"
    );
    client.close_stream(stream_id).await.unwrap();

    // PhonePush roundtrip through hostd.sock IPC.
    let ipc = UnixStream::connect(host.ipc_socket_path()).await.unwrap();
    let (ipc_rd, mut ipc_wr) = ipc.into_split();
    let mut ipc_lines = BufReader::new(ipc_rd).lines();
    ipc_wr
        .write_all(b"{\"type\":\"bridge.hello\",\"capabilities\":[\"phone\"]}\n")
        .await
        .unwrap();
    ipc_wr.flush().await.unwrap();
    let _welcome = ipc_lines.next_line().await.unwrap().unwrap();

    let (push_res_tx, mut push_res_rx) = tokio::sync::oneshot::channel::<Value>();
    tokio::spawn(async move {
        while let Ok(Some(line)) = ipc_lines.next_line().await {
            if let Ok(v) = serde_json::from_str::<Value>(&line)
                && v["type"] == "phone.result"
            {
                let _ = push_res_tx.send(v);
                break;
            }
        }
    });

    ipc_wr
        .write_all(
            format!(
                "{}\n",
                json!({
                    "type": "phone.command",
                    "id": "push-1",
                    "payload": { "type": "status", "payload": {} },
                    "timeoutMs": 5000
                })
            )
            .as_bytes(),
        )
        .await
        .unwrap();
    ipc_wr.flush().await.unwrap();

    // Brief settle so any aborted losing Happy Eyeballs TCP socket finishes closing on hostd.
    tokio::time::sleep(Duration::from_millis(50)).await;

    let mut handled_push = false;
    let push_deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < push_deadline {
        match tokio::time::timeout(Duration::from_millis(500), events.recv()).await {
            Ok(Ok(ev)) if ev.event == PHONE_PUSH_EVENT => {
                let push_id = ev.data["pushId"].as_str().unwrap().to_string();
                assert_eq!(ev.data["command"]["type"], "status");
                client
                    .reply_phone_push(
                        &push_id,
                        json!({ "ok": true, "data": { "battery": 95 } }),
                    )
                    .await
                    .unwrap();
                handled_push = true;
                break;
            }
            Ok(Err(tokio::sync::broadcast::error::RecvError::Closed)) => {
                panic!("events channel closed while waiting for muscle.phone.push");
            }
            _ => {}
        }
    }
    if !handled_push {
        let maybe_reply = push_res_rx.try_recv();
        panic!("did not receive muscle.phone.push event; push_res_rx={maybe_reply:?}");
    }
    let push_reply = tokio::time::timeout(Duration::from_secs(3), push_res_rx)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(push_reply["ok"], true);
    assert_eq!(push_reply["result"]["data"]["battery"], 95);

    client.disconnect().await;
    host.shutdown().await;
    relay.shutdown().await;
}

#[tokio::test]
async fn pocket_client_direct_ipv6_win() {
    let relay_dir = tempfile::tempdir().unwrap();
    let host_dir = tempfile::tempdir().unwrap();

    let relay = RelayServer::bind(RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: relay_dir.path().to_path_buf(),
        admin_email: Some("owner@bslab.local".into()),
        admin_password: Some("MuscleLink#2026".into()),
        pbkdf2_iterations: 50_000,
        ..RelayConfig::default()
    })
    .await
    .unwrap();
    let relay_origin = relay.http_origin();

    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-v6-only".into());
    host_cfg.device_name = "Mac Studio V6".into();
    host_cfg.direct_ipv4_bind = None;
    host_cfg.direct_ipv6_bind = Some("[::1]:0".parse().unwrap());
    host_cfg.advertise_loopback = true;
    host_cfg.relay_url = Some(relay_origin.clone());
    host_cfg.relay_email = Some("owner@bslab.local".into());
    host_cfg.relay_password = Some("MuscleLink#2026".into());
    let host = HostDaemon::start(host_cfg).await.unwrap();
    if host.direct_ipv6_addr().is_none() {
        // Skip gracefully if the test machine has IPv6 loopback disabled.
        host.shutdown().await;
        relay.shutdown().await;
        return;
    }
    let host_id = host.device_id().to_string();
    let ticket = host.create_pairing_ticket();

    let client = PocketClient::new(Some(&relay_origin), "TestPhoneV6", "2.3.0").unwrap();
    client
        .login_with_password("owner@bslab.local", "MuscleLink#2026")
        .await
        .unwrap();
    wait_host_online(&client, &host_id).await;

    client
        .set_pairing_hint(Some(host_id.clone()), ticket.token, ticket.direct)
        .await;
    let t0 = Instant::now();
    client.connect_host(&host_id, None).await.unwrap();
    assert!(t0.elapsed() < Duration::from_millis(200));
    assert_eq!(client.active_transport_route().await, "direct_ipv6");

    client.disconnect().await;
    host.shutdown().await;
    relay.shutdown().await;
}

#[tokio::test]
async fn pocket_client_falls_back_to_relay_after_unreachable_direct() {
    let relay_dir = tempfile::tempdir().unwrap();
    let host_dir = tempfile::tempdir().unwrap();
    let media_dir = tempfile::tempdir().unwrap();
    let download_dir = tempfile::tempdir().unwrap();

    let (blob_bytes, full_sha) = generate_test_bytes(256 * 1024);
    std::fs::write(media_dir.path().join("relay_only.bin"), &blob_bytes).unwrap();

    // Bind and drop a socket to obtain a guaranteed-closed loopback port.
    let closed_port = {
        let tmp = TcpListener::bind("127.0.0.1:0").await.unwrap();
        tmp.local_addr().unwrap().port()
    };

    let relay = RelayServer::bind(RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: relay_dir.path().to_path_buf(),
        admin_email: Some("owner@bslab.local".into()),
        admin_password: Some("MuscleLink#2026".into()),
        pbkdf2_iterations: 50_000,
        ..RelayConfig::default()
    })
    .await
    .unwrap();
    let relay_origin = relay.http_origin();

    // Host has NO direct listener or QUIC punch enabled; only relay agent.
    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-relay-fallback".into());
    host_cfg.device_name = "Mac Studio Relay".into();
    host_cfg.direct_ipv4_bind = None;
    host_cfg.direct_ipv6_bind = None;
    host_cfg.quic_punch_enabled = false;
    host_cfg.relay_url = Some(relay_origin.clone());
    host_cfg.relay_email = Some("owner@bslab.local".into());
    host_cfg.relay_password = Some("MuscleLink#2026".into());
    host_cfg.allowed_roots = vec![media_dir.path().to_path_buf()];
    let host = HostDaemon::start(host_cfg).await.unwrap();
    let host_id = host.device_id().to_string();
    let ticket = host.create_pairing_ticket();

    let client = PocketClient::new(Some(&relay_origin), "TestPhoneRelay", "2.3.0").unwrap();
    client
        .login_with_password("owner@bslab.local", "MuscleLink#2026")
        .await
        .unwrap();
    wait_host_online(&client, &host_id).await;

    // Supply unreachable direct port alongside the pairing token; client must fall back cleanly to relay_mlnk.
    client
        .set_pairing_hint(
            Some(host_id.clone()),
            ticket.token,
            vec![format!("127.0.0.1:{closed_port}")],
        )
        .await;
    client.connect_host(&host_id, None).await.unwrap();
    assert_eq!(client.active_transport_route().await, "relay_mlnk");

    let dest = download_dir.path().join("relay.bin");
    let sum = client
        .download_blob_to_path("relay_only.bin", dest.to_str().unwrap(), 0, |_, _| {})
        .await
        .unwrap();
    assert_eq!(sum.route, "relay_mlnk");
    assert_eq!(sum.sha256, full_sha);
    assert_eq!(std::fs::read(&dest).unwrap(), blob_bytes);

    client.disconnect().await;
    host.shutdown().await;
    relay.shutdown().await;
}

#[tokio::test]
async fn pocket_client_detects_legacy_v1_server() {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let server_origin = format!("http://{addr}");
    let fake_host_kp = IdentityKeyPair::generate().unwrap();
    let host_pub = fake_host_kp.public_key_b64();

    let server = tokio::spawn(async move {
        loop {
            let Ok((mut stream, _)) = listener.accept().await else {
                break;
            };
            let host_pub = host_pub.clone();
            tokio::spawn(async move {
                let mut buf = vec![0u8; 4096];
                let n = stream.read(&mut buf).await.unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]);
                let first_line = req.lines().next().unwrap_or("");
                let (status, body) = if first_line.starts_with("GET /health ") {
                    ("200 OK", json!({ "status": "ok" }).to_string())
                } else if first_line.starts_with("GET /api/v1/devices/legacy-host ") {
                    (
                        "200 OK",
                        json!({
                            "deviceId": "legacy-host",
                            "name": "Legacy Mac",
                            "role": "host",
                            "platform": "darwin",
                            "identityKey": host_pub,
                            "membershipId": "m1",
                            "online": true,
                            "lastSeenAt": null,
                            "clientVersion": "1.0.0",
                            "harnessVersion": "1.0.0"
                        })
                        .to_string(),
                    )
                } else if first_line.starts_with("GET /ws/v1/connect ") {
                    // Reject WS upgrade so we verify connect_host selected legacy /ws/v1/connect!
                    (
                        "426 Upgrade Required",
                        json!({ "error": { "code": "LEGACY_WS_HIT", "message": "legacy v1 path" } })
                            .to_string(),
                    )
                } else {
                    ("404 Not Found", json!({ "error": { "code": "NOT_FOUND", "message": first_line } }).to_string())
                };
                let resp = format!(
                    "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
                let _ = stream.write_all(resp.as_bytes()).await;
            });
        }
    });

    let client = PocketClient::new(Some(&server_origin), "TestLegacy", "2.3.0").unwrap();
    client.check_health().await.unwrap();
    assert_eq!(client.server_protocol().await, None);

    let now = dsh_core::framing::now_ms();
    client
        .restore_credentials(dsh_core::StoredCredentials {
            server_origin: server_origin.clone(),
            account: "legacy@example.com".into(),
            device_id: "c1".into(),
            private_key_b64: fake_host_kp.private_key_b64(),
            public_key_b64: fake_host_kp.public_key_b64(),
            tokens: dsh_core::DeviceTokenPair {
                access_token: "at".into(),
                access_token_expires_at: now + 3_600_000,
                refresh_token: "rt".into(),
                refresh_token_expires_at: now + 86_400_000,
            },
            server_protocol: None,
        })
        .await
        .unwrap();

    let err = client.connect_host("legacy-host", None).await.unwrap_err();
    let msg = err.to_string();
    assert!(
        msg.contains("426") || msg.contains("中转控制通道") || msg.contains("Upgrade"),
        "expected legacy /ws/v1/connect attempt error, got: {msg}"
    );
    assert!(!client.supports_native_binary_transfer().await);

    server.abort();
}

/// Spawns a raw TCP HTTP/1.1 reverse proxy simulating Caddy's:
/// `handle_path /mlnk/* { reverse_proxy <upstream_addr> }`
/// Rewrites the first request line by stripping `/mlnk`, returns 404 for non-`/mlnk` paths,
/// and bidirectionally copies bytes so WebSocket upgrades work identically to Caddy.
async fn spawn_mlnk_subpath_proxy(upstream_addr: std::net::SocketAddr) -> (String, tokio::task::JoinHandle<()>) {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let proxy_addr = listener.local_addr().unwrap();
    let origin = format!("http://{proxy_addr}");
    let task = tokio::spawn(async move {
        loop {
            let Ok((mut client_sock, _)) = listener.accept().await else {
                break;
            };
            tokio::spawn(async move {
                let mut buf = Vec::with_capacity(4096);
                let mut tmp = [0u8; 2048];
                let header_end = loop {
                    let Ok(n) = client_sock.read(&mut tmp).await else {
                        return;
                    };
                    if n == 0 {
                        return;
                    }
                    buf.extend_from_slice(&tmp[..n]);
                    if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
                        break pos + 4;
                    }
                };
                let header_str = String::from_utf8_lossy(&buf[..header_end]).to_string();
                let mut lines = header_str.splitn(2, "\r\n");
                let first_line = lines.next().unwrap_or_default();
                let rest_headers = lines.next().unwrap_or_default();
                let mut parts = first_line.split_whitespace();
                let (Some(method), Some(path_q), Some(version)) =
                    (parts.next(), parts.next(), parts.next())
                else {
                    return;
                };
                if !path_q.starts_with("/mlnk/") && path_q != "/mlnk" {
                    let body = "{\"error\":{\"code\":\"NOT_FOUND\",\"message\":\"not under /mlnk\"}}";
                    let resp = format!(
                        "HTTP/1.1 404 Not Found\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                        body.len()
                    );
                    let _ = client_sock.write_all(resp.as_bytes()).await;
                    return;
                }
                let stripped = path_q.strip_prefix("/mlnk").unwrap_or("/");
                let stripped = if stripped.is_empty() { "/" } else { stripped };
                let is_ws = rest_headers
                    .lines()
                    .any(|l| l.to_ascii_lowercase().contains("upgrade: websocket"));
                let rewritten = if is_ws {
                    format!("{method} {stripped} {version}\r\n{rest_headers}")
                } else {
                    let filtered: String = rest_headers
                        .split("\r\n")
                        .filter(|l| !l.to_ascii_lowercase().starts_with("connection:"))
                        .collect::<Vec<_>>()
                        .join("\r\n");
                    format!("{method} {stripped} {version}\r\nConnection: close\r\n{filtered}")
                };
                let Ok(mut upstream) = tokio::net::TcpStream::connect(upstream_addr).await else {
                    return;
                };
                let _ = upstream.set_nodelay(true);
                let _ = client_sock.set_nodelay(true);
                if upstream.write_all(rewritten.as_bytes()).await.is_err() {
                    return;
                }
                if header_end < buf.len() && upstream.write_all(&buf[header_end..]).await.is_err() {
                    return;
                }
                let _ = tokio::io::copy_bidirectional(&mut client_sock, &mut upstream).await;
            });
        }
    });
    (origin, task)
}

#[tokio::test]
async fn zero_touch_upgrade_subpath_discovery_and_device_key_proof_e2e() {
    let relay_dir = tempfile::tempdir().unwrap();
    let host_dir = tempfile::tempdir().unwrap();
    let media_dir = tempfile::tempdir().unwrap();
    let download_dir = tempfile::tempdir().unwrap();

    // Generate pre-existing Mac & Phone X25519 identity keypairs (simulating legacy v1 devices).
    let host_kp = IdentityKeyPair::generate().unwrap();
    let phone_kp = IdentityKeyPair::generate().unwrap();
    let attacker_kp = IdentityKeyPair::generate().unwrap();
    let host_id = "mac-legacy-migrated";
    let phone_id = "phone-legacy-v2502a";
    let host_fp = dsh_core::format_identity_fingerprint(&host_kp.public_key_b64()).unwrap();
    let phone_fp = dsh_core::format_identity_fingerprint(&phone_kp.public_key_b64()).unwrap();

    // Pre-write migrated host-identity.json & trusted_peers.json into host_dir.
    std::fs::write(
        host_dir.path().join("host-identity.json"),
        serde_json::to_vec_pretty(&json!({
            "deviceId": host_id,
            "privateKeyB64": host_kp.private_key_b64(),
            "publicKeyB64": host_kp.public_key_b64(),
        }))
        .unwrap(),
    )
    .unwrap();
    std::fs::write(
        host_dir.path().join("trusted_peers.json"),
        serde_json::to_vec_pretty(&json!({
            "peers": {
                phone_id: {
                    "deviceId": phone_id,
                    "publicKeyB64": phone_kp.public_key_b64(),
                    "fingerprint": phone_fp,
                    "name": "V2502A",
                    "platform": "android",
                    "clientVersion": null,
                    "trustedAt": 1790000000000u64,
                }
            }
        }))
        .unwrap(),
    )
    .unwrap();

    // Pre-write relay-preseed.json (zero private keys, zero admin password needed!).
    let preseed_path = relay_dir.path().join("relay-preseed.json");
    std::fs::write(
        &preseed_path,
        serde_json::to_vec_pretty(&json!({
            "email": "owner@bslab.local",
            "devices": [
                {
                    "deviceId": host_id,
                    "role": "host",
                    "name": "Mac Studio",
                    "platform": "darwin",
                    "identityKey": host_kp.public_key_b64(),
                },
                {
                    "deviceId": phone_id,
                    "role": "client",
                    "name": "V2502A",
                    "platform": "android",
                    "identityKey": phone_kp.public_key_b64(),
                }
            ]
        }))
        .unwrap(),
    )
    .unwrap();

    let (blob_bytes, full_sha) = generate_test_bytes(512 * 1024);
    std::fs::write(media_dir.path().join("migrated.bin"), &blob_bytes).unwrap();

    let relay = RelayServer::bind(RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: relay_dir.path().to_path_buf(),
        admin_email: None,
        admin_password: None,
        preseed_file: Some(preseed_path),
        pbkdf2_iterations: 50_000,
        ..RelayConfig::default()
    })
    .await
    .unwrap();

    // Put a Caddy-like `/mlnk` subpath reverse proxy in front of dsh-relayd.
    let (proxy_origin, proxy_task) = spawn_mlnk_subpath_proxy(relay.local_addr()).await;
    let proxy_mlnk_url = format!("{proxy_origin}/mlnk");

    // Start dsh-hostd WITHOUT email or password — authenticates via Noise_N device-key proof!
    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.direct_ipv4_bind = None;
    host_cfg.direct_ipv6_bind = None;
    host_cfg.quic_punch_enabled = false;
    host_cfg.relay_url = Some(proxy_mlnk_url.clone());
    host_cfg.relay_email = None;
    host_cfg.relay_password = None;
    host_cfg.allowed_roots = vec![media_dir.path().to_path_buf()];
    let host = HostDaemon::start(host_cfg).await.unwrap();

    // Security checks on /mlnk/api/v1/auth/device-{challenge,verify}:
    let http = reqwest::Client::new();
    // 1. Unknown device returns 404 DEVICE_NOT_REGISTERED.
    let unk = http
        .post(format!("{proxy_mlnk_url}/api/v1/auth/device-challenge"))
        .json(&json!({ "deviceId": "no-such-device" }))
        .send()
        .await
        .unwrap();
    assert_eq!(unk.status().as_u16(), 404);

    // 2. Wrong private key cannot decrypt sealedNonce.
    let ch = http
        .post(format!("{proxy_mlnk_url}/api/v1/auth/device-challenge"))
        .json(&json!({ "deviceId": phone_id }))
        .send()
        .await
        .unwrap();
    assert_eq!(ch.status().as_u16(), 200);
    let ch_val: Value = ch.json().await.unwrap();
    let ch_id = ch_val["challengeId"].as_str().unwrap();
    let sealed = ch_val["sealedNonce"].as_str().unwrap();
    let atk_link_kp = dsh_link_proto::IdentityKeyPair::from_base64url(
        &attacker_kp.private_key_b64(),
        &attacker_kp.public_key_b64(),
    )
    .unwrap();
    assert!(dsh_link_proto::open_device_challenge(&atk_link_kp, phone_id, sealed).is_err());

    // 3. Valid proof succeeds ONCE; replay of same challengeId is rejected with 401!
    let phone_link_kp = dsh_link_proto::IdentityKeyPair::from_base64url(
        &phone_kp.private_key_b64(),
        &phone_kp.public_key_b64(),
    )
    .unwrap();
    let nonce = dsh_link_proto::open_device_challenge(&phone_link_kp, phone_id, sealed).unwrap();
    let proof = dsh_link_proto::compute_device_challenge_proof(&nonce, ch_id, phone_id);
    let v_ok = http
        .post(format!("{proxy_mlnk_url}/api/v1/auth/device-verify"))
        .json(&json!({ "deviceId": phone_id, "challengeId": ch_id, "proof": proof }))
        .send()
        .await
        .unwrap();
    assert_eq!(v_ok.status().as_u16(), 200);
    let v_replay = http
        .post(format!("{proxy_mlnk_url}/api/v1/auth/device-verify"))
        .json(&json!({ "deviceId": phone_id, "challengeId": ch_id, "proof": proof }))
        .send()
        .await
        .unwrap();
    assert_eq!(v_replay.status().as_u16(), 401);

    // Now test PocketClient zero-touch upgrade with bogus OLD v1 tokens (future expiry -> triggers 401 retry!).
    let now = dsh_core::framing::now_ms();
    let client = PocketClient::new(Some(&proxy_origin), "V2502A", "2.4.0").unwrap();
    client
        .restore_credentials(dsh_core::StoredCredentials {
            server_origin: proxy_origin.clone(),
            account: "owner@bslab.local".into(),
            device_id: phone_id.into(),
            private_key_b64: phone_kp.private_key_b64(),
            public_key_b64: phone_kp.public_key_b64(),
            tokens: dsh_core::DeviceTokenPair {
                access_token: "legacy_v1_bogus_access".into(),
                access_token_expires_at: now + 3_600_000,
                refresh_token: "legacy_v1_bogus_refresh".into(),
                refresh_token_expires_at: now + 86_400_000,
            },
            server_protocol: None,
        })
        .await
        .unwrap();

    // list_hosts() automatically discovers `/mlnk/health`, performs Noise_N proof, and returns hosts!
    let mut host_online = false;
    for _ in 0..80 {
        let hosts = client.list_hosts().await.unwrap();
        if hosts.iter().any(|h| h.device_id == host_id && h.online) {
            host_online = true;
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    assert!(host_online, "passwordless hostd did not come online behind /mlnk");

    // Verify user-visible server_origin stayed BARE (no `/mlnk` injected!) while tokens migrated!
    let exported = client.export_credentials().await.unwrap();
    assert_eq!(exported.server_origin, proxy_origin);
    assert_eq!(exported.server_protocol.as_deref(), Some("mlnk-v1"));
    assert_ne!(exported.tokens.access_token, "legacy_v1_bogus_access");
    assert_ne!(exported.tokens.refresh_token, "legacy_v1_bogus_refresh");

    // Also verify expired bogus v1 tokens auto-migrate inside valid_access_token()!
    let client_expired = PocketClient::new(Some(&proxy_origin), "V2502A", "2.4.0").unwrap();
    client_expired
        .restore_credentials(dsh_core::StoredCredentials {
            server_origin: proxy_origin.clone(),
            account: "owner@bslab.local".into(),
            device_id: phone_id.into(),
            private_key_b64: phone_kp.private_key_b64(),
            public_key_b64: phone_kp.public_key_b64(),
            tokens: dsh_core::DeviceTokenPair {
                access_token: "expired_v1_access".into(),
                access_token_expires_at: now.saturating_sub(60_000),
                refresh_token: "expired_v1_refresh".into(),
                refresh_token_expires_at: now.saturating_sub(60_000),
            },
            server_protocol: None,
        })
        .await
        .unwrap();
    let hosts_after_expired = client_expired.list_hosts().await.unwrap();
    assert!(hosts_after_expired.iter().any(|h| h.device_id == host_id && h.online));
    assert_eq!(
        client_expired.export_credentials().await.unwrap().server_origin,
        proxy_origin
    );

    // Connect over `/mlnk/ws/v2/connect` with NO pairing token and download a file!
    let caps = client_expired.connect_host(host_id, Some(&host_fp)).await.unwrap();
    assert_eq!(client_expired.active_transport_route().await, "relay_mlnk");
    assert!(caps.iter().any(|c| c == "mlnk.v1"));

    let dest = download_dir.path().join("migrated_dl.bin");
    let summary = client_expired
        .download_blob_to_path("migrated.bin", dest.to_str().unwrap(), 0, |_, _| {})
        .await
        .unwrap();
    assert_eq!(summary.total_bytes, (512 * 1024) as u64);
    assert_eq!(summary.sha256, full_sha);
    assert_eq!(summary.route, "relay_mlnk");
    assert_eq!(std::fs::read(&dest).unwrap(), blob_bytes);

    client_expired.disconnect().await;
    host.shutdown().await;
    relay.shutdown().await;
    proxy_task.abort();
}

#[tokio::test]
async fn pocket_client_chunked_large_session_list_and_stream_snapshot_e2e() {
    let relay_dir = tempfile::tempdir().unwrap();
    let host_dir = tempfile::tempdir().unwrap();

    let relay = RelayServer::bind(RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: relay_dir.path().to_path_buf(),
        admin_email: Some("owner@bslab.local".into()),
        admin_password: Some("MuscleLink#2026".into()),
        pbkdf2_iterations: 50_000,
        ..RelayConfig::default()
    })
    .await
    .unwrap();
    let relay_origin = relay.http_origin();

    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-chunk-e2e".into());
    host_cfg.device_name = "Mac Chunk Test".into();
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    host_cfg.advertise_loopback = true;
    host_cfg.relay_url = Some(relay_origin.clone());
    host_cfg.relay_email = Some("owner@bslab.local".into());
    host_cfg.relay_password = Some("MuscleLink#2026".into());
    let host = HostDaemon::start(host_cfg).await.unwrap();
    let host_id = host.device_id().to_string();
    let ticket = host.create_pairing_ticket();

    // Mock DSH host-bridge IPC client serving ~450 KB session/list, echoing 250 KB prompt,
    // and emitting a 1.5 MB session/follow snapshot.
    let ipc = UnixStream::connect(host.ipc_socket_path()).await.unwrap();
    let (ipc_rd, mut ipc_wr) = ipc.into_split();
    let (out_tx, mut out_rx) = tokio::sync::mpsc::channel::<String>(64);
    let writer_task = tokio::spawn(async move {
        while let Some(line) = out_rx.recv().await {
            if ipc_wr.write_all(line.as_bytes()).await.is_err() {
                break;
            }
            if ipc_wr.write_all(b"\n").await.is_err() {
                break;
            }
            let _ = ipc_wr.flush().await;
        }
    });
    let _ = out_tx
        .send(json!({ "type": "bridge.hello" }).to_string())
        .await;

    let out_tx_c = out_tx.clone();
    let bridge_task = tokio::spawn(async move {
        let mut lines = BufReader::new(ipc_rd).lines();
        while let Ok(Some(line)) = lines.next_line().await {
            let Ok(msg) = serde_json::from_str::<Value>(&line) else {
                continue;
            };
            match msg["type"].as_str().unwrap_or("") {
                "gateway.call" => {
                    let id = msg["id"].as_str().unwrap_or("");
                    let method = msg["method"].as_str().unwrap_or("");
                    let reply = match method {
                        "session/list" => {
                            let sessions: Vec<Value> = (0..600)
                                .map(|i| {
                                    json!({
                                        "id": format!("sess-{i:04}"),
                                        "title": format!("历史会话 #{i}"),
                                        "preview": "p".repeat(650),
                                    })
                                })
                                .collect();
                            json!({ "type": "gateway.result", "id": id, "ok": true, "result": { "sessions": sessions } })
                        }
                        "session/prompt" => {
                            let img_len = msg["params"]["imageBase64"]
                                .as_str()
                                .map(|s| s.len())
                                .unwrap_or(0);
                            json!({ "type": "gateway.result", "id": id, "ok": true, "result": { "imageBytes": img_len } })
                        }
                        _ => json!({ "type": "gateway.result", "id": id, "ok": true, "result": {} }),
                    };
                    let _ = out_tx_c.send(reply.to_string()).await;
                }
                "gateway.stream.open" => {
                    let sid = msg["streamId"].as_str().unwrap_or("").to_string();
                    let snapshot = json!({
                        "type": "gateway.stream.frame",
                        "streamId": sid,
                        "payload": {
                            "type": "snapshot",
                            "history": "H".repeat(1536 * 1024),
                        }
                    });
                    let _ = out_tx_c.send(snapshot.to_string()).await;
                    let _ = out_tx_c
                        .send(
                            json!({
                                "type": "gateway.stream.close",
                                "streamId": sid,
                                "reason": "done"
                            })
                            .to_string(),
                        )
                        .await;
                }
                _ => {}
            }
        }
    });

    let client = PocketClient::new(Some(&relay_origin), "TestPhoneChunk", "2.4.1").unwrap();
    client
        .login_with_password("owner@bslab.local", "MuscleLink#2026")
        .await
        .unwrap();
    wait_host_online(&client, &host_id).await;
    client
        .set_pairing_hint(Some(host_id.clone()), ticket.token, ticket.direct)
        .await;
    client.connect_host(&host_id, None).await.unwrap();

    // 450 KB RpcOk
    let list_res = client
        .call_rpc("session/list", json!({}))
        .await
        .unwrap();
    let sessions = list_res["sessions"].as_array().unwrap();
    assert_eq!(sessions.len(), 600);
    assert!(serde_json::to_vec(&list_res).unwrap().len() > 400_000);

    // 250 KB RpcReq
    let prompt_res = client
        .call_rpc("session/prompt", json!({ "imageBase64": "I".repeat(250 * 1024) }))
        .await
        .unwrap();
    assert_eq!(prompt_res["imageBytes"], 250 * 1024);

    // 1.5 MB StreamFrame JSON snapshot
    let mut events = client.subscribe_events().await.unwrap();
    let stream_id = "big-follow-1";
    client
        .open_stream_with_id(stream_id, "session/follow", json!({ "sessionId": "sess-0001" }))
        .await
        .unwrap();
    let mut got_big_snapshot = false;
    let deadline = Instant::now() + Duration::from_secs(10);
    while Instant::now() < deadline {
        match tokio::time::timeout(Duration::from_millis(500), events.recv()).await {
            Ok(Ok(ev)) if ev.event == "harness.remote.frame" && ev.data["streamId"] == stream_id => {
                if let Some(h) = ev.data["value"]["history"].as_str() {
                    assert_eq!(h.len(), 1536 * 1024);
                    got_big_snapshot = true;
                    break;
                }
            }
            _ => {}
        }
    }
    assert!(got_big_snapshot, "expected 1.5 MB chunked stream snapshot frame");

    client.disconnect().await;
    bridge_task.abort();
    drop(out_tx);
    let _ = writer_task.await;
    host.shutdown().await;
    relay.shutdown().await;
}

#[tokio::test]
async fn offline_cloud_lan_discovery_connect_stealth_and_lockdown() {
    use dsh_core::{CachedHostProfile, DeviceTokenPair, StoredCredentials};
    use dsh_link_proto::{
        DEFAULT_HANDSHAKE_TIMEOUT, HandshakeInitMeta, HandshakeInitSecret,
        IdentityKeyPair as LinkIdentityKeyPair, MuxSession, NoopMuxHandler, TransportMode,
        build_lan_discovery_probe, client_handshake_stream, default_local_capabilities,
    };
    use tokio::net::{TcpStream, UdpSocket};

    let tmp_dir = tempfile::tempdir().unwrap();
    let host_dir = tmp_dir.path().join("host");
    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir);
    host_cfg.device_name = "Home Mac Studio".into();
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    host_cfg.lan_discovery_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.relay_url = None;
    host_cfg.advertise_loopback = true;

    let host = HostDaemon::start(host_cfg).await.unwrap();
    let host_id = host.device_id().to_string();
    let host_pub_b64 = host.identity_key_b64();
    let host_fp = host.fingerprint();
    let tcp_addr = host.direct_ipv4_addr().unwrap();
    let udp_addr = host.lan_discovery_addr().expect("UDP discovery socket should be bound");
    let ipc_path = host.ipc_socket_path().to_path_buf();

    // Attach mock IPC host-bridge answering `session/list`.
    let mut ipc_stream = UnixStream::connect(&ipc_path).await.unwrap();
    ipc_stream
        .write_all(
            format!(
                "{}\n",
                json!({
                    "type": "bridge.hello",
                    "name": "offline-bridge",
                    "harnessVersion": "2.6.1"
                })
            )
            .as_bytes(),
        )
        .await
        .unwrap();
    let (ipc_r, mut ipc_w) = ipc_stream.into_split();
    let (out_tx, mut out_rx) = tokio::sync::mpsc::channel::<String>(32);
    let writer_task = tokio::spawn(async move {
        while let Some(line) = out_rx.recv().await {
            if ipc_w.write_all(line.as_bytes()).await.is_err()
                || ipc_w.write_all(b"\n").await.is_err()
            {
                break;
            }
        }
    });
    let bridge_task = tokio::spawn(async move {
        let mut lines = BufReader::new(ipc_r).lines();
        while let Ok(Some(line)) = lines.next_line().await {
            let Ok(msg) = serde_json::from_str::<Value>(&line) else {
                continue;
            };
            if msg.get("type").and_then(Value::as_str) == Some("gateway.call") {
                let id = msg["id"].as_str().unwrap_or("");
                let method = msg["method"].as_str().unwrap_or("");
                let resp = if method == "session/list" {
                    json!({
                        "type": "gateway.result",
                        "id": id,
                        "ok": true,
                        "result": { "sessions": [{ "id": "lan-sess-1", "title": "Offline Home Session" }] }
                    })
                } else {
                    json!({
                        "type": "gateway.result",
                        "id": id,
                        "ok": false,
                        "error": { "code": "UNKNOWN_ENDPOINT", "message": method }
                    })
                };
                let _ = out_tx.send(resp.to_string()).await;
            }
        }
    });

    // Pair the client identity directly once via ticket so host trusts this client key.
    let client_kp = IdentityKeyPair::generate().unwrap();
    let client_link_kp = LinkIdentityKeyPair::from_base64url(
        &client_kp.private_key_b64(),
        &client_kp.public_key_b64(),
    )
    .unwrap();
    let client_id = "offline-phone-1".to_string();
    let pairing_token = host.create_pairing_ticket().token.expect("pairing token");
    {
        let mut stream = TcpStream::connect(tcp_addr).await.unwrap();
        let outcome = client_handshake_stream(
            &mut stream,
            &client_link_kp,
            &host_pub_b64,
            HandshakeInitMeta {
                mode: TransportMode::Direct,
                connection_id: "pair-1".into(),
                host_device_id: host_id.clone(),
                client_device_id: client_id.clone(),
            },
            HandshakeInitSecret {
                pairing_token: Some(pairing_token),
                client_name: Some("Offline Phone".into()),
                platform: Some("android".into()),
                client_version: Some("2.6.1".into()),
                capabilities: default_local_capabilities(),
                punch_nonce: None,
            },
            DEFAULT_HANDSHAKE_TIMEOUT,
        )
        .await
        .expect("initial direct pairing should succeed");
        let sess = MuxSession::from_stream(stream, outcome, true, Arc::new(NoopMuxHandler));
        sess.close();
    }

    // 1. Stealth check: wrong-hash probe & garbage packets receive 0 bytes.
    let probe_sock = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let mut recv_buf = [0u8; 256];
    let bad_probe_1 = build_lan_discovery_probe("wrong-host-id", &host_pub_b64, [1; 8]);
    let bad_probe_2 = build_lan_discovery_probe(&host_id, "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB", [2; 8]);
    probe_sock.send_to(&bad_probe_1, udp_addr).await.unwrap();
    probe_sock.send_to(&bad_probe_2, udp_addr).await.unwrap();
    probe_sock.send_to(b"RANDOM_GARBAGE_BYTES_NOT_MLKD", udp_addr).await.unwrap();
    assert!(
        tokio::time::timeout(Duration::from_millis(200), probe_sock.recv_from(&mut recv_buf))
            .await
            .is_err(),
        "stealth UDP discovery must reply 0 bytes to unauthorized or garbage probes"
    );

    // 2. Cloud-independent PocketClient pointing at dead cloud URL with expired token & STALE cached IP.
    let dead_cloud = "http://127.0.0.1:1";
    let client = PocketClient::new(Some(dead_cloud), "Offline Phone", "2.6.1").unwrap();
    client
        .restore_credentials(StoredCredentials {
            server_origin: dead_cloud.into(),
            account: "owner@bslab.local".into(),
            device_id: client_id,
            private_key_b64: client_kp.private_key_b64(),
            public_key_b64: client_kp.public_key_b64(),
            tokens: DeviceTokenPair {
                access_token: "expired-access-token".into(),
                access_token_expires_at: 1,
                refresh_token: "expired-refresh-token".into(),
                refresh_token_expires_at: 1,
            },
            server_protocol: Some("mlnk-v1".into()),
        })
        .await
        .unwrap();
    client
        .restore_cached_hosts(vec![CachedHostProfile {
            device_id: host_id.clone(),
            name: "Home Mac Studio".into(),
            platform: "macos".into(),
            identity_key: host_pub_b64.clone(),
            fingerprint: host_fp.clone(),
            harness_version: Some("2.6.1".into()),
            last_lan_endpoints: vec!["192.0.2.99:9443".into()],
            updated_at_ms: 1,
        }])
        .await;
    client.set_lan_discovery_target_override(Some(udp_addr)).await;

    // 3. list_hosts() succeeds with online == true even though cloud is completely dead!
    let hosts = client
        .list_hosts()
        .await
        .expect("list_hosts must return live LAN host when cloud is offline");
    assert_eq!(hosts.len(), 1);
    assert_eq!(hosts[0].device_id, host_id);
    assert!(hosts[0].online);

    // 4. Cached host endpoint should now contain the freshly discovered live TCP addr.
    let exported = client.export_cached_hosts().await;
    assert_eq!(exported[0].last_lan_endpoints[0], tcp_addr.to_string());

    // 5. inspect_host() also succeeds offline via cached profile + live LAN probe.
    let inspected = client
        .inspect_host(&host_id)
        .await
        .expect("inspect_host must succeed offline for live LAN host");
    assert!(inspected.online);
    assert_eq!(inspected.fingerprint.as_deref(), Some(host_fp.as_str()));

    // 6. Reset cached endpoint back to STALE IP and call connect_host() directly (no list_hosts first!)
    // to prove connect_host() itself performs UDP hash discovery + Noise_IK with ZERO cloud calls!
    client
        .restore_cached_hosts(vec![CachedHostProfile {
            device_id: host_id.clone(),
            name: "Home Mac Studio".into(),
            platform: "macos".into(),
            identity_key: host_pub_b64.clone(),
            fingerprint: host_fp.clone(),
            harness_version: Some("2.6.1".into()),
            last_lan_endpoints: vec!["192.0.2.99:9443".into()],
            updated_at_ms: 1,
        }])
        .await;
    let caps = client
        .connect_host(&host_id, Some(&host_fp))
        .await
        .expect("connect_host must succeed over offline LAN direct");
    assert!(caps.iter().any(|c| c == "mlnk.v1"));
    assert_eq!(client.active_transport_route().await, "direct_lan");
    assert_eq!(
        client.export_cached_hosts().await[0].last_lan_endpoints[0],
        tcp_addr.to_string()
    );

    let list_res = client
        .list_sessions()
        .await
        .expect("session/list RPC over offline LAN direct should succeed");
    assert_eq!(list_res["sessions"][0]["id"], "lan-sess-1");
    client.disconnect().await;

    // 7. Lockdown silently drops even a valid hash probe!
    host.set_lockdown(true, "emergency lockdown test");
    let valid_probe = build_lan_discovery_probe(&host_id, &host_pub_b64, [9; 8]);
    probe_sock.send_to(&valid_probe, udp_addr).await.unwrap();
    assert!(
        tokio::time::timeout(Duration::from_millis(200), probe_sock.recv_from(&mut recv_buf))
            .await
            .is_err(),
        "locked down host must silently drop even valid LAN discovery probes"
    );
    assert!(
        client.list_hosts().await.is_err(),
        "list_hosts must fail when cloud is dead and host is locked down"
    );

    // 8. Unlocking restores valid discovery replies immediately.
    host.set_lockdown(false, "all clear");
    probe_sock.send_to(&valid_probe, udp_addr).await.unwrap();
    let (n, _) = tokio::time::timeout(Duration::from_millis(500), probe_sock.recv_from(&mut recv_buf))
        .await
        .expect("unlocked host must reply to valid probe")
        .unwrap();
    assert_eq!(
        dsh_link_proto::verify_lan_discovery_reply(&recv_buf[..n], &host_id, &host_pub_b64, [9; 8]),
        Some(tcp_addr.port())
    );

    bridge_task.abort();
    let _ = writer_task.await;
    host.shutdown().await;
}

#[tokio::test]
async fn pocket_client_blob_download_cancel_stops_stream_and_skips_audit() {
    const CANCEL_BLOB_SIZE: usize = 32 * 1024 * 1024;
    let relay_dir = tempfile::tempdir().unwrap();
    let host_dir = tempfile::tempdir().unwrap();
    let media_dir = tempfile::tempdir().unwrap();
    let download_dir = tempfile::tempdir().unwrap();

    let (blob_bytes, _) = generate_test_bytes(CANCEL_BLOB_SIZE);
    std::fs::write(media_dir.path().join("cancel_32mb.bin"), &blob_bytes).unwrap();

    let relay = RelayServer::bind(RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: relay_dir.path().to_path_buf(),
        admin_email: Some("owner@bslab.local".into()),
        admin_password: Some("MuscleLink#2026".into()),
        pbkdf2_iterations: 50_000,
        ..RelayConfig::default()
    })
    .await
    .unwrap();
    let relay_origin = relay.http_origin();

    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-cancel-e2e".into());
    host_cfg.device_name = "Mac Studio Cancel".into();
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    host_cfg.advertise_loopback = true;
    host_cfg.relay_url = Some(relay_origin.clone());
    host_cfg.relay_email = Some("owner@bslab.local".into());
    host_cfg.relay_password = Some("MuscleLink#2026".into());
    host_cfg.allowed_roots = vec![media_dir.path().to_path_buf()];
    let host = HostDaemon::start(host_cfg).await.unwrap();
    let host_id = host.device_id().to_string();
    let ticket = host.create_pairing_ticket();

    let client = PocketClient::new(Some(&relay_origin), "TestPhoneCancel", "2.6.11").unwrap();
    client
        .login_with_password("owner@bslab.local", "MuscleLink#2026")
        .await
        .unwrap();
    wait_host_online(&client, &host_id).await;
    client
        .set_pairing_hint(Some(host_id.clone()), ticket.token, ticket.direct)
        .await;
    client.connect_host(&host_id, None).await.unwrap();

    // Verify pre-cancelled token returns CANCELLED immediately without contacting host.
    let dest_pre = download_dir.path().join("pre_cancelled.bin");
    let (_pre_tx, pre_rx) = tokio::sync::watch::channel(true);
    let pre_err = client
        .download_blob_to_path_cancellable("cancel_32mb.bin", dest_pre.to_str().unwrap(), 0, pre_rx, |_, _| {})
        .await
        .unwrap_err();
    assert!(
        matches!(pre_err, dsh_core::DshError::Rpc { ref code, .. } if code == "CANCELLED"),
        "expected CANCELLED for pre-cancelled download, got: {pre_err:?}"
    );

    // Cancel mid-stream after the first progress callback.
    let dest = download_dir.path().join("cancelled.bin");
    let (cancel_tx, cancel_rx) = tokio::sync::watch::channel(false);
    let cancel_tx_cb = cancel_tx.clone();
    let started = Instant::now();
    let err = client
        .download_blob_to_path_cancellable(
            "cancel_32mb.bin",
            dest.to_str().unwrap(),
            0,
            cancel_rx,
            move |received, _total| {
                if received > 0 {
                    let _ = cancel_tx_cb.send(true);
                }
            },
        )
        .await
        .unwrap_err();
    let elapsed = started.elapsed();
    assert!(
        matches!(err, dsh_core::DshError::Rpc { ref code, .. } if code == "CANCELLED"),
        "expected CANCELLED error, got: {err:?}"
    );
    assert!(
        elapsed < Duration::from_secs(5),
        "cancel should return promptly, took {elapsed:?}"
    );

    // Give hostd a brief moment to process BlobError(CANCELLED) and stop sending.
    tokio::time::sleep(Duration::from_millis(150)).await;
    let completed_audit = host.recent_audit(100).into_iter().any(|entry| {
        entry.event == "blob.download"
            && entry
                .detail
                .as_deref()
                .is_some_and(|d| d.contains("cancel_32mb.bin"))
    });
    assert!(
        !completed_audit,
        "cancelled download must not record blob.download completion in host audit ledger"
    );

    client.disconnect().await;
    host.shutdown().await;
    relay.shutdown().await;
}
