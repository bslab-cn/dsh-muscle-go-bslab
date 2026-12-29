use serde::{Deserialize, Serialize};
use url::Url;

use crate::error::{LinkError, Result};

pub const MLNK_PROTO_ID: &str = "mlnk1";
pub const MLNK_PROTOCOL_LABEL: &str = "mlnk-v1";
pub const CAP_COMPRESS_DEFLATE_V1: &str = "compress.deflate.v1";
pub const CAP_RESUME_V1: &str = "resume.v1";
pub const CAP_DIRECT_QUIC_PUNCH_V1: &str = "direct.quic.punch.v1";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QuicPunchReq {
    #[serde(default)]
    pub client_endpoints: Vec<String>,
    pub punch_nonce: String,
    #[serde(default)]
    pub purpose: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QuicPunchResp {
    #[serde(default)]
    pub host_endpoints: Vec<String>,
    pub server_cert_sha256: String,
    pub punch_nonce: String,
    pub expires_in_ms: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TransportMode {
    Direct,
    Relay,
}

impl TransportMode {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Direct => "direct",
            Self::Relay => "relay",
        }
    }

    pub fn parse_str(value: &str) -> Result<Self> {
        match value {
            "direct" => Ok(Self::Direct),
            "relay" => Ok(Self::Relay),
            other => Err(LinkError::protocol(
                "INVALID_MODE",
                format!("unsupported transport mode: {other}"),
            )),
        }
    }
}

/// Wire-compatible with `dsh_core::rest::AttentionDigest`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AttentionDigestWire {
    pub revision: u64,
    #[serde(default)]
    pub pending_approvals: u32,
    #[serde(default)]
    pub pending_questions: u32,
    #[serde(default)]
    pub running_sessions: u32,
    #[serde(default)]
    pub completed_unread: u32,
    #[serde(default)]
    pub urgent_kind: Option<String>,
    #[serde(default)]
    pub urgency: String,
    #[serde(default)]
    pub attention_token: Option<String>,
    #[serde(default)]
    pub updated_at: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DirectEndpoint {
    /// Socket address string, e.g. `"192.168.1.10:9443"` or `"[240e::1]:9443"`.
    pub addr: String,
    /// `"ipv4"` or `"ipv6"`.
    pub family: String,
    /// `"lan"` or `"global"`.
    pub scope: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairingTicket {
    pub server: Option<String>,
    pub host: String,
    pub fp: String,
    #[serde(default)]
    pub direct: Vec<String>,
    pub token: Option<String>,
    pub proto: String,
    pub name: Option<String>,
}

impl PairingTicket {
    pub fn new(host: impl Into<String>, fp: impl Into<String>) -> Self {
        Self {
            server: None,
            host: host.into(),
            fp: fp.into(),
            direct: Vec::new(),
            token: None,
            proto: MLNK_PROTO_ID.to_string(),
            name: None,
        }
    }

    pub fn to_uri(&self) -> String {
        let mut url = Url::parse("dshmuscle://pair").expect("static URI parses");
        {
            let mut pairs = url.query_pairs_mut();
            if let Some(server) = &self.server
                && !server.is_empty()
            {
                pairs.append_pair("server", server);
            }
            pairs.append_pair("host", &self.host);
            pairs.append_pair("fp", &self.fp);
            for ep in &self.direct {
                if !ep.is_empty() {
                    pairs.append_pair("direct", ep);
                }
            }
            if let Some(token) = &self.token
                && !token.is_empty()
            {
                pairs.append_pair("token", token);
            }
            pairs.append_pair("proto", &self.proto);
            if let Some(name) = &self.name
                && !name.is_empty()
            {
                pairs.append_pair("name", name);
            }
        }
        url.to_string()
    }

    pub fn parse(input: &str) -> Result<Self> {
        let url = Url::parse(input.trim())
            .map_err(|e| LinkError::InvalidArgument(format!("invalid pairing URI: {e}")))?;
        if url.scheme() != "dshmuscle" || url.host_str() != Some("pair") {
            return Err(LinkError::InvalidArgument(
                "pairing URI must start with dshmuscle://pair".into(),
            ));
        }
        let mut server = None;
        let mut host = None;
        let mut fp = None;
        let mut direct = Vec::new();
        let mut token = None;
        let mut proto = MLNK_PROTO_ID.to_string();
        let mut name = None;

        for (k, v) in url.query_pairs() {
            match k.as_ref() {
                "server" => server = Some(v.into_owned()),
                "host" | "hostId" => host = Some(v.into_owned()),
                "fp" | "fingerprint" => fp = Some(v.into_owned()),
                "direct" => {
                    for part in v.split(',') {
                        let trimmed = part.trim();
                        if !trimmed.is_empty() {
                            direct.push(trimmed.to_string());
                        }
                    }
                }
                "token" => token = Some(v.into_owned()),
                "proto" | "protocol" => proto = v.into_owned(),
                "name" | "hostName" => name = Some(v.into_owned()),
                _ => {}
            }
        }

        let host = host.filter(|s| !s.is_empty()).ok_or_else(|| {
            LinkError::InvalidArgument("pairing URI missing required 'host' parameter".into())
        })?;
        let fp = fp.filter(|s| !s.is_empty()).ok_or_else(|| {
            LinkError::InvalidArgument("pairing URI missing required 'fp' parameter".into())
        })?;

        Ok(Self {
            server,
            host,
            fp,
            direct,
            token,
            proto,
            name,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pairing_ticket_roundtrip() {
        let mut ticket = PairingTicket::new("host-01", "ABCD EF01 2345");
        ticket.server = Some("https://relay.example.com".into());
        ticket.direct = vec!["192.168.1.20:9443".into(), "[240e::1]:9443".into()];
        ticket.token = Some("tok_abc123".into());
        ticket.name = Some("Mac Studio".into());

        let uri = ticket.to_uri();
        assert!(uri.starts_with("dshmuscle://pair?"));
        let parsed = PairingTicket::parse(&uri).unwrap();
        assert_eq!(parsed, ticket);
    }
}
