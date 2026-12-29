use std::collections::HashMap;
use std::io::{BufRead, Write};
use std::sync::Arc;
use std::time::Duration;

use dsh_link_proto::{
    BoxFuture, DEFAULT_HANDSHAKE_TIMEOUT, HandshakeInitMeta, HandshakeInitSecret, IdentityKeyPair,
    MuxHandler, MuxSession, PairingTicket, StreamPayload, TransportMode, WirePacket,
    client_handshake_channels, decode_packet, encode_packet,
};
use futures_util::{SinkExt, StreamExt};
use serde_json::{Value, json};
use tokio::sync::{Mutex, mpsc};
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use uuid::Uuid;

struct PushForwardHandler {
    out_tx: mpsc::UnboundedSender<Value>,
}

impl MuxHandler for PushForwardHandler {
    fn handle_phone_push(
        &self,
        _session: MuxSession,
        _channel_id: u32,
        payload: Value,
    ) -> BoxFuture<'static, Value> {
        let tx = self.out_tx.clone();
        Box::pin(async move {
            let _ = tx.send(json!({
                "event": "phone.push",
                "payload": payload,
            }));
            if payload.get("type").and_then(Value::as_str) == Some("observe") {
                return json!({
                    "ok": true,
                    "data": {
                        "package": "com.example.mock",
                        "nodes": [],
                        "screenshotBase64": "/9j/4AAQSkZJRgABAQAAAQABAAD/",
                    },
                });
            }
            json!({
                "ok": true,
                "acked": true,
                "received": payload,
            })
        })
    }
}

fn parse_arg(args: &[String], key: &str) -> String {
    args.windows(2)
        .find(|w| w[0] == key)
        .map(|w| w[1].clone())
        .unwrap_or_else(|| panic!("missing required arg {key}"))
}

