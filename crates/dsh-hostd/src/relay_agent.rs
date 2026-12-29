use std::sync::Arc;
use std::time::{Duration, Instant};

use bytes::Bytes;
use dsh_link_proto::{
    DEFAULT_HANDSHAKE_TIMEOUT, MuxSession, TransportMode, WirePacket,
    compute_device_challenge_proof, decode_packet, encode_packet, open_device_challenge,
    server_handshake_channels_ext,
};
use futures_util::{SinkExt, StreamExt};
use serde_json::{Value, json};
use tokio::sync::{mpsc, watch};
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use url::Url;

use crate::daemon::wait_shutdown;
use crate::handler::{HostContext, HostMuxHandler};

const WS_PACKET_QUEUE_CAPACITY: usize = 32;
const CONTROL_WS_CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
const CONTROL_WS_SEND_TIMEOUT: Duration = Duration::from_secs(10);
const CONTROL_WS_PING_INTERVAL: Duration = Duration::from_secs(20);
const CONTROL_WS_LIVENESS_TIMEOUT: Duration = Duration::from_secs(55);
const HEALTHY_SESSION_RESET_THRESHOLD: Duration = Duration::from_secs(30);

pub fn spawn_relay_agent(
    relay_url: String,
    email: Option<String>,
    password: Option<String>,
    initial_session_token: Option<String>,
    ctx: Arc<HostContext>,
    mut shutdown: watch::Receiver<bool>,
) -> tokio::task::JoinHandle<()> {
    tokio::spawn(async move {
        let http = reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(8))
            .timeout(Duration::from_secs(15))
            .build()
            .unwrap_or_default();
        let origin = relay_url.trim_end_matches('/').to_string();
        let mut access_token: Option<String> = None;
        let mut refresh_token: Option<String> = None;
        let mut backoff_ms = 500u64;

        loop {
            if *shutdown.borrow() {
                return;
            }
            if access_token.is_none() {
                let reg_res = tokio::select! {
                    _ = wait_shutdown(&mut shutdown) => return,
                    res = register_with_relay(
                        &http,
                        &origin,
                        email.as_deref(),
                        password.as_deref(),
                        initial_session_token.as_deref(),
                        refresh_token.as_deref(),
                        &ctx,
                    ) => res,
                };
                match reg_res {
                    Ok((atk, rtk)) => {
                        access_token = Some(atk);
                        refresh_token = Some(rtk);
                        backoff_ms = 500;
                    }
                    Err(e) => {
                        tracing::warn!("relay registration failed: {e}");
                        tokio::select! {
                            _ = wait_shutdown(&mut shutdown) => return,
                            _ = tokio::time::sleep(Duration::from_millis(backoff_ms)) => {}
                        }
                        backoff_ms = (backoff_ms * 2).min(30_000);
                        continue;
                    }
                }
            }

            if *shutdown.borrow() {
                return;
            }
            let atk = access_token.clone().unwrap();
            let started_at = Instant::now();
            let ws_result = run_host_control_loop(&origin, &atk, &ctx, &mut shutdown).await;
            if started_at.elapsed() >= HEALTHY_SESSION_RESET_THRESHOLD {
                backoff_ms = 500;
            }
            match ws_result {
                ControlExit::Shutdown => return,
                ControlExit::AuthError => {
                    access_token = None;
                }
                ControlExit::Disconnected(reason) => {
                    tracing::warn!("relay control WS disconnected ({origin}): {reason}");
                }
            }

            let jitter = (rand::random::<u64>() % 300) + 50;
            tokio::select! {
                _ = wait_shutdown(&mut shutdown) => return,
                _ = tokio::time::sleep(Duration::from_millis(backoff_ms + jitter)) => {}
            }
            backoff_ms = (backoff_ms * 2).min(30_000);
        }
    })
}

enum ControlExit {
    Shutdown,
    AuthError,
    Disconnected(String),
}

