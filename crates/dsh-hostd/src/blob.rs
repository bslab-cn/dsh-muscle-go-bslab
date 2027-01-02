use std::fs;
use std::future::Future;
use std::io::SeekFrom;
use std::path::{Component, Path, PathBuf};
use std::time::{Duration, UNIX_EPOCH};

use dsh_link_proto::{
    BLOB_CREDIT_REFILL_THRESHOLD, BlobDonePayload, BlobErrorPayload, BlobEvent, BlobMetaPayload,
    BlobOp, BlobOpenPayload, DEFAULT_BLOB_CHUNK_BYTES, MuxSession, hex_encode,
};
use sha2::{Digest, Sha256};
use tokio::fs::OpenOptions;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::sync::mpsc;
use uuid::Uuid;

use crate::audit::AuditLedger;

pub const BLOB_FILE_OPEN_TIMEOUT: Duration = Duration::from_secs(3);

const BLOCKED_COMPONENTS: &[&str] = &[
    ".ssh",
    ".gnupg",
    ".aws",
    ".kube",
    ".docker",
    ".timemachine",
    "com.apple.timemachine.localsnapshots",
    "backups.backupdb",
];

const BLOCKED_SUBTREES: &[&[&str]] = &[
    &[".dsh", "muscle-link"],
    &[".dsh", "ds-harness-remote"],
    &[".dsh", "agy-accounts"],
    &[".dsh", "omni-link"],
    &["library", "keychains"],
    &["library", "cookies"],
    &["library", "safari"],
    &["google", "chrome"],
    &["microsoft", "edge"],
    &["firefox", "profiles"],
    &["appdata", "roaming", "microsoft", "protect"],
    &["appdata", "local", "microsoft", "credentials"],
];

const BLOCKED_FILENAMES: &[&str] = &[
    ".netrc",
    ".npmrc",
    ".git-credentials",
    "host-identity.json",
    "trusted_peers.json",
    "lockdown.json",
    "audit.jsonl",
    "audit.jsonl.1",
    "id_rsa",
    "id_ed25519",
    "id_ecdsa",
    "id_dsa",
];

/// Sensitive Directory Iron Curtain: blocks credentials, keys, browser profiles,
/// keychains, and Muscle Link internal state files regardless of `allowed_roots`.
pub fn check_not_sensitive(canon: &Path) -> Result<(), BlobErrorPayload> {
    let comps: Vec<String> = canon
        .components()
        .filter_map(|c| match c {
            Component::Normal(s) => Some(s.to_string_lossy().to_ascii_lowercase()),
            _ => None,
        })
        .collect();

    for c in &comps {
        if BLOCKED_COMPONENTS.contains(&c.as_str()) {
            return Err(BlobErrorPayload {
                code: "SENSITIVE_PATH_DENIED".into(),
                message: format!("access to sensitive directory '{c}' is denied"),
                retryable: false,
            });
        }
    }

    for pattern in BLOCKED_SUBTREES {
        if comps.len() >= pattern.len() {
            for win in comps.windows(pattern.len()) {
                if win.iter().zip(pattern.iter()).all(|(a, b)| a.as_str() == *b) {
                    return Err(BlobErrorPayload {
                        code: "SENSITIVE_PATH_DENIED".into(),
                        message: format!(
                            "access to sensitive subtree '{}' is denied",
                            pattern.join("/")
                        ),
                        retryable: false,
                    });
                }
            }
        }
    }

    if let Some(fname) = canon.file_name().map(|s| s.to_string_lossy().to_ascii_lowercase())
        && BLOCKED_FILENAMES.contains(&fname.as_str())
    {
        return Err(BlobErrorPayload {
            code: "SENSITIVE_PATH_DENIED".into(),
            message: format!("access to sensitive file '{fname}' is denied"),
            retryable: false,
        });
    }

    Ok(())
}

struct TempUploadGuard {
    path: PathBuf,
    active: bool,
}

impl TempUploadGuard {
    fn new(path: PathBuf) -> Self {
        Self { path, active: true }
    }

    fn disarm(&mut self) {
        self.active = false;
    }
}

impl Drop for TempUploadGuard {
    fn drop(&mut self) {
        if self.active {
            let _ = fs::remove_file(&self.path);
        }
    }
}

pub struct BlobGuard {
    allowed_roots: Vec<PathBuf>,
    readonly_download_roots: Vec<PathBuf>,
}

fn canonicalize_roots(raw_roots: &[PathBuf]) -> Vec<PathBuf> {
    let mut roots = Vec::new();
    for root in raw_roots {
        if let Ok(canon) = fs::canonicalize(root)
            && !roots.contains(&canon)
        {
            roots.push(canon);
        }
    }
    roots
}

