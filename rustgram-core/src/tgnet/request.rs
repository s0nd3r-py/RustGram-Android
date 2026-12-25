//! RPC request lifecycle, typed wrapper chain, and proxy check metadata
//! mirrored from `TMessagesProj/jni/tgnet/Request.cpp` & `ProxyCheckInfo.h`.

use std::collections::HashSet;
use std::sync::{Arc, Mutex};

use super::api_scheme::{
    TlAccountRegisterDevice, TlAuthExportAuthorization, TlAuthImportAuthorization,
    TlHelpGetCdnConfig, TlHelpGetConfig,
};
use super::buffers::{BuffersStorage, NativeByteBuffer, PooledBuffer, TlObject};
use super::defines::{request_flag, ConnectionType, PFS_ENABLED};
use super::mtproto_scheme::{
    InitConnection, InvokeWithGooglePlayIntegrity, InvokeWithLayer, InvokeWithReCaptcha, JsonValue,
    TlAuthBindTempAuthKey, TlDestroySession, TlError, TlGetFutureSalts, TlGzipPacked,
    TlInputClientProxy, TlInvokeAfterMsg, TlJsonObjectValue, TlPing, TlPingDelayDisconnect,
    TlRpcDropAnswer,
};
use super::TgNetError;

pub type InternalCompleteFn = Box<dyn FnOnce(Result<PooledBuffer, TlError>, i32, i64, i64, u32) + Send>;

pub enum RequestCallback {
    Java {
        on_complete: bool,
        on_quick_ack: bool,
        on_write_to_socket: bool,
    },
    Internal(Option<InternalCompleteFn>),
    None,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum InternalRequestKind {
    HelpGetConfig,
    HelpGetCdnConfig,
    AccountRegisterDevice,
    AuthExportAuthorization(u32),
    AuthImportAuthorization,
    AuthBindTempAuthKey,
    RpcDropAnswer,
    GetFutureSalts,
    Ping,
    PingDelayDisconnect,
    DestroySession,
}

/// Typed TL payload tree supporting zero-allocation layer/captcha/gzip wrapping and unwrapping.
pub enum RpcPayload {
    ApiRaw(Vec<u8>),
    HelpGetConfig,
    HelpGetCdnConfig,
    AccountRegisterDevice(TlAccountRegisterDevice),
    AuthExportAuthorization(TlAuthExportAuthorization),
    AuthImportAuthorization(TlAuthImportAuthorization),
    AuthBindTempAuthKey(TlAuthBindTempAuthKey),
    RpcDropAnswer(TlRpcDropAnswer),
    GetFutureSalts(TlGetFutureSalts),
    Ping(TlPing),
    PingDelayDisconnect(TlPingDelayDisconnect),
    DestroySession(TlDestroySession),
    GzipPacked {
        compressed: Vec<u8>,
        original: Box<RpcPayload>,
    },
    InvokeWithLayer {
        layer: i32,
        query: Box<RpcPayload>,
    },
    InvokeWithGooglePlayIntegrity {
        nonce: String,
        token: String,
        query: Box<RpcPayload>,
    },
    InvokeWithReCaptcha {
        token: String,
        query: Box<RpcPayload>,
    },
    InitConnection {
        flags: i32,
        api_id: i32,
        device_model: String,
        system_version: String,
        app_version: String,
        system_lang_code: String,
        lang_pack: String,
        lang_code: String,
        proxy: Option<TlInputClientProxy>,
        params: Vec<TlJsonObjectValue>,
        query: Box<RpcPayload>,
    },
}

impl RpcPayload {
    pub fn is_need_layer(&self) -> bool {
        match self {
            Self::ApiRaw(_)
            | Self::HelpGetConfig
            | Self::HelpGetCdnConfig
            | Self::AccountRegisterDevice(_)
            | Self::AuthExportAuthorization(_)
            | Self::AuthImportAuthorization(_) => true,
            Self::InvokeWithLayer { query, .. }
            | Self::InvokeWithGooglePlayIntegrity { query, .. }
            | Self::InvokeWithReCaptcha { query, .. }
            | Self::InitConnection { query, .. } => query.is_need_layer(),
            Self::GzipPacked { original, .. } => original.is_need_layer(),
            _ => false,
        }
    }

