use thiserror::Error;

pub type Result<T> = std::result::Result<T, LinkError>;

#[derive(Debug, Error)]
pub enum LinkError {
    #[error("crypto error [{code}]: {message}")]
    Crypto { code: String, message: String },

    #[error("protocol error [{code}]: {message}")]
    Protocol { code: String, message: String },

    #[error("handshake rejected [{code}]: {message}")]
    HandshakeRejected { code: String, message: String },

    #[error("rpc error [{code}]: {message}")]
    Rpc {
        code: String,
        message: String,
        retryable: bool,
    },

    #[error("blob error [{code}]: {message}")]
    Blob {
        code: String,
        message: String,
        retryable: bool,
    },

    #[error("timeout: {0}")]
    Timeout(String),

    #[error("connection closed: {0}")]
    ConnectionClosed(String),

    #[error("invalid argument: {0}")]
    InvalidArgument(String),

    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
}

impl LinkError {
    pub fn crypto(code: impl Into<String>, message: impl Into<String>) -> Self {
        Self::Crypto {
            code: code.into(),
            message: message.into(),
        }
    }

    pub fn protocol(code: impl Into<String>, message: impl Into<String>) -> Self {
        Self::Protocol {
            code: code.into(),
            message: message.into(),
        }
    }

    pub fn rejected(code: impl Into<String>, message: impl Into<String>) -> Self {
        Self::HandshakeRejected {
            code: code.into(),
            message: message.into(),
        }
    }

    pub fn rpc(code: impl Into<String>, message: impl Into<String>, retryable: bool) -> Self {
        Self::Rpc {
            code: code.into(),
            message: message.into(),
            retryable,
        }
    }

    pub fn blob(code: impl Into<String>, message: impl Into<String>, retryable: bool) -> Self {
        Self::Blob {
            code: code.into(),
            message: message.into(),
            retryable,
        }
    }
}
