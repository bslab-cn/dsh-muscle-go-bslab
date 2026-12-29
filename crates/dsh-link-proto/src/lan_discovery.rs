use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;

/// Default UDP port for zero-leak LAN host discovery.
pub const LAN_DISCOVERY_PORT: u16 = 9444;
/// Fixed wire size for both discovery probes and replies (48 bytes).
pub const LAN_DISCOVERY_PACKET_LEN: usize = 48;

const PROBE_MAGIC: &[u8; 4] = b"MLKD";
const REPLY_MAGIC: &[u8; 4] = b"MLKR";
const DISCOVERY_VERSION: u8 = 1;
const PROBE_HASH_DOMAIN: &[u8] = b"mlnk-lan-discover-v1:";
const REPLY_MAC_DOMAIN: &[u8] = b"mlnk-lan-reply-v1:";

fn compute_probe_hash(host_device_id: &str, host_identity_key_b64: &str, nonce: &[u8; 8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(PROBE_HASH_DOMAIN);
    hasher.update(host_device_id.as_bytes());
    hasher.update(b":");
    hasher.update(host_identity_key_b64.as_bytes());
    hasher.update(nonce);
    hasher.finalize().into()
}

fn compute_reply_mac(
    host_device_id: &str,
    host_identity_key_b64: &str,
    nonce: &[u8; 8],
    tcp_port: u16,
) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(REPLY_MAC_DOMAIN);
    hasher.update(host_device_id.as_bytes());
    hasher.update(b":");
    hasher.update(host_identity_key_b64.as_bytes());
    hasher.update(nonce);
    hasher.update(tcp_port.to_be_bytes());
    hasher.finalize().into()
}

/// Builds a fixed 48-byte zero-leak LAN discovery probe (`MLKD`).
///
/// Layout:
/// - `0..4`: `b"MLKD"`
/// - `4`: version (`1u8`)
/// - `5..37`: `SHA256("mlnk-lan-discover-v1:" || device_id || ":" || identity_key_b64 || nonce)`
/// - `37..45`: `nonce` (8 random bytes)
/// - `45..48`: reserved (`[0u8; 3]`)
pub fn build_lan_discovery_probe(
    host_device_id: &str,
    host_identity_key_b64: &str,
    nonce: [u8; 8],
) -> [u8; LAN_DISCOVERY_PACKET_LEN] {
    let mut pkt = [0u8; LAN_DISCOVERY_PACKET_LEN];
    pkt[0..4].copy_from_slice(PROBE_MAGIC);
    pkt[4] = DISCOVERY_VERSION;
    let hash = compute_probe_hash(host_device_id, host_identity_key_b64, &nonce);
    pkt[5..37].copy_from_slice(&hash);
    pkt[37..45].copy_from_slice(&nonce);
    pkt
}

/// Verifies a 48-byte LAN discovery probe against this host's identity in constant time.
/// Returns `Some(nonce)` iff magic, version, reserved bytes, and probe hash all match.
pub fn verify_lan_discovery_probe(
    packet: &[u8],
    my_device_id: &str,
    my_identity_key_b64: &str,
) -> Option<[u8; 8]> {
    if packet.len() != LAN_DISCOVERY_PACKET_LEN {
        return None;
    }
    if &packet[0..4] != PROBE_MAGIC || packet[4] != DISCOVERY_VERSION {
        return None;
    }
    if packet[45..48] != [0u8; 3] {
        return None;
    }
    let mut nonce = [0u8; 8];
    nonce.copy_from_slice(&packet[37..45]);
    let expected = compute_probe_hash(my_device_id, my_identity_key_b64, &nonce);
    if bool::from(expected.ct_eq(&packet[5..37])) {
        Some(nonce)
    } else {
        None
    }
}

/// Builds a fixed 48-byte zero-leak LAN discovery reply (`MLKR`).
///
/// Layout:
/// - `0..4`: `b"MLKR"`
/// - `4`: version (`1u8`)
/// - `5..7`: `tcp_port` (big-endian `u16`)
/// - `7..15`: echoed `nonce` (8 bytes)
/// - `15..47`: `SHA256("mlnk-lan-reply-v1:" || device_id || ":" || identity_key_b64 || nonce || tcp_port_be)`
/// - `47`: reserved (`0u8`)
pub fn build_lan_discovery_reply(
    my_device_id: &str,
    my_identity_key_b64: &str,
    nonce: [u8; 8],
    tcp_port: u16,
) -> [u8; LAN_DISCOVERY_PACKET_LEN] {
    let mut pkt = [0u8; LAN_DISCOVERY_PACKET_LEN];
    pkt[0..4].copy_from_slice(REPLY_MAGIC);
    pkt[4] = DISCOVERY_VERSION;
    pkt[5..7].copy_from_slice(&tcp_port.to_be_bytes());
    pkt[7..15].copy_from_slice(&nonce);
    let mac = compute_reply_mac(my_device_id, my_identity_key_b64, &nonce, tcp_port);
    pkt[15..47].copy_from_slice(&mac);
    pkt
}

