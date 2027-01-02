use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};
use std::sync::atomic::{AtomicU64, Ordering};

use dsh_core::{
    AttentionDigest, CachedHostProfile, DEFAULT_PRIMARY_RELAY, DEFAULT_STANDBY_RELAY, DshError,
    PocketClient, StoredCredentials,
};
use dsh_core::relay::{DISCONNECTED_EVENT, LAGGED_EVENT};
use serde_json::Value;

const MAX_PRE_CANCELLED_IDS: usize = 256;

#[derive(Default)]
struct BlobCancelRegistry {
    active: HashMap<String, tokio::sync::watch::Sender<bool>>,
    pre_cancelled: VecDeque<String>,
}

impl BlobCancelRegistry {
    fn register(&mut self, transfer_id: &str) -> Option<tokio::sync::watch::Receiver<bool>> {
        if let Some(pos) = self.pre_cancelled.iter().position(|id| id == transfer_id) {
            self.pre_cancelled.remove(pos);
            return None;
        }
        let (tx, rx) = tokio::sync::watch::channel(false);
        self.active.insert(transfer_id.to_string(), tx);
        Some(rx)
    }

    fn cancel(&mut self, transfer_id: &str) {
        if let Some(tx) = self.active.get(transfer_id) {
            let _ = tx.send(true);
            return;
        }
        if !self.pre_cancelled.iter().any(|id| id == transfer_id) {
            if self.pre_cancelled.len() >= MAX_PRE_CANCELLED_IDS {
                self.pre_cancelled.pop_front();
            }
            self.pre_cancelled.push_back(transfer_id.to_string());
        }
    }

    fn remove(&mut self, transfer_id: &str) {
        self.active.remove(transfer_id);
    }

    fn cancel_all(&mut self) {
        for (_, tx) in self.active.drain() {
            let _ = tx.send(true);
        }
        self.pre_cancelled.clear();
    }
}

struct BlobCancelGuard {
    registry: Arc<Mutex<BlobCancelRegistry>>,
    transfer_id: String,
}

impl Drop for BlobCancelGuard {
    fn drop(&mut self) {
        if let Ok(mut reg) = self.registry.lock() {
            reg.remove(&self.transfer_id);
        }
    }
}

uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum PocketError {
    #[error("{detail}")]
    Failure { code: String, detail: String },
}