async fn authenticate_with_device_key(
    http: &reqwest::Client,
    origin: &str,
    ctx: &HostContext,
) -> anyhow::Result<(String, String)> {
    let device_id = ctx.trust.device_id();
    let challenge_url = format!("{origin}/api/v1/auth/device-challenge");
    let resp = http
        .post(&challenge_url)
        .json(&json!({ "deviceId": device_id }))
        .send()
        .await?;
    if !resp.status().is_success() {
        anyhow::bail!("device-challenge failed with status {}", resp.status());
    }
    let ch_body: Value = resp.json().await?;
    let challenge_id = ch_body
        .get("challengeId")
        .and_then(Value::as_str)
        .ok_or_else(|| anyhow::anyhow!("device-challenge response missing challengeId"))?;
    let sealed_nonce = ch_body
        .get("sealedNonce")
        .and_then(Value::as_str)
        .ok_or_else(|| anyhow::anyhow!("device-challenge response missing sealedNonce"))?;

    let nonce32 = open_device_challenge(ctx.trust.identity(), device_id, sealed_nonce)?;
    let proof = compute_device_challenge_proof(&nonce32, challenge_id, device_id);

    let verify_url = format!("{origin}/api/v1/auth/device-verify");
    let v_resp = http
        .post(&verify_url)
        .json(&json!({
            "deviceId": device_id,
            "challengeId": challenge_id,
            "proof": proof,
        }))
        .send()
        .await?;
    if !v_resp.status().is_success() {
        anyhow::bail!("device-verify failed with status {}", v_resp.status());
    }
    let v_body: Value = v_resp.json().await?;
    let atk = v_body
        .pointer("/tokens/accessToken")
        .and_then(Value::as_str)
        .ok_or_else(|| anyhow::anyhow!("device-verify response missing accessToken"))?;
    let rtk = v_body
        .pointer("/tokens/refreshToken")
        .and_then(Value::as_str)
        .ok_or_else(|| anyhow::anyhow!("device-verify response missing refreshToken"))?;
    Ok((atk.to_string(), rtk.to_string()))
}

async fn register_with_relay(
    http: &reqwest::Client,
    origin: &str,
    email: Option<&str>,
    password: Option<&str>,
    session_token: Option<&str>,
    existing_refresh: Option<&str>,
    ctx: &HostContext,
) -> anyhow::Result<(String, String)> {
    // Try refresh token first if we already registered earlier.
    if let Some(rtk) = existing_refresh {
        let url = format!("{origin}/api/v1/devices/token/refresh");
        let resp = http
            .post(&url)
            .json(&json!({
                "deviceId": ctx.trust.device_id(),
                "refreshToken": rtk,
            }))
            .send()
            .await;
        if let Ok(r) = resp
            && r.status().is_success()
            && let Ok(val) = r.json::<Value>().await
            && let (Some(a), Some(rf)) = (
                val.pointer("/tokens/accessToken").and_then(Value::as_str),
                val.pointer("/tokens/refreshToken").and_then(Value::as_str),
            )
        {
            return Ok((a.to_string(), rf.to_string()));
        }
    }

    let has_session = session_token.is_some_and(|s| !s.is_empty());
    let has_password_creds = email.is_some_and(|s| !s.is_empty())
        && password.is_some_and(|s| !s.is_empty());

    // Prefer passwordless cryptographic device-key proof when no session/password is supplied.
    if !has_session && !has_password_creds {
        return authenticate_with_device_key(http, origin, ctx).await;
    }

    let bearer = if let Some(tok) = session_token.filter(|s| !s.is_empty()) {
        tok.to_string()
    } else if let (Some(email), Some(password)) = (email, password) {
        let login_url = format!("{origin}/api/v1/auth/password/login");
        let resp = http
            .post(&login_url)
            .json(&json!({ "email": email, "password": password }))
            .send()
            .await?;
        if !resp.status().is_success() {
            // Fall back to device-key proof if this host is already pre-seeded.
            if let Ok(pair) = authenticate_with_device_key(http, origin, ctx).await {
                return Ok(pair);
            }
            anyhow::bail!("login failed with status {}", resp.status());
        }
        let body: Value = resp.json().await?;
        body.get("sessionToken")
            .and_then(Value::as_str)
            .ok_or_else(|| anyhow::anyhow!("login response missing sessionToken"))?
            .to_string()
    } else {
        anyhow::bail!("missing relay credentials (sessionToken or email/password)");
    };

    let reg_url = format!("{origin}/api/v1/devices/register");
    let resp = http
        .post(&reg_url)
        .bearer_auth(&bearer)
        .json(&json!({
            "deviceId": ctx.trust.device_id(),
            "role": "host",
            "name": ctx.config.device_name,
            "platform": ctx.config.platform,
            "identityKey": ctx.trust.public_key_b64(),
            "clientVersion": ctx.config.client_version,
            "harnessVersion": ctx.config.harness_version,
            "directEndpoints": ctx.direct_endpoints(),
        }))
        .send()
        .await?;
    if !resp.status().is_success() {
        anyhow::bail!("register failed with status {}", resp.status());
    }
    let body: Value = resp.json().await?;
    let atk = body
        .pointer("/tokens/accessToken")
        .and_then(Value::as_str)
        .ok_or_else(|| anyhow::anyhow!("register response missing accessToken"))?;
    let rtk = body
        .pointer("/tokens/refreshToken")
        .and_then(Value::as_str)
        .ok_or_else(|| anyhow::anyhow!("register response missing refreshToken"))?;
    Ok((atk.to_string(), rtk.to_string()))
}