/// Default read-only temporary directories allowed for blob downloads even when
/// `allowed_roots` is explicitly narrowed (e.g. `--allow-root /Users/demo`).
pub fn default_readonly_temp_roots() -> Vec<PathBuf> {
    let mut candidates = Vec::new();
    #[cfg(unix)]
    candidates.push(PathBuf::from("/tmp"));
    candidates.push(std::env::temp_dir());

    let mut roots = Vec::new();
    for raw in candidates {
        if let Ok(canon) = fs::canonicalize(&raw)
            && canon.is_dir()
            && !roots.contains(&canon)
        {
            roots.push(canon);
        }
    }
    roots
}

/// Default read-only download roots enabled by `dsh-hostd`:
/// - System temporary directories on all platforms (`/tmp`, `std::env::temp_dir()`).
/// - Mounted external/NAS volumes (`/Volumes`) on macOS (Time Machine directories remain
///   blocked by `check_not_sensitive`, and `/Volumes/Macintosh HD` canonicalizes to `/`
///   outside `/Volumes`, so the root filesystem is never exposed).
pub fn default_readonly_download_roots() -> Vec<PathBuf> {
    let mut roots = default_readonly_temp_roots();
    #[cfg(target_os = "macos")]
    {
        if let Ok(canon) = fs::canonicalize("/Volumes")
            && canon.is_dir()
            && !roots.contains(&canon)
        {
            roots.push(canon);
        }
    }
    roots
}

impl BlobGuard {
    pub fn new(raw_roots: &[PathBuf]) -> Self {
        Self {
            allowed_roots: canonicalize_roots(raw_roots),
            readonly_download_roots: Vec::new(),
        }
    }

    pub fn with_readonly_roots(raw_roots: &[PathBuf], readonly_roots: &[PathBuf]) -> Self {
        Self {
            allowed_roots: canonicalize_roots(raw_roots),
            readonly_download_roots: canonicalize_roots(readonly_roots),
        }
    }

    pub fn allowed_roots(&self) -> &[PathBuf] {
        &self.allowed_roots
    }

    pub fn readonly_download_roots(&self) -> &[PathBuf] {
        &self.readonly_download_roots
    }

    fn is_within_roots(&self, candidate: &Path) -> bool {
        self.allowed_roots
            .iter()
            .any(|root| candidate.starts_with(root))
    }

    fn is_within_readonly_roots(&self, candidate: &Path) -> bool {
        self.readonly_download_roots
            .iter()
            .any(|root| candidate.starts_with(root))
    }

    fn validate_no_nul(raw: &str) -> Result<(), BlobErrorPayload> {
        if raw.is_empty() || raw.contains('\0') {
            return Err(BlobErrorPayload {
                code: "INVALID_PATH".into(),
                message: "path is empty or contains NUL".into(),
                retryable: false,
            });
        }
        Ok(())
    }

