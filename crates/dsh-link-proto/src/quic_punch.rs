use std::io;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV6, UdpSocket as StdUdpSocket};
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context, Poll};
use std::time::Duration;

use quinn::{ClientConfig, Endpoint, EndpointConfig, RecvStream, SendStream, ServerConfig, TransportConfig};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, SignatureScheme};
use sha2::{Digest, Sha256};
use socket2::{Domain, Protocol, Socket, Type};
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
use tokio::net::UdpSocket;
use tokio::task::JoinSet;
use uuid::Uuid;

use crate::crypto::{IdentityKeyPair, constant_time_eq, hex_encode, hmac_sha256, sha256_hex};
use crate::error::{LinkError, Result};
use crate::handshake::{
    DEFAULT_HANDSHAKE_TIMEOUT, HandshakeInitMeta, HandshakeInitSecret, HandshakeOutcome,
    HandshakeRespSecret, client_handshake_stream, default_local_capabilities,
    server_handshake_stream_stealth,
};
use crate::session::{MuxHandler, MuxSession};
use crate::types::{QuicPunchResp, TransportMode};

pub const MLNK_QUIC_ALPN: &[u8] = b"mlnk-v1";
pub const DEFAULT_QUIC_PUNCH_TTL_MS: u64 = 15_000;
const PUNCH_MAGIC: &[u8] = b"MLNKP1";
const QUIC_SERVER_NAME: &str = "mlnk.internal";

/// Ensures `rustls` has the `ring` crypto provider installed (idempotent).
#[allow(deprecated)]
pub fn ensure_rustls_provider() {
    let _ = rustls::crypto::ring::default_provider().install_default();
}

#[allow(deprecated)]
fn ring_provider() -> Arc<rustls::crypto::CryptoProvider> {
    Arc::new(rustls::crypto::ring::default_provider())
}

/// Generates an ephemeral self-signed TLS 1.3 certificate + private key and its lowercase hex SHA-256 pin.
pub fn generate_ephemeral_quic_cert() -> Result<(CertificateDer<'static>, PrivateKeyDer<'static>, String)> {
    ensure_rustls_provider();
    let certified = rcgen::generate_simple_self_signed(vec![QUIC_SERVER_NAME.to_string()])
        .map_err(|e| LinkError::crypto("QUIC_CERT_GEN_FAILED", format!("{e}")))?;
    let cert_der: CertificateDer<'static> = certified.cert.der().clone();
    let key_der = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(certified.key_pair.serialize_der()));
    let pin_hex = sha256_hex(cert_der.as_ref());
    Ok((cert_der, key_der, pin_hex))
}

