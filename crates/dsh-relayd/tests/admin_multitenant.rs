use std::time::Duration;

use dsh_link_proto::IdentityKeyPair;
use dsh_relayd::{RelayConfig, RelayServer, send_admin_request};
use futures_util::StreamExt;
use serde_json::{Value, json};
use tokio_tungstenite::tungstenite::client::IntoClientRequest;

#[tokio::test]
async fn multi_tenant_isolation_and_live_admin_sock() {
    let dir = tempfile::tempdir().unwrap();
    let cfg = RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: dir.path().to_path_buf(),
        pbkdf2_iterations: 50_000,
        ..Default::default()
    };
    let server = RelayServer::bind(cfg).await.unwrap();
    let origin = server.http_origin();
    let ws_origin = server.ws_origin();
    let sock = server.admin_socket_path().to_path_buf();
    let http = reqwest::Client::new();

    // 1. Add User A and User B live via admin.sock (zero downtime).
    let add_a = send_admin_request(
        &sock,
        &json!({ "op": "user.add", "email": "alice@example.com", "password": "AlicePassword#1" }),
    )
    .await
    .unwrap()
    .unwrap();
    assert_eq!(add_a["ok"], true);

    let add_b = send_admin_request(
        &sock,
        &json!({ "op": "user.add", "email": "bob@example.com", "password": "BobPassword#1" }),
    )
    .await
    .unwrap()
    .unwrap();
    assert_eq!(add_b["ok"], true);

    // Duplicate user.add is rejected.
    let dup = send_admin_request(
        &sock,
        &json!({ "op": "user.add", "email": "alice@example.com", "password": "AnotherPassword#1" }),
    )
    .await
    .unwrap();
    assert!(dup.is_err());

    // 2. Login both users and register a host for each.
    let login = |email: String, pw: String| {
        let http = http.clone();
        let origin = origin.clone();
        async move {
            let r = http
                .post(format!("{origin}/api/v1/auth/password/login"))
                .json(&json!({ "email": email, "password": pw }))
                .send()
                .await
                .unwrap();
            assert!(r.status().is_success());
            r.json::<Value>().await.unwrap()["sessionToken"]
                .as_str()
                .unwrap()
                .to_string()
        }
    };
    let sess_a = login("alice@example.com".into(), "AlicePassword#1".into()).await;
    let sess_b = login("bob@example.com".into(), "BobPassword#1".into()).await;

    let kp_a = IdentityKeyPair::generate().unwrap();
    let kp_b = IdentityKeyPair::generate().unwrap();

    let reg_host = |sess: String, id: String, pk: String| {
        let http = http.clone();
        let origin = origin.clone();
        async move {
            let r = http
                .post(format!("{origin}/api/v1/devices/register"))
                .bearer_auth(sess)
                .json(&json!({
                    "deviceId": id,
                    "role": "host",
                    "name": id,
                    "platform": "macos",
                    "identityKey": pk,
                }))
                .send()
                .await
                .unwrap();
            assert!(r.status().is_success());
            r.json::<Value>().await.unwrap()["tokens"]["accessToken"]
                .as_str()
                .unwrap()
                .to_string()
        }
    };
    let atk_a = reg_host(sess_a.clone(), "host-alice".into(), kp_a.public_key_b64()).await;
    let atk_b = reg_host(sess_b.clone(), "host-bob".into(), kp_b.public_key_b64()).await;

    // 3. Connect both host control WebSockets.
    let connect_host_ws = |atk: String| {
        let ws_origin = ws_origin.clone();
        async move {
            let mut req = format!("{ws_origin}/ws/v2/host").into_client_request().unwrap();
            req.headers_mut()
                .insert("Authorization", format!("Bearer {atk}").parse().unwrap());
            let (ws, _) = tokio_tungstenite::connect_async(req).await.unwrap();
            ws
        }
    };
    let mut ws_a = connect_host_ws(atk_a.clone()).await;
    let mut ws_b = connect_host_ws(atk_b.clone()).await;

    // Allow control sockets to register as online.
    tokio::time::sleep(Duration::from_millis(80)).await;

    // Verify user.list shows online hosts and NEVER exposes password hashes.
    let users_resp = send_admin_request(&sock, &json!({ "op": "user.list" }))
        .await
        .unwrap()
        .unwrap();
    let users_str = users_resp.to_string();
    assert!(!users_str.contains("password"));
    let users = users_resp["users"].as_array().unwrap();
    assert_eq!(users.len(), 2);
    assert!(users.iter().all(|u| u["onlineHosts"] == 1));

    // 4. Multi-tenant isolation: Bob CANNOT list Alice's host and CANNOT open tunnel to Alice's host.
    let bob_hosts = http
        .get(format!("{origin}/api/v1/hosts"))
        .bearer_auth(&sess_b)
        .send()
        .await
        .unwrap()
        .json::<Value>()
        .await
        .unwrap();
    let bob_list = bob_hosts["devices"].as_array().unwrap();
    assert_eq!(bob_list.len(), 1);
    assert_eq!(bob_list[0]["deviceId"], "host-bob");

    let mut bad_tunnel_req = format!("{ws_origin}/ws/v2/connect?hostDeviceId=host-alice")
        .into_client_request()
        .unwrap();
    bad_tunnel_req
        .headers_mut()
        .insert("Authorization", format!("Bearer {sess_b}").parse().unwrap());
    let err = tokio_tungstenite::connect_async(bad_tunnel_req).await;
    assert!(err.is_err(), "Bob must not connect to Alice's host");

    // 5. user.passwd invalidates Bob's old sessionToken.
    send_admin_request(
        &sock,
        &json!({ "op": "user.passwd", "email": "bob@example.com", "password": "BobNewPassword#2" }),
    )
    .await
    .unwrap()
    .unwrap();
    let old_sess_resp = http
        .get(format!("{origin}/api/v1/hosts"))
        .bearer_auth(&sess_b)
        .send()
        .await
        .unwrap();
    assert_eq!(old_sess_resp.status().as_u16(), 401);

    // 6. user.delete removes Bob and kicks Bob's active host control WS without affecting Alice.
    let del_resp = send_admin_request(
        &sock,
        &json!({ "op": "user.delete", "email": "bob@example.com" }),
    )
    .await
    .unwrap()
    .unwrap();
    assert_eq!(del_resp["removedDevices"], json!(["host-bob"]));

    // Bob's WS must receive Close/EOF promptly.
    let bob_closed = tokio::time::timeout(Duration::from_secs(3), async {
        while let Some(Ok(msg)) = ws_b.next().await {
            if matches!(msg, tokio_tungstenite::tungstenite::Message::Close(_)) {
                return true;
            }
        }
        true
    })
    .await
    .unwrap_or(false);
    assert!(bob_closed, "Bob's host control WS must close on user.delete");

    // Alice's host MUST still be online and unaffected.
    let devs = send_admin_request(
        &sock,
        &json!({ "op": "devices.list", "email": "alice@example.com" }),
    )
    .await
    .unwrap()
    .unwrap();
    let alice_devs = devs["devices"].as_array().unwrap();
    assert_eq!(alice_devs.len(), 1);
    assert_eq!(alice_devs[0]["online"], true);

    let _ = ws_a.close(None).await;
    server.shutdown().await;
}

