//! Host fixture module shells; exports and compute are extracted from production.
#![allow(dead_code, unused_imports)]

mod controller;
mod jni_buffers;
mod jni_storage;
mod jni_utilities;
mod mtproto;
mod ndk_media;

// Preserve the error payload used by the extracted AES methods. No error or
// compute path is stubbed; the rest of the app's UniFFI error enum is not needed.
mod error {
    #[derive(Debug)]
    pub enum RustGramError {
        Crypto { reason: String },
    }
    pub type RustResult<T> = Result<T, RustGramError>;
}