fn decode_sha256_hex(hex: &str) -> Result<[u8; 32]> {
    let trimmed = hex.trim();
    if trimmed.len() != 64 {
        return Err(LinkError::InvalidArgument(
            "expected 64-char hex SHA-256 certificate pin".into(),
        ));
    }
    let mut out = [0u8; 32];
    let bytes = trimmed.as_bytes();
    for i in 0..32 {
        let hi = hex_nibble(bytes[i * 2])
            .ok_or_else(|| LinkError::InvalidArgument("invalid hex in SHA-256 pin".into()))?;
        let lo = hex_nibble(bytes[i * 2 + 1])
            .ok_or_else(|| LinkError::InvalidArgument("invalid hex in SHA-256 pin".into()))?;
        out[i] = (hi << 4) | lo;
    }
    Ok(out)
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

/// Strict certificate-pinning TLS verifier requiring an exact constant-time SHA-256 match
/// against the end-entity certificate DER bytes (zero CA dependency, MITM-proof).
#[derive(Debug)]
pub struct PinnedSha256CertVerifier {
    expected_sha256: [u8; 32],
    algorithms: rustls::crypto::WebPkiSupportedAlgorithms,
}

impl PinnedSha256CertVerifier {
    pub fn from_hex(expected_hex: &str) -> Result<Self> {
        ensure_rustls_provider();
        let expected_sha256 = decode_sha256_hex(expected_hex)?;
        let algorithms = ring_provider().signature_verification_algorithms;
        Ok(Self {
            expected_sha256,
            algorithms,
        })
    }
}

impl ServerCertVerifier for PinnedSha256CertVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> std::result::Result<ServerCertVerified, rustls::Error> {
        let actual = Sha256::digest(end_entity.as_ref());
        if constant_time_eq(&actual, &self.expected_sha256) {
            Ok(ServerCertVerified::assertion())
        } else {
            Err(rustls::Error::InvalidCertificate(
                rustls::CertificateError::ApplicationVerificationFailure,
            ))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(message, cert, dss, &self.algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(message, cert, dss, &self.algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.algorithms.supported_schemes()
    }
}

/// Builds a WireGuard-grade stealth pre-punch datagram (`"MLNKP1" || HMAC-SHA256(nonce, "mlnk-punch|{role}")`).
pub fn build_punch_datagram(punch_nonce: &str, role: &str) -> Vec<u8> {
    let msg = format!("mlnk-punch|{role}");
    let mac = hmac_sha256(punch_nonce.as_bytes(), msg.as_bytes());
    let mut out = Vec::with_capacity(PUNCH_MAGIC.len() + mac.len());
    out.extend_from_slice(PUNCH_MAGIC);
    out.extend_from_slice(&mac);
    out
}

fn normalize_target_for_socket(target: SocketAddr, socket_is_v6: bool) -> Option<SocketAddr> {
    match (target, socket_is_v6) {
        (SocketAddr::V4(v4), true) => Some(SocketAddr::V6(SocketAddrV6::new(
            v4.ip().to_ipv6_mapped(),
            v4.port(),
            0,
            0,
        ))),
        (SocketAddr::V6(_), false) => None,
        (addr, _) => Some(addr),
    }
}

fn canonical_peer_addr(addr: SocketAddr) -> SocketAddr {
    match addr {
        SocketAddr::V6(v6) => {
            if let Some(v4) = v6.ip().to_ipv4_mapped() {
                SocketAddr::V4(std::net::SocketAddrV4::new(v4, v6.port()))
            } else {
                SocketAddr::V6(v6)
            }
        }
        other => other,
    }
}

/// Sends 3 rapid outbound UDP pre-punch datagrams (0ms, 40ms, 90ms) to open stateful
/// home ONT/router IPv6 and 5G carrier firewalls.
pub async fn send_punch_burst(
    sock: &UdpSocket,
    targets: &[SocketAddr],
    punch_nonce: &str,
    role: &str,
) {
    if targets.is_empty() {
        return;
    }
    let socket_is_v6 = sock.local_addr().is_ok_and(|a| a.is_ipv6());
    let dgram = build_punch_datagram(punch_nonce, role);
    for delay_ms in [0u64, 40, 90] {
        if delay_ms > 0 {
            tokio::time::sleep(Duration::from_millis(delay_ms)).await;
        }
        for &target in targets {
            if let Some(dst) = normalize_target_for_socket(target, socket_is_v6) {
                let _ = sock.send_to(&dgram, dst).await;
            }
        }
    }
}

fn send_punch_burst_sync_once(sock: &StdUdpSocket, targets: &[SocketAddr], punch_nonce: &str, role: &str) {
    if targets.is_empty() {
        return;
    }
    let socket_is_v6 = sock.local_addr().is_ok_and(|a| a.is_ipv6());
    let dgram = build_punch_datagram(punch_nonce, role);
    for &target in targets {
        if let Some(dst) = normalize_target_for_socket(target, socket_is_v6) {
            let _ = sock.send_to(&dgram, dst);
        }
    }
}

fn bind_ephemeral_dual_stack_udp() -> Result<(StdUdpSocket, bool)> {
    // Prefer dual-stack IPv6 `[::]:0` with `only_v6 = false` so a single ephemeral port
    // serves both global IPv6 and LAN IPv4 peers.
    if let Ok(sock) = Socket::new(Domain::IPV6, Type::DGRAM, Some(Protocol::UDP)) {
        let _ = sock.set_only_v6(false);
        let addr: SocketAddr = "[::]:0".parse().unwrap();
        if sock.bind(&addr.into()).is_ok() && sock.set_nonblocking(true).is_ok() {
            return Ok((sock.into(), true));
        }
    }
    let sock = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))
        .map_err(LinkError::Io)?;
    let addr: SocketAddr = "0.0.0.0:0".parse().unwrap();
    sock.bind(&addr.into()).map_err(LinkError::Io)?;
    sock.set_nonblocking(true).map_err(LinkError::Io)?;
    Ok((sock.into(), false))
}

fn probe_outbound_ip(target: &str) -> Option<IpAddr> {
    let bind_addr = if target.starts_with('[') {
        "[::]:0"
    } else {
        "0.0.0.0:0"
    };
    let sock = StdUdpSocket::bind(bind_addr).ok()?;
    sock.connect(target).ok()?;
    Some(sock.local_addr().ok()?.ip())
}

fn is_ipv6_link_local(v6: &Ipv6Addr) -> bool {
    (v6.segments()[0] & 0xffc0) == 0xfe80
}

fn is_ipv6_ula(v6: &Ipv6Addr) -> bool {
    (v6.segments()[0] & 0xfe00) == 0xfc00
}

/// Discovers candidate local UDP endpoints for `port` using non-sending UDP `connect()` probes.
/// Works reliably on macOS, Linux, Android, and Windows with zero C FFI dependencies.
pub fn discover_local_udp_endpoints(port: u16, socket_is_v6: bool, advertise_loopback: bool) -> Vec<String> {
    let mut ips: Vec<IpAddr> = Vec::new();
    for target in ["192.0.2.1:80", "10.255.255.254:80"] {
        if let Some(IpAddr::V4(v4)) = probe_outbound_ip(target)
            && !v4.is_unspecified()
            && !v4.is_loopback()
            && !v4.is_link_local()
            && !ips.contains(&IpAddr::V4(v4))
        {
            ips.push(IpAddr::V4(v4));
        }
    }
    if socket_is_v6 {
        for target in ["[2001:db8::1]:80", "[2400:3200::1]:53"] {
            if let Some(IpAddr::V6(v6)) = probe_outbound_ip(target)
                && !v6.is_unspecified()
                && !v6.is_loopback()
                && !v6.is_multicast()
                && !is_ipv6_link_local(&v6)
                && !is_ipv6_ula(&v6)
                && !ips.contains(&IpAddr::V6(v6))
            {
                ips.push(IpAddr::V6(v6));
            }
        }
    }
    if advertise_loopback {
        let lo4 = IpAddr::V4(Ipv4Addr::LOCALHOST);
        if !ips.contains(&lo4) {
            ips.push(lo4);
        }
        if socket_is_v6 {
            let lo6 = IpAddr::V6(Ipv6Addr::LOCALHOST);
            if !ips.contains(&lo6) {
                ips.push(lo6);
            }
        }
    }
    // Prefer global IPv6 first, then LAN IPv4, then loopback.
    ips.sort_by_key(|ip| match ip {
        IpAddr::V6(v6) if !v6.is_loopback() && !is_ipv6_ula(v6) => 0u8,
        IpAddr::V4(v4) if v4.is_private() => 1,
        IpAddr::V6(v6) if is_ipv6_ula(v6) => 2,
        IpAddr::V4(v4) if !v4.is_loopback() => 3,
        IpAddr::V6(_) => 4,
        IpAddr::V4(_) => 5,
    });
    ips.into_iter()
        .map(|ip| SocketAddr::new(ip, port).to_string())
        .collect()
}

fn parse_socket_addrs(raw: &[String]) -> Vec<SocketAddr> {
    raw.iter()
        .filter_map(|s| s.trim().parse::<SocketAddr>().ok())
        .collect()
}

fn make_transport_config() -> Arc<TransportConfig> {
    let mut transport = TransportConfig::default();
    if let Ok(idle) = Duration::from_secs(30).try_into() {
        transport.max_idle_timeout(Some(idle));
    }
    transport.keep_alive_interval(Some(Duration::from_secs(10)));
    transport.max_concurrent_bidi_streams(8u32.into());
    Arc::new(transport)
}

fn make_quinn_endpoint(
    std_sock: StdUdpSocket,
    server_config: Option<ServerConfig>,
) -> Result<Endpoint> {
    let runtime = quinn::default_runtime()
        .ok_or_else(|| LinkError::protocol("QUIC_NO_RUNTIME", "no async runtime for quinn"))?;
    Endpoint::new(EndpointConfig::default(), server_config, std_sock, runtime)
        .map_err(|e| LinkError::protocol("QUIC_ENDPOINT_FAILED", format!("{e}")))
}

/// Adapts a `(quinn::SendStream, quinn::RecvStream)` pair into `AsyncRead + AsyncWrite + Unpin + Send`
/// so a QUIC bidirectional stream plugs directly into `MuxSession::from_stream(...)`.
pub struct QuicBiStream {
    send: SendStream,
    recv: RecvStream,
}

impl QuicBiStream {
    pub fn new(send: SendStream, recv: RecvStream) -> Self {
        Self { send, recv }
    }
}

impl AsyncRead for QuicBiStream {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        Pin::new(&mut self.recv).poll_read(cx, buf)
    }
}

