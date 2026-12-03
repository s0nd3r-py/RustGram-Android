use thiserror::Error;

#[derive(Debug, Error, uniffi::Error)]
pub enum RustGramError {
    #[error("Storage error: {reason}")]
    Storage { reason: String },
    #[error("Network error: {reason}")]
    Network { reason: String },
    #[error("Crypto error: {reason}")]
    Crypto { reason: String },
    #[error("Protocol error: {reason}")]
    Protocol { reason: String },
    #[error("IO error: {reason}")]
    Io { reason: String },
    #[error("Runtime error: {reason}")]
    Runtime { reason: String },
    #[error("Invalid argument: {reason}")]
    InvalidArgument { reason: String },
}

impl From<std::io::Error> for RustGramError {
    fn from(err: std::io::Error) -> Self {
        Self::Io {
            reason: err.to_string(),
        }
    }
}

impl From<rusqlite::Error> for RustGramError {
    fn from(err: rusqlite::Error) -> Self {
        Self::Storage {
            reason: err.to_string(),
        }
    }
}

pub type RustResult<T> = Result<T, RustGramError>;