#[tokio::test]
async fn login_rate_limiting_and_paired_device_isolation() {
    let dir = tempfile::tempdir().unwrap();
    let cfg = RelayConfig {
        bind_addr: "127.0.0.1:0".parse().unwrap(),
        data_dir: dir.path().to_path_buf(),
        pbkdf2_iterations: 20_000,
        ..Default::default()
    };
    let server = RelayServer::bind(cfg).await.unwrap();
    let origin = server.http_origin();
    let sock = server.admin_socket_path().to_path_buf();
    let http = reqwest::Client::new();

    send_admin_request(
        &sock,
        &json!({ "op": "user.add", "email": "target@example.com", "password": "GoodPassword#99" }),
    )
    .await
    .unwrap()
    .unwrap();

    // Register a paired device first so we can verify device-challenge stays unaffected by password lockout.
    let init_login = http
        .post(format!("{origin}/api/v1/auth/password/login"))
        .header("X-Forwarded-For", "198.51.100.1")
        .json(&json!({ "email": "target@example.com", "password": "GoodPassword#99" }))
        .send()
        .await
        .unwrap();
    assert_eq!(init_login.status().as_u16(), 200);
    let sess = init_login.json::<Value>().await.unwrap()["sessionToken"]
        .as_str()
        .unwrap()
        .to_string();

    let kp = IdentityKeyPair::generate().unwrap();
    let reg = http
        .post(format!("{origin}/api/v1/devices/register"))
        .bearer_auth(&sess)
        .json(&json!({
            "deviceId": "paired-phone-1",
            "role": "client",
            "name": "Phone",
            "platform": "android",
            "identityKey": kp.public_key_b64(),
        }))
        .send()
        .await
        .unwrap();
    assert!(reg.status().is_success());

    // 1. Successful login clears prior IP failure counter (5 fails + 1 success + 5 fails must NOT lock).
    for _ in 0..5 {
        let r = http
            .post(format!("{origin}/api/v1/auth/password/login"))
            .header("X-Forwarded-For", "198.51.100.2")
            .json(&json!({ "email": "missing@example.com", "password": "wrong" }))
            .send()
            .await
            .unwrap();
        assert_eq!(r.status().as_u16(), 401);
    }
    let ok_reset = http
        .post(format!("{origin}/api/v1/auth/password/login"))
        .header("X-Forwarded-For", "198.51.100.2")
        .json(&json!({ "email": "target@example.com", "password": "GoodPassword#99" }))
        .send()
        .await
        .unwrap();
    assert_eq!(ok_reset.status().as_u16(), 200);

    // 2. Per-IP lockout: 6 failed logins from 198.51.100.10 -> 401; 7th returns 429 + Retry-After.
    for _ in 0..6 {
        let r = http
            .post(format!("{origin}/api/v1/auth/password/login"))
            .header("X-Forwarded-For", "198.51.100.10")
            .json(&json!({ "email": "nobody@example.com", "password": "bad" }))
            .send()
            .await
            .unwrap();
        assert_eq!(r.status().as_u16(), 401);
    }
    let locked = http
        .post(format!("{origin}/api/v1/auth/password/login"))
        .header("X-Forwarded-For", "198.51.100.10")
        .json(&json!({ "email": "target@example.com", "password": "GoodPassword#99" }))
        .send()
        .await
        .unwrap();
    assert_eq!(locked.status().as_u16(), 429);
    let retry_after: u64 = locked
        .headers()
        .get("retry-after")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.parse().ok())
        .unwrap_or(0);
    assert!(retry_after > 0);
    let body = locked.json::<Value>().await.unwrap();
    assert_eq!(body["error"]["code"], "RATE_LIMITED");

    // 3. Spoofing a left prefix in X-Forwarded-For must STILL map to rightmost 198.51.100.10 -> 429.
    let spoofed = http
        .post(format!("{origin}/api/v1/auth/password/login"))
        .header("X-Forwarded-For", "203.0.113.9, 198.51.100.10")
        .json(&json!({ "email": "target@example.com", "password": "GoodPassword#99" }))
        .send()
        .await
        .unwrap();
    assert_eq!(spoofed.status().as_u16(), 429);

    // Different real IP is unaffected.
    let other_ip = http
        .post(format!("{origin}/api/v1/auth/password/login"))
        .header("X-Forwarded-For", "198.51.100.11")
        .json(&json!({ "email": "target@example.com", "password": "GoodPassword#99" }))
        .send()
        .await
        .unwrap();
    assert_eq!(other_ip.status().as_u16(), 200);

    // 4. Per-account lockout across distributed IPs (10 wrong passwords from distinct IPs).
    for i in 0..10 {
        let ip = format!("198.51.100.{}", 100 + i);
        let r = http
            .post(format!("{origin}/api/v1/auth/password/login"))
            .header("X-Forwarded-For", &ip)
            .json(&json!({ "email": "target@example.com", "password": "wrong-password" }))
            .send()
            .await
            .unwrap();
        assert_eq!(r.status().as_u16(), 401);
    }
    let acct_locked = http
        .post(format!("{origin}/api/v1/auth/password/login"))
        .header("X-Forwarded-For", "198.51.100.200")
        .json(&json!({ "email": "target@example.com", "password": "GoodPassword#99" }))
        .send()
        .await
        .unwrap();
    assert_eq!(acct_locked.status().as_u16(), 429);
    assert_eq!(
        acct_locked.json::<Value>().await.unwrap()["error"]["code"],
        "RATE_LIMITED"
    );

    // 5. Already-paired device challenge MUST remain unaffected by password spray lockout!
    let dev_chal = http
        .post(format!("{origin}/api/v1/auth/device-challenge"))
        .header("X-Forwarded-For", "198.51.100.201")
        .json(&json!({ "deviceId": "paired-phone-1" }))
        .send()
        .await
        .unwrap();
    assert_eq!(dev_chal.status().as_u16(), 200);

    server.shutdown().await;
}