impl AsyncWrite for QuicBiStream {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        AsyncWrite::poll_write(Pin::new(&mut self.send), cx, buf)
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        AsyncWrite::poll_flush(Pin::new(&mut self.send), cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        AsyncWrite::poll_shutdown(Pin::new(&mut self.send), cx)
    }
}

/// Ephemeral host-side QUIC hole-punch listener (zero permanent listening ports).
pub struct HostQuicPunchListener {
    endpoint: Endpoint,
    punch_sock: StdUdpSocket,
    client_targets: Vec<SocketAddr>,
    punch_nonce: String,
    cert_sha256: String,
    host_endpoints: Vec<String>,
    expires_in_ms: u64,
}

impl HostQuicPunchListener {
    /// Binds an ephemeral UDP port, generates a self-signed TLS 1.3 cert + SHA-256 pin,
    /// fires the initial outbound UDP pre-punch datagram immediately, and returns the listener
    /// alongside the `QuicPunchResp` to send back over the authenticated relay RPC.
    pub fn bind(
        client_endpoints: Vec<String>,
        punch_nonce: String,
        advertise_loopback: bool,
        expires_in_ms: u64,
    ) -> Result<(Self, QuicPunchResp)> {
        if punch_nonce.is_empty() || punch_nonce.len() > 256 {
            return Err(LinkError::InvalidArgument(
                "punch_nonce must be 1..=256 bytes".into(),
            ));
        }
        ensure_rustls_provider();
        let (cert_der, key_der, cert_sha256) = generate_ephemeral_quic_cert()?;
        let mut tls_server = rustls::ServerConfig::builder_with_provider(ring_provider())
            .with_safe_default_protocol_versions()
            .map_err(|e| LinkError::crypto("QUIC_TLS_SERVER_CONFIG", format!("{e}")))?
            .with_no_client_auth()
            .with_single_cert(vec![cert_der], key_der)
            .map_err(|e| LinkError::crypto("QUIC_TLS_SERVER_CONFIG", format!("{e}")))?;
        tls_server.alpn_protocols = vec![MLNK_QUIC_ALPN.to_vec()];
        let quic_tls = quinn::crypto::rustls::QuicServerConfig::try_from(tls_server)
            .map_err(|e| LinkError::crypto("QUIC_SERVER_CONFIG", format!("{e}")))?;
        let mut server_config = ServerConfig::with_crypto(Arc::new(quic_tls));
        server_config.transport_config(make_transport_config());

        let (std_sock, is_v6) = bind_ephemeral_dual_stack_udp()?;
        let local_port = std_sock.local_addr().map_err(LinkError::Io)?.port();
        let punch_sock = std_sock.try_clone().map_err(LinkError::Io)?;
        let client_targets = parse_socket_addrs(&client_endpoints);

        // Immediately send the 0ms outbound burst on the exact same UDP port to open firewalls
        // before the client even receives the RPC response.
        send_punch_burst_sync_once(&punch_sock, &client_targets, &punch_nonce, "host");

        let endpoint = make_quinn_endpoint(std_sock, Some(server_config))?;
        let host_endpoints = discover_local_udp_endpoints(local_port, is_v6, advertise_loopback);
        let resp = QuicPunchResp {
            host_endpoints: host_endpoints.clone(),
            server_cert_sha256: cert_sha256.clone(),
            punch_nonce: punch_nonce.clone(),
            expires_in_ms,
        };
        Ok((
            Self {
                endpoint,
                punch_sock,
                client_targets,
                punch_nonce,
                cert_sha256,
                host_endpoints,
                expires_in_ms,
            },
            resp,
        ))
    }