    pub fn resolve_download(&self, raw_path: &str) -> Result<PathBuf, BlobErrorPayload> {
        Self::validate_no_nul(raw_path)?;
        let path = Path::new(raw_path);
        // Reject explicit parent traversal components immediately.
        if path.components().any(|c| matches!(c, Component::ParentDir)) {
            return Err(BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: "path traversal is forbidden".into(),
                retryable: false,
            });
        }
        let is_abs = path.is_absolute();
        if is_abs {
            if self.allowed_roots.is_empty() && self.readonly_download_roots.is_empty() {
                return Err(BlobErrorPayload {
                    code: "PERMISSION_DENIED".into(),
                    message: "no allowed_roots configured".into(),
                    retryable: false,
                });
            }
        } else if self.allowed_roots.is_empty() {
            return Err(BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: "no allowed_roots configured".into(),
                retryable: false,
            });
        }
        let candidate = if is_abs {
            path.to_path_buf()
        } else {
            self.allowed_roots[0].join(path)
        };
        let canon = fs::canonicalize(&candidate).map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                BlobErrorPayload {
                    code: "NOT_FOUND".into(),
                    message: format!("file not found: {raw_path}"),
                    retryable: false,
                }
            } else {
                BlobErrorPayload {
                    code: "PERMISSION_DENIED".into(),
                    message: format!("cannot resolve path: {e}"),
                    retryable: false,
                }
            }
        })?;
        let allowed = if is_abs {
            self.is_within_roots(&canon) || self.is_within_readonly_roots(&canon)
        } else {
            self.is_within_roots(&canon)
        };
        if !allowed {
            return Err(BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: "requested path resolves outside allowed_roots".into(),
                retryable: false,
            });
        }
        check_not_sensitive(&canon)?;
        Ok(canon)
    }

    pub fn resolve_upload(&self, raw_path: &str) -> Result<PathBuf, BlobErrorPayload> {
        Self::validate_no_nul(raw_path)?;
        if self.allowed_roots.is_empty() {
            return Err(BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: "no allowed_roots configured".into(),
                retryable: false,
            });
        }
        let path = Path::new(raw_path);
        if path.components().any(|c| matches!(c, Component::ParentDir)) {
            return Err(BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: "path traversal is forbidden".into(),
                retryable: false,
            });
        }
        let candidate = if path.is_absolute() {
            path.to_path_buf()
        } else {
            self.allowed_roots[0].join(path)
        };
        let file_name = candidate
            .file_name()
            .and_then(|s| s.to_str())
            .ok_or_else(|| BlobErrorPayload {
                code: "INVALID_PATH".into(),
                message: "upload path missing valid filename".into(),
                retryable: false,
            })?;
        if file_name.is_empty()
            || file_name == "."
            || file_name == ".."
            || file_name.contains('/')
            || file_name.contains('\\')
            || file_name.contains('\0')
        {
            return Err(BlobErrorPayload {
                code: "INVALID_PATH".into(),
                message: "upload filename is invalid".into(),
                retryable: false,
            });
        }
        let parent = candidate.parent().ok_or_else(|| BlobErrorPayload {
            code: "INVALID_PATH".into(),
            message: "upload path missing parent directory".into(),
            retryable: false,
        })?;
        let canon_parent = fs::canonicalize(parent).map_err(|e| BlobErrorPayload {
            code: "PERMISSION_DENIED".into(),
            message: format!("cannot resolve parent directory: {e}"),
            retryable: false,
        })?;
        if !self.is_within_roots(&canon_parent) {
            return Err(BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: "upload destination resolves outside allowed_roots".into(),
                retryable: false,
            });
        }
        let final_path = canon_parent.join(file_name);
        // If target already exists (e.g. symlink), ensure its real target stays inside allowed_roots.
        if fs::symlink_metadata(&final_path).is_ok() {
            let canon_target = fs::canonicalize(&final_path).map_err(|_| BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: "existing upload target cannot be canonicalized".into(),
                retryable: false,
            })?;
            if !self.is_within_roots(&canon_target) {
                return Err(BlobErrorPayload {
                    code: "PERMISSION_DENIED".into(),
                    message: "existing upload target escapes allowed_roots".into(),
                    retryable: false,
                });
            }
            check_not_sensitive(&canon_target)?;
            return Ok(canon_target);
        }
        check_not_sensitive(&final_path)?;
        Ok(final_path)
    }
}

pub async fn handle_blob_request(
    guard: &BlobGuard,
    session: MuxSession,
    channel_id: u32,
    req: BlobOpenPayload,
    inbound: mpsc::Receiver<BlobEvent>,
) {
    handle_blob_request_with_audit(guard, None, None, None, session, channel_id, req, inbound).await;
}

#[allow(clippy::too_many_arguments)]
pub async fn handle_blob_request_with_audit(
    guard: &BlobGuard,
    audit: Option<&AuditLedger>,
    route: Option<&str>,
    remote_addr: Option<&str>,
    session: MuxSession,
    channel_id: u32,
    req: BlobOpenPayload,
    inbound: mpsc::Receiver<BlobEvent>,
) {
    match req.op {
        BlobOp::Download => {
            handle_download(guard, audit, route, remote_addr, session, channel_id, req).await
        }
        BlobOp::Upload => {
            handle_upload(
                guard,
                audit,
                route,
                remote_addr,
                session,
                channel_id,
                req,
                inbound,
            )
            .await
        }
    }
}

async fn open_download_file_with<F, Fut>(
    path: &Path,
    timeout: Duration,
    open_fn: F,
) -> Result<tokio::fs::File, (BlobErrorPayload, Option<String>)>
where
    F: FnOnce(PathBuf) -> Fut,
    Fut: Future<Output = std::io::Result<tokio::fs::File>>,
{
    match tokio::time::timeout(timeout, open_fn(path.to_path_buf())).await {
        Ok(Ok(file)) => Ok(file),
        Ok(Err(e)) if e.kind() == std::io::ErrorKind::PermissionDenied => Err((
            BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: format!("电脑端无权限读取文件：{e}"),
                retryable: false,
            },
            Some(format!("download:{} permission denied: {e}", path.display())),
        )),
        Ok(Err(e)) => Err((
            BlobErrorPayload {
                code: "IO_ERROR".into(),
                message: format!("failed to open file: {e}"),
                retryable: false,
            },
            None,
        )),
        Err(_) => Err((
            BlobErrorPayload {
                code: "PERMISSION_DENIED".into(),
                message: "电脑端打开文件超时（可能被系统权限弹窗拦截，请在电脑桌面点击“允许”或开启完全磁盘访问权限）".into(),
                retryable: false,
            },
            Some(format!(
                "download:{} open timeout (possible OS permission prompt)",
                path.display()
            )),
        )),
    }
}

