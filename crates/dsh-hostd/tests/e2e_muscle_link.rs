use std::net::SocketAddr;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::time::Duration;

use dsh_hostd::{HostDaemon, HostdConfig};
use dsh_link_proto::{
    BlobEvent, BoxFuture, DEFAULT_HANDSHAKE_TIMEOUT, HandshakeInitMeta, HandshakeInitSecret,
    IdentityKeyPair, MuxHandler, MuxSession, NoopMuxHandler, StreamPayload, TransportMode,
    WirePacket, client_handshake_channels, client_handshake_stream, decode_packet, encode_packet,
    hex_encode,
};
use dsh_relayd::{RelayConfig, RelayServer};
use futures_util::{SinkExt, StreamExt};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpStream, UnixStream};
use tokio::sync::mpsc;
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use uuid::Uuid;

const TWENTY_MIB: usize = 20 * 1024 * 1024;
const NINE_MIB: usize = 9 * 1024 * 1024;

fn generate_deterministic_video_bytes(len: usize) -> (Vec<u8>, String) {
    let mut data = vec![0u8; len];
    // Deterministic fast xorshift64 stream simulating incompressible video bytes.
    let mut state: u64 = 0x51a9_c3f7_8b2d_14e5;
    for chunk in data.as_chunks_mut::<8>().0 {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        chunk.copy_from_slice(&state.to_le_bytes());
    }
    let rem = len % 8;
    if rem > 0 {
        let start = len - rem;
        state ^= state << 13;
        data[start..].copy_from_slice(&state.to_le_bytes()[..rem]);
    }
    let mut hasher = Sha256::new();
    hasher.update(&data);
    (data, hex_encode(&hasher.finalize()))
}

async fn login_and_register_client(
    http: &reqwest::Client,
    relay_origin: &str,
    email: &str,
    password: &str,
    client_device_id: &str,
    client_pub_b64: &str,
) -> (String, String, String) {
    let login_resp = http
        .post(format!("{relay_origin}/api/v1/auth/password/login"))
        .json(&json!({ "email": email, "password": password }))
        .send()
        .await
        .unwrap();
    assert!(login_resp.status().is_success());
    let login_json: Value = login_resp.json().await.unwrap();
    let sess = login_json["sessionToken"].as_str().unwrap().to_string();

    let reg_resp = http
        .post(format!("{relay_origin}/api/v1/devices/register"))
        .bearer_auth(&sess)
        .json(&json!({
            "deviceId": client_device_id,
            "role": "client",
            "name": "Test Phone",
            "platform": "android",
            "identityKey": client_pub_b64,
            "clientVersion": "0.1.0",
        }))
        .send()
        .await
        .unwrap();
    assert!(reg_resp.status().is_success());
    let reg_json: Value = reg_resp.json().await.unwrap();
    let atk = reg_json["tokens"]["accessToken"].as_str().unwrap().to_string();
    let rtk = reg_json["tokens"]["refreshToken"].as_str().unwrap().to_string();
    (sess, atk, rtk)
}

async fn wait_for_host_online(
    http: &reqwest::Client,
    relay_origin: &str,
    access_token: &str,
    host_device_id: &str,
) -> Value {
    for _ in 0..80 {
        let resp = http
            .get(format!("{relay_origin}/api/v1/hosts/{host_device_id}"))
            .bearer_auth(access_token)
            .send()
            .await
            .unwrap();
        if resp.status().is_success() {
            let body: Value = resp.json().await.unwrap();
            if body["device"]["online"].as_bool() == Some(true) {
                return body["device"].clone();
            }
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    panic!("host {host_device_id} did not come online on relay in time");
}

async fn connect_direct(
    addr: SocketAddr,
    client_kp: &IdentityKeyPair,
    client_device_id: &str,
    host_pub_b64: &str,
    host_device_id: &str,
    pairing_token: Option<String>,
) -> dsh_link_proto::Result<MuxSession> {
    let mut stream = TcpStream::connect(addr).await?;
    let _ = stream.set_nodelay(true);
    let outcome = client_handshake_stream(
        &mut stream,
        client_kp,
        host_pub_b64,
        HandshakeInitMeta {
            mode: TransportMode::Direct,
            connection_id: Uuid::new_v4().to_string(),
            host_device_id: host_device_id.to_string(),
            client_device_id: client_device_id.to_string(),
        },
        HandshakeInitSecret {
            pairing_token,
            client_name: Some("E2E Phone".into()),
            platform: Some("android".into()),
            client_version: Some("0.1.0".into()),
            capabilities: dsh_link_proto::default_local_capabilities(),
            punch_nonce: None,
        },
        DEFAULT_HANDSHAKE_TIMEOUT,
    )
    .await?;
    Ok(MuxSession::from_stream(
        stream,
        outcome,
        true,
        Arc::new(NoopMuxHandler),
    ))
}

struct RelayConnectParams<'a> {
    relay_ws_origin: &'a str,
    client_access_token: &'a str,
    client_kp: &'a IdentityKeyPair,
    client_device_id: &'a str,
    host_pub_b64: &'a str,
    host_device_id: &'a str,
    pairing_token: Option<String>,
    handler: Arc<dyn MuxHandler>,
}

async fn connect_relay(params: RelayConnectParams<'_>) -> dsh_link_proto::Result<MuxSession> {
    let RelayConnectParams {
        relay_ws_origin,
        client_access_token,
        client_kp,
        client_device_id,
        host_pub_b64,
        host_device_id,
        pairing_token,
        handler,
    } = params;
    let ws_url = format!("{relay_ws_origin}/ws/v2/connect?hostDeviceId={host_device_id}");
    let mut req = ws_url.into_client_request().unwrap();
    req.headers_mut()
        .insert("Authorization", format!("Bearer {client_access_token}").parse().unwrap());
    let (ws_stream, upgrade_resp) = tokio_tungstenite::connect_async(req)
        .await
        .map_err(|e| dsh_link_proto::LinkError::ConnectionClosed(e.to_string()))?;
    let connection_id = upgrade_resp
        .headers()
        .get("x-mlnk-connection-id")
        .and_then(|v| v.to_str().ok())
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
        .ok_or_else(|| {
            dsh_link_proto::LinkError::protocol(
                "MISSING_CONNECTION_ID",
                "relay WS upgrade missing X-MLNK-Connection-Id header",
            )
        })?;
    let (mut ws_tx, mut ws_rx) = ws_stream.split();

    let (out_tx, mut out_rx) = mpsc::channel::<WirePacket>(32);
    let (in_tx, mut in_rx) = mpsc::channel::<WirePacket>(32);

    tokio::spawn(async move {
        while let Some(pkt) = out_rx.recv().await {
            let Ok(raw) = encode_packet(&pkt) else {
                break;
            };
            if ws_tx.send(Message::Binary(raw)).await.is_err() {
                break;
            }
        }
        let _ = ws_tx.close().await;
    });

    tokio::spawn(async move {
        while let Some(Ok(msg)) = ws_rx.next().await {
            match msg {
                Message::Binary(raw) => match decode_packet(raw) {
                    Ok(pkt) => {
                        if in_tx.send(pkt).await.is_err() {
                            break;
                        }
                    }
                    Err(_) => break,
                },
                Message::Close(_) => break,
                _ => {}
            }
        }
    });

    let outcome = client_handshake_channels(
        &out_tx,
        &mut in_rx,
        client_kp,
        host_pub_b64,
        HandshakeInitMeta {
            mode: TransportMode::Relay,
            connection_id,
            host_device_id: host_device_id.to_string(),
            client_device_id: client_device_id.to_string(),
        },
        HandshakeInitSecret {
            pairing_token,
            client_name: Some("E2E Phone".into()),
            platform: Some("android".into()),
            client_version: Some("0.1.0".into()),
            capabilities: dsh_link_proto::default_local_capabilities(),
            punch_nonce: None,
        },
        DEFAULT_HANDSHAKE_TIMEOUT,
    )
    .await?;
    Ok(MuxSession::from_channels(out_tx, in_rx, outcome, true, handler))
}

struct PhonePushEchoHandler;

impl MuxHandler for PhonePushEchoHandler {
    fn handle_phone_push(
        &self,
        _session: MuxSession,
        _channel_id: u32,
        payload: Value,
    ) -> BoxFuture<'static, Value> {
        Box::pin(async move {
            json!({
                "ok": true,
                "ackAction": payload.get("action").cloned().unwrap_or(Value::Null),
                "deviceState": "tap_done",
            })
        })
    }
}

