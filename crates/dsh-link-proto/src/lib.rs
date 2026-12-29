pub mod crypto;
pub mod error;
pub mod handshake;
pub mod lan_discovery;
pub mod mux;
#[cfg(feature = "quic")]
pub mod quic_punch;
pub mod session;
pub mod types;
pub mod wire;

pub use crypto::{
    IdentityKeyPair, MAX_NOISE_MESSAGE_BYTES, MAX_NOISE_PLAINTEXT_BYTES, NOISE_IK_PROTOCOL,
    NOISE_N_PROTOCOL, NOISE_TAG_BYTES, NoiseIkInitiator, NoiseIkResponder, NoiseTransport,
    compute_device_challenge_proof, constant_time_eq, create_mlnk_prologue, decode_key32,
    format_fingerprint, format_identity_fingerprint, hex_encode, hmac_sha256,
    identity_fingerprint_bytes, open_device_challenge, pbkdf2_hmac_sha256,
    seal_device_challenge, sha256_hex,
};
pub use error::{LinkError, Result};
pub use handshake::{
    DEFAULT_HANDSHAKE_TIMEOUT, HandshakeInitMeta, HandshakeInitSecret, HandshakeOutcome,
    HandshakeRejectBody, HandshakeRespSecret, client_handshake_channels, client_handshake_stream,
    decode_handshake_init, default_local_capabilities, encode_handshake_init,
    negotiate_capabilities, server_handshake_channels, server_handshake_channels_ext,
    server_handshake_stream, server_handshake_stream_ext, server_handshake_stream_stealth,
    server_handshake_stream_with_options,
};
pub use lan_discovery::{
    LAN_DISCOVERY_PACKET_LEN, LAN_DISCOVERY_PORT, build_lan_discovery_probe,
    build_lan_discovery_reply, verify_lan_discovery_probe, verify_lan_discovery_reply,
};
#[cfg(feature = "quic")]
pub use quic_punch::{
    DEFAULT_QUIC_PUNCH_TTL_MS, HostQuicPunchListener, MLNK_QUIC_ALPN, PinnedSha256CertVerifier,
    PreparedQuicClientPunch, QuicBiStream, build_punch_datagram, client_quic_punch_connect,
    discover_local_udp_endpoints, ensure_rustls_provider, generate_ephemeral_quic_cert,
    send_punch_burst,
};
pub use mux::{
    BLOB_CHUNK_PREFIX_LEN, BlobCreditPayload, BlobDonePayload, BlobErrorPayload, BlobMetaPayload,
    BlobOp, BlobOpenPayload, CHUNK_FLAG_DEFLATE, CHUNK_HEADER_LEN, COMPRESS_MIN_BYTES, ChunkHeader,
    DEFAULT_BLOB_CHUNK_BYTES, FrameType, INNER_HEADER_LEN, MAX_INNER_PAYLOAD_LEN,
    MAX_REASSEMBLED_MSG_BYTES, MSG_CHUNK_PAYLOAD_BYTES, MuxFrame, ResumeAckPayload,
    ResumeBindPayload, RpcErrPayload, RpcReqPayload, STREAM_SUBFLAG_BINARY, STREAM_SUBFLAG_JSON,
    StreamClosePayload, StreamOpenPayload, StreamPayload, decode_blob_chunk,
    decode_chunk_frame_payload, decode_inner_frame, decode_stream_payload, encode_blob_chunk,
    encode_chunk_frame_payload, encode_inner_frame, encode_stream_binary, encode_stream_json,
};
pub use session::{
    BLOB_CREDIT_REFILL_THRESHOLD, BLOB_INITIAL_CREDIT_CHUNKS, BLOB_RECV_QUEUE_CAPACITY,
    BULK_QUEUE_CAPACITY, BlobDownloadHandle, BlobDownloadSummary, BlobEvent, BoxFuture,
    HIGH_QUEUE_CAPACITY, MAX_BLOB_CREDIT_WINDOW, MAX_HIGH_STREAK_BEFORE_BULK,
    MAX_INFLIGHT_REASSEMBLIES, MAX_TOTAL_REASSEMBLY_BYTES, MuxHandler, MuxSession, MuxStream,
    NoopMuxHandler, REASSEMBLY_TTL, STREAM_QUEUE_CAPACITY, SessionMeta, SessionTrafficStats,
};
pub use types::{
    AttentionDigestWire, CAP_COMPRESS_DEFLATE_V1, CAP_DIRECT_QUIC_PUNCH_V1, CAP_RESUME_V1,
    DirectEndpoint, MLNK_PROTO_ID, MLNK_PROTOCOL_LABEL, PairingTicket, QuicPunchReq, QuicPunchResp,
    TransportMode,
};
pub use wire::{
    MAX_OUTER_PAYLOAD_LEN, MLNK_MAGIC, MLNK_VERSION, OUTER_HEADER_LEN, PacketKind, WirePacket,
    decode_packet, encode_packet, read_packet, write_packet, write_packet_no_flush,
};