fn http_to_ws_origin(http_origin: &str) -> String {
    if let Some(rest) = http_origin.strip_prefix("https://") {
        format!("wss://{rest}")
    } else if let Some(rest) = http_origin.strip_prefix("http://") {
        format!("ws://{rest}")
    } else {
        http_origin.to_string()
    }
}

async fn run_host_control_loop(
    http_origin: &str,
    access_token: &str,
    ctx: &Arc<HostContext>,
    shutdown: &mut watch::Receiver<bool>,
) -> ControlExit {
    if *shutdown.borrow() {
        return ControlExit::Shutdown;
    }
    let ws_url = format!("{}/ws/v2/host", http_to_ws_origin(http_origin));
    let mut req = match ws_url.into_client_request() {
        Ok(r) => r,
        Err(e) => return ControlExit::Disconnected(e.to_string()),
    };
    if let Ok(val) = format!("Bearer {access_token}").parse() {
        req.headers_mut().insert("Authorization", val);
    }

    let connect_res = tokio::select! {
        _ = wait_shutdown(shutdown) => return ControlExit::Shutdown,
        res = tokio::time::timeout(CONTROL_WS_CONNECT_TIMEOUT, tokio_tungstenite::connect_async(req)) => res,
    };
    let ws_stream = match connect_res {
        Ok(Ok((ws, _))) => ws,
        Ok(Err(tokio_tungstenite::tungstenite::Error::Http(resp)))
            if resp.status().as_u16() == 401 || resp.status().as_u16() == 403 =>
        {
            return ControlExit::AuthError;
        }
        Ok(Err(e)) => return ControlExit::Disconnected(e.to_string()),
        Err(_) => return ControlExit::Disconnected("control ws connect timeout".into()),
    };

    let (mut ws_tx, mut ws_rx) = ws_stream.split();
    let mut attention_rx = ctx.subscribe_attention();
    let mut endpoints_rx = ctx.subscribe_endpoints();

    // Push initial status immediately.
    let init_status = json!({
        "type": "status.update",
        "directEndpoints": endpoints_rx.borrow().clone(),
        "attentionDigest": attention_rx.borrow().clone(),
    });
    let init_send = tokio::select! {
        _ = wait_shutdown(shutdown) => {
            let _ = tokio::time::timeout(Duration::from_millis(80), ws_tx.close()).await;
            return ControlExit::Shutdown;
        }
        res = tokio::time::timeout(
            CONTROL_WS_SEND_TIMEOUT,
            ws_tx.send(Message::Text(init_status.to_string().into())),
        ) => res,
    };
    if !matches!(init_send, Ok(Ok(()))) {
        return ControlExit::Disconnected("failed to send initial status".into());
    }

    // Active client-side keepalive + read liveness watchdog so half-open NAT/TUN sockets
    // (where the cloud relay already closed the host while the local TUN fd stays ESTABLISHED)
    // are detected and reconnected automatically instead of hanging indefinitely.
    let mut last_rx = Instant::now();
    let mut keepalive_tick = tokio::time::interval(CONTROL_WS_PING_INTERVAL);
    keepalive_tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    keepalive_tick.tick().await;

    loop {
        if *shutdown.borrow() {
            let _ = tokio::time::timeout(Duration::from_millis(80), ws_tx.close()).await;
            return ControlExit::Shutdown;
        }
        tokio::select! {
            _ = wait_shutdown(shutdown) => {
                let _ = tokio::time::timeout(Duration::from_millis(80), ws_tx.close()).await;
                return ControlExit::Shutdown;
            }
            _ = keepalive_tick.tick() => {
                if last_rx.elapsed() > CONTROL_WS_LIVENESS_TIMEOUT {
                    let _ = tokio::time::timeout(Duration::from_millis(80), ws_tx.close()).await;
                    return ControlExit::Disconnected(format!(
                        "control ws liveness timeout ({}s without server frame)",
                        last_rx.elapsed().as_secs()
                    ));
                }
                match tokio::time::timeout(
                    CONTROL_WS_SEND_TIMEOUT,
                    ws_tx.send(Message::Ping(Bytes::new())),
                ).await {
                    Ok(Ok(())) => {}
                    Ok(Err(e)) => return ControlExit::Disconnected(format!("keepalive ping failed: {e}")),
                    Err(_) => return ControlExit::Disconnected("keepalive ping send timeout".into()),
                }
            }
            changed = attention_rx.changed() => {
                if changed.is_ok() {
                    let digest = attention_rx.borrow().clone();
                    let update = json!({
                        "type": "status.update",
                        "attentionDigest": digest,
                    });
                    if !matches!(
                        tokio::time::timeout(
                            CONTROL_WS_SEND_TIMEOUT,
                            ws_tx.send(Message::Text(update.to_string().into())),
                        ).await,
                        Ok(Ok(()))
                    ) {
                        return ControlExit::Disconnected("failed to push attention update".into());
                    }
                }
            }
            changed = endpoints_rx.changed() => {
                if changed.is_ok() {
                    let eps = endpoints_rx.borrow().clone();
                    let update = json!({
                        "type": "status.update",
                        "directEndpoints": eps,
                    });
                    if !matches!(
                        tokio::time::timeout(
                            CONTROL_WS_SEND_TIMEOUT,
                            ws_tx.send(Message::Text(update.to_string().into())),
                        ).await,
                        Ok(Ok(()))
                    ) {
                        return ControlExit::Disconnected("failed to push endpoints update".into());
                    }
                }
            }
            maybe_msg = ws_rx.next() => {
                match maybe_msg {
                    Some(Ok(Message::Text(text))) => {
                        last_rx = Instant::now();
                        if let Ok(val) = serde_json::from_str::<Value>(&text)
                            && val.get("type").and_then(Value::as_str) == Some("tunnel.request")
                        {
                            let conn_id = val.get("connectionId").and_then(Value::as_str).unwrap_or("").to_string();
                            let client_id = val.get("clientDeviceId").and_then(Value::as_str).unwrap_or("").to_string();
                            let ticket = val.get("relayTicket").and_then(Value::as_str).unwrap_or("").to_string();
                            if !conn_id.is_empty() && !ticket.is_empty() {
                                let origin_c = http_origin.to_string();
                                let ctx_c = Arc::clone(ctx);
                                tokio::spawn(async move {
                                    if let Err(e) = handle_incoming_tunnel(
                                        &origin_c,
                                        &conn_id,
                                        &client_id,
                                        &ticket,
                                        ctx_c,
                                    ).await {
                                        tracing::debug!("relay tunnel {conn_id} ended/rejected: {e}");
                                    }
                                });
                            }
                        }
                    }
                    Some(Ok(Message::Ping(p))) => {
                        last_rx = Instant::now();
                        if !matches!(
                            tokio::time::timeout(
                                CONTROL_WS_SEND_TIMEOUT,
                                ws_tx.send(Message::Pong(p)),
                            ).await,
                            Ok(Ok(()))
                        ) {
                            return ControlExit::Disconnected("pong send failed".into());
                        }
                    }
                    Some(Ok(Message::Pong(_))) => {
                        last_rx = Instant::now();
                    }
                    Some(Ok(Message::Close(_))) | None => {
                        return ControlExit::Disconnected("control ws closed".into());
                    }
                    Some(Ok(_)) => {
                        last_rx = Instant::now();
                    }
                    Some(Err(e)) => return ControlExit::Disconnected(e.to_string()),
                }
            }
        }
    }
}

