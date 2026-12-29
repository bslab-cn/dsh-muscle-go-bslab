use std::collections::{HashMap, VecDeque};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use dsh_link_proto::{MAX_REASSEMBLED_MSG_BYTES, ResumeAckPayload, constant_time_eq};
use rand::RngCore;
use serde_json::{Value, json};

pub const MAX_RESUME_LEASES: usize = 16;
pub const RESUME_LEASE_TTL: Duration = Duration::from_secs(90);
pub const MAX_EVENTS_PER_LEASE: usize = 128;
pub const MAX_BYTES_PER_LEASE: usize = 2 * 1024 * 1024; // 2 MiB
const MAX_RESUME_ACK_BYTES: usize = MAX_REASSEMBLED_MSG_BYTES - 64 * 1024;

struct BufferedEvent {
    seq: u64,
    encoded_len: usize,
    value: Value,
}

struct ResumeLease {
    token: String,
    client_device_id: String,
    remote_static_b64: String,
    bound_session_uid: u64,
    last_active: Instant,
    next_seq: u64,
    /// The highest sequence number strictly prior to the first buffered event
    /// (i.e. `0` before any eviction, or the `seq` of the most recently evicted event).
    oldest_seq: u64,
    events: VecDeque<BufferedEvent>,
    buffered_bytes: usize,
}

pub struct ResumeLeaseStore {
    leases: Mutex<HashMap<String, ResumeLease>>,
}

impl Default for ResumeLeaseStore {
    fn default() -> Self {
        Self::new()
    }
}

impl ResumeLeaseStore {
    pub fn new() -> Self {
        Self {
            leases: Mutex::new(HashMap::new()),
        }
    }

    fn evict_expired_locked(leases: &mut HashMap<String, ResumeLease>, now: Instant) {
        leases.retain(|_, lease| now.saturating_duration_since(lease.last_active) < RESUME_LEASE_TTL);
    }

    /// Allocates and binds a fresh resume lease strictly to `(client_device_id, remote_static_b64)`.
    pub fn allocate_lease(
        &self,
        client_device_id: &str,
        remote_static_b64: &str,
        session_uid: u64,
    ) -> String {
        let mut raw = [0u8; 32];
        rand::rng().fill_bytes(&mut raw);
        let token = format!("rsm_{}", URL_SAFE_NO_PAD.encode(raw));
        let now = Instant::now();

        let mut leases = self.leases.lock().unwrap();
        Self::evict_expired_locked(&mut leases, now);

        while leases.len() >= MAX_RESUME_LEASES {
            if let Some(oldest_key) = leases
                .iter()
                .min_by_key(|(_, l)| l.last_active)
                .map(|(k, _)| k.clone())
            {
                leases.remove(&oldest_key);
            } else {
                break;
            }
        }

        leases.insert(
            token.clone(),
            ResumeLease {
                token: token.clone(),
                client_device_id: client_device_id.to_string(),
                remote_static_b64: remote_static_b64.to_string(),
                bound_session_uid: session_uid,
                last_active: now,
                next_seq: 1,
                oldest_seq: 0,
                events: VecDeque::new(),
                buffered_bytes: 0,
            },
        );
        token
    }

    /// Records an outbound `gateway.stream.frame` event into the active lease bound
    /// to `session_uid`. Returns the monotonically assigned `seq` if a lease exists.
    pub fn record_stream_event(
        &self,
        session_uid: u64,
        stream_id: &str,
        endpoint: &str,
        value: &Value,
    ) -> Option<u64> {
        let now = Instant::now();
        let mut leases = self.leases.lock().unwrap();
        Self::evict_expired_locked(&mut leases, now);

        let lease = leases
            .values_mut()
            .find(|l| l.bound_session_uid == session_uid)?;

        let seq = lease.next_seq;
        lease.next_seq = lease.next_seq.saturating_add(1);
        lease.last_active = now;

        let event_json = json!({
            "seq": seq,
            "streamId": stream_id,
            "endpoint": endpoint,
            "value": value,
        });
        let encoded_len = serde_json::to_vec(&event_json).map(|v| v.len()).unwrap_or(0);
        if encoded_len > MAX_BYTES_PER_LEASE {
            // Single event exceeds ring buffer budget: advance oldest_seq past it so a
            // subsequent resume detects the gap honestly instead of replaying partial history.
            lease.events.clear();
            lease.buffered_bytes = 0;
            lease.oldest_seq = seq;
            return Some(seq);
        }

        while lease.events.len() >= MAX_EVENTS_PER_LEASE
            || lease.buffered_bytes.saturating_add(encoded_len) > MAX_BYTES_PER_LEASE
        {
            if let Some(evicted) = lease.events.pop_front() {
                lease.buffered_bytes = lease.buffered_bytes.saturating_sub(evicted.encoded_len);
                lease.oldest_seq = evicted.seq;
            } else {
                break;
            }
        }

        lease.buffered_bytes = lease.buffered_bytes.saturating_add(encoded_len);
        lease.events.push_back(BufferedEvent {
            seq,
            encoded_len,
            value: event_json,
        });
        Some(seq)
    }