impl From<DshError> for PocketError {
    fn from(err: DshError) -> Self {
        let code = match &err {
            DshError::InvalidServerUrl(_) => "INVALID_SERVER_URL",
            DshError::Network(_) => "NETWORK_ERROR",
            DshError::Api { code, .. } => code.as_str(),
            DshError::Crypto { code, .. } => code.as_str(),
            DshError::Protocol { code, .. } => code.as_str(),
            DshError::HostFingerprintMismatch { .. } => "HOST_FINGERPRINT_MISMATCH",
            DshError::Rpc { code, .. } => code.as_str(),
            DshError::NotAuthenticated(_) => "NOT_AUTHENTICATED",
            DshError::Disconnected(_) => "DISCONNECTED",
            DshError::Timeout(_) => "TIMEOUT",
        };
        Self::Failure {
            code: code.to_string(),
            detail: err.to_string(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RelayPreset {
    pub label: String,
    pub url: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiAttentionDigest {
    pub revision: u64,
    pub pending_approvals: u32,
    pub pending_questions: u32,
    pub running_sessions: u32,
    pub completed_unread: u32,
    pub urgent_kind: Option<String>,
    pub urgency: String,
    pub attention_token: Option<String>,
    pub updated_at: u64,
}

fn map_attention_digest(d: Option<AttentionDigest>) -> Option<FfiAttentionDigest> {
    d.map(|digest| FfiAttentionDigest {
        revision: digest.revision,
        pending_approvals: digest.pending_approvals,
        pending_questions: digest.pending_questions,
        running_sessions: digest.running_sessions,
        completed_unread: digest.completed_unread,
        urgent_kind: digest.urgent_kind,
        urgency: digest.urgency,
        attention_token: digest.attention_token,
        updated_at: digest.updated_at,
    })
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiHostSummary {
    pub device_id: String,
    pub name: String,
    pub platform: String,
    pub online: bool,
    pub harness_version: Option<String>,
    pub fingerprint: Option<String>,
    pub attention_digest: Option<FfiAttentionDigest>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiHostEvent {
    pub event: String,
    pub data_json: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiBlobDownloadSummary {
    pub total_bytes: u64,
    pub sha256: String,
    pub route: String,
    pub mtime_ms: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TransportStats {
    pub route: String,
    pub protocol: String,
    pub deflate_enabled: bool,
    pub rtt_ms: Option<u64>,
    pub tx_wire_bytes: u64,
    pub rx_wire_bytes: u64,
    pub tx_raw_bytes: u64,
    pub rx_raw_bytes: u64,
    pub resume_supported: bool,
    pub quic_punch_supported: bool,
}

#[uniffi::export(callback_interface)]
pub trait FfiBlobProgressListener: Send + Sync {
    fn on_progress(&self, received_bytes: u64, total_bytes: u64);
}

/// Callback implemented in Kotlin to receive real-time streaming chat/approval events.
#[uniffi::export(callback_interface)]
pub trait HostEventListener: Send + Sync {
    fn on_event(&self, event: FfiHostEvent);
    fn on_disconnected(&self, reason: String);
}

#[uniffi::export]
pub fn default_relay_presets() -> Vec<RelayPreset> {
    vec![
        RelayPreset {
            label: "自建主力节点 (杭州轻量)".into(),
            url: DEFAULT_PRIMARY_RELAY.into(),
        },
        RelayPreset {
            label: "自建备用节点 (杭州 ECS)".into(),
            url: DEFAULT_STANDBY_RELAY.into(),
        },
    ]
}

#[derive(uniffi::Object)]
pub struct PocketBridge {
    client: Arc<PocketClient>,
    rt: tokio::runtime::Runtime,
    /// Bumped per connect so a replaced session's listener goes quiet.
    generation: Arc<AtomicU64>,
    blob_cancels: Arc<Mutex<BlobCancelRegistry>>,
}

/// All methods block: call them off the Android main thread, and never from
/// inside a `HostEventListener` callback (it runs on a runtime worker).
#[uniffi::export]
impl PocketBridge {
    #[uniffi::constructor]
    pub fn new(
        server_url: Option<String>,
        device_name: String,
        client_version: String,
    ) -> Result<Arc<Self>, PocketError> {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(4)
            .build()
            .map_err(|e| PocketError::Failure {
                code: "RUNTIME_INIT".into(),
                detail: e.to_string(),
            })?;
        let client = PocketClient::new(server_url.as_deref(), &device_name, &client_version)?;
        Ok(Arc::new(Self {
            client: Arc::new(client),
            rt,
            generation: Arc::new(AtomicU64::new(0)),
            blob_cancels: Arc::new(Mutex::new(BlobCancelRegistry::default())),
        }))
    }

    pub fn server_origin(&self) -> String {
        self.rt.block_on(self.client.server_origin())
    }

    pub fn switch_server(&self, server_url: String) -> Result<String, PocketError> {
        self.rt
            .block_on(self.client.switch_server(&server_url))
            .map_err(Into::into)
    }

    pub fn check_health(&self) -> Result<(), PocketError> {
        self.rt
            .block_on(self.client.check_health())
            .map_err(Into::into)
    }

    /// Logs in with email & password; returns serialized `StoredCredentials` JSON.
    /// The refresh token rotates on use and reusing an old one revokes the device,
    /// so persist `export_credentials_json()` again after every successful call.
    pub fn login_with_password(
        &self,
        email: String,
        password: String,
    ) -> Result<String, PocketError> {
        let creds = self
            .rt
            .block_on(self.client.login_with_password(&email, &password))?;
        serde_json::to_string(&creds).map_err(|e| PocketError::Failure {
            code: "SERIALIZE_ERROR".into(),
            detail: e.to_string(),
        })
    }

    pub fn restore_credentials_json(&self, creds_json: String) -> Result<(), PocketError> {
        let creds: StoredCredentials =
            serde_json::from_str(&creds_json).map_err(|e| PocketError::Failure {
                code: "INVALID_CREDENTIALS_JSON".into(),
                detail: e.to_string(),
            })?;
        self.rt
            .block_on(self.client.restore_credentials(creds))
            .map_err(Into::into)
    }

    pub fn export_credentials_json(&self) -> Option<String> {
        self.rt
            .block_on(self.client.export_credentials())
            .and_then(|c| serde_json::to_string(&c).ok())
    }

    pub fn restore_cached_hosts_json(&self, hosts_json: String) -> Result<(), PocketError> {
        let hosts: Vec<CachedHostProfile> =
            serde_json::from_str(&hosts_json).map_err(|e| PocketError::Failure {
                code: "INVALID_CACHED_HOSTS_JSON".into(),
                detail: e.to_string(),
            })?;
        self.rt.block_on(self.client.restore_cached_hosts(hosts));
        Ok(())
    }

    pub fn export_cached_hosts_json(&self) -> String {
        let hosts = self.rt.block_on(self.client.export_cached_hosts());
        serde_json::to_string(&hosts).unwrap_or_else(|_| "[]".into())
    }

    pub fn list_hosts(&self) -> Result<Vec<FfiHostSummary>, PocketError> {
        let hosts = self.rt.block_on(self.client.list_hosts())?;
        Ok(hosts
            .into_iter()
            .map(|h| FfiHostSummary {
                device_id: h.device_id,
                name: h.name,
                platform: h.platform,
                online: h.online,
                harness_version: h.harness_version,
                fingerprint: h.fingerprint,
                attention_digest: map_attention_digest(h.attention_digest),
            })
            .collect())
    }

    pub fn inspect_host(&self, host_device_id: String) -> Result<FfiHostSummary, PocketError> {
        let h = self.rt.block_on(self.client.inspect_host(&host_device_id))?;
        Ok(FfiHostSummary {
            device_id: h.device_id,
            name: h.name,
            platform: h.platform,
            online: h.online,
            harness_version: h.harness_version,
            fingerprint: h.fingerprint,
            attention_digest: map_attention_digest(h.attention_digest),
        })
    }

    pub fn connect_host(
        &self,
        host_device_id: String,
        expected_fingerprint: Option<String>,
        listener: Box<dyn HostEventListener>,
    ) -> Result<Vec<String>, PocketError> {
        let (caps, mut rx, attempt_id) = self.rt.block_on(
            self.client
                .connect_host_with_events(&host_device_id, expected_fingerprint.as_deref()),
        )?;
        let client = Arc::clone(&self.client);
        let disconnect_gen = self.generation.load(Ordering::SeqCst);
        let current_gen = Arc::clone(&self.generation);
        self.rt.spawn(async move {
            loop {
                let item = rx.recv().await;
                if client.current_connect_attempt() != attempt_id
                    || current_gen.load(Ordering::SeqCst) != disconnect_gen
                {
                    break;
                }
                match item {
                    Ok(ev) if ev.event == DISCONNECTED_EVENT => {
                        let reason = ev.data.get("reason").and_then(Value::as_str).unwrap_or("连接已断开");
                        listener.on_disconnected(reason.to_string());
                        break;
                    }
                    Ok(ev) => {
                        let data_json =
                            serde_json::to_string(&ev.data).unwrap_or_else(|_| "null".into());
                        listener.on_event(FfiHostEvent {
                            event: ev.event,
                            data_json,
                        });
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(skipped)) => {
                        listener.on_event(FfiHostEvent {
                            event: LAGGED_EVENT.to_string(),
                            data_json: serde_json::json!({ "skipped": skipped }).to_string(),
                        });
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Closed) => {
                        if client.current_connect_attempt() == attempt_id
                            && current_gen.load(Ordering::SeqCst) == disconnect_gen
                        {
                            listener.on_disconnected("加密连接已关闭".into());
                        }
                        break;
                    }
                }
            }
        });
        Ok(caps)
    }

    pub fn disconnect(&self) {
        self.generation.fetch_add(1, Ordering::SeqCst);
        if let Ok(mut reg) = self.blob_cancels.lock() {
            reg.cancel_all();
        }
        self.rt.block_on(self.client.disconnect());
    }

    pub fn prompt(&self, session_id: String, text: String) -> Result<String, PocketError> {
        self.rt
            .block_on(self.client.prompt(&session_id, &text))
            .map_err(Into::into)
    }

    pub fn cancel_turn(&self, session_id: String) -> Result<(), PocketError> {
        self.rt
            .block_on(self.client.cancel_turn(&session_id))
            .map_err(Into::into)
    }

    /// Calls any DSH Host RPC endpoint (`session/list`, `session/send`, `models/catalog`, `$events/result`, etc.).
    pub fn call_endpoint_json(
        &self,
        endpoint: String,
        args_json: String,
    ) -> Result<String, PocketError> {
        let args: Value = serde_json::from_str(&args_json).map_err(|e| PocketError::Failure {
            code: "INVALID_ARGS_JSON".into(),
            detail: e.to_string(),
        })?;
        let res = self.rt.block_on(self.client.call_endpoint(&endpoint, args))?;
        serde_json::to_string(&res).map_err(|e| PocketError::Failure {
            code: "SERIALIZE_ERROR".into(),
            detail: e.to_string(),
        })
    }

    /// Calls a top-level encrypted Noise RPC method (`attention.resolveToken`, `attention.list`, `attention.ackUnread`, etc.).
    pub fn call_rpc_json(
        &self,
        method: String,
        params_json: String,
    ) -> Result<String, PocketError> {
        let params: Value =
            serde_json::from_str(&params_json).map_err(|e| PocketError::Failure {
                code: "INVALID_ARGS_JSON".into(),
                detail: e.to_string(),
            })?;
        let res = self.rt.block_on(self.client.call_rpc(&method, params))?;
        serde_json::to_string(&res).map_err(|e| PocketError::Failure {
            code: "SERIALIZE_ERROR".into(),
            detail: e.to_string(),
        })
    }

    pub fn open_stream_with_id_json(
        &self,
        stream_id: String,
        endpoint: String,
        args_json: String,
    ) -> Result<String, PocketError> {
        let args: Value = serde_json::from_str(&args_json).map_err(|e| PocketError::Failure {
            code: "INVALID_ARGS_JSON".into(),
            detail: e.to_string(),
        })?;
        self.rt
            .block_on(self.client.open_stream_with_id(&stream_id, &endpoint, args))
            .map_err(Into::into)
    }

    pub fn open_stream_json(
        &self,
        endpoint: String,
        args_json: String,
    ) -> Result<String, PocketError> {
        let args: Value = serde_json::from_str(&args_json).map_err(|e| PocketError::Failure {
            code: "INVALID_ARGS_JSON".into(),
            detail: e.to_string(),
        })?;
        self.rt
            .block_on(self.client.open_stream(&endpoint, args))
            .map_err(Into::into)
    }

    pub fn close_stream(&self, stream_id: String) -> Result<(), PocketError> {
        self.rt
            .block_on(self.client.close_stream(&stream_id))
            .map_err(Into::into)
    }

    pub fn set_pairing_hint(
        &self,
        host_device_id: Option<String>,
        pairing_token: Option<String>,
        direct_endpoints: Vec<String>,
    ) {
        self.rt.block_on(self.client.set_pairing_hint(
            host_device_id,
            pairing_token,
            direct_endpoints,
        ));
    }

    pub fn active_transport_route(&self) -> String {
        self.client.active_transport_route_sync()
    }

    pub fn get_transport_stats(&self) -> TransportStats {
        let stats = self.rt.block_on(self.client.probe_transport_stats());
        TransportStats {
            route: stats.route,
            protocol: stats.protocol,
            deflate_enabled: stats.deflate_enabled,
            rtt_ms: stats.rtt_ms,
            tx_wire_bytes: stats.tx_wire_bytes,
            rx_wire_bytes: stats.rx_wire_bytes,
            tx_raw_bytes: stats.tx_raw_bytes,
            rx_raw_bytes: stats.rx_raw_bytes,
            resume_supported: stats.resume_supported,
            quic_punch_supported: stats.quic_punch_supported,
        }
    }

    pub fn supports_native_binary_transfer(&self) -> bool {
        self.client.supports_native_binary_transfer_sync()
    }

    pub fn download_blob_to_path_cancellable(
        &self,
        transfer_id: String,
        remote_path: String,
        local_path: String,
        resume_offset: u64,
        listener: Box<dyn FfiBlobProgressListener>,
    ) -> Result<FfiBlobDownloadSummary, PocketError> {
        let rx = {
            let mut reg = self.blob_cancels.lock().map_err(|_| PocketError::Failure {
                code: "LOCK_POISONED".into(),
                detail: "blob cancel registry poisoned".into(),
            })?;
            reg.register(&transfer_id)
        };
        let Some(cancel_rx) = rx else {
            return Err(PocketError::Failure {
                code: "CANCELLED".into(),
                detail: "下载已取消".into(),
            });
        };
        let _guard = BlobCancelGuard {
            registry: Arc::clone(&self.blob_cancels),
            transfer_id,
        };
        let summary = self.rt.block_on(self.client.download_blob_to_path_cancellable(
            &remote_path,
            &local_path,
            resume_offset,
            cancel_rx,
            move |received, total| {
                listener.on_progress(received, total);
            },
        ))?;
        Ok(FfiBlobDownloadSummary {
            total_bytes: summary.total_bytes,
            sha256: summary.sha256,
            route: summary.route,
            mtime_ms: summary.mtime_ms,
        })
    }

    /// Lock-and-signal only (never calls `rt.block_on`), safe to invoke on Android main thread.
    pub fn cancel_blob_download(&self, transfer_id: String) {
        if let Ok(mut reg) = self.blob_cancels.lock() {
            reg.cancel(&transfer_id);
        }
    }

    pub fn download_blob_to_path(
        &self,
        remote_path: String,
        local_path: String,
        resume_offset: u64,
        listener: Box<dyn FfiBlobProgressListener>,
    ) -> Result<FfiBlobDownloadSummary, PocketError> {
        let summary = self.rt.block_on(self.client.download_blob_to_path(
            &remote_path,
            &local_path,
            resume_offset,
            move |received, total| {
                listener.on_progress(received, total);
            },
        ))?;
        Ok(FfiBlobDownloadSummary {
            total_bytes: summary.total_bytes,
            sha256: summary.sha256,
            route: summary.route,
            mtime_ms: summary.mtime_ms,
        })
    }

    pub fn reply_phone_push_json(
        &self,
        push_id: String,
        result_json: String,
    ) -> Result<(), PocketError> {
        let value: Value =
            serde_json::from_str(&result_json).map_err(|e| PocketError::Failure {
                code: "INVALID_RESULT_JSON".into(),
                detail: e.to_string(),
            })?;
        self.rt
            .block_on(self.client.reply_phone_push(&push_id, value))
            .map_err(Into::into)
    }

    pub fn write_stream_input_json(
        &self,
        stream_id: String,
        payload_json: String,
    ) -> Result<(), PocketError> {
        let payload: Value =
            serde_json::from_str(&payload_json).map_err(|e| PocketError::Failure {
                code: "INVALID_PAYLOAD_JSON".into(),
                detail: e.to_string(),
            })?;
        self.rt
            .block_on(self.client.write_stream_input(&stream_id, payload))
            .map_err(Into::into)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blob_cancel_registry_cancels_active_transfer() {
        let mut reg = BlobCancelRegistry::default();
        let rx = reg.register("tx-1").expect("active transfer should register");
        assert!(!*rx.borrow());
        reg.cancel("tx-1");
        assert!(*rx.borrow());
        reg.remove("tx-1");
        assert!(reg.active.is_empty());
    }

    #[test]
    fn blob_cancel_registry_handles_pre_cancel_and_bounds_capacity() {
        let mut reg = BlobCancelRegistry::default();
        reg.cancel("early-1");
        assert!(reg.register("early-1").is_none());
        // Consumed once, subsequent registration with a new ID succeeds.
        assert!(reg.register("early-1").is_some());

        for i in 0..(MAX_PRE_CANCELLED_IDS + 20) {
            reg.cancel(&format!("id-{i}"));
        }
        assert_eq!(reg.pre_cancelled.len(), MAX_PRE_CANCELLED_IDS);
        assert!(reg.register("id-0").is_some());
        assert!(reg.register(&format!("id-{}", MAX_PRE_CANCELLED_IDS + 19)).is_none());
    }

    #[test]
    fn blob_cancel_registry_cancel_all_and_guard_cleanup() {
        let registry = Arc::new(Mutex::new(BlobCancelRegistry::default()));
        let rx1 = registry.lock().unwrap().register("a").unwrap();
        let rx2 = registry.lock().unwrap().register("b").unwrap();
        registry.lock().unwrap().cancel("pre-c");

        registry.lock().unwrap().cancel_all();
        assert!(*rx1.borrow());
        assert!(*rx2.borrow());
        assert!(registry.lock().unwrap().active.is_empty());
        assert!(registry.lock().unwrap().pre_cancelled.is_empty());

        {
            let _rx3 = registry.lock().unwrap().register("guarded").unwrap();
            let _guard = BlobCancelGuard {
                registry: Arc::clone(&registry),
                transfer_id: "guarded".into(),
            };
            assert!(registry.lock().unwrap().active.contains_key("guarded"));
        }
        assert!(!registry.lock().unwrap().active.contains_key("guarded"));
    }
}