    pub fn local_addr(&self) -> io::Result<SocketAddr> {
        self.endpoint.local_addr()
    }

    pub fn cert_sha256(&self) -> &str {
        &self.cert_sha256
    }

    pub fn host_endpoints(&self) -> &[String] {
        &self.host_endpoints
    }

    /// Accepts at most ONE QUIC connection within `expires_in_ms`, immediately disables
    /// further incoming connections on this ephemeral endpoint, verifies `punch_nonce`,
    /// `client_device_id`, and `authorize` under WireGuard stealth Noise IK, and returns
    /// `(MuxSession, peer_addr, outcome)`.
    pub async fn accept_one<F>(
        self,
        local_kp: &IdentityKeyPair,
        expected_client_device_id: &str,
        handler: Arc<dyn MuxHandler>,
        authorize: F,
    ) -> Result<(MuxSession, SocketAddr, HandshakeOutcome)>
    where
        F: FnOnce(
            &HandshakeInitMeta,
            &str,
            &HandshakeInitSecret,
        ) -> std::result::Result<HandshakeRespSecret, (String, String)>,
    {
        let burst_task = if !self.client_targets.is_empty() {
            let targets = self.client_targets.clone();
            let nonce = self.punch_nonce.clone();
            let sock = self.punch_sock.try_clone().ok();
            sock.and_then(|s| UdpSocket::from_std(s).ok()).map(|u| {
                tokio::spawn(async move {
                    send_punch_burst(&u, &targets, &nonce, "host").await;
                })
            })
        } else {
            None
        };

        let ttl = Duration::from_millis(self.expires_in_ms.clamp(500, 60_000));
        let incoming = match tokio::time::timeout(ttl, self.endpoint.accept()).await {
            Ok(Some(inc)) => inc,
            Ok(None) => {
                self.endpoint.set_server_config(None);
                if let Some(t) = burst_task {
                    t.abort();
                }
                return Err(LinkError::ConnectionClosed("QUIC punch listener closed".into()));
            }
            Err(_) => {
                self.endpoint.set_server_config(None);
                if let Some(t) = burst_task {
                    t.abort();
                }
                return Err(LinkError::Timeout("QUIC punch accept timed out".into()));
            }
        };

        // Immediately stop accepting any further connections on this ephemeral listener!
        self.endpoint.set_server_config(None);
        if let Some(t) = burst_task {
            t.abort();
        }

        let conn = tokio::time::timeout(Duration::from_secs(5), incoming)
            .await
            .map_err(|_| LinkError::Timeout("QUIC TLS handshake timed out".into()))?
            .map_err(|e| LinkError::protocol("QUIC_ACCEPT_FAILED", format!("{e}")))?;
        let peer_addr = canonical_peer_addr(conn.remote_address());

        let (send, recv) = match tokio::time::timeout(DEFAULT_HANDSHAKE_TIMEOUT, conn.accept_bi()).await {
            Ok(Ok(streams)) => streams,
            Ok(Err(e)) => {
                conn.close(0u32.into(), b"");
                return Err(LinkError::protocol("QUIC_BI_STREAM_FAILED", format!("{e}")));
            }
            Err(_) => {
                conn.close(0u32.into(), b"");
                return Err(LinkError::Timeout("QUIC accept_bi timed out".into()));
            }
        };

        let mut bi = QuicBiStream::new(send, recv);
        let expected_nonce = self.punch_nonce.clone();
        let expected_client = expected_client_device_id.to_string();

        let outcome = match server_handshake_stream_stealth(
            &mut bi,
            local_kp,
            DEFAULT_HANDSHAKE_TIMEOUT.min(Duration::from_secs(3)),
            move |meta, remote_pk, secret| {
                if meta.mode != TransportMode::Direct {
                    return Err(("MODE_MISMATCH".into(), "expected direct transport mode".into()));
                }
                if !constant_time_eq(meta.client_device_id.as_bytes(), expected_client.as_bytes()) {
                    return Err(("CLIENT_ID_MISMATCH".into(), "client device id mismatch".into()));
                }
                let presented_nonce = secret.punch_nonce.as_deref().unwrap_or("");
                if !constant_time_eq(presented_nonce.as_bytes(), expected_nonce.as_bytes()) {
                    return Err(("PUNCH_NONCE_MISMATCH".into(), "invalid punch nonce".into()));
                }
                authorize(meta, remote_pk, secret)
            },
        )
        .await
        {
            Ok(o) => o,
            Err(e) => {
                // Silent close (0 Noise bytes already ensured by stealth handshake).
                conn.close(0u32.into(), b"");
                return Err(e);
            }
        };

        let session = MuxSession::from_stream(bi, outcome.clone(), false, handler);
        Ok((session, peer_addr, outcome))
    }
}