    /// Validates a `ResumeBind` request, re-binds the lease to `new_session_uid` on success,
    /// and returns missed events strictly within `(last_seen_seq, latest_seq]`.
    pub fn rebind(
        &self,
        token: &str,
        client_device_id: &str,
        remote_static_b64: &str,
        last_seen_seq: u64,
        new_session_uid: u64,
    ) -> ResumeAckPayload {
        let now = Instant::now();
        let mut leases = self.leases.lock().unwrap();
        Self::evict_expired_locked(&mut leases, now);

        let deny = |msg: &str| ResumeAckPayload {
            resumed: false,
            server_seq: 0,
            missed_events: Vec::new(),
            session_token: token.to_string(),
            message: Some(msg.to_string()),
        };

        let Some(lease) = leases.get_mut(token) else {
            return deny("resume lease not found or expired");
        };

        if !constant_time_eq(lease.client_device_id.as_bytes(), client_device_id.as_bytes())
            || !constant_time_eq(lease.remote_static_b64.as_bytes(), remote_static_b64.as_bytes())
        {
            return deny("resume lease owner mismatch");
        }

        let latest_seq = lease.next_seq.saturating_sub(1);
        if last_seen_seq < lease.oldest_seq || last_seen_seq > latest_seq {
            return deny("resume sequence outside retained window");
        }

        let mut total_bytes = 0usize;
        let mut missed = Vec::new();
        for ev in &lease.events {
            if ev.seq > last_seen_seq {
                total_bytes = total_bytes.saturating_add(ev.encoded_len + 2);
                if total_bytes > MAX_RESUME_ACK_BYTES {
                    return deny("missed events exceed max frame budget");
                }
                missed.push(ev.value.clone());
            }
        }

        lease.bound_session_uid = new_session_uid;
        lease.last_active = now;

        ResumeAckPayload {
            resumed: true,
            server_seq: latest_seq,
            missed_events: missed,
            session_token: lease.token.clone(),
            message: None,
        }
    }

    pub fn purge_for_device(&self, client_device_id: &str) -> usize {
        let mut leases = self.leases.lock().unwrap();
        let before = leases.len();
        leases.retain(|_, l| l.client_device_id != client_device_id);
        before.saturating_sub(leases.len())
    }

    pub fn purge_all(&self) -> usize {
        let mut leases = self.leases.lock().unwrap();
        let count = leases.len();
        leases.clear();
        count
    }

    pub fn active_count(&self) -> usize {
        let now = Instant::now();
        let mut leases = self.leases.lock().unwrap();
        Self::evict_expired_locked(&mut leases, now);
        leases.len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resume_lease_replays_missed_and_rejects_hijack_and_gap() {
        let store = ResumeLeaseStore::new();
        let tok = store.allocate_lease("phone-1", "pk-1", 10);

        for i in 1..=5u64 {
            let seq = store
                .record_stream_event(10, "st-1", "session/follow", &json!({ "n": i }))
                .unwrap();
            assert_eq!(seq, i);
        }

        // Hijack attempt with wrong device id or wrong static key fails.
        assert!(!store.rebind(&tok, "phone-2", "pk-1", 2, 11).resumed);
        assert!(!store.rebind(&tok, "phone-1", "pk-other", 2, 11).resumed);

        // Valid rebind returns seq 3..=5 and rebinds to session 11.
        let ack = store.rebind(&tok, "phone-1", "pk-1", 2, 11);
        assert!(ack.resumed);
        assert_eq!(ack.server_seq, 5);
        assert_eq!(ack.missed_events.len(), 3);
        assert_eq!(ack.missed_events[0]["seq"], 3);
        assert_eq!(ack.missed_events[2]["value"]["n"], 5);

        // New events on old session_uid 10 are ignored; events on rebound 11 are recorded.
        assert!(
            store
                .record_stream_event(10, "st-1", "session/follow", &json!({ "old": true }))
                .is_none()
        );
        assert_eq!(
            store.record_stream_event(11, "st-1", "session/follow", &json!({ "n": 6 })),
            Some(6)
        );

        // Exceeding MAX_EVENTS_PER_LEASE evicts oldest events and rejects stale last_seen_seq.
        for i in 7..=(MAX_EVENTS_PER_LEASE as u64 + 20) {
            store.record_stream_event(11, "st-1", "session/follow", &json!({ "n": i }));
        }
        assert!(!store.rebind(&tok, "phone-1", "pk-1", 0, 12).resumed);
        let tail_ack = store.rebind(&tok, "phone-1", "pk-1", 145, 12);
        assert!(tail_ack.resumed);
        assert_eq!(tail_ack.server_seq, MAX_EVENTS_PER_LEASE as u64 + 20);

        // Revoking purges lease immediately.
        assert_eq!(store.purge_for_device("phone-1"), 1);
        assert!(!store.rebind(&tok, "phone-1", "pk-1", 145, 13).resumed);
    }
}
