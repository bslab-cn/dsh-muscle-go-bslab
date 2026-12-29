use std::collections::VecDeque;
use std::fs::{self, File, OpenOptions};
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};

pub const AUDIT_RING_CAPACITY: usize = 100;
pub const AUDIT_MAX_FILE_BYTES: u64 = 5 * 1024 * 1024; // 5 MiB

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AuditEntry {
    pub ts_ms: u64,
    pub event: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub client_device_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub client_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub route: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub remote_addr: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub detail: Option<String>,
}

struct LedgerState {
    ring: VecDeque<AuditEntry>,
}

/// Thread-safe append-only local security audit ledger stored in `<data_dir>/audit.jsonl`
/// (`0600` on Unix), rotating to `audit.jsonl.1` when size exceeds 5 MiB and retaining
/// the most recent 100 entries in memory.
pub struct AuditLedger {
    path: PathBuf,
    rotated_path: PathBuf,
    state: Mutex<LedgerState>,
}

impl AuditLedger {
    pub fn open(data_dir: &Path) -> Self {
        let _ = fs::create_dir_all(data_dir);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(data_dir, fs::Permissions::from_mode(0o700));
        }
        let path = data_dir.join("audit.jsonl");
        let rotated_path = data_dir.join("audit.jsonl.1");
        let mut ring = VecDeque::with_capacity(AUDIT_RING_CAPACITY);
        if let Ok(file) = File::open(&path) {
            let reader = BufReader::new(file);
            for line in reader.lines().map_while(Result::ok) {
                let trimmed = line.trim();
                if trimmed.is_empty() {
                    continue;
                }
                if let Ok(entry) = serde_json::from_str::<AuditEntry>(trimmed) {
                    if ring.len() >= AUDIT_RING_CAPACITY {
                        ring.pop_front();
                    }
                    ring.push_back(entry);
                }
            }
        }
        Self {
            path,
            rotated_path,
            state: Mutex::new(LedgerState { ring }),
        }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn record(
        &self,
        event: impl Into<String>,
        client_device_id: Option<&str>,
        client_name: Option<&str>,
        route: Option<&str>,
        remote_addr: Option<&str>,
        detail: Option<&str>,
    ) {
        let entry = AuditEntry {
            ts_ms: now_ms(),
            event: event.into(),
            client_device_id: client_device_id.filter(|s| !s.is_empty()).map(ToString::to_string),
            client_name: client_name.filter(|s| !s.is_empty()).map(ToString::to_string),
            route: route.filter(|s| !s.is_empty()).map(ToString::to_string),
            remote_addr: remote_addr.filter(|s| !s.is_empty()).map(ToString::to_string),
            detail: detail.filter(|s| !s.is_empty()).map(ToString::to_string),
        };
        let line = match serde_json::to_string(&entry) {
            Ok(s) => s,
            Err(_) => return,
        };

        let mut st = self.state.lock().unwrap();
        if st.ring.len() >= AUDIT_RING_CAPACITY {
            st.ring.pop_front();
        }
        st.ring.push_back(entry);

        if let Ok(meta) = fs::metadata(&self.path)
            && meta.len() > AUDIT_MAX_FILE_BYTES
        {
            let _ = fs::rename(&self.path, &self.rotated_path);
        }

        let mut opts = OpenOptions::new();
        opts.create(true).append(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        if let Ok(mut file) = opts.open(&self.path) {
            let _ = writeln!(file, "{line}");
            let _ = file.flush();
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(&self.path, fs::Permissions::from_mode(0o600));
            }
        }
    }

    /// Returns up to `limit` most recent audit entries (newest first).
    pub fn recent(&self, limit: usize) -> Vec<AuditEntry> {
        let cap = limit.clamp(1, AUDIT_RING_CAPACITY);
        let st = self.state.lock().unwrap();
        st.ring.iter().rev().take(cap).cloned().collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn audit_ledger_persists_caps_ring_and_rotates() {
        let dir = tempfile::tempdir().unwrap();
        let ledger = AuditLedger::open(dir.path());
        for i in 0..120 {
            ledger.record(
                "handshake.ok",
                Some(&format!("phone-{i}")),
                Some("Pixel"),
                Some("direct_lan"),
                Some("192.168.1.5:12345"),
                None,
            );
        }
        let recent = ledger.recent(100);
        assert_eq!(recent.len(), 100);
        assert_eq!(recent[0].client_device_id.as_deref(), Some("phone-119"));
        assert_eq!(recent[99].client_device_id.as_deref(), Some("phone-20"));

        // Re-opening loads tail from disk.
        let reloaded = AuditLedger::open(dir.path());
        let r2 = reloaded.recent(5);
        assert_eq!(r2.len(), 5);
        assert_eq!(r2[0].client_device_id.as_deref(), Some("phone-119"));

        // Force rotation when file exceeds 5 MiB.
        let big = vec![b'x'; (AUDIT_MAX_FILE_BYTES + 1024) as usize];
        fs::write(reloaded.path(), &big).unwrap();
        reloaded.record("lockdown.enabled", None, None, None, None, Some("panic"));
        assert!(dir.path().join("audit.jsonl.1").exists());
        assert!(fs::metadata(reloaded.path()).unwrap().len() < 1024);

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(reloaded.path()).unwrap().permissions().mode() & 0o777;
            assert_eq!(mode, 0o600);
        }
    }
}