/// Pre-bound ephemeral client UDP socket created before sending `direct.quic.punch` RPC
/// so the reported `client_endpoints` port matches the actual outbound QUIC/punch 5-tuple.
pub struct PreparedQuicClientPunch {
    std_sock: StdUdpSocket,
    is_v6: bool,
    pub local_port: u16,
    pub client_endpoints: Vec<String>,
}

impl PreparedQuicClientPunch {
    pub fn prepare(advertise_loopback: bool) -> Result<Self> {
        let (std_sock, is_v6) = bind_ephemeral_dual_stack_udp()?;
        let local_port = std_sock.local_addr().map_err(LinkError::Io)?.port();
        let client_endpoints = discover_local_udp_endpoints(local_port, is_v6, advertise_loopback);
        Ok(Self {
            std_sock,
            is_v6,
            local_port,
            client_endpoints,
        })
    }
}

/// Connects to a host's ephemeral `HostQuicPunchListener` using pinned TLS 1.3 cert SHA-256,
/// outbound UDP pre-punch burst, concurrent racing across `host_endpoints`, and Noise IK
/// carrying `punch_nonce`.
#[allow(clippy::too_many_arguments)]
pub async fn client_quic_punch_connect(
    prepared: PreparedQuicClientPunch,
    host_endpoints: &[String],
    server_cert_sha256: &str,
    punch_nonce: &str,
    local_kp: &IdentityKeyPair,
    host_pub_b64: &str,
    host_device_id: &str,
    client_device_id: &str,
    client_name: &str,
    client_version: &str,
    pairing_token: Option<String>,
    timeout: Duration,
    handler: Arc<dyn MuxHandler>,
) -> Result<(MuxSession, SocketAddr)> {
    ensure_rustls_provider();
    let targets = parse_socket_addrs(host_endpoints);
    if targets.is_empty() {
        return Err(LinkError::InvalidArgument(
            "host_endpoints must contain at least one valid socket address".into(),
        ));
    }
    let verifier = Arc::new(PinnedSha256CertVerifier::from_hex(server_cert_sha256)?);
    let mut tls_client = rustls::ClientConfig::builder_with_provider(ring_provider())
        .with_safe_default_protocol_versions()
        .map_err(|e| LinkError::crypto("QUIC_TLS_CLIENT_CONFIG", format!("{e}")))?
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_no_client_auth();
    tls_client.alpn_protocols = vec![MLNK_QUIC_ALPN.to_vec()];
    let quic_tls = quinn::crypto::rustls::QuicClientConfig::try_from(tls_client)
        .map_err(|e| LinkError::crypto("QUIC_CLIENT_CONFIG", format!("{e}")))?;
    let mut client_config = ClientConfig::new(Arc::new(quic_tls));
    client_config.transport_config(make_transport_config());

    let punch_sock = prepared.std_sock.try_clone().map_err(LinkError::Io)?;
    send_punch_burst_sync_once(&punch_sock, &targets, punch_nonce, "client");
    let burst_targets = targets.clone();
    let burst_nonce = punch_nonce.to_string();
    let burst_task = UdpSocket::from_std(punch_sock).ok().map(|u| {
        tokio::spawn(async move {
            send_punch_burst(&u, &burst_targets, &burst_nonce, "client").await;
        })
    });

    let mut endpoint = make_quinn_endpoint(prepared.std_sock, None)?;
    endpoint.set_default_client_config(client_config);

    let mut race: JoinSet<Result<(quinn::Connection, SocketAddr)>> = JoinSet::new();
    for target in targets {
        let Some(dial_addr) = normalize_target_for_socket(target, prepared.is_v6) else {
            continue;
        };
        let ep = endpoint.clone();
        race.spawn(async move {
            let connecting = ep
                .connect(dial_addr, QUIC_SERVER_NAME)
                .map_err(|e| LinkError::protocol("QUIC_CONNECT_INIT", format!("{e}")))?;
            let conn = connecting
                .await
                .map_err(|e| LinkError::protocol("QUIC_CONNECT_FAILED", format!("{e}")))?;
            Ok((conn, canonical_peer_addr(dial_addr)))
        });
    }

    if race.is_empty() {
        if let Some(t) = burst_task {
            t.abort();
        }
        return Err(LinkError::InvalidArgument(
            "no compatible QUIC host endpoints for local socket family".into(),
        ));
    }

    let deadline = tokio::time::Instant::now() + timeout;
    let mut last_err: Option<LinkError> = None;
    let connected = loop {
        match tokio::time::timeout_at(deadline, race.join_next()).await {
            Ok(Some(Ok(Ok(pair)))) => {
                race.abort_all();
                while race.try_join_next().is_some() {}
                break pair;
            }
            Ok(Some(Ok(Err(e)))) => {
                last_err = Some(e);
            }
            Ok(Some(Err(join_err))) => {
                last_err = Some(LinkError::protocol("QUIC_TASK_FAILED", join_err.to_string()));
            }
            Ok(None) => {
                if let Some(t) = burst_task {
                    t.abort();
                }
                return Err(last_err
                    .unwrap_or_else(|| LinkError::ConnectionClosed("all QUIC endpoints failed".into())));
            }
            Err(_) => {
                race.abort_all();
                if let Some(t) = burst_task {
                    t.abort();
                }
                return Err(last_err
                    .unwrap_or_else(|| LinkError::Timeout("QUIC punch connect timed out".into())));
            }
        }
    };
    if let Some(t) = burst_task {
        t.abort();
    }

    let (conn, peer_addr) = connected;
    let (send, recv) = tokio::time::timeout(DEFAULT_HANDSHAKE_TIMEOUT, conn.open_bi())
        .await
        .map_err(|_| LinkError::Timeout("QUIC open_bi timed out".into()))?
        .map_err(|e| LinkError::protocol("QUIC_OPEN_BI_FAILED", format!("{e}")))?;

    let mut bi = QuicBiStream::new(send, recv);
    let connection_id = Uuid::new_v4().to_string();
    let outcome = match client_handshake_stream(
        &mut bi,
        local_kp,
        host_pub_b64,
        HandshakeInitMeta {
            mode: TransportMode::Direct,
            connection_id,
            host_device_id: host_device_id.to_string(),
            client_device_id: client_device_id.to_string(),
        },
        HandshakeInitSecret {
            pairing_token,
            client_name: Some(client_name.to_string()),
            platform: Some(std::env::consts::OS.to_string()),
            client_version: Some(client_version.to_string()),
            capabilities: default_local_capabilities(),
            punch_nonce: Some(punch_nonce.to_string()),
        },
        timeout.min(DEFAULT_HANDSHAKE_TIMEOUT),
    )
    .await
    {
        Ok(o) => o,
        Err(e) => {
            conn.close(0u32.into(), b"");
            return Err(e);
        }
    };

    let session = MuxSession::from_stream(bi, outcome, true, handler);
    Ok((session, peer_addr))
}