#[tokio::test]
async fn e2e_muscle_link_full_suite() {
    let relay_dir = tempfile::tempdir().unwrap();
    let host_dir = tempfile::tempdir().unwrap();
    let media_dir = tempfile::tempdir().unwrap();
    let outside_dir = tempfile::tempdir().unwrap();

    // Prepare 20 MiB deterministic test video + outside secret file + escaping symlink.
    let (video_bytes, video_sha256) = generate_deterministic_video_bytes(TWENTY_MIB);
    let video_path = media_dir.path().join("family_20mb.mp4");
    std::fs::write(&video_path, &video_bytes).unwrap();
    let outside_secret = outside_dir.path().join("secret.txt");
    std::fs::write(&outside_secret, b"do-not-leak").unwrap();
    #[cfg(unix)]
    std::os::unix::fs::symlink(&outside_secret, media_dir.path().join("escape_symlink"))
        .unwrap();

    // Start real RelayServer on ephemeral IPv4 loopback.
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
    let relay_ws_origin = relay.ws_origin();

    // Start real HostDaemon with IPv4 + IPv6 loopback direct listeners + relay agent + rescue PTY enabled.
    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-mac-studio".into());
    host_cfg.device_name = "Mac Studio E2E".into();
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = Some("[::1]:0".parse().unwrap());
    host_cfg.advertise_loopback = true;
    host_cfg.relay_url = Some(relay_origin.clone());
    host_cfg.relay_email = Some("owner@bslab.local".into());
    host_cfg.relay_password = Some("MuscleLink#2026".into());
    host_cfg.allowed_roots = vec![media_dir.path().to_path_buf()];
    host_cfg.rescue_terminal_enabled = true;
    let host = HostDaemon::start(host_cfg).await.unwrap();
    let host_pub = host.identity_key_b64();
    let host_id = host.device_id().to_string();
    let direct_v4 = host.direct_ipv4_addr().expect("IPv4 direct addr bound");
    let direct_v6 = host.direct_ipv6_addr();

    let http = reqwest::Client::new();
    let client_kp = IdentityKeyPair::generate().unwrap();
    let client_id = "phone-pixel-e2e";
    let (_sess, client_atk, client_rtk) = login_and_register_client(
        &http,
        &relay_origin,
        "owner@bslab.local",
        "MuscleLink#2026",
        client_id,
        &client_kp.public_key_b64(),
    )
    .await;

    // Health check & host online check.
    let health: Value = http
        .get(format!("{relay_origin}/health"))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(health["ok"], true);
    assert_eq!(health["protocol"], "mlnk-v1");

    let host_listing = wait_for_host_online(&http, &relay_origin, &client_atk, &host_id).await;
    assert_eq!(host_listing["protocol"], "mlnk-v1");
    assert_eq!(host_listing["identityKey"], host_pub);

    // 1. Untrusted client keypair rejected before session allocation.
    let rogue_kp = IdentityKeyPair::generate().unwrap();
    let rogue_err = connect_direct(
        direct_v4,
        &rogue_kp,
        "rogue-device",
        &host_pub,
        &host_id,
        None,
    )
    .await
    .err()
    .expect("untrusted peer must be rejected");
    // Direct TCP uses WireGuard-style stealth handshake: sends 0 bytes and drops silently.
    assert!(
        matches!(rogue_err, dsh_link_proto::LinkError::ConnectionClosed(_)),
        "expected stealth silent close, got: {rogue_err}"
    );

    // 2. Pair legitimate client with one-time pairing token over Direct IPv4.
    let ticket = host.create_pairing_ticket();
    let pair_token = ticket.token.clone().unwrap();
    let s_direct_v4 = connect_direct(
        direct_v4,
        &client_kp,
        client_id,
        &host_pub,
        &host_id,
        Some(pair_token.clone()),
    )
    .await
    .unwrap();
    let status = s_direct_v4
        .rpc_call("hostd.status", json!({}), Duration::from_secs(3))
        .await
        .unwrap();
    assert_eq!(status["ok"], true);
    assert_eq!(status["dshBridgeConnected"], false);

    // Second reuse of the same one-time token by another keypair MUST be rejected!
    let reuse_err = connect_direct(
        direct_v4,
        &rogue_kp,
        "rogue-reuse",
        &host_pub,
        &host_id,
        Some(pair_token),
    )
    .await
    .err()
    .expect("reused pairing token must be rejected");
    // Direct TCP stealth mode drops reused-token attempts silently with 0 bytes.
    assert!(
        matches!(reuse_err, dsh_link_proto::LinkError::ConnectionClosed(_)),
        "expected stealth silent close on token reuse, got: {reuse_err}"
    );

    // Subsequent Direct IPv4 connection works WITHOUT token via pinned trust.
    let s_v4_pinned = connect_direct(direct_v4, &client_kp, client_id, &host_pub, &host_id, None)
        .await
        .unwrap();
    assert_eq!(
        s_v4_pinned
            .rpc_call("hostd.status", json!({}), Duration::from_secs(3))
            .await
            .unwrap()["ok"],
        true
    );

    // Direct IPv6 ([::1]) connection test if host IPv6 loopback listener is available.
    if let Some(v6_addr) = direct_v6 {
        let s_v6 = connect_direct(v6_addr, &client_kp, client_id, &host_pub, &host_id, None)
            .await
            .unwrap();
        let mut sink = Vec::new();
        let sum = s_v6
            .download_blob("family_20mb.mp4", 0, Some(64 * 1024), &mut sink)
            .await
            .unwrap();
        assert_eq!(sum.total_bytes, 64 * 1024);
        assert_eq!(&sink[..], &video_bytes[..64 * 1024]);
        s_v6.close();
    }

    // Path traversal + absolute path outside allowed_roots + escaping symlink rejected.
    for bad_path in [
        "../../etc/passwd",
        &outside_secret.to_string_lossy(),
        "escape_symlink",
    ] {
        let mut sink = Vec::new();
        let err = s_v4_pinned
            .download_blob(bad_path, 0, None, &mut sink)
            .await
            .unwrap_err();
        assert!(
            err.to_string().contains("PERMISSION_DENIED"),
            "path {bad_path} should be denied, got: {err}"
        );
    }
    s_direct_v4.close();
    s_v4_pinned.close();

    // 3. Full 20 MiB Video Zero-Base64 Transfer over Cloud Relay binary tunnel.
    let relay_session = connect_relay(RelayConnectParams {
        relay_ws_origin: &relay_ws_origin,
        client_access_token: &client_atk,
        client_kp: &client_kp,
        client_device_id: client_id,
        host_pub_b64: &host_pub,
        host_device_id: &host_id,
        pairing_token: None,
        handler: Arc::new(PhonePushEchoHandler),
    })
    .await
    .unwrap();

    // 4. Priority Anti-HoL Blocking: start 20 MiB download AND fire 20 concurrent RPC calls.
    let mut full_sink = Vec::with_capacity(TWENTY_MIB);
    let rpc_done_before_blob_end = Arc::new(AtomicUsize::new(0));
    let blob_finished = Arc::new(AtomicBool::new(false));
    let relay_for_rpcs = relay_session.clone();
    let rpc_counter = Arc::clone(&rpc_done_before_blob_end);
    let blob_flag = Arc::clone(&blob_finished);

    let rpc_task = tokio::spawn(async move {
        let mut futs = Vec::new();
        for _ in 0..20 {
            let s = relay_for_rpcs.clone();
            let c = Arc::clone(&rpc_counter);
            let bf = Arc::clone(&blob_flag);
            futs.push(tokio::spawn(async move {
                let res = s
                    .rpc_call("hostd.status", json!({}), Duration::from_secs(10))
                    .await
                    .unwrap();
                assert_eq!(res["ok"], true);
                if !bf.load(Ordering::SeqCst) {
                    c.fetch_add(1, Ordering::SeqCst);
                }
            }));
        }
        for f in futs {
            f.await.unwrap();
        }
    });

    let summary = relay_session
        .download_blob("family_20mb.mp4", 0, None, &mut full_sink)
        .await
        .unwrap();
    blob_finished.store(true, Ordering::SeqCst);
    rpc_task.await.unwrap();

    assert_eq!(summary.total_bytes, TWENTY_MIB as u64);
    assert_eq!(summary.sha256, video_sha256);
    assert_eq!(full_sink.len(), TWENTY_MIB);

    let rx_wire = relay_session.rx_wire_bytes();
    let max_allowed_wire = (TWENTY_MIB as u64) * 101 / 100;
    println!(
        "20 MiB relay rx_wire_bytes={rx_wire} (raw={TWENTY_MIB}, overhead={:.3}%), rpcs_completed_mid_blob={}",
        ((rx_wire as f64 - TWENTY_MIB as f64) / TWENTY_MIB as f64) * 100.0,
        rpc_done_before_blob_end.load(Ordering::SeqCst)
    );
    assert!(
        rx_wire <= max_allowed_wire,
        "wire overhead exceeded 1%: rx_wire={rx_wire} > max={max_allowed_wire}"
    );
    assert!(
        rpc_done_before_blob_end.load(Ordering::SeqCst) > 0,
        "expected RPC responses to interleave while 20 MiB blob download was in flight"
    );

    // 5. Resumable Transfer: cut at ~9 MiB, reconnect, resume offset = 9 MiB, verify full SHA-256.
    let mut partial_buf = Vec::with_capacity(TWENTY_MIB);
    {
        let mut handle = relay_session
            .start_blob_download("family_20mb.mp4", 0, None)
            .await
            .unwrap();
        while let Some(BlobEvent::Chunk { data, .. }) = handle.next_event().await {
            let need = NINE_MIB.saturating_sub(partial_buf.len());
            if need == 0 {
                break;
            }
            let take = need.min(data.len());
            partial_buf.extend_from_slice(&data[..take]);
            if partial_buf.len() >= NINE_MIB {
                break;
            }
        }
    }
    assert_eq!(partial_buf.len(), NINE_MIB);
    relay_session.close();

    let relay_session2 = connect_relay(RelayConnectParams {
        relay_ws_origin: &relay_ws_origin,
        client_access_token: &client_atk,
        client_kp: &client_kp,
        client_device_id: client_id,
        host_pub_b64: &host_pub,
        host_device_id: &host_id,
        pairing_token: None,
        handler: Arc::new(PhonePushEchoHandler),
    })
    .await
    .unwrap();
    let tail_summary = relay_session2
        .download_blob("family_20mb.mp4", NINE_MIB as u64, None, &mut partial_buf)
        .await
        .unwrap();
    assert_eq!(tail_summary.total_bytes, (TWENTY_MIB - NINE_MIB) as u64);
    assert_eq!(partial_buf.len(), TWENTY_MIB);
    let mut hasher = Sha256::new();
    hasher.update(&partial_buf);
    assert_eq!(hex_encode(&hasher.finalize()), video_sha256);

    // 6. DSH offline fault isolation + Out-of-Band Rescue PTY over encrypted relay tunnel.
    let gw_err = relay_session2
        .rpc_call(
            "gateway.call",
            json!({ "method": "session/list", "params": {} }),
            Duration::from_secs(3),
        )
        .await
        .unwrap_err();
    assert!(
        gw_err.to_string().contains("DSH_BRIDGE_OFFLINE"),
        "expected DSH_BRIDGE_OFFLINE, got: {gw_err}"
    );

    let mut pty_stream = relay_session2
        .open_stream("rescue.terminal", json!({ "cols": 80, "rows": 24 }))
        .await
        .unwrap();
    let ready_msg = tokio::time::timeout(Duration::from_secs(3), pty_stream.recv())
        .await
        .unwrap()
        .unwrap();
    let terminal_id = match ready_msg {
        StreamPayload::Json(v) => v["terminalId"].as_str().unwrap().to_string(),
        other => panic!("expected ready JSON frame, got {other:?}"),
    };
    pty_stream
        .send_binary(b"printf 'RESCUE_ALIVE_%d\\n' $((40+2))\n")
        .await
        .unwrap();
    let mut pty_output = Vec::new();
    let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
    let mut found_marker = false;
    while tokio::time::Instant::now() < deadline {
        match tokio::time::timeout(Duration::from_millis(500), pty_stream.recv()).await {
            Ok(Some(StreamPayload::Binary(b))) => {
                pty_output.extend_from_slice(&b);
                if String::from_utf8_lossy(&pty_output).contains("RESCUE_ALIVE_42") {
                    found_marker = true;
                    break;
                }
            }
            Ok(Some(_)) => {}
            Ok(None) => break,
            Err(_) => {}
        }
    }
    assert!(
        found_marker,
        "did not observe RESCUE_ALIVE_42 in PTY output: {}",
        String::from_utf8_lossy(&pty_output)
    );
    let close_res = relay_session2
        .rpc_call(
            "rescue.terminal.close",
            json!({ "terminalId": terminal_id }),
            Duration::from_secs(3),
        )
        .await
        .unwrap();
    assert_eq!(close_res["ok"], true);
    pty_stream.close("done").await.unwrap();
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert_eq!(host.active_rescue_ptys(), 0);

    // 7. Local IPC bridge mock: gateway.call, gateway.stream.open, attention.sync -> relay, phone.command -> PhonePush/PhoneAck.
    let ipc = UnixStream::connect(host.ipc_socket_path()).await.unwrap();
    let (ipc_rd, mut ipc_wr) = ipc.into_split();
    let mut ipc_lines = BufReader::new(ipc_rd).lines();

    ipc_wr
        .write_all(b"{\"type\":\"bridge.hello\",\"capabilities\":[\"gateway\",\"attention\",\"phone\"]}\n")
        .await
        .unwrap();
    let welcome: Value = serde_json::from_str(&ipc_lines.next_line().await.unwrap().unwrap()).unwrap();
    assert_eq!(welcome["type"], "bridge.welcome");

    // attention.sync -> reflected on dsh-relayd GET /api/v1/hosts
    let sync_msg = json!({
        "type": "attention.sync",
        "digest": {
            "revision": 42,
            "pendingApprovals": 2,
            "pendingQuestions": 1,
            "runningSessions": 3,
            "completedUnread": 5,
            "urgentKind": "approval_needed",
            "urgency": "critical",
            "attentionToken": "tok_attn_42",
            "updatedAt": 1798339852911u64,
        },
        "items": [
            { "attentionToken": "tok_attn_42", "title": "Approve deploy" }
        ]
    });
    ipc_wr
        .write_all(format!("{sync_msg}\n").as_bytes())
        .await
        .unwrap();
    ipc_wr.flush().await.unwrap();

    let mut observed_rev = 0u64;
    for _ in 0..30 {
        let hosts_json: Value = http
            .get(format!("{relay_origin}/api/v1/hosts"))
            .bearer_auth(&client_atk)
            .send()
            .await
            .unwrap()
            .json()
            .await
            .unwrap();
        if let Some(rev) = hosts_json["devices"][0]["attentionDigest"]["revision"].as_u64() {
            observed_rev = rev;
            if rev == 42 {
                break;
            }
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    assert_eq!(observed_rev, 42, "relay host listing must reflect synced attentionDigest");

    // Spawn mock IPC responder task for gateway.call + gateway.stream.open + phone.result capture.
    let (phone_res_tx, phone_res_rx) = tokio::sync::oneshot::channel::<Value>();
    let phone_res_tx = Arc::new(tokio::sync::Mutex::new(Some(phone_res_tx)));
    let (ipc_out_tx, mut ipc_out_rx) = mpsc::channel::<String>(32);
    tokio::spawn(async move {
        while let Some(mut line) = ipc_out_rx.recv().await {
            if !line.ends_with('\n') {
                line.push('\n');
            }
            if ipc_wr.write_all(line.as_bytes()).await.is_err() {
                break;
            }
            let _ = ipc_wr.flush().await;
        }
    });
    let ipc_out_reader = ipc_out_tx.clone();
    let phone_tx_c = Arc::clone(&phone_res_tx);
    tokio::spawn(async move {
        while let Ok(Some(line)) = ipc_lines.next_line().await {
            let Ok(v) = serde_json::from_str::<Value>(&line) else {
                continue;
            };
            match v["type"].as_str().unwrap_or("") {
                "gateway.call" => {
                    let reply = json!({
                        "type": "gateway.result",
                        "id": v["id"],
                        "ok": true,
                        "result": { "method": v["method"], "sessions": ["s1", "s2"] }
                    });
                    let _ = ipc_out_reader.send(reply.to_string()).await;
                }
                "gateway.stream.open" => {
                    let sid = v["streamId"].as_str().unwrap().to_string();
                    let frame = json!({
                        "type": "gateway.stream.frame",
                        "streamId": sid,
                        "payload": { "event": "chunk", "seq": 1 }
                    });
                    let _ = ipc_out_reader.send(frame.to_string()).await;
                }
                "phone.result" => {
                    if let Some(tx) = phone_tx_c.lock().await.take() {
                        let _ = tx.send(v);
                    }
                }
                _ => {}
            }
        }
    });

    let gw_ok = relay_session2
        .rpc_call(
            "gateway.call",
            json!({ "method": "session/list", "params": {} }),
            Duration::from_secs(3),
        )
        .await
        .unwrap();
    assert_eq!(gw_ok["sessions"], json!(["s1", "s2"]));

    let mut gw_stream = relay_session2
        .open_stream("session/follow", json!({ "sessionId": "s1" }))
        .await
        .unwrap();
    let ev = tokio::time::timeout(Duration::from_secs(3), gw_stream.recv())
        .await
        .unwrap()
        .unwrap();
    assert_eq!(ev, StreamPayload::Json(json!({ "event": "chunk", "seq": 1 })));
    gw_stream.close("done").await.unwrap();

    // PhonePush -> PhoneAck instant roundtrip triggered via hostd.sock IPC.
    ipc_out_tx
        .send(
            json!({
                "type": "phone.command",
                "id": "pc-1",
                "payload": { "action": "tap", "x": 100, "y": 200 },
                "timeoutMs": 5000,
            })
            .to_string(),
        )
        .await
        .unwrap();
    let phone_res = tokio::time::timeout(Duration::from_secs(3), phone_res_rx)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(phone_res["ok"], true);
    assert_eq!(phone_res["result"]["ackAction"], "tap");

    // 8. Rescue terminal disabled test on separate HostDaemon instance.
    let disabled_dir = tempfile::tempdir().unwrap();
    let mut disabled_cfg = HostdConfig::default_with_data_dir(disabled_dir.path().to_path_buf());
    disabled_cfg.device_id = Some("host-no-rescue".into());
    disabled_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    disabled_cfg.direct_ipv6_bind = None;
    disabled_cfg.rescue_terminal_enabled = false;
    let disabled_host = HostDaemon::start(disabled_cfg).await.unwrap();
    let d_token = disabled_host.create_pairing_ticket().token.unwrap();
    let d_sess = connect_direct(
        disabled_host.direct_ipv4_addr().unwrap(),
        &client_kp,
        client_id,
        &disabled_host.identity_key_b64(),
        disabled_host.device_id(),
        Some(d_token),
    )
    .await
    .unwrap();
    let res_err = d_sess
        .rpc_call("rescue.terminal.open", json!({}), Duration::from_secs(3))
        .await
        .unwrap_err();
    assert!(
        res_err.to_string().contains("RESCUE_TERMINAL_DISABLED"),
        "expected RESCUE_TERMINAL_DISABLED, got: {res_err}"
    );
    d_sess.close();
    disabled_host.shutdown().await;

    // 9. Refresh token replay attack revokes device tokens on dsh-relayd.
    let refresh1 = http
        .post(format!("{relay_origin}/api/v1/devices/token/refresh"))
        .json(&json!({ "deviceId": client_id, "refreshToken": client_rtk }))
        .send()
        .await
        .unwrap();
    assert!(refresh1.status().is_success());
    let refresh1_json: Value = refresh1.json().await.unwrap();
    let new_atk = refresh1_json["tokens"]["accessToken"].as_str().unwrap().to_string();

    let replay = http
        .post(format!("{relay_origin}/api/v1/devices/token/refresh"))
        .json(&json!({ "deviceId": client_id, "refreshToken": client_rtk }))
        .send()
        .await
        .unwrap();
    assert_eq!(replay.status().as_u16(), 401);
    let replay_json: Value = replay.json().await.unwrap();
    assert_eq!(replay_json["error"]["code"], "TOKEN_REVOKED");

    let revoked_check = http
        .get(format!("{relay_origin}/api/v1/hosts"))
        .bearer_auth(&new_atk)
        .send()
        .await
        .unwrap();
    assert_eq!(revoked_check.status().as_u16(), 401);

    relay_session2.close();
    host.shutdown().await;
    relay.shutdown().await;
}

#[tokio::test]
async fn relay_security_limits_and_isolation() {
    let relay_dir = tempfile::tempdir().unwrap();
    let host_dir = tempfile::tempdir().unwrap();
    let relay = RelayServer::bind(RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: relay_dir.path().to_path_buf(),
        admin_email: Some("usera@bslab.local".into()),
        admin_password: Some("PassA#2026".into()),
        pbkdf2_iterations: 50_000,
        ..RelayConfig::default()
    })
    .await
    .unwrap();

    // Seed User B directly in the store before restarting the server.
    {
        let mut store = dsh_relayd::RelayStore::open(relay_dir.path(), 50_000, 3600, 86400).unwrap();
        store.ensure_user("userb@bslab.local", "PassB#2026").unwrap();
    }
    relay.shutdown().await;

    let relay = RelayServer::bind(RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: relay_dir.path().to_path_buf(),
        pbkdf2_iterations: 50_000,
        ..RelayConfig::default()
    })
    .await
    .unwrap();
    let relay_origin = relay.http_origin();

    // 1. Pre-auth oversized HTTP body (> 256 KiB) returns 413 PAYLOAD_TOO_LARGE.
    let http = reqwest::Client::new();
    let oversized_body = vec![b'a'; 300 * 1024];
    let resp_413 = http
        .post(format!("{relay_origin}/api/v1/auth/password/login"))
        .header("content-type", "application/json")
        .body(oversized_body)
        .send()
        .await
        .unwrap();
    assert_eq!(resp_413.status().as_u16(), 413);
    let err_413: Value = resp_413.json().await.unwrap();
    assert_eq!(err_413["error"]["code"], "BODY_TOO_LARGE");

    // Start Host A under User A.
    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-user-a".into());
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    host_cfg.relay_url = Some(relay_origin.clone());
    host_cfg.relay_email = Some("usera@bslab.local".into());
    host_cfg.relay_password = Some("PassA#2026".into());
    let host = HostDaemon::start(host_cfg).await.unwrap();

    let kp_a = IdentityKeyPair::generate().unwrap();
    let kp_b = IdentityKeyPair::generate().unwrap();
    let (_sess_a, atk_a, _rtk_a) = login_and_register_client(
        &http,
        &relay_origin,
        "usera@bslab.local",
        "PassA#2026",
        "client-a",
        &kp_a.public_key_b64(),
    )
    .await;
    let (_sess_b, atk_b, _rtk_b) = login_and_register_client(
        &http,
        &relay_origin,
        "userb@bslab.local",
        "PassB#2026",
        "client-b",
        &kp_b.public_key_b64(),
    )
    .await;

    let _online = wait_for_host_online(&http, &relay_origin, &atk_a, "host-user-a").await;

    // 1b. Non-WS request to /ws/v2/connect returns 400 and leaves pending_tunnels count at 0.
    let bad_ws_resp = http
        .get(format!("{relay_origin}/ws/v2/connect?hostDeviceId=host-user-a"))
        .bearer_auth(&atk_a)
        .send()
        .await
        .unwrap();
    assert_eq!(bad_ws_resp.status().as_u16(), 400);
    assert_eq!(relay.pending_tunnel_count().await, 0);

    // 2a. Cross-account isolation: User B cannot inspect or open a tunnel to User A's host.
    let b_get = http
        .get(format!("{relay_origin}/api/v1/hosts/host-user-a"))
        .bearer_auth(&atk_b)
        .send()
        .await
        .unwrap();
    assert_eq!(b_get.status().as_u16(), 404);

    let b_connect = http
        .get(format!("{relay_origin}/ws/v2/connect?hostDeviceId=host-user-a"))
        .bearer_auth(&atk_b)
        .send()
        .await
        .unwrap();
    assert_eq!(b_connect.status().as_u16(), 404);
    assert_eq!(relay.pending_tunnel_count().await, 0);

    // 2b. Client device accessToken cannot re-register or overwrite host deviceId.
    let hijack_resp = http
        .post(format!("{relay_origin}/api/v1/devices/register"))
        .bearer_auth(&atk_a)
        .json(&json!({
            "deviceId": "host-user-a",
            "role": "host",
            "name": "Hijacked",
            "platform": "android",
            "identityKey": kp_a.public_key_b64(),
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(hijack_resp.status().as_u16(), 403);

    // Verify client device accessToken may still re-register its own deviceId with same role.
    let self_rereg = http
        .post(format!("{relay_origin}/api/v1/devices/register"))
        .bearer_auth(&atk_a)
        .json(&json!({
            "deviceId": "client-a",
            "role": "client",
            "name": "Renamed Phone",
            "platform": "android",
            "identityKey": kp_a.public_key_b64(),
        }))
        .send()
        .await
        .unwrap();
    assert!(self_rereg.status().is_success());

    host.shutdown().await;
    relay.shutdown().await;
}

#[tokio::test]
async fn slow_blob_consumer_never_blocks_concurrent_rpcs() {
    let host_dir = tempfile::tempdir().unwrap();
    let media_dir = tempfile::tempdir().unwrap();

    // 6 MiB file (> 3x the 2 MiB initial credit window of 64 * 32 KiB chunks).
    let (data, expected_sha) = generate_deterministic_video_bytes(6 * 1024 * 1024);
    std::fs::write(media_dir.path().join("six_mb.bin"), &data).unwrap();

    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-flow".into());
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    host_cfg.allowed_roots = vec![media_dir.path().to_path_buf()];
    let host = HostDaemon::start(host_cfg).await.unwrap();

    let client_kp = IdentityKeyPair::generate().unwrap();
    let token = host.create_pairing_ticket().token.unwrap();
    let session = connect_direct(
        host.direct_ipv4_addr().unwrap(),
        &client_kp,
        "client-flow",
        &host.identity_key_b64(),
        host.device_id(),
        Some(token),
    )
    .await
    .unwrap();

    // Start blob download, pause consuming chunks for 150ms while firing 10 RPC calls.
    let mut handle = session
        .start_blob_download("six_mb.bin", 0, None)
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(150)).await;

    let rpc_start = tokio::time::Instant::now();
    for _ in 0..10 {
        let res = session
            .rpc_call("hostd.status", json!({}), Duration::from_secs(2))
            .await
            .expect("RPC must succeed immediately even with paused blob consumer");
        assert_eq!(res["ok"], true);
    }
    assert!(
        rpc_start.elapsed() < Duration::from_secs(2),
        "RPCs stalled behind slow blob consumer"
    );

    // Finish draining the 6 MiB blob and verify exact SHA-256.
    let mut sink = Vec::with_capacity(data.len());
    let mut received = 0u64;
    let mut hasher = Sha256::new();
    let mut done_sha = String::new();
    while let Some(ev) = handle.next_event().await {
        match ev {
            BlobEvent::Chunk { offset, data: chunk } => {
                assert_eq!(offset, received);
                sink.extend_from_slice(&chunk);
                hasher.update(&chunk);
                received += chunk.len() as u64;
            }
            BlobEvent::Done(d) => {
                done_sha = d.sha256;
                break;
            }
            BlobEvent::Error(e) => panic!("unexpected blob error: {e:?}"),
            BlobEvent::Meta(_) => {}
        }
    }
    assert_eq!(received, data.len() as u64);
    assert_eq!(hex_encode(&hasher.finalize()), expected_sha);
    assert_eq!(done_sha, expected_sha);

    session.close();
    host.shutdown().await;
}

#[tokio::test]
async fn upload_blob_atomic_commit_and_cleanup_on_failure() {
    let host_dir = tempfile::tempdir().unwrap();
    let media_dir = tempfile::tempdir().unwrap();

    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-upload".into());
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    host_cfg.allowed_roots = vec![media_dir.path().to_path_buf()];
    let host = HostDaemon::start(host_cfg).await.unwrap();

    let client_kp = IdentityKeyPair::generate().unwrap();
    let token = host.create_pairing_ticket().token.unwrap();
    let session = connect_direct(
        host.direct_ipv4_addr().unwrap(),
        &client_kp,
        "client-upload",
        &host.identity_key_b64(),
        host.device_id(),
        Some(token),
    )
    .await
    .unwrap();

    // 1. Valid multi-MiB upload (> 64 chunks so upload credit refill path is also exercised!).
    let (upload_data, upload_sha) = generate_deterministic_video_bytes(3 * 1024 * 1024);
    let mut cursor = std::io::Cursor::new(upload_data.clone());
    let done = session
        .upload_blob("uploaded.bin", 0, &mut cursor)
        .await
        .unwrap();
    assert_eq!(done.total_bytes, upload_data.len() as u64);
    assert_eq!(done.sha256, upload_sha);
    let saved = std::fs::read(media_dir.path().join("uploaded.bin")).unwrap();
    assert_eq!(saved, upload_data);

    // 2. Bad-checksum upload leaves NO target file and NO .part file.
    let ch = session.alloc_channel_id();
    let open = dsh_link_proto::BlobOpenPayload {
        op: dsh_link_proto::BlobOp::Upload,
        path: "corrupt.bin".into(),
        offset: 0,
        max_bytes: None,
    };
    session
        .send_high_frame(dsh_link_proto::MuxFrame::json(
            dsh_link_proto::FrameType::BlobOpen,
            ch,
            &open,
        )
        .unwrap())
        .await
        .unwrap();
    let chunk_payload = dsh_link_proto::encode_blob_chunk(0, b"partial-corrupt-bytes").unwrap();
    session
        .send_bulk_frame(
            dsh_link_proto::MuxFrame::new(dsh_link_proto::FrameType::BlobChunk, ch, chunk_payload)
                .unwrap(),
        )
        .await
        .unwrap();
    let bad_done = dsh_link_proto::BlobDonePayload {
        total_bytes: 21,
        sha256: "0000000000000000000000000000000000000000000000000000000000000000".into(),
    };
    session
        .send_bulk_frame(
            dsh_link_proto::MuxFrame::json(dsh_link_proto::FrameType::BlobDone, ch, &bad_done)
                .unwrap(),
        )
        .await
        .unwrap();

    // Give host a moment to process bad done and remove the temp file.
    tokio::time::sleep(Duration::from_millis(200)).await;
    assert!(!media_dir.path().join("corrupt.bin").exists());

    // 3. Aborted upload (BlobError before BlobDone) leaves NO target file and NO .part file.
    let ch2 = session.alloc_channel_id();
    let open2 = dsh_link_proto::BlobOpenPayload {
        op: dsh_link_proto::BlobOp::Upload,
        path: "aborted.bin".into(),
        offset: 0,
        max_bytes: None,
    };
    session
        .send_high_frame(dsh_link_proto::MuxFrame::json(
            dsh_link_proto::FrameType::BlobOpen,
            ch2,
            &open2,
        )
        .unwrap())
        .await
        .unwrap();
    let chunk_payload2 = dsh_link_proto::encode_blob_chunk(0, b"aborted-data").unwrap();
    session
        .send_bulk_frame(
            dsh_link_proto::MuxFrame::new(dsh_link_proto::FrameType::BlobChunk, ch2, chunk_payload2)
                .unwrap(),
        )
        .await
        .unwrap();
    session
        .send_bulk_frame(
            dsh_link_proto::MuxFrame::json(
                dsh_link_proto::FrameType::BlobError,
                ch2,
                &dsh_link_proto::BlobErrorPayload {
                    code: "CANCELLED".into(),
                    message: "client aborted".into(),
                    retryable: true,
                },
            )
            .unwrap(),
        )
        .await
        .unwrap();

    tokio::time::sleep(Duration::from_millis(200)).await;
    assert!(!media_dir.path().join("aborted.bin").exists());

    let leftover_parts: Vec<_> = std::fs::read_dir(media_dir.path())
        .unwrap()
        .filter_map(|e| e.ok())
        .filter(|e| e.file_name().to_string_lossy().ends_with(".part"))
        .collect();
    assert!(
        leftover_parts.is_empty(),
        "unexpected leftover .part files: {leftover_parts:?}"
    );

    session.close();
    host.shutdown().await;
}

#[tokio::test]
async fn rescue_pty_natural_exit_and_abrupt_close_cleanup() {
    let host_dir = tempfile::tempdir().unwrap();
    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-pty".into());
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    host_cfg.rescue_terminal_enabled = true;
    let host = HostDaemon::start(host_cfg).await.unwrap();

    let client_kp = IdentityKeyPair::generate().unwrap();
    let token = host.create_pairing_ticket().token.unwrap();
    let session = connect_direct(
        host.direct_ipv4_addr().unwrap(),
        &client_kp,
        "client-pty",
        &host.identity_key_b64(),
        host.device_id(),
        Some(token),
    )
    .await
    .unwrap();

    // 1. Natural shell exit delivers StreamClose automatically and removes PTY session.
    let mut pty1 = session
        .open_stream("rescue.terminal", json!({ "cols": 80, "rows": 24 }))
        .await
        .unwrap();
    let ready1 = tokio::time::timeout(Duration::from_secs(3), pty1.recv())
        .await
        .unwrap()
        .unwrap();
    assert!(matches!(ready1, StreamPayload::Json(_)));
    assert_eq!(host.active_rescue_ptys(), 1);

    pty1.send_binary(b"exit\n").await.unwrap();
    let closed = tokio::time::timeout(Duration::from_secs(5), async {
        while pty1.recv().await.is_some() {}
    })
    .await;
    assert!(closed.is_ok(), "natural shell exit must close stream automatically");
    for _ in 0..20 {
        if host.active_rescue_ptys() == 0 {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    assert_eq!(host.active_rescue_ptys(), 0);

    // 2. Abrupt MuxSession::close() terminates active background PTY process group.
    let pid_file = host_dir.path().join("bg.pid");
    let mut pty2 = session
        .open_stream("rescue.terminal", json!({ "cols": 80, "rows": 24 }))
        .await
        .unwrap();
    let _ready2 = tokio::time::timeout(Duration::from_secs(3), pty2.recv())
        .await
        .unwrap()
        .unwrap();
    assert_eq!(host.active_rescue_ptys(), 1);

    let cmd = format!("sleep 60 & echo $! > {}\n", pid_file.display());
    pty2.send_binary(cmd.as_bytes()).await.unwrap();

    let mut bg_pid = 0i32;
    for _ in 0..40 {
        if let Ok(text) = std::fs::read_to_string(&pid_file)
            && let Ok(pid) = text.trim().parse::<i32>()
            && pid > 0
        {
            bg_pid = pid;
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    assert!(bg_pid > 0, "background sleep PID was not recorded");
    #[cfg(unix)]
    assert_eq!(unsafe { libc::kill(bg_pid, 0) }, 0, "background sleep should be alive");

    // Abruptly close the MuxSession without calling rescue.terminal.close.
    session.close();
    session.closed().await;

    let mut bg_dead = false;
    for _ in 0..40 {
        if host.active_rescue_ptys() == 0 {
            #[cfg(unix)]
            if unsafe { libc::kill(bg_pid, 0) } != 0 {
                bg_dead = true;
                break;
            }
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    #[cfg(unix)]
    if !bg_dead {
        unsafe {
            libc::kill(bg_pid, libc::SIGKILL);
        }
    }
    assert_eq!(host.active_rescue_ptys(), 0);
    assert!(bg_dead, "abrupt MuxSession::close must terminate active PTY process group");

    host.shutdown().await;
}

#[tokio::test]
async fn ipc_oversized_line_disconnects_cleanly() {
    let host_dir = tempfile::tempdir().unwrap();
    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-ipc".into());
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    let host = HostDaemon::start(host_cfg).await.unwrap();

    // Stream > MAX_IPC_LINE_BYTES without a newline.
    let mut stream = UnixStream::connect(host.ipc_socket_path()).await.unwrap();
    let chunk = vec![b'x'; 256 * 1024];
    let mut sent = 0usize;
    let limit = dsh_hostd::ipc::MAX_IPC_LINE_BYTES + 1024 * 1024;
    let mut disconnected = false;
    while sent < limit {
        match tokio::time::timeout(Duration::from_secs(2), stream.write_all(&chunk)).await {
            Ok(Ok(())) => sent += chunk.len(),
            Ok(Err(_)) | Err(_) => {
                disconnected = true;
                break;
            }
        }
    }
    if !disconnected {
        // Server closes the read end after rejecting oversized line.
        let mut buf = [0u8; 16];
        use tokio::io::AsyncReadExt;
        let res = tokio::time::timeout(Duration::from_secs(2), stream.read(&mut buf)).await;
        disconnected = matches!(res, Ok(Ok(0)) | Ok(Err(_)));
    }
    assert!(disconnected, "server must disconnect oversized IPC line without newline");

    // Verify IPC server remains healthy for legitimate subsequent connections.
    let ipc2 = UnixStream::connect(host.ipc_socket_path()).await.unwrap();
    let (rd, mut wr) = ipc2.into_split();
    wr.write_all(b"{\"type\":\"bridge.hello\"}\n").await.unwrap();
    let mut lines = BufReader::new(rd).lines();
    let welcome: Value = serde_json::from_str(&lines.next_line().await.unwrap().unwrap()).unwrap();
    assert_eq!(welcome["type"], "bridge.welcome");

    host.shutdown().await;
}

#[tokio::test]
async fn active_sessions_telemetry_revoke_kick_and_resume_bind() {
    let host_dir = tempfile::tempdir().unwrap();
    let mut host_cfg = HostdConfig::default_with_data_dir(host_dir.path().to_path_buf());
    host_cfg.device_id = Some("host-v25".into());
    host_cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    host_cfg.direct_ipv6_bind = None;
    let host = HostDaemon::start(host_cfg).await.unwrap();
    let addr = host.direct_ipv4_addr().unwrap();

    let client_kp = IdentityKeyPair::generate().unwrap();
    let token = host.create_pairing_ticket().token.unwrap();
    let s1 = connect_direct(
        addr,
        &client_kp,
        "phone-v25",
        &host.identity_key_b64(),
        host.device_id(),
        Some(token),
    )
    .await
    .unwrap();
    assert!(s1.deflate_enabled());
    assert!(s1.resume_supported());
    let lease_tok = s1.peer_resume_token().expect("resume token issued").to_string();

    // Verify hostd.status reports activeSessions with live telemetry.
    let status = s1
        .rpc_call("hostd.status", json!({}), Duration::from_secs(3))
        .await
        .unwrap();
    let active = status["activeSessions"].as_array().unwrap();
    assert_eq!(active.len(), 1);
    assert_eq!(active[0]["clientDeviceId"], "phone-v25");
    assert_eq!(active[0]["route"], "direct_lan");
    assert_eq!(active[0]["deflateEnabled"], true);

    // Reconnect and verify real ResumeBind / ResumeAck succeeds for same client key.
    s1.close();
    let s2 = connect_direct(
        addr,
        &client_kp,
        "phone-v25",
        &host.identity_key_b64(),
        host.device_id(),
        None,
    )
    .await
    .unwrap();
    let ack = s2.resume_bind(&lease_tok, 0, Duration::from_secs(3)).await.unwrap();
    assert!(ack.resumed);
    assert_eq!(ack.server_seq, 0);

    // Revoking via IPC immediately closes s2 and purges its resume lease.
    let ipc = UnixStream::connect(host.ipc_socket_path()).await.unwrap();
    let (rd, mut wr) = ipc.into_split();
    let mut lines = BufReader::new(rd).lines();
    wr.write_all(b"{\"type\":\"peers.revoke\",\"id\":\"rev-1\",\"deviceId\":\"phone-v25\"}\n")
        .await
        .unwrap();
    let resp = loop {
        let resp_line = lines.next_line().await.unwrap().unwrap();
        let val: Value = serde_json::from_str(&resp_line).unwrap();
        if val["type"] == "peers.revoked" {
            break val;
        }
    };
    assert_eq!(resp["type"], "peers.revoked");
    assert_eq!(resp["ok"], true);

    tokio::time::timeout(Duration::from_secs(3), s2.closed())
        .await
        .expect("revoked session must be kicked immediately");

    // Re-connecting without pairing token now fails because peer was revoked.
    assert!(
        connect_direct(
            addr,
            &client_kp,
            "phone-v25",
            &host.identity_key_b64(),
            host.device_id(),
            None,
        )
        .await
        .is_err()
    );

    host.shutdown().await;
}

#[tokio::test]
async fn v26_stealth_drop_lockdown_persistence_and_quic_punch_rpc_e2e() {
    use dsh_link_proto::{
        PreparedQuicClientPunch, QuicPunchReq, QuicPunchResp, client_quic_punch_connect,
        quic_punch::generate_punch_nonce,
    };

    let tmp_dir = tempfile::tempdir().unwrap();
    let files_dir = tmp_dir.path().join("files");
    std::fs::create_dir_all(&files_dir).unwrap();
    let sample_path = files_dir.join("clip.bin");
    let (sample_bytes, sample_sha) = generate_deterministic_video_bytes(256 * 1024);
    std::fs::write(&sample_path, &sample_bytes).unwrap();

    let host_dir = tmp_dir.path().join("host");
    let mut cfg = HostdConfig::default_with_data_dir(host_dir.clone());
    cfg.direct_ipv4_bind = Some("127.0.0.1:0".parse().unwrap());
    cfg.direct_ipv6_bind = None;
    cfg.allowed_roots = vec![files_dir.clone()];
    cfg.advertise_loopback = true;

    let host = HostDaemon::start(cfg.clone()).await.unwrap();
    let addr = host.direct_ipv4_addr().unwrap();
    let ticket = host.create_pairing_ticket();
    let token = ticket.token.unwrap();

    // 1. Stealth direct TCP: invalid garbage receives 0 bytes and drops silently.
    {
        let mut junk = TcpStream::connect(addr).await.unwrap();
        junk.write_all(b"NOT_A_VALID_MLNK_PACKET_PROBE_123456").await.unwrap();
        let _ = junk.shutdown().await;
        let mut buf = [0u8; 64];
        let read_res = tokio::time::timeout(
            Duration::from_secs(2),
            tokio::io::AsyncReadExt::read(&mut junk, &mut buf),
        )
        .await
        .expect("stealth drop should close promptly");
        match read_res {
            Ok(0) => {}
            Err(e) if e.kind() == std::io::ErrorKind::ConnectionReset => {}
            other => panic!("stealth handshake must send 0 bytes on garbage input, got: {other:?}"),
        }
    }

    // 2. Pair a trusted client and test `direct.quic.punch` RPC + binary blob over QUIC!
    let client_kp = IdentityKeyPair::generate().unwrap();
    let ctrl = connect_direct(
        addr,
        &client_kp,
        "phone-v26",
        &host.identity_key_b64(),
        host.device_id(),
        Some(token),
    )
    .await
    .unwrap();
    assert!(ctrl.has_capability(dsh_link_proto::CAP_DIRECT_QUIC_PUNCH_V1));

    let prepared = PreparedQuicClientPunch::prepare(true).unwrap();
    let nonce = generate_punch_nonce();
    let punch_req = QuicPunchReq {
        client_endpoints: prepared.client_endpoints.clone(),
        punch_nonce: nonce.clone(),
        purpose: "blob".into(),
    };
    let resp_val = ctrl
        .rpc_call("direct.quic.punch", serde_json::to_value(&punch_req).unwrap(), Duration::from_secs(3))
        .await
        .expect("direct.quic.punch RPC should succeed");
    let resp: QuicPunchResp = serde_json::from_value(resp_val).unwrap();
    assert!(!resp.host_endpoints.is_empty());

    let (quic_sess, peer_addr) = client_quic_punch_connect(
        prepared,
        &resp.host_endpoints,
        &resp.server_cert_sha256,
        &nonce,
        &client_kp,
        &host.identity_key_b64(),
        host.device_id(),
        "phone-v26",
        "Phone v26",
        "2.6.0",
        None,
        Duration::from_secs(4),
        Arc::new(NoopMuxHandler),
    )
    .await
    .expect("QUIC punch direct tunnel should connect");
    assert!(peer_addr.ip().is_loopback());

    let dl = quic_sess.start_blob_download("clip.bin", 0, None).await.unwrap();
    let mut out = Vec::new();
    let summary = dl.read_all_into(&mut out).await.unwrap();
    assert_eq!(summary.total_bytes, sample_bytes.len() as u64);
    assert_eq!(summary.sha256, sample_sha);
    quic_sess.close();

    // 3. Panic lockdown kicks active sessions, denies new handshakes, AND persists across restart!
    host.set_lockdown(true, "emergency test");
    tokio::time::timeout(Duration::from_secs(3), ctrl.closed())
        .await
        .expect("lockdown must immediately close active sessions");
    assert!(
        connect_direct(addr, &client_kp, "phone-v26", &host.identity_key_b64(), host.device_id(), None)
            .await
            .is_err()
    );
    host.shutdown().await;

    let restarted = HostDaemon::start(cfg).await.unwrap();
    assert!(restarted.is_locked_down(), "lockdown must survive restart");
    let addr2 = restarted.direct_ipv4_addr().unwrap();
    assert!(
        connect_direct(addr2, &client_kp, "phone-v26", &restarted.identity_key_b64(), restarted.device_id(), None)
            .await
            .is_err()
    );

    // Audit ledger captured all key security events.
    let audit = restarted.recent_audit(50);
    assert!(audit.iter().any(|e| e.event == "quic.punch.opened"));
    assert!(audit.iter().any(|e| e.event == "quic.punch.connected"));
    assert!(audit.iter().any(|e| e.event == "blob.download"));
    assert!(audit.iter().any(|e| e.event == "lockdown.enabled"));

    // Unlocking restores access cleanly.
    restarted.set_lockdown(false, "all clear");
    assert!(!restarted.is_locked_down());
    let ctrl2 = connect_direct(addr2, &client_kp, "phone-v26", &restarted.identity_key_b64(), restarted.device_id(), None)
        .await
        .expect("unlocked host must accept trusted peer again");
    ctrl2.close();
    restarted.shutdown().await;
}