    pub fn internal_kind(&self) -> Option<InternalRequestKind> {
        match self {
            Self::ApiRaw(_) => None,
            Self::HelpGetConfig => Some(InternalRequestKind::HelpGetConfig),
            Self::HelpGetCdnConfig => Some(InternalRequestKind::HelpGetCdnConfig),
            Self::AccountRegisterDevice(_) => Some(InternalRequestKind::AccountRegisterDevice),
            Self::AuthExportAuthorization(v) => {
                Some(InternalRequestKind::AuthExportAuthorization(v.dc_id as u32))
            }
            Self::AuthImportAuthorization(_) => Some(InternalRequestKind::AuthImportAuthorization),
            Self::AuthBindTempAuthKey(_) => Some(InternalRequestKind::AuthBindTempAuthKey),
            Self::RpcDropAnswer(_) => Some(InternalRequestKind::RpcDropAnswer),
            Self::GetFutureSalts(_) => Some(InternalRequestKind::GetFutureSalts),
            Self::Ping(_) => Some(InternalRequestKind::Ping),
            Self::PingDelayDisconnect(_) => Some(InternalRequestKind::PingDelayDisconnect),
            Self::DestroySession(_) => Some(InternalRequestKind::DestroySession),
            Self::GzipPacked { original, .. } => original.internal_kind(),
            Self::InvokeWithLayer { query, .. }
            | Self::InvokeWithGooglePlayIntegrity { query, .. }
            | Self::InvokeWithReCaptcha { query, .. }
            | Self::InitConnection { query, .. } => query.internal_kind(),
        }
    }

    /// Mirrors `removeCaptchaWrappers` from `ConnectionsManager.cpp:2285`.
    pub fn remove_captcha_wrappers(self) -> Self {
        match self {
            Self::InvokeWithReCaptcha { query, .. } => query.remove_captcha_wrappers(),
            Self::GzipPacked { original, .. } => original.remove_captcha_wrappers(),
            Self::InvokeWithGooglePlayIntegrity { nonce, token, query } => {
                Self::InvokeWithGooglePlayIntegrity {
                    nonce,
                    token,
                    query: Box::new(query.remove_captcha_wrappers()),
                }
            }
            Self::InvokeWithLayer { layer, query } => Self::InvokeWithLayer {
                layer,
                query: Box::new(query.remove_captcha_wrappers()),
            },
            Self::InitConnection {
                flags,
                api_id,
                device_model,
                system_version,
                app_version,
                system_lang_code,
                lang_pack,
                lang_code,
                proxy,
                params,
                query,
            } => Self::InitConnection {
                flags,
                api_id,
                device_model,
                system_version,
                app_version,
                system_lang_code,
                lang_pack,
                lang_code,
                proxy,
                params,
                query: Box::new(query.remove_captcha_wrappers()),
            },
            other => other,
        }
    }

    pub fn try_compress_if_smaller(&mut self) -> Result<(), TgNetError> {
        let orig_size = self.get_object_size()?;
        let mut raw = BuffersStorage::global().get_free_buffer(orig_size);
        self.serialize_to_stream(&mut raw)?;
        let raw_slice = raw.as_written_slice();
        if raw_slice.is_empty() {
            return Ok(());
        }
        let Ok(compressed) = TlGzipPacked::compress(raw_slice) else {
            return Ok(());
        };
        if compressed.len() + 4 >= raw_slice.len() {
            return Ok(());
        }
        let dummy = std::mem::replace(self, Self::HelpGetConfig);
        *self = Self::GzipPacked {
            compressed,
            original: Box::new(dummy),
        };
        Ok(())
    }