/// Helper generating a random 256-bit hex punch nonce.
pub fn generate_punch_nonce() -> String {
    let mut b = [0u8; 32];
    b[..16].copy_from_slice(Uuid::new_v4().as_bytes());
    b[16..].copy_from_slice(Uuid::new_v4().as_bytes());
    hex_encode(&b)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::mux::{
        BlobDonePayload, BlobMetaPayload, BlobOpenPayload, DEFAULT_BLOB_CHUNK_BYTES, RpcErrPayload,
        RpcReqPayload,
    };
    use crate::session::{BlobEvent, BoxFuture, NoopMuxHandler};
    use serde_json::{Value, json};
    use tokio::sync::mpsc;

    struct EchoQuicHandler;

    impl MuxHandler for EchoQuicHandler {
        fn handle_rpc(
            &self,
            _session: MuxSession,
            _channel_id: u32,
            req: RpcReqPayload,
        ) -> BoxFuture<'static, std::result::Result<Value, RpcErrPayload>> {
            Box::pin(async move { Ok(json!({ "method": req.method, "echo": req.params })) })
        }

        fn handle_blob_open(
            &self,
            session: MuxSession,
            channel_id: u32,
            _req: BlobOpenPayload,
            _inbound: mpsc::Receiver<BlobEvent>,
        ) -> BoxFuture<'static, ()> {
            Box::pin(async move {
                let total = 1024 * 1024usize;
                let data = vec![0x5Au8; total];
                let _ = session
                    .send_blob_meta(
                        channel_id,
                        BlobMetaPayload {
                            size: total as u64,
                            offset: 0,
                            mtime_ms: 12345,
                        },
                    )
                    .await;
                let mut hasher = Sha256::new();
                let mut off = 0usize;
                while off < total {
                    let end = (off + DEFAULT_BLOB_CHUNK_BYTES).min(total);
                    hasher.update(&data[off..end]);
                    if session
                        .send_blob_chunk(channel_id, off as u64, &data[off..end])
                        .await
                        .is_err()
                    {
                        return;
                    }
                    off = end;
                }
                let _ = session
                    .send_blob_done(
                        channel_id,
                        BlobDonePayload {
                            total_bytes: total as u64,
                            sha256: hex_encode(&hasher.finalize()),
                        },
                    )
                    .await;
            })
        }
    }

    #[tokio::test]
    async fn quic_punch_full_roundtrip_rpc_400kb_and_blob_1mb() {
        let host_kp = IdentityKeyPair::generate().unwrap();
        let client_kp = IdentityKeyPair::generate().unwrap();
        let nonce = generate_punch_nonce();
        let prepared = PreparedQuicClientPunch::prepare(true).unwrap();

        let (listener, resp) =
            HostQuicPunchListener::bind(prepared.client_endpoints.clone(), nonce.clone(), true, 10_000)
                .unwrap();

        let host_kp_c = host_kp.clone();
        let server_task = tokio::spawn(async move {
            listener
                .accept_one(
                    &host_kp_c,
                    "phone-1",
                    Arc::new(EchoQuicHandler),
                    |_meta, _pk, _secret| {
                        Ok(HandshakeRespSecret {
                            capabilities: default_local_capabilities(),
                            resume_token: None,
                        })
                    },
                )
                .await
        });

        let (client_sess, peer_addr) = client_quic_punch_connect(
            prepared,
            &resp.host_endpoints,
            &resp.server_cert_sha256,
            &nonce,
            &client_kp,
            &host_kp.public_key_b64(),
            "host-1",
            "phone-1",
            "Test Phone",
            "1.0.0",
            None,
            Duration::from_secs(5),
            Arc::new(NoopMuxHandler),
        )
        .await
        .expect("quic punch connect should succeed");
        assert!(peer_addr.ip().is_loopback());

        let (server_sess, _s_peer, _) = server_task.await.unwrap().expect("server accept should succeed");

        // 400 KB compressible JSON RPC
        let big_text = "MuscleLink-QUIC-Compress-Payload-".repeat(12_500); // >400 KB
        let rpc_res = client_sess
            .rpc_call("echo.big", json!({ "text": big_text }), Duration::from_secs(5))
            .await
            .expect("400KB compressed RPC should succeed");
        assert_eq!(rpc_res["echo"]["text"].as_str().unwrap().len(), big_text.len());
        assert!(client_sess.traffic_stats().tx_compressed_bytes > 0);

        // 1 MB binary blob transfer
        let handle = client_sess
            .start_blob_download("test.bin", 0, None)
            .await
            .expect("blob start should succeed");
        let mut sink = Vec::new();
        let summary = handle.read_all_into(&mut sink).await.expect("1MB blob should succeed");
        assert_eq!(summary.total_bytes, 1024 * 1024);
        assert_eq!(sink.len(), 1024 * 1024);
        assert!(sink.iter().all(|&b| b == 0x5A));

        client_sess.close();
        server_sess.close();
    }

    #[tokio::test]
    async fn quic_punch_wrong_cert_pin_rejected_at_tls() {
        let host_kp = IdentityKeyPair::generate().unwrap();
        let client_kp = IdentityKeyPair::generate().unwrap();
        let nonce = generate_punch_nonce();
        let prepared = PreparedQuicClientPunch::prepare(true).unwrap();

        let (listener, resp) =
            HostQuicPunchListener::bind(prepared.client_endpoints.clone(), nonce.clone(), true, 3_000)
                .unwrap();
        let wrong_pin = "0".repeat(64);
        assert_ne!(wrong_pin, resp.server_cert_sha256);
        let loopback_ep = vec![format!("127.0.0.1:{}", listener.local_addr().unwrap().port())];

        let host_kp_c = host_kp.clone();
        let server_task = tokio::spawn(async move {
            listener
                .accept_one(
                    &host_kp_c,
                    "phone-1",
                    Arc::new(NoopMuxHandler),
                    |_meta, _pk, _secret| {
                        Ok(HandshakeRespSecret {
                            capabilities: default_local_capabilities(),
                            resume_token: None,
                        })
                    },
                )
                .await
        });

        let err = client_quic_punch_connect(
            prepared,
            &loopback_ep,
            &wrong_pin,
            &nonce,
            &client_kp,
            &host_kp.public_key_b64(),
            "host-1",
            "phone-1",
            "Test Phone",
            "1.0.0",
            None,
            Duration::from_secs(3),
            Arc::new(NoopMuxHandler),
        )
        .await
        .err()
        .expect("wrong cert pin must fail at TLS");
        assert!(
            matches!(err, LinkError::Protocol { ref code, .. } if code == "QUIC_CONNECT_FAILED"),
            "expected TLS pin failure, got: {err:?}"
        );
        let _ = server_task.await;
    }

    #[tokio::test]
    async fn quic_punch_wrong_nonce_rejected_silently_at_noise() {
        let host_kp = IdentityKeyPair::generate().unwrap();
        let client_kp = IdentityKeyPair::generate().unwrap();
        let real_nonce = generate_punch_nonce();
        let wrong_nonce = generate_punch_nonce();
        let prepared = PreparedQuicClientPunch::prepare(true).unwrap();

        let (listener, resp) =
            HostQuicPunchListener::bind(prepared.client_endpoints.clone(), real_nonce, true, 5_000)
                .unwrap();

        let host_kp_c = host_kp.clone();
        let server_task = tokio::spawn(async move {
            listener
                .accept_one(
                    &host_kp_c,
                    "phone-1",
                    Arc::new(NoopMuxHandler),
                    |_meta, _pk, _secret| {
                        Ok(HandshakeRespSecret {
                            capabilities: default_local_capabilities(),
                            resume_token: None,
                        })
                    },
                )
                .await
        });

        let client_err = client_quic_punch_connect(
            prepared,
            &resp.host_endpoints,
            &resp.server_cert_sha256,
            &wrong_nonce,
            &client_kp,
            &host_kp.public_key_b64(),
            "host-1",
            "phone-1",
            "Test Phone",
            "1.0.0",
            None,
            Duration::from_secs(3),
            Arc::new(NoopMuxHandler),
        )
        .await
        .err()
        .expect("wrong punch_nonce must be rejected");
        // Stealth rejection sends 0 Noise bytes and silently closes the QUIC connection (never HandshakeRejected!).
        assert!(
            matches!(client_err, LinkError::ConnectionClosed(_) | LinkError::Io(_)),
            "expected silent close, got: {client_err:?}"
        );

        let server_err = server_task.await.unwrap().err().expect("server must reject wrong nonce");
        assert!(matches!(
            server_err,
            LinkError::HandshakeRejected { ref code, .. } if code == "PUNCH_NONCE_MISMATCH"
        ));
    }
}
