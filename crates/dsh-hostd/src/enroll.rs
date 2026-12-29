use std::io::Read;
use std::path::PathBuf;
use std::time::Duration;

use dsh_link_proto::{
    MLNK_PROTOCOL_LABEL, compute_device_challenge_proof, open_device_challenge,
};
use serde_json::{Value, json};

use crate::trust::TrustStore;

#[derive(Debug, clap::Args)]
pub struct EnrollArgs {
    #[arg(long)]
    pub data_dir: Option<PathBuf>,

    #[arg(long = "relay-url", required = true)]
    pub relay_urls: Vec<String>,

    #[arg(long)]
    pub email: String,

    #[arg(long)]
    pub password: Option<String>,

    #[arg(long)]
    pub password_stdin: bool,

    #[arg(long)]
    pub device_name: Option<String>,

    #[arg(long)]
    pub device_id: Option<String>,

    #[arg(long)]
    pub json: bool,
}

fn default_hostname() -> String {
    #[cfg(unix)]
    {
        let mut buf = [0u8; 256];
        let rc = unsafe { libc::gethostname(buf.as_mut_ptr() as *mut libc::c_char, buf.len()) };
        if rc == 0 {
            let len = buf.iter().position(|&b| b == 0).unwrap_or(buf.len());
            if let Ok(s) = std::str::from_utf8(&buf[..len]) {
                let trimmed = s.trim();
                if !trimmed.is_empty() {
                    return trimmed.to_string();
                }
            }
        }
    }
    std::env::var("HOSTNAME")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "DSH Host".into())
}

fn resolve_password(args: &EnrollArgs) -> anyhow::Result<String> {
    if args.password_stdin {
        let mut buf = String::new();
        std::io::stdin().read_to_string(&mut buf)?;
        let pw = buf.trim_end_matches(['\r', '\n']).to_string();
        if pw.is_empty() {
            anyhow::bail!("empty password received on stdin");
        }
        return Ok(pw);
    }
    if let Some(pw) = &args.password {
        if pw.is_empty() {
            anyhow::bail!("--password must not be empty");
        }
        return Ok(pw.clone());
    }
    if let Ok(pw) = std::env::var("HOSTD_RELAY_PASSWORD")
        && !pw.is_empty()
    {
        return Ok(pw);
    }
    anyhow::bail!("provide --password or --password-stdin")
}

async fn probe_mlnk_origin(http: &reqwest::Client, raw_url: &str) -> anyhow::Result<String> {
    let trimmed = raw_url.trim().trim_end_matches('/');
    if trimmed.is_empty() {
        anyhow::bail!("relay URL must not be empty");
    }
    let candidates: Vec<String> = if trimmed.ends_with("/mlnk") {
        vec![trimmed.to_string()]
    } else {
        vec![trimmed.to_string(), format!("{trimmed}/mlnk")]
    };
    for candidate in &candidates {
        let url = format!("{candidate}/health");
        if let Ok(resp) = http.get(&url).send().await
            && resp.status().is_success()
            && let Ok(body) = resp.json::<Value>().await
            && body.get("protocol").and_then(Value::as_str) == Some(MLNK_PROTOCOL_LABEL)
        {
            return Ok(candidate.clone());
        }
    }
    anyhow::bail!(
        "could not reach an mlnk-v1 relay at '{}' (also probed '/mlnk')",
        trimmed
    )
}