async fn handle_download(
    guard: &BlobGuard,
    audit: Option<&AuditLedger>,
    route: Option<&str>,
    remote_addr: Option<&str>,
    session: MuxSession,
    channel_id: u32,
    req: BlobOpenPayload,
) {
    let client_id = session.meta().client_device_id.clone();
    let path = match guard.resolve_download(&req.path) {
        Ok(p) => p,
        Err(err) => {
            if err.code == "SENSITIVE_PATH_DENIED"
                && let Some(ledger) = audit
            {
                ledger.record(
                    "blob.denied_sensitive",
                    Some(&client_id),
                    None,
                    route,
                    remote_addr,
                    Some(&format!("download:{}", req.path)),
                );
            }
            let _ = session.send_blob_error(channel_id, err).await;
            return;
        }
    };

    let mut file = match open_download_file_with(&path, BLOB_FILE_OPEN_TIMEOUT, |p| async move {
        tokio::fs::File::open(p).await
    })
    .await
    {
        Ok(f) => f,
        Err((err, audit_detail)) => {
            if err.code == "PERMISSION_DENIED"
                && let Some(ledger) = audit
            {
                ledger.record(
                    "blob.denied",
                    Some(&client_id),
                    None,
                    route,
                    remote_addr,
                    audit_detail.as_deref(),
                );
            }
            let _ = session.send_blob_error(channel_id, err).await;
            return;
        }
    };

    let metadata = match file.metadata().await {
        Ok(m) => m,
        Err(e) => {
            let _ = session
                .send_blob_error(
                    channel_id,
                    BlobErrorPayload {
                        code: "IO_ERROR".into(),
                        message: format!("failed to stat file: {e}"),
                        retryable: false,
                    },
                )
                .await;
            return;
        }
    };

    if !metadata.is_file() {
        let _ = session
            .send_blob_error(
                channel_id,
                BlobErrorPayload {
                    code: "NOT_A_FILE".into(),
                    message: "requested path is not a regular file".into(),
                    retryable: false,
                },
            )
            .await;
        return;
    }

    let size = metadata.len();
    if req.offset > size {
        let _ = session
            .send_blob_error(
                channel_id,
                BlobErrorPayload {
                    code: "OFFSET_OUT_OF_RANGE".into(),
                    message: format!("offset {} exceeds file size {size}", req.offset),
                    retryable: false,
                },
            )
            .await;
        return;
    }

    let mtime_ms = metadata
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0);

    if req.offset > 0
        && let Err(e) = file.seek(SeekFrom::Start(req.offset)).await
    {
        let _ = session
            .send_blob_error(
                channel_id,
                BlobErrorPayload {
                    code: "IO_ERROR".into(),
                    message: format!("failed to seek file: {e}"),
                    retryable: false,
                },
            )
            .await;
        return;
    }

    if session
        .send_blob_meta(
            channel_id,
            BlobMetaPayload {
                size,
                offset: req.offset,
                mtime_ms,
            },
        )
        .await
        .is_err()
    {
        return;
    }

    let mut reader = tokio::io::BufReader::with_capacity(256 * 1024, file);
    let mut remaining = match req.max_bytes {
        Some(limit) => limit.min(size - req.offset),
        None => size - req.offset,
    };
    let mut cursor = req.offset;
    let mut total_sent = 0u64;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; DEFAULT_BLOB_CHUNK_BYTES];

    while remaining > 0 {
        let want = (remaining as usize).min(buf.len());
        let n = match reader.read(&mut buf[..want]).await {
            Ok(0) => break,
            Ok(n) => n,
            Err(e) => {
                let _ = session
                    .send_blob_error(
                        channel_id,
                        BlobErrorPayload {
                            code: "IO_ERROR".into(),
                            message: format!("failed to read file: {e}"),
                            retryable: true,
                        },
                    )
                    .await;
                return;
            }
        };
        hasher.update(&buf[..n]);
        if session
            .send_blob_chunk(channel_id, cursor, &buf[..n])
            .await
            .is_err()
        {
            return;
        }
        cursor += n as u64;
        total_sent += n as u64;
        remaining -= n as u64;
    }

    let _ = session
        .send_blob_done(
            channel_id,
            BlobDonePayload {
                total_bytes: total_sent,
                sha256: hex_encode(&hasher.finalize()),
            },
        )
        .await;
    if let Some(ledger) = audit {
        ledger.record(
            "blob.download",
            Some(&client_id),
            None,
            route,
            remote_addr,
            Some(&format!("{} ({total_sent}B)", req.path)),
        );
    }
}

