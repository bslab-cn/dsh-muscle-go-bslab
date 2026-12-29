use std::path::{Path, PathBuf};

use serde_json::{Value, json};

pub const MAX_ADMIN_LINE_BYTES: usize = 64 * 1024;

pub fn admin_socket_path(data_dir: &Path) -> PathBuf {
    data_dir.join("admin.sock")
}

#[cfg(unix)]
pub(crate) mod unix {
    use std::fs;
    use std::path::PathBuf;
    use std::sync::Arc;

    use serde_json::{Value, json};
    use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
    use tokio::net::{UnixListener, UnixStream};
    use tokio::sync::oneshot;

    use super::MAX_ADMIN_LINE_BYTES;
    use crate::server::RelayState;

    pub async fn start_admin_socket(
        socket_path: PathBuf,
        state: Arc<RelayState>,
        mut shutdown_rx: oneshot::Receiver<()>,
    ) -> anyhow::Result<tokio::task::JoinHandle<()>> {
        if let Some(parent) = socket_path.parent() {
            fs::create_dir_all(parent)?;
        }
        if socket_path.exists() {
            if UnixStream::connect(&socket_path).await.is_ok() {
                anyhow::bail!("relay admin socket already in use: {}", socket_path.display());
            }
            let _ = fs::remove_file(&socket_path);
        }

        let listener = UnixListener::bind(&socket_path)?;
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&socket_path, fs::Permissions::from_mode(0o600))?;
        }

        let handle = tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = &mut shutdown_rx => break,
                    accepted = listener.accept() => {
                        let Ok((stream, _)) = accepted else {
                            continue;
                        };
                        let cred = match stream.peer_cred() {
                            Ok(c) => c,
                            Err(e) => {
                                tracing::warn!("admin socket peer_cred failed: {e}");
                                continue;
                            }
                        };
                        let expected_uid = unsafe { libc::geteuid() };
                        if cred.uid() != expected_uid {
                            tracing::warn!(
                                "admin socket rejected unauthorized uid {} (expected {expected_uid})",
                                cred.uid()
                            );
                            continue;
                        }
                        let state = Arc::clone(&state);
                        tokio::spawn(async move {
                            handle_admin_conn(stream, state).await;
                        });
                    }
                }
            }
            let _ = fs::remove_file(&socket_path);
        });
        Ok(handle)
    }

    async fn read_bounded_line<R: AsyncBufReadExt + Unpin>(
        reader: &mut R,
        max_bytes: usize,
    ) -> std::io::Result<Option<String>> {
        let mut buf = Vec::new();
        loop {
            let chunk = reader.fill_buf().await?;
            if chunk.is_empty() {
                if buf.is_empty() {
                    return Ok(None);
                }
                return String::from_utf8(buf)
                    .map(Some)
                    .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e));
            }
            if let Some(pos) = chunk.iter().position(|&b| b == b'\n') {
                let take = pos + 1;
                if buf.len().saturating_add(take) > max_bytes {
                    reader.consume(take);
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::InvalidData,
                        "admin request line exceeds 64 KiB",
                    ));
                }
                buf.extend_from_slice(&chunk[..take]);
                reader.consume(take);
                return String::from_utf8(buf)
                    .map(Some)
                    .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e));
            }
            let len = chunk.len();
            if buf.len().saturating_add(len) > max_bytes {
                reader.consume(len);
                return Err(std::io::Error::new(
                    std::io::ErrorKind::InvalidData,
                    "admin request line exceeds 64 KiB",
                ));
            }
            buf.extend_from_slice(chunk);
            reader.consume(len);
        }
    }

    async fn handle_admin_conn(stream: UnixStream, state: Arc<RelayState>) {
        let (rd, mut wr) = stream.into_split();
        let mut reader = BufReader::new(rd);
        let line = match read_bounded_line(&mut reader, MAX_ADMIN_LINE_BYTES).await {
            Ok(Some(l)) => l,
            Ok(None) => return,
            Err(e) => {
                let err = json!({ "ok": false, "error": e.to_string() }).to_string() + "\n";
                let _ = wr.write_all(err.as_bytes()).await;
                let _ = wr.flush().await;
                return;
            }
        };

        let resp: Value = match serde_json::from_str::<Value>(line.trim()) {
            Ok(req) => state.handle_admin_op(req).await,
            Err(e) => json!({ "ok": false, "error": format!("invalid json: {e}") }),
        };
        let encoded = resp.to_string() + "\n";
        let _ = wr.write_all(encoded.as_bytes()).await;
        let _ = wr.flush().await;
    }
}

/// Sends a single-line JSON request to `<data_dir>/admin.sock`.
/// Returns `Err(io::Error)` if the socket cannot be reached so callers can fall back to offline store.
#[cfg(unix)]
pub async fn send_admin_request(
    socket_path: &Path,
    req: &Value,
) -> std::io::Result<Result<Value, String>> {
    use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
    use tokio::net::UnixStream;

    let stream = UnixStream::connect(socket_path).await?;
    let (rd, mut wr) = stream.into_split();
    let payload = format!("{req}\n");
    wr.write_all(payload.as_bytes()).await?;
    wr.flush().await?;

    let mut reader = BufReader::new(rd);
    let mut line = String::new();
    let n = reader.read_line(&mut line).await?;
    if n == 0 {
        return Err(std::io::Error::new(
            std::io::ErrorKind::UnexpectedEof,
            "admin socket closed without response",
        ));
    }
    let val: Value = serde_json::from_str(line.trim())
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
    if val.get("ok").and_then(Value::as_bool).unwrap_or(false) {
        Ok(Ok(val))
    } else {
        let msg = val
            .get("error")
            .and_then(Value::as_str)
            .unwrap_or("admin operation failed")
            .to_string();
        Ok(Err(msg))
    }
}

#[cfg(not(unix))]
pub async fn send_admin_request(
    _socket_path: &Path,
    _req: &Value,
) -> std::io::Result<Result<Value, String>> {
    Err(std::io::Error::new(
        std::io::ErrorKind::Unsupported,
        "admin socket only supported on unix",
    ))
}

pub fn format_admin_ok(mut val: Value) -> Value {
    if let Some(obj) = val.as_object_mut() {
        obj.insert("ok".into(), json!(true));
    }
    val
}