    pub fn serialize_with_invoke_after(&self, invoke_after_msg_id: Option<i64>) -> Result<PooledBuffer, TgNetError> {
        let mut size = self.get_object_size()?;
        if invoke_after_msg_id.is_some() {
            size += 12;
        }
        let mut buf = BuffersStorage::global().get_free_buffer(size);
        if let Some(after_id) = invoke_after_msg_id {
            let wrapper = TlInvokeAfterMsg {
                msg_id: after_id,
                query: self,
            };
            wrapper.serialize_to_stream(&mut buf)?;
        } else {
            self.serialize_to_stream(&mut buf)?;
        }
        buf.flip();
        Ok(buf)
    }
}

impl TlObject for RpcPayload {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::ApiRaw(bytes) => stream.write_bytes(bytes),
            Self::HelpGetConfig => TlHelpGetConfig.serialize_to_stream(stream),
            Self::HelpGetCdnConfig => TlHelpGetCdnConfig.serialize_to_stream(stream),
            Self::AccountRegisterDevice(v) => v.serialize_to_stream(stream),
            Self::AuthExportAuthorization(v) => v.serialize_to_stream(stream),
            Self::AuthImportAuthorization(v) => v.serialize_to_stream(stream),
            Self::AuthBindTempAuthKey(v) => v.serialize_to_stream(stream),
            Self::RpcDropAnswer(v) => v.serialize_to_stream(stream),
            Self::GetFutureSalts(v) => v.serialize_to_stream(stream),
            Self::Ping(v) => v.serialize_to_stream(stream),
            Self::PingDelayDisconnect(v) => v.serialize_to_stream(stream),
            Self::DestroySession(v) => v.serialize_to_stream(stream),
            Self::GzipPacked { compressed, .. } => TlGzipPacked::write_packed(stream, compressed),
            Self::InvokeWithLayer { layer, query } => InvokeWithLayer {
                layer: *layer,
                query: query.as_ref(),
            }
            .serialize_to_stream(stream),
            Self::InvokeWithGooglePlayIntegrity { nonce, token, query } => {
                InvokeWithGooglePlayIntegrity {
                    nonce,
                    token,
                    query: query.as_ref(),
                }
                .serialize_to_stream(stream)
            }
            Self::InvokeWithReCaptcha { token, query } => InvokeWithReCaptcha {
                token,
                query: query.as_ref(),
            }
            .serialize_to_stream(stream),
            Self::InitConnection {
                flags,
                api_id,
                device_model,
                system_version,
                app_version,
                system_lang_code,
                lang_pack,
                lang_code,
                proxy,
                params,
                query,
            } => {
                let json = JsonValue::Object(params.clone());
                InitConnection {
                    flags: *flags,
                    api_id: *api_id,
                    device_model,
                    system_version,
                    app_version,
                    system_lang_code,
                    lang_pack,
                    lang_code,
                    proxy: proxy.as_ref(),
                    params: Some(&json),
                    query: query.as_ref(),
                }
                .serialize_to_stream(stream)
            }
        }
    }
}

// Keep capacity for authentication even when offline work fills the backlog.
// Internal control RPCs never enter through the Java admission path.
const MAX_JAVA_REQUESTS: usize = 2_048;
const LOGIN_RESERVED_REQUESTS: usize = 16;
const MAX_JAVA_BYTES: usize = 64 * 1024 * 1024;
const LOGIN_RESERVED_BYTES: usize = 1024 * 1024;

#[derive(Default)]
pub(super) struct JavaRequestUsage {
    tokens: HashSet<i32>,
    payload_bytes: usize,
}

impl JavaRequestUsage {
    pub(super) fn diagnostics(&self, token: i32) -> (i64, bool) {
        (self.tokens.len() as i64, self.tokens.contains(&token))
    }
}

/// Moves with a request from the command channel through login, retries and
/// late-reply retention. Dropping the last owner releases its original charge.
pub(super) struct JavaRequestLease {
    usage: Arc<Mutex<JavaRequestUsage>>,
    token: i32,
    bytes: usize,
}