async fn handle_incoming_tunnel(
    http_origin: &str,
    connection_id: &str,
    expected_client_id: &str,
    ticket: &str,
    ctx: Arc<HostContext>,
) -> anyhow::Result<()> {
    let mut url = Url::parse(&format!("{}/ws/v2/tunnel", http_to_ws_origin(http_origin)))?;
    url.query_pairs_mut()
        .append_pair("connectionId", connection_id)
        .append_pair("role", "host")
        .append_pair("hostDeviceId", ctx.trust.device_id())
        .append_pair("ticket", ticket);

    let (ws_stream, _) = tokio_tungstenite::connect_async(url.as_str()).await?;
    let (mut ws_tx, mut ws_rx) = ws_stream.split();

    let (out_tx, mut out_rx) = mpsc::channel::<WirePacket>(WS_PACKET_QUEUE_CAPACITY);
    let (in_tx, mut in_rx) = mpsc::channel::<WirePacket>(WS_PACKET_QUEUE_CAPACITY);

    let writer_task = tokio::spawn(async move {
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

    let reader_task = tokio::spawn(async move {
        while let Some(Ok(msg)) = ws_rx.next().await {
            match msg {
                Message::Binary(raw) => {
                    match decode_packet(raw) {
                        Ok(pkt) => {
                            if in_tx.send(pkt).await.is_err() {
                                break;
                            }
                        }
                        Err(_) => break,
                    }
                }
                Message::Close(_) => break,
                Message::Ping(_) | Message::Pong(_) | Message::Text(_) | Message::Frame(_) => {}
            }
        }
    });

    let session_uid = ctx.next_session_uid();
    let ctx_auth = Arc::clone(&ctx);
    let expected_conn = connection_id.to_string();
    let expected_host = ctx.trust.device_id().to_string();
    let expected_client = expected_client_id.to_string();

    let outcome = match server_handshake_channels_ext(
        &out_tx,
        &mut in_rx,
        ctx.trust.identity(),
        DEFAULT_HANDSHAKE_TIMEOUT,
        move |meta, remote_pk, secret| {
            if meta.mode != TransportMode::Relay {
                return Err(("MODE_MISMATCH".into(), "expected relay transport mode".into()));
            }
            if meta.connection_id != expected_conn {
                return Err(("CONNECTION_ID_MISMATCH".into(), "connectionId mismatch".into()));
            }
            if meta.host_device_id != expected_host {
                return Err(("HOST_ID_MISMATCH".into(), "hostDeviceId mismatch".into()));
            }
            if meta.client_device_id != expected_client {
                return Err(("CLIENT_ID_MISMATCH".into(), "clientDeviceId mismatch".into()));
            }
            ctx_auth.authorize_handshake(session_uid, meta, remote_pk, secret)
        },
    )
    .await
    {
        Ok(o) => o,
        Err(e) => {
            ctx.audit.record(
                "handshake.denied",
                Some(expected_client_id),
                None,
                Some("relay_mlnk"),
                Some(http_origin),
                Some(&e.to_string()),
            );
            return Err(e.into());
        }
    };

    let client_device_id = outcome.meta.client_device_id.clone();
    let client_name = outcome.secret.client_name.clone();
    ctx.audit.record(
        "handshake.ok",
        Some(&client_device_id),
        client_name.as_deref(),
        Some("relay_mlnk"),
        Some(http_origin),
        None,
    );
    let handler = Arc::new(HostMuxHandler::new(Arc::clone(&ctx), session_uid));
    let session = MuxSession::from_channels(out_tx, in_rx, outcome, false, handler);
    ctx.register_session_entry(
        session_uid,
        session.clone(),
        client_device_id,
        client_name,
        "relay_mlnk".to_string(),
        Some(http_origin.to_string()),
    );

    session.closed().await;
    reader_task.abort();
    let _ = writer_task.await;
    Ok(())
}