/// Verifies a 48-byte LAN discovery reply in constant time.
/// Returns `Some(tcp_port)` iff magic, version, nonce, reserved byte, non-zero port, and MAC all match.
pub fn verify_lan_discovery_reply(
    packet: &[u8],
    expected_host_device_id: &str,
    expected_host_identity_key_b64: &str,
    expected_nonce: [u8; 8],
) -> Option<u16> {
    if packet.len() != LAN_DISCOVERY_PACKET_LEN {
        return None;
    }
    if &packet[0..4] != REPLY_MAGIC || packet[4] != DISCOVERY_VERSION || packet[47] != 0 {
        return None;
    }
    if !bool::from(packet[7..15].ct_eq(&expected_nonce)) {
        return None;
    }
    let tcp_port = u16::from_be_bytes([packet[5], packet[6]]);
    if tcp_port == 0 {
        return None;
    }
    let expected = compute_reply_mac(
        expected_host_device_id,
        expected_host_identity_key_b64,
        &expected_nonce,
        tcp_port,
    );
    if bool::from(expected.ct_eq(&packet[15..47])) {
        Some(tcp_port)
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOST_ID: &str = "host-1234-abcd";
    const HOST_KEY: &str = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    const NONCE: [u8; 8] = [0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88];

    #[test]
    fn valid_probe_and_reply_roundtrip_without_plaintext_leak() {
        let probe = build_lan_discovery_probe(HOST_ID, HOST_KEY, NONCE);
        assert_eq!(probe.len(), 48);
        assert!(!probe.windows(HOST_ID.len()).any(|w| w == HOST_ID.as_bytes()));
        assert!(!probe.windows(HOST_KEY.len()).any(|w| w == HOST_KEY.as_bytes()));
        assert_eq!(verify_lan_discovery_probe(&probe, HOST_ID, HOST_KEY), Some(NONCE));

        let reply = build_lan_discovery_reply(HOST_ID, HOST_KEY, NONCE, 9443);
        assert_eq!(reply.len(), 48);
        assert!(!reply.windows(HOST_ID.len()).any(|w| w == HOST_ID.as_bytes()));
        assert!(!reply.windows(HOST_KEY.len()).any(|w| w == HOST_KEY.as_bytes()));
        assert_eq!(verify_lan_discovery_reply(&reply, HOST_ID, HOST_KEY, NONCE), Some(9443));
    }

    #[test]
    fn wrong_device_id_or_pubkey_rejected() {
        let probe = build_lan_discovery_probe(HOST_ID, HOST_KEY, NONCE);
        assert_eq!(verify_lan_discovery_probe(&probe, "other-host", HOST_KEY), None);
        assert_eq!(
            verify_lan_discovery_probe(&probe, HOST_ID, "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"),
            None
        );

        let reply = build_lan_discovery_reply(HOST_ID, HOST_KEY, NONCE, 9443);
        assert_eq!(verify_lan_discovery_reply(&reply, "other-host", HOST_KEY, NONCE), None);
        assert_eq!(
            verify_lan_discovery_reply(
                &reply,
                HOST_ID,
                "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB",
                NONCE
            ),
            None
        );
        assert_eq!(verify_lan_discovery_reply(&reply, HOST_ID, HOST_KEY, [0u8; 8]), None);
    }

    #[test]
    fn tampered_port_reserved_version_and_garbage_rejected() {
        let mut probe = build_lan_discovery_probe(HOST_ID, HOST_KEY, NONCE);
        probe[45] = 1;
        assert_eq!(verify_lan_discovery_probe(&probe, HOST_ID, HOST_KEY), None);
        probe[45] = 0;
        probe[4] = 2;
        assert_eq!(verify_lan_discovery_probe(&probe, HOST_ID, HOST_KEY), None);
        assert_eq!(verify_lan_discovery_probe(&probe[..47], HOST_ID, HOST_KEY), None);
        assert_eq!(verify_lan_discovery_probe(b"garbage", HOST_ID, HOST_KEY), None);

        let mut reply = build_lan_discovery_reply(HOST_ID, HOST_KEY, NONCE, 9443);
        reply[5..7].copy_from_slice(&9999u16.to_be_bytes());
        assert_eq!(verify_lan_discovery_reply(&reply, HOST_ID, HOST_KEY, NONCE), None);

        let zero_port_reply = build_lan_discovery_reply(HOST_ID, HOST_KEY, NONCE, 0);
        assert_eq!(verify_lan_discovery_reply(&zero_port_reply, HOST_ID, HOST_KEY, NONCE), None);

        let mut bad_reserved = build_lan_discovery_reply(HOST_ID, HOST_KEY, NONCE, 9443);
        bad_reserved[47] = 1;
        assert_eq!(verify_lan_discovery_reply(&bad_reserved, HOST_ID, HOST_KEY, NONCE), None);
        assert_eq!(verify_lan_discovery_reply(&[0xFFu8; 48], HOST_ID, HOST_KEY, NONCE), None);
    }
}