impl JavaRequestLease {
    pub(super) fn reserve_with_reason(
        usage: &Arc<Mutex<JavaRequestUsage>>, token: i32, bytes: usize, flags: u32,
    ) -> Result<Self, &'static str> {
        let (slots, capacity) = if flags & request_flag::WITHOUT_LOGIN != 0 {
            (MAX_JAVA_REQUESTS, MAX_JAVA_BYTES)
        } else {
            (MAX_JAVA_REQUESTS - LOGIN_RESERVED_REQUESTS, MAX_JAVA_BYTES - LOGIN_RESERVED_BYTES)
        };
        let mut state = usage.lock().unwrap_or_else(|err| err.into_inner());
        let Some(total) = state.payload_bytes.checked_add(bytes) else {
            log::warn!(
                "tgnet lease reject=bytes_overflow token={token} bytes={bytes} used_bytes={} used_tokens={}",
                state.payload_bytes, state.tokens.len()
            );
            return Err("lease_bytes_overflow");
        };
        if state.tokens.len() >= slots {
            log::warn!(
                "tgnet lease reject=slots token={token} used_tokens={} slots={slots} flags={flags:#x}",
                state.tokens.len()
            );
            return Err("lease_slots");
        }
        if total > capacity {
            log::warn!(
                "tgnet lease reject=bytes token={token} bytes={bytes} total={total} capacity={capacity} used_tokens={}",
                state.tokens.len()
            );
            return Err("lease_bytes");
        }
        if !state.tokens.insert(token) {
            log::warn!(
                "tgnet lease reject=dup_token token={token} used_tokens={} used_bytes={}",
                state.tokens.len(), state.payload_bytes
            );
            return Err("lease_dup_token");
        }
        state.payload_bytes = total;
        Ok(Self { usage: Arc::clone(usage), token, bytes })
    }

    pub(super) fn reserve(
        usage: &Arc<Mutex<JavaRequestUsage>>, token: i32, bytes: usize, flags: u32,
    ) -> Option<Self> {
        Self::reserve_with_reason(usage, token, bytes, flags).ok()
    }
}

impl Drop for JavaRequestLease {
    fn drop(&mut self) {
        // Separate lock from command admission. A failed send can drop its
        // command synchronously while that lock is still held by the caller.
        let mut state = self.usage.lock().unwrap_or_else(|err| err.into_inner());
        state.tokens.remove(&self.token);
        state.payload_bytes -= self.bytes;
    }
}

pub struct Request {
    pub(super) java_lease: Option<JavaRequestLease>,
    pub instance_num: i32,
    pub message_id: i64,
    pub message_seq_no: i32,
    pub datacenter_id: u32,
    pub connection_token: u32,
    // QuickAck belongs to one accepted packet on one socket. Keeping it here
    // also drops missing acknowledgements on normal completion and cleanup.
    pub pending_quick_ack: Option<(u32, u32, i32)>, // (DC, socket generation, ack id)
    pub request_token: i32,
    pub retry_count: u32,
    pub failed_by_salt: bool,
    pub failed_by_flood_wait: i32,
    pub awaiting_integrity_check: bool,
    pub awaiting_captcha_check: bool,
    pub captcha_check_generation: i32,
    pub premium_flood_wait: bool,
    pub connection_type_raw: u32,
    pub request_flags: u32,
    pub download_size: u32,
    pub completed_sent: bool,
    pub completed: bool,
    pub cancelled: bool,
    pub is_init_request: bool,
    pub is_init_media_request: bool,
    pub serialized_length: usize,
    pub start_time: i32,
    pub start_time_millis: i64,
    pub min_start_time: i32,
    pub last_resend_time: i32,
    pub is_resending: bool,
    pub server_failure_count: u32,
    pub disable_clear_callback: bool,
    pub do_not_clear_on_drop: bool,
    pub clear_after: i32,
    pub payload: RpcPayload,
    pub is_api_request: bool,
    pub internal_kind: Option<InternalRequestKind>,
    pub on_bind_init_fn: Option<Box<dyn FnMut(&mut RpcPayload, i64) + Send>>,
    pub callback: RequestCallback,
    pub on_cancel_done: Option<Box<dyn FnOnce() + Send>>,
    responds_to_message_ids: Vec<i64>,
}