fn http_to_ws(origin: &str) -> String {
    let trimmed = origin.trim_end_matches('/');
    if let Some(rest) = trimmed.strip_prefix("https://") {
        format!("wss://{rest}")
    } else if let Some(rest) = trimmed.strip_prefix("http://") {
        format!("ws://{rest}")
    } else {
        trimmed.to_string()
    }
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().collect();
    let uri = parse_arg(&args, "--uri");
    let relay_origin = parse_arg(&args, "--relay-origin").trim_end_matches('/').to_string();
    let email = parse_arg(&args, "--email");
    let password = parse_arg(&args, "--password");

    let ticket = PairingTicket::parse(&uri)?;
    let client_kp = IdentityKeyPair::generate()?;
    let client_device_id = format!("client-{}", Uuid::new_v4().simple());

    let http = reqwest::Client::builder()
        .timeout(Duration::from_secs(10))
        .build()?;

    let login_json: Value = http
        .post(format!("{relay_origin}/api/v1/auth/password/login"))
        .json(&json!({ "email": email, "password": password }))
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    let session_token = login_json["sessionToken"]
        .as_str()
        .ok_or_else(|| anyhow::anyhow!("missing sessionToken"))?;

    let reg_json: Value = http
        .post(format!("{relay_origin}/api/v1/devices/register"))
        .bearer_auth(session_token)
        .json(&json!({
            "deviceId": client_device_id,
            "role": "client",
            "name": "Rust E2E Phone",
            "platform": "android",
            "identityKey": client_kp.public_key_b64(),
            "clientVersion": "0.1.0",
        }))
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    let access_token = reg_json["tokens"]["accessToken"]
        .as_str()
        .ok_or_else(|| anyhow::anyhow!("missing accessToken"))?
        .to_string();

    // Fetch host public key from relay host listing.
    let host_json: Value = http
        .get(format!("{relay_origin}/api/v1/hosts/{}", ticket.host))
        .bearer_auth(&access_token)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;
    let host_pub_b64 = host_json["device"]["identityKey"]
        .as_str()
        .ok_or_else(|| anyhow::anyhow!("host missing identityKey"))?
        .to_string();

    let (ev_tx, mut ev_rx) = mpsc::unbounded_channel::<Value>();
    std::thread::spawn(move || {
        let mut stdout = std::io::stdout().lock();
        while let Some(val) = ev_rx.blocking_recv() {
            if let Ok(line) = serde_json::to_string(&val) {
                let _ = stdout.write_all(line.as_bytes());
                let _ = stdout.write_all(b"\n");
                let _ = stdout.flush();
            }
        }
    });

    // Connect binary WebSocket tunnel through dsh-relayd.
    let ws_url = format!("{}/ws/v2/connect?hostDeviceId={}", http_to_ws(&relay_origin), ticket.host);
    let mut req = ws_url.into_client_request()?;
    req.headers_mut()
        .insert("Authorization", format!("Bearer {access_token}").parse()?);
    let (ws_stream, upgrade_resp) = tokio_tungstenite::connect_async(req).await?;
    let connection_id = upgrade_resp
        .headers()
        .get("x-mlnk-connection-id")
        .and_then(|v| v.to_str().ok())
        .filter(|s| !s.is_empty())
        .ok_or_else(|| anyhow::anyhow!("missing x-mlnk-connection-id"))?
        .to_string();

    let (mut ws_tx, mut ws_rx) = ws_stream.split();
    let (out_tx, mut out_rx) = mpsc::channel::<WirePacket>(64);
    let (in_tx, mut in_rx) = mpsc::channel::<WirePacket>(64);

    tokio::spawn(async move {
        while let Some(pkt) = out_rx.recv().await {
            let Ok(raw) = encode_packet(&pkt) else { break };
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
        &client_kp,
        &host_pub_b64,
        HandshakeInitMeta {
            mode: TransportMode::Relay,
            connection_id: connection_id.clone(),
            host_device_id: ticket.host.clone(),
            client_device_id: client_device_id.clone(),
        },
        HandshakeInitSecret {
            pairing_token: ticket.token,
            client_name: Some("Rust E2E Phone".into()),
            platform: Some("android".into()),
            client_version: Some("0.1.0".into()),
            capabilities: dsh_link_proto::default_local_capabilities(),
            punch_nonce: None,
        },
        DEFAULT_HANDSHAKE_TIMEOUT,
    )
    .await?;

    let handler = Arc::new(PushForwardHandler { out_tx: ev_tx.clone() });
    let session = MuxSession::from_channels(out_tx, in_rx, outcome, true, handler);

    let _ = ev_tx.send(json!({
        "event": "ready",
        "deviceId": client_device_id,
        "hostDeviceId": ticket.host,
        "connectionId": connection_id,
        "accessToken": access_token,
    }));

    let open_streams: Arc<Mutex<HashMap<String, (u32, MuxSession)>>> =
        Arc::new(Mutex::new(HashMap::new()));
    let (in_cmd_tx, mut in_cmd_rx) = mpsc::unbounded_channel::<String>();
    std::thread::spawn(move || {
        let stdin = std::io::stdin();
        for line in stdin.lock().lines() {
            match line {
                Ok(l) => {
                    if in_cmd_tx.send(l).is_err() {
                        break;
                    }
                }
                Err(_) => break,
            }
        }
    });

    while let Some(line) = in_cmd_rx.recv().await {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let Ok(cmd) = serde_json::from_str::<Value>(trimmed) else {
            continue;
        };
        match cmd.get("cmd").and_then(Value::as_str).unwrap_or("") {
            "rpc" => {
                let id = cmd.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let method = cmd.get("method").and_then(Value::as_str).unwrap_or("").to_string();
                let params = cmd.get("params").cloned().unwrap_or(Value::Null);
                let sess = session.clone();
                let tx = ev_tx.clone();
                tokio::spawn(async move {
                    match sess.rpc_call(&method, params, Duration::from_secs(15)).await {
                        Ok(result) => {
                            let _ = tx.send(json!({
                                "event": "rpc.result",
                                "id": id,
                                "ok": true,
                                "result": result,
                            }));
                        }
                        Err(err) => {
                            let _ = tx.send(json!({
                                "event": "rpc.result",
                                "id": id,
                                "ok": false,
                                "error": err.to_string(),
                            }));
                        }
                    }
                });
            }
            "stream.open" => {
                let id = cmd.get("id").and_then(Value::as_str).unwrap_or("").to_string();
                let endpoint = cmd.get("endpoint").and_then(Value::as_str).unwrap_or("").to_string();
                let sargs = cmd.get("args").cloned().unwrap_or(json!({}));
                let sess = session.clone();
                let tx = ev_tx.clone();
                let streams = Arc::clone(&open_streams);
                tokio::spawn(async move {
                    match sess.open_stream(&endpoint, sargs).await {
                        Ok(mut stream) => {
                            let cid = stream.channel_id();
                            streams.lock().await.insert(id.clone(), (cid, sess.clone()));
                            let _ = tx.send(json!({
                                "event": "stream.opened",
                                "id": id,
                                "channelId": cid,
                            }));
                            while let Some(item) = stream.recv().await {
                                match item {
                                    StreamPayload::Json(val) => {
                                        let _ = tx.send(json!({
                                            "event": "stream.frame",
                                            "id": id,
                                            "payload": val,
                                        }));
                                    }
                                    StreamPayload::Binary(bytes) => {
                                        let _ = tx.send(json!({
                                            "event": "stream.binary",
                                            "id": id,
                                            "len": bytes.len(),
                                        }));
                                    }
                                }
                            }
                            streams.lock().await.remove(&id);
                            let _ = tx.send(json!({
                                "event": "stream.end",
                                "id": id,
                            }));
                        }
                        Err(err) => {
                            let _ = tx.send(json!({
                                "event": "stream.error",
                                "id": id,
                                "error": err.to_string(),
                            }));
                        }
                    }
                });
            }
            "stream.input" => {
                let id = cmd.get("id").and_then(Value::as_str).unwrap_or("");
                let payload = cmd.get("payload").cloned().unwrap_or(Value::Null);
                if let Some((cid, sess)) = open_streams.lock().await.get(id).cloned() {
                    let _ = sess.send_stream_json(cid, &payload).await;
                }
            }
            "stream.close" => {
                let id = cmd.get("id").and_then(Value::as_str).unwrap_or("");
                let reason = cmd
                    .get("reason")
                    .and_then(Value::as_str)
                    .unwrap_or("client closed")
                    .to_string();
                if let Some((cid, sess)) = open_streams.lock().await.remove(id) {
                    sess.remove_stream(cid);
                    let _ = sess.send_stream_close(cid, reason).await;
                }
            }
            "quit" => {
                session.close();
                break;
            }
            _ => {}
        }
    }

    Ok(())
}