#[allow(clippy::too_many_arguments)]
async fn handle_upload(
    guard: &BlobGuard,
    audit: Option<&AuditLedger>,
    route: Option<&str>,
    remote_addr: Option<&str>,
    session: MuxSession,
    channel_id: u32,
    req: BlobOpenPayload,
    mut inbound: mpsc::Receiver<BlobEvent>,
) {
    let client_id = session.meta().client_device_id.clone();
    let target_path = match guard.resolve_upload(&req.path) {
        Ok(p) => p,
        Err(err) => {
            if err.code == "SENSITIVE_PATH_DENIED"
                && let Some(ledger) = audit
            {
                ledger.record(
                    "blob.denied_sensitive",
                    Some(&client_id),
                    None,
                    route,
                    remote_addr,
                    Some(&format!("upload:{}", req.path)),
                );
            }
            let _ = session.send_blob_error(channel_id, err).await;
            return;
        }
    };

    // For fresh uploads (offset == 0), write to a sibling 0600 temp file and atomically rename
    // only after sync_all() and SHA-256 verification succeed.
    let (write_path, mut temp_guard) = if req.offset == 0 {
        let Some(parent) = target_path.parent() else {
            let _ = session
                .send_blob_error(
                    channel_id,
                    BlobErrorPayload {
                        code: "INVALID_PATH".into(),
                        message: "upload target missing parent directory".into(),
                        retryable: false,
                    },
                )
                .await;
            return;
        };
        let temp_path = parent.join(format!(".mlnk.upload.{}.part", Uuid::new_v4().simple()));
        (temp_path.clone(), Some(TempUploadGuard::new(temp_path)))
    } else {
        (target_path.clone(), None)
    };

    let mut open_opts = OpenOptions::new();
    open_opts.write(true);
    if req.offset == 0 {
        open_opts.create_new(true);
        #[cfg(unix)]
        {
            open_opts.mode(0o600);
        }
    } else {
        open_opts.create(true);
    }

    let mut file = match open_opts.open(&write_path).await {
        Ok(f) => f,
        Err(e) => {
            let _ = session
                .send_blob_error(
                    channel_id,
                    BlobErrorPayload {
                        code: "IO_ERROR".into(),
                        message: format!("failed to open upload target: {e}"),
                        retryable: false,
                    },
                )
                .await;
            return;
        }
    };
    #[cfg(unix)]
    if req.offset == 0 {
        use std::os::unix::fs::PermissionsExt;
        if let Err(e) = file.set_permissions(fs::Permissions::from_mode(0o600)).await {
            let _ = session
                .send_blob_error(
                    channel_id,
                    BlobErrorPayload {
                        code: "IO_ERROR".into(),
                        message: format!("failed to set temp file permissions: {e}"),
                        retryable: false,
                    },
                )
                .await;
            return;
        }
    }
    if req.offset > 0
        && let Err(e) = file.seek(SeekFrom::Start(req.offset)).await
    {
        let _ = session
            .send_blob_error(
                channel_id,
                BlobErrorPayload {
                    code: "IO_ERROR".into(),
                    message: format!("failed to seek upload target: {e}"),
                    retryable: false,
                },
            )
            .await;
        return;
    }

    let mut writer = tokio::io::BufWriter::with_capacity(256 * 1024, file);
    let mut hasher = Sha256::new();
    let mut total_written = 0u64;
    let mut unacked_credits = 0u32;
    while let Some(ev) = inbound.recv().await {
        match ev {
            BlobEvent::Chunk { offset, data } => {
                let Some(expected_offset) = req.offset.checked_add(total_written) else {
                    let _ = session
                        .send_blob_error(
                            channel_id,
                            BlobErrorPayload {
                                code: "OFFSET_OVERFLOW".into(),
                                message: "upload offset overflow".into(),
                                retryable: false,
                            },
                        )
                        .await;
                    return;
                };
                if offset != expected_offset {
                    let _ = session
                        .send_blob_error(
                            channel_id,
                            BlobErrorPayload {
                                code: "OFFSET_MISMATCH".into(),
                                message: format!(
                                    "expected upload offset {expected_offset}, got {offset}"
                                ),
                                retryable: true,
                            },
                        )
                        .await;
                    return;
                }
                if let Err(e) = writer.write_all(&data).await {
                    let _ = session
                        .send_blob_error(
                            channel_id,
                            BlobErrorPayload {
                                code: "IO_ERROR".into(),
                                message: format!("failed to write upload chunk: {e}"),
                                retryable: true,
                            },
                        )
                        .await;
                    return;
                }
                hasher.update(&data);
                let Some(next_total) = total_written.checked_add(data.len() as u64) else {
                    let _ = session
                        .send_blob_error(
                            channel_id,
                            BlobErrorPayload {
                                code: "OFFSET_OVERFLOW".into(),
                                message: "upload total byte count overflow".into(),
                                retryable: false,
                            },
                        )
                        .await;
                    return;
                };
                total_written = next_total;
                unacked_credits = unacked_credits.saturating_add(1);
                if unacked_credits >= BLOB_CREDIT_REFILL_THRESHOLD {
                    let grant = unacked_credits;
                    unacked_credits = 0;
                    let _ = session.send_blob_credit(channel_id, grant).await;
                }
            }
            BlobEvent::Done(done) => {
                if let Err(e) = writer.flush().await {
                    let _ = session
                        .send_blob_error(
                            channel_id,
                            BlobErrorPayload {
                                code: "IO_ERROR".into(),
                                message: format!("failed to flush upload file: {e}"),
                                retryable: true,
                            },
                        )
                        .await;
                    return;
                }
                if let Err(e) = writer.get_ref().sync_all().await {
                    let _ = session
                        .send_blob_error(
                            channel_id,
                            BlobErrorPayload {
                                code: "IO_ERROR".into(),
                                message: format!("failed to sync upload file: {e}"),
                                retryable: true,
                            },
                        )
                        .await;
                    return;
                }
                let actual_sha = hex_encode(&hasher.finalize());
                if done.total_bytes != total_written || done.sha256 != actual_sha {
                    let _ = session
                        .send_blob_error(
                            channel_id,
                            BlobErrorPayload {
                                code: "CHECKSUM_MISMATCH".into(),
                                message: format!(
                                    "upload checksum mismatch: expected={} actual={actual_sha}",
                                    done.sha256
                                ),
                                retryable: true,
                            },
                        )
                        .await;
                    return;
                }
                drop(writer);
                if let Some(mut g) = temp_guard.take() {
                    if let Err(e) = tokio::fs::rename(&write_path, &target_path).await {
                        // Guard stays armed on error and deletes the temp file.
                        let _ = session
                            .send_blob_error(
                                channel_id,
                                BlobErrorPayload {
                                    code: "IO_ERROR".into(),
                                    message: format!("failed to finalize upload rename: {e}"),
                                    retryable: true,
                                },
                            )
                            .await;
                        return;
                    }
                    g.disarm();
                }
                let _ = session
                    .send_blob_done(
                        channel_id,
                        BlobDonePayload {
                            total_bytes: total_written,
                            sha256: actual_sha,
                        },
                    )
                    .await;
                if let Some(ledger) = audit {
                    ledger.record(
                        "blob.upload",
                        Some(&client_id),
                        None,
                        route,
                        remote_addr,
                        Some(&format!("{} ({total_written}B)", req.path)),
                    );
                }
                return;
            }
            BlobEvent::Error(_) => return,
            BlobEvent::Meta(_) => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blob_guard_blocks_traversal_and_escaping_symlinks() {
        let root = tempfile::tempdir().unwrap();
        let outside = tempfile::tempdir().unwrap();
        let secret = outside.path().join("secret.txt");
        fs::write(&secret, b"top-secret").unwrap();

        let allowed_file = root.path().join("ok.bin");
        fs::write(&allowed_file, b"hello").unwrap();

        let guard = BlobGuard::new(&[root.path().to_path_buf()]);
        assert!(guard.resolve_download("ok.bin").is_ok());
        assert!(guard.resolve_download(&allowed_file.to_string_lossy()).is_ok());

        let err = guard.resolve_download("../../etc/passwd").unwrap_err();
        assert_eq!(err.code, "PERMISSION_DENIED");

        let err = guard.resolve_download(&secret.to_string_lossy()).unwrap_err();
        assert_eq!(err.code, "PERMISSION_DENIED");

        #[cfg(unix)]
        {
            let link_path = root.path().join("escape_link");
            std::os::unix::fs::symlink(&secret, &link_path).unwrap();
            let err = guard.resolve_download("escape_link").unwrap_err();
            assert_eq!(err.code, "PERMISSION_DENIED");
        }
    }

    #[test]
    fn iron_curtain_blocks_sensitive_paths_and_symlink_escapes() {
        let root = tempfile::tempdir().unwrap();
        let ssh_dir = root.path().join(".ssh");
        fs::create_dir_all(&ssh_dir).unwrap();
        let ssh_key = ssh_dir.join("id_ed25519");
        fs::write(&ssh_key, b"FAKE_KEY").unwrap();

        let mlnk_dir = root.path().join(".dsh").join("muscle-link");
        fs::create_dir_all(&mlnk_dir).unwrap();
        let host_id_file = mlnk_dir.join("host-identity.json");
        fs::write(&host_id_file, b"{}").unwrap();

        let chrome_dir = root.path().join("Google").join("Chrome").join("Default");
        fs::create_dir_all(&chrome_dir).unwrap();
        fs::write(chrome_dir.join("Cookies"), b"cookie").unwrap();

        let normal_video = root.path().join("Movies").join("demo.mp4");
        fs::create_dir_all(normal_video.parent().unwrap()).unwrap();
        fs::write(&normal_video, b"mp4data").unwrap();

        let guard = BlobGuard::new(&[root.path().to_path_buf()]);

        // Normal media file succeeds!
        assert!(guard.resolve_download("Movies/demo.mp4").is_ok());
        assert!(guard.resolve_upload("Movies/new.mp4").is_ok());

        // Sensitive dirs & files denied (both download and upload).
        assert_eq!(
            guard.resolve_download(".ssh/id_ed25519").unwrap_err().code,
            "SENSITIVE_PATH_DENIED"
        );
        assert_eq!(
            guard.resolve_download(".dsh/muscle-link/host-identity.json").unwrap_err().code,
            "SENSITIVE_PATH_DENIED"
        );
        assert_eq!(
            guard.resolve_download("Google/Chrome/Default/Cookies").unwrap_err().code,
            "SENSITIVE_PATH_DENIED"
        );
        assert_eq!(
            guard.resolve_upload(".dsh/muscle-link/trusted_peers.json").unwrap_err().code,
            "SENSITIVE_PATH_DENIED"
        );
        assert_eq!(
            guard.resolve_upload("audit.jsonl").unwrap_err().code,
            "SENSITIVE_PATH_DENIED"
        );
        assert_eq!(
            guard.resolve_upload("Movies/lockdown.json").unwrap_err().code,
            "SENSITIVE_PATH_DENIED"
        );

        // Symlink inside allowed root pointing to sensitive file inside allowed root is STILL blocked!
        #[cfg(unix)]
        {
            let link_ssh = root.path().join("Movies").join("innocent.txt");
            std::os::unix::fs::symlink(&ssh_key, &link_ssh).unwrap();
            assert_eq!(
                guard.resolve_download("Movies/innocent.txt").unwrap_err().code,
                "SENSITIVE_PATH_DENIED"
            );
            let link_id = root.path().join("Movies").join("data.json");
            std::os::unix::fs::symlink(&host_id_file, &link_id).unwrap();
            assert_eq!(
                guard.resolve_download("Movies/data.json").unwrap_err().code,
                "SENSITIVE_PATH_DENIED"
            );
            assert_eq!(
                guard.resolve_upload("Movies/data.json").unwrap_err().code,
                "SENSITIVE_PATH_DENIED"
            );
        }
    }

    #[test]
    fn readonly_temp_roots_allow_download_only_and_keep_iron_curtain() {
        let allowed = tempfile::tempdir().unwrap();
        let ro_temp = tempfile::tempdir().unwrap();
        let outside = tempfile::tempdir().unwrap();

        let temp_img = ro_temp.path().join("preview.png");
        fs::write(&temp_img, b"png").unwrap();

        let outside_secret = outside.path().join("secret.txt");
        fs::write(&outside_secret, b"secret").unwrap();

        let sensitive_ssh_dir = ro_temp.path().join(".ssh");
        fs::create_dir_all(&sensitive_ssh_dir).unwrap();
        let sensitive_key = sensitive_ssh_dir.join("id_ed25519");
        fs::write(&sensitive_key, b"FAKE_KEY").unwrap();

        let sensitive_file = ro_temp.path().join("host-identity.json");
        fs::write(&sensitive_file, b"{}").unwrap();

        let guard = BlobGuard::with_readonly_roots(
            &[allowed.path().to_path_buf()],
            &[ro_temp.path().to_path_buf()],
        );

        // Absolute download inside read-only temp root succeeds.
        assert!(guard.resolve_download(&temp_img.to_string_lossy()).is_ok());

        // Relative path must NOT resolve against read-only temp root.
        assert_eq!(
            guard.resolve_download("preview.png").unwrap_err().code,
            "NOT_FOUND"
        );

        // Upload into read-only temp root is strictly denied.
        assert_eq!(
            guard
                .resolve_upload(&ro_temp.path().join("out.png").to_string_lossy())
                .unwrap_err()
                .code,
            "PERMISSION_DENIED"
        );

        // Sensitive directories and filenames inside read-only temp root stay blocked.
        assert_eq!(
            guard
                .resolve_download(&sensitive_key.to_string_lossy())
                .unwrap_err()
                .code,
            "SENSITIVE_PATH_DENIED"
        );
        assert_eq!(
            guard
                .resolve_download(&sensitive_file.to_string_lossy())
                .unwrap_err()
                .code,
            "SENSITIVE_PATH_DENIED"
        );

        // Symlink escaping read-only temp root stays blocked.
        #[cfg(unix)]
        {
            let link_path = ro_temp.path().join("escape_link.png");
            std::os::unix::fs::symlink(&outside_secret, &link_path).unwrap();
            assert_eq!(
                guard
                    .resolve_download(&link_path.to_string_lossy())
                    .unwrap_err()
                    .code,
                "PERMISSION_DENIED"
            );
        }

        // Default readonly roots contain existing canonical directories without duplicates.
        let defaults = default_readonly_temp_roots();
        assert!(!defaults.is_empty());
        for (i, d) in defaults.iter().enumerate() {
            assert!(d.is_dir());
            assert!(defaults[..i].iter().all(|prev| prev != d));
        }

        // Absolute download still works when allowed_roots is empty but readonly root is configured.
        let ro_only_guard = BlobGuard::with_readonly_roots(&[], &[ro_temp.path().to_path_buf()]);
        assert!(
            ro_only_guard
                .resolve_download(&temp_img.to_string_lossy())
                .is_ok()
        );
        assert_eq!(
            ro_only_guard.resolve_download("preview.png").unwrap_err().code,
            "PERMISSION_DENIED"
        );
    }

    #[test]
    fn timemachine_dirs_are_blocked_and_macos_volumes_readonly_blocks_root_escape() {
        let root = tempfile::tempdir().unwrap();
        let fake_volumes = tempfile::tempdir().unwrap();

        let nas_poster = fake_volumes.path().join("家庭影音").join("poster.jpg");
        fs::create_dir_all(nas_poster.parent().unwrap()).unwrap();
        fs::write(&nas_poster, b"jpg").unwrap();

        let tm_dot = fake_volumes.path().join(".timemachine").join("backup.img");
        fs::create_dir_all(tm_dot.parent().unwrap()).unwrap();
        fs::write(&tm_dot, b"tm").unwrap();

        let tm_snap = fake_volumes
            .path()
            .join("com.apple.TimeMachine.localsnapshots")
            .join("snap.img");
        fs::create_dir_all(tm_snap.parent().unwrap()).unwrap();
        fs::write(&tm_snap, b"snap").unwrap();

        let tm_db = fake_volumes
            .path()
            .join("MyBackup")
            .join("Backups.backupdb")
            .join("data.png");
        fs::create_dir_all(tm_db.parent().unwrap()).unwrap();
        fs::write(&tm_db, b"db").unwrap();

        let guard = BlobGuard::with_readonly_roots(
            &[root.path().to_path_buf()],
            &[fake_volumes.path().to_path_buf()],
        );

        // Regular NAS volume media is readable, never writable.
        assert!(guard.resolve_download(&nas_poster.to_string_lossy()).is_ok());
        assert_eq!(
            guard
                .resolve_upload(&fake_volumes.path().join("家庭影音").join("up.jpg").to_string_lossy())
                .unwrap_err()
                .code,
            "PERMISSION_DENIED"
        );

        // All Time Machine paths are blocked by the iron curtain.
        for tm_path in [&tm_dot, &tm_snap, &tm_db] {
            assert_eq!(
                guard
                    .resolve_download(&tm_path.to_string_lossy())
                    .unwrap_err()
                    .code,
                "SENSITIVE_PATH_DENIED"
            );
        }

        // Symlink mimicking `/Volumes/Macintosh HD -> /` must NOT grant access outside `/Volumes`.
        #[cfg(unix)]
        {
            let root_link = fake_volumes.path().join("Macintosh HD");
            std::os::unix::fs::symlink("/", &root_link).unwrap();
            let escaped = root_link.join("etc").join("hosts");
            assert_eq!(
                guard
                    .resolve_download(&escaped.to_string_lossy())
                    .unwrap_err()
                    .code,
                "PERMISSION_DENIED"
            );
        }

        #[cfg(target_os = "macos")]
        {
            let defaults = default_readonly_download_roots();
            let canon_volumes = fs::canonicalize("/Volumes").unwrap();
            assert!(defaults.contains(&canon_volumes));
        }
    }

    #[tokio::test]
    async fn open_download_file_maps_timeout_and_permission_denied() {
        let p = Path::new("/tmp/test-file.bin");

        let (timeout_err, timeout_audit) = open_download_file_with(p, Duration::from_millis(40), |_| async {
            tokio::time::sleep(Duration::from_secs(5)).await;
            Err(std::io::Error::other("unreachable"))
        })
        .await
        .unwrap_err();
        assert_eq!(timeout_err.code, "PERMISSION_DENIED");
        assert!(!timeout_err.retryable);
        assert!(timeout_err.message.contains("超时"));
        assert!(
            timeout_audit
                .as_deref()
                .unwrap_or("")
                .contains("open timeout (possible OS permission prompt)")
        );

        let (perm_err, perm_audit) = open_download_file_with(p, Duration::from_secs(1), |_| async {
            Err(std::io::Error::new(
                std::io::ErrorKind::PermissionDenied,
                "operation not permitted",
            ))
        })
        .await
        .unwrap_err();
        assert_eq!(perm_err.code, "PERMISSION_DENIED");
        assert!(!perm_err.retryable);
        assert!(perm_err.message.contains("无权限"));
        assert!(perm_audit.as_deref().unwrap_or("").contains("permission denied"));

        let (io_err, io_audit) = open_download_file_with(p, Duration::from_secs(1), |_| async {
            Err(std::io::Error::other("disk offline"))
        })
        .await
        .unwrap_err();
        assert_eq!(io_err.code, "IO_ERROR");
        assert!(io_audit.is_none());
    }
}