impl Request {
    pub fn new(
        instance_num: i32,
        token: i32,
        connection_type_raw: u32,
        flags: u32,
        datacenter_id: u32,
        download_size: u32,
        payload: RpcPayload,
        callback: RequestCallback,
    ) -> Self {
        let is_api_request = matches!(payload, RpcPayload::ApiRaw(_));
        let internal_kind = payload.internal_kind();
        Self {
            java_lease: None,
            instance_num,
            message_id: 0,
            message_seq_no: 0,
            datacenter_id,
            connection_token: 0,
            pending_quick_ack: None,
            request_token: token,
            retry_count: 0,
            failed_by_salt: false,
            failed_by_flood_wait: 0,
            awaiting_integrity_check: false,
            awaiting_captcha_check: false,
            captcha_check_generation: 0,
            premium_flood_wait: false,
            connection_type_raw,
            request_flags: flags,
            download_size,
            completed_sent: false,
            completed: false,
            cancelled: false,
            is_init_request: false,
            is_init_media_request: false,
            serialized_length: 0,
            start_time: 0,
            start_time_millis: 0,
            min_start_time: 0,
            last_resend_time: 0,
            is_resending: false,
            server_failure_count: 0,
            disable_clear_callback: false,
            do_not_clear_on_drop: false,
            clear_after: 0,
            payload,
            is_api_request,
            internal_kind,
            on_bind_init_fn: None,
            callback,
            on_cancel_done: None,
            responds_to_message_ids: Vec::new(),
        }
    }

    pub fn base_connection_type(&self) -> ConnectionType {
        ConnectionType::base_type(self.connection_type_raw).unwrap_or(ConnectionType::Generic)
    }

    pub fn connection_num(&self) -> u8 {
        let raw = ((self.connection_type_raw >> 16) & 0xff) as usize;
        match self.base_connection_type() {
            ConnectionType::Download => (raw % super::defines::DOWNLOAD_CONNECTIONS_COUNT) as u8,
            ConnectionType::Upload => (raw % super::defines::UPLOAD_CONNECTIONS_COUNT) as u8,
            ConnectionType::Proxy => (raw % super::defines::PROXY_CONNECTIONS_COUNT) as u8,
            _ => 0,
        }
    }

    pub fn add_respond_message_id(&mut self, id: i64) {
        self.responds_to_message_ids.push(id);
    }

    pub fn responds_to_message_id(&self, id: i64) -> bool {
        self.message_id == id || self.responds_to_message_ids.contains(&id)
    }

    pub(super) fn arm_cancel_timeout(&mut self, now: i32) {
        self.clear_after = now.saturating_add(25);
    }

    pub(super) fn cancellation_expired(&self, now: i32) -> bool {
        now >= self.clear_after && ((self.cancelled && self.do_not_clear_on_drop)
            || self.internal_kind == Some(InternalRequestKind::RpcDropAnswer))
    }

    pub(super) fn mark_cancelled(&mut self, now: i32) {
        if self.cancelled {
            return;
        }
        self.cancelled = true;
        self.pending_quick_ack = None;
        if (self.request_flags & request_flag::LISTEN_AFTER_CANCEL) != 0 {
            // Start a single grace period even if the server never acknowledges the drop.
            self.do_not_clear_on_drop = true;
            self.arm_cancel_timeout(now);
        }
    }

    pub fn clear(&mut self, reset_time: bool) {
        self.message_id = 0;
        self.message_seq_no = 0;
        self.connection_token = 0;
        self.pending_quick_ack = None;
        if reset_time {
            self.start_time = 0;
            self.min_start_time = 0;
        }
    }

    pub fn has_init_flag(&self) -> bool {
        self.is_init_request || self.is_init_media_request
    }

    pub fn is_media_request(&self) -> bool {
        matches!(
            self.base_connection_type(),
            ConnectionType::GenericMedia | ConnectionType::Download
        )
    }

    pub fn is_cancel_request(&self) -> bool {
        (self.request_flags & request_flag::IS_CANCEL) != 0
    }

    pub fn need_init_request(
        &self,
        has_media_address: bool,
        last_init_version: u32,
        last_init_media_version: u32,
        current_version: u32,
    ) -> bool {
        let media = PFS_ENABLED && self.is_media_request() && has_media_address;
        (!media && last_init_version != current_version)
            || (media && last_init_media_version != current_version)
    }
}

