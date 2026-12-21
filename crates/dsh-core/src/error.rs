use thiserror::Error;

#[derive(Debug, Error)]
pub enum DshError {
    #[error("无效的服务器地址: {0}")]
    InvalidServerUrl(String),

    #[error("网络请求失败: {0}")]
    Network(String),

    #[error("服务器返回错误 [{code}]: {message}")]
    Api {
        code: String,
        message: String,
        status: Option<u16>,
        retryable: bool,
    },

    #[error("加密与握手错误 [{code}]: {message}")]
    Crypto { code: String, message: String },

    #[error("协议解析错误 [{code}]: {message}")]
    Protocol { code: String, message: String },

    #[error("主机身份指纹不匹配: 预期 {expected}, 实际 {actual}")]
    HostFingerprintMismatch { expected: String, actual: String },

    #[error("RPC 调用失败 [{code}]: {message}")]
    Rpc {
        code: String,
        message: String,
        retryable: bool,
    },

    #[error("未登录或凭证已失效: {0}")]
    NotAuthenticated(String),

    #[error("连接已关闭: {0}")]
    Disconnected(String),

    #[error("操作超时: {0}")]
    Timeout(String),
}

pub type Result<T> = std::result::Result<T, DshError>;