pub async fn run_enroll(args: EnrollArgs, default_data_dir: PathBuf) -> anyhow::Result<()> {
    let data_dir = args.data_dir.clone().unwrap_or(default_data_dir);
    let device_name = args
        .device_name
        .clone()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(default_hostname);
    let password = resolve_password(&args)?;

    let mut relay_urls = Vec::new();
    for item in &args.relay_urls {
        for part in item.split(',') {
            let t = part.trim();
            if !t.is_empty() && !relay_urls.iter().any(|x| x == t) {
                relay_urls.push(t.to_string());
            }
        }
    }
    if relay_urls.is_empty() {
        anyhow::bail!("at least one --relay-url is required");
    }

    let trust = TrustStore::open(&data_dir, args.device_id.as_deref())?;
    let http = reqwest::Client::builder()
        .connect_timeout(Duration::from_secs(8))
        .timeout(Duration::from_secs(15))
        .build()?;

    let mut enrolled = Vec::new();
    for raw_url in &relay_urls {
        let eff_origin = probe_mlnk_origin(&http, raw_url).await?;

        // 1. Login with account password.
        let login_resp = http
            .post(format!("{eff_origin}/api/v1/auth/password/login"))
            .json(&json!({ "email": args.email, "password": password }))
            .send()
            .await?;
        if !login_resp.status().is_success() {
            anyhow::bail!(
                "login to {eff_origin} failed with status {}",
                login_resp.status()
            );
        }
        let login_body: Value = login_resp.json().await?;
        let session_token = login_body
            .get("sessionToken")
            .and_then(Value::as_str)
            .ok_or_else(|| anyhow::anyhow!("login response missing sessionToken"))?;

        // 2. Register host device identity public key.
        let reg_resp = http
            .post(format!("{eff_origin}/api/v1/devices/register"))
            .bearer_auth(session_token)
            .json(&json!({
                "deviceId": trust.device_id(),
                "role": "host",
                "name": device_name,
                "platform": std::env::consts::OS,
                "identityKey": trust.public_key_b64(),
                "clientVersion": env!("CARGO_PKG_VERSION"),
                "directEndpoints": [],
            }))
            .send()
            .await?;
        if !reg_resp.status().is_success() {
            anyhow::bail!(
                "device register at {eff_origin} failed with status {}",
                reg_resp.status()
            );
        }

        // 3. Verify passwordless device-challenge + device-verify succeeds.
        let ch_resp = http
            .post(format!("{eff_origin}/api/v1/auth/device-challenge"))
            .json(&json!({ "deviceId": trust.device_id() }))
            .send()
            .await?;
        if !ch_resp.status().is_success() {
            anyhow::bail!(
                "device-challenge at {eff_origin} failed with status {}",
                ch_resp.status()
            );
        }
        let ch_body: Value = ch_resp.json().await?;
        let challenge_id = ch_body
            .get("challengeId")
            .and_then(Value::as_str)
            .ok_or_else(|| anyhow::anyhow!("device-challenge missing challengeId"))?;
        let sealed_nonce = ch_body
            .get("sealedNonce")
            .and_then(Value::as_str)
            .ok_or_else(|| anyhow::anyhow!("device-challenge missing sealedNonce"))?;
        let nonce32 = open_device_challenge(trust.identity(), trust.device_id(), sealed_nonce)?;
        let proof = compute_device_challenge_proof(&nonce32, challenge_id, trust.device_id());

        let v_resp = http
            .post(format!("{eff_origin}/api/v1/auth/device-verify"))
            .json(&json!({
                "deviceId": trust.device_id(),
                "challengeId": challenge_id,
                "proof": proof,
            }))
            .send()
            .await?;
        if !v_resp.status().is_success() {
            anyhow::bail!(
                "device-verify at {eff_origin} failed with status {}",
                v_resp.status()
            );
        }

        enrolled.push(eff_origin);
    }

    if args.json {
        println!(
            "{}",
            serde_json::to_string_pretty(&json!({
                "ok": true,
                "deviceId": trust.device_id(),
                "fingerprint": trust.fingerprint(),
                "deviceName": device_name,
                "dataDir": data_dir.display().to_string(),
                "relays": enrolled,
            }))?
        );
    } else {
        println!("dsh-hostd enrolled successfully");
        println!("  deviceId:    {}", trust.device_id());
        println!("  fingerprint: {}", trust.fingerprint());
        println!("  deviceName:  {device_name}");
        println!("  dataDir:     {}", data_dir.display());
        println!("  relays:      {}", enrolled.join(", "));
    }
    Ok(())
}