#[cfg(test)]
mod admission_tests {
    use super::*;

    #[test]
    fn offline_payloads_reserve_login_space_and_release_it_on_drop() {
        let usage = Arc::new(Mutex::new(JavaRequestUsage::default()));
        let normal = MAX_JAVA_BYTES - LOGIN_RESERVED_BYTES;
        let media = JavaRequestLease::reserve(&usage, 11, normal, 0).unwrap();
        assert!(JavaRequestLease::reserve(&usage, 12, 1, 0).is_none());
        let login = JavaRequestLease::reserve(&usage, 12, LOGIN_RESERVED_BYTES, request_flag::WITHOUT_LOGIN).unwrap();
        assert!(JavaRequestLease::reserve(&usage, 13, 1, request_flag::WITHOUT_LOGIN).is_none());
        assert!(JavaRequestLease::reserve(&usage, 13, usize::MAX, 0).is_none());
        drop(media);
        drop(login);
        let state = usage.lock().unwrap();
        assert_eq!(state.payload_bytes, 0);
        assert!(state.tokens.is_empty());
    }

    #[test]
    fn tiny_offline_requests_are_bounded_by_count_and_retries_hold_their_lease() {
        let usage = Arc::new(Mutex::new(JavaRequestUsage::default()));
        let leases: Vec<_> = (1..=(MAX_JAVA_REQUESTS - LOGIN_RESERVED_REQUESTS) as i32)
            .map(|token| JavaRequestLease::reserve(&usage, token, 4, 0).unwrap())
            .collect();
        let token = MAX_JAVA_REQUESTS as i32;
        assert!(JavaRequestLease::reserve(&usage, token, 4, 0).is_none());
        let mut req = Request::new(0, token, ConnectionType::Generic as u32, request_flag::WITHOUT_LOGIN,
            2, 0, RpcPayload::ApiRaw(vec![0; 4]), RequestCallback::None);
        req.java_lease = Some(JavaRequestLease::reserve(&usage, token, 4, request_flag::WITHOUT_LOGIN).unwrap());
        drop(leases);
        req.clear(true);
        assert!(JavaRequestLease::reserve(&usage, token, 4, 0).is_none());
        drop(req);
        assert!(JavaRequestLease::reserve(&usage, token, 4, 0).is_some());
    }
}

#[cfg(test)]
mod cancellation_tests {
    use super::*;

    #[test]
    fn late_listener_cancellation_starts_one_bounded_grace_period() {
        let mut request = Request::new(0, 11, ConnectionType::Download as u32,
            request_flag::LISTEN_AFTER_CANCEL, 2, 0, RpcPayload::HelpGetConfig, RequestCallback::None);
        request.mark_cancelled(100);
        assert!(request.cancelled);
        assert!(request.do_not_clear_on_drop);
        assert_eq!(request.clear_after, 125);
        request.mark_cancelled(110);
        request.clear(true);
        assert!(request.cancelled, "retry state reset cannot revive a cancellation");
        assert_eq!(request.clear_after, 125, "repeated cancellation cannot extend retention");
    }

    #[test]
    fn ordinary_cancellation_does_not_retain_a_late_listener() {
        let mut request = Request::new(0, 11, ConnectionType::Generic as u32,
            0, 2, 0, RpcPayload::HelpGetConfig, RequestCallback::None);
        request.mark_cancelled(100);
        assert!(request.cancelled);
        assert!(!request.do_not_clear_on_drop);
        assert_eq!(request.clear_after, 0);
    }
}

#[derive(Clone, Debug)]
pub struct ProxyCheckInfo {
    pub dc_id: u32,
    pub deadline_ms: i64,
    pub connection_num: usize,
    pub request_token: i32,
    pub address: String,
    pub port: u16,
    pub username: String,
    pub password: String,
    pub secret: Vec<u8>,
    pub ping_id: i64,
    pub instance_num: i32,
    pub callback_id: u64,
}
