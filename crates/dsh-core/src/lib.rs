pub mod client;
pub mod crypto;
pub mod error;
pub mod framing;
pub mod lan_discover;
pub mod mlnk_client;
pub mod relay;
pub mod rest;

pub use client::{
    CachedHostProfile, DEFAULT_PRIMARY_RELAY, DEFAULT_STANDBY_RELAY, HostSummary, PocketClient,
    StoredCredentials,
};
pub use crypto::{IdentityKeyPair, format_identity_fingerprint};
pub use error::{DshError, Result};
pub use lan_discover::{discover_lan_host, discover_lan_hosts_batch, is_lan_ip, is_lan_socket_addr};
pub use mlnk_client::{
    BlobFileSummary, MuscleLinkClientSession, PairingHint, SessionTransportStats,
};
pub use relay::HostEvent;
pub use rest::{AttentionDigest, DeviceTokenPair, normalize_server_url};
