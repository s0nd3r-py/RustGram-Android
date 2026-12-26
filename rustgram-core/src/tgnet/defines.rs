//! Constants, enums, address structures, and download budget tracking mirrored from
//! `TMessagesProj/jni/tgnet/Defines.h` and `DownloadRequestBudget.h`.

use std::collections::BTreeMap;

pub const USE_DEBUG_SESSION: bool = false;
pub const READ_BUFFER_SIZE: usize = 1024 * 1024 * 2;
pub const MAX_DESERIALIZE_DEPTH: usize = 16;
pub const PFS_ENABLED: bool = true;
pub const DEFAULT_DATACENTER_ID: u32 = i32::MAX as u32;
pub const DC_UPDATE_TIME: i32 = 60 * 60;
pub const TEMP_AUTH_KEY_EXPIRE_TIME: i32 = 24 * 60 * 60;
pub const PROXY_CONNECTIONS_COUNT: usize = 4;
pub const DOWNLOAD_CONNECTIONS_COUNT: usize = 8;
pub const UPLOAD_CONNECTIONS_COUNT: usize = 8;
pub const CONNECTION_BACKGROUND_KEEP_TIME: i64 = 10_000;
pub const MAX_ACCOUNT_COUNT: usize = 21;

pub const USE_IPV4_ONLY: i32 = 0;
pub const USE_IPV6_ONLY: i32 = 1;
pub const USE_IPV4_IPV6_RANDOM: i32 = 2;

pub const NETWORK_TYPE_MOBILE: i32 = 0;
pub const NETWORK_TYPE_WIFI: i32 = 1;
pub const NETWORK_TYPE_ROAMING: i32 = 2;

#[repr(u32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum ConnectionType {
    Generic = 1,
    Download = 2,
    Upload = 4,
    Push = 8,
    Temp = 16,
    Proxy = 32,
    GenericMedia = 64,
}

impl ConnectionType {
    pub const ALL_CONNECTION_TYPES: u32 =
        Self::Generic as u32 | Self::Download as u32 | Self::Upload as u32;

    pub fn from_raw(raw: u32) -> Option<Self> {
        match raw {
            1 => Some(Self::Generic),
            2 => Some(Self::Download),
            4 => Some(Self::Upload),
            8 => Some(Self::Push),
            16 => Some(Self::Temp),
            32 => Some(Self::Proxy),
            64 => Some(Self::GenericMedia),
            _ => None,
        }
    }

    /// Java passes `(index << 16) | baseType` for numbered download/upload sockets.
    pub fn base_type(raw: u32) -> Option<Self> {
        Self::from_raw(raw & 0xffff)
    }

    pub fn is_media(self) -> bool {
        matches!(self, Self::Download | Self::GenericMedia)
    }
}

pub mod tcp_address_flag {
    pub const IPV6: i32 = 1;
    pub const DOWNLOAD: i32 = 2;
    pub const O: i32 = 4;
    pub const CDN: i32 = 8;
    pub const STATIC: i32 = 16;
    pub const TEMP: i32 = 2048;
}

#[repr(i32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConnectionState {
    Connecting = 1,
    WaitingForNetwork = 2,
    Connected = 3,
    ConnectingViaProxy = 4,
}

#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum HandshakeType {
    Perm = 0,
    Temp = 1,
    MediaTemp = 2,
    Current = 3,
    All = 4,
}

pub mod request_flag {
    pub const ENABLE_UNAUTHORIZED: u32 = 1;
    pub const FAIL_ON_SERVER_ERRORS: u32 = 2;
    pub const CAN_COMPRESS: u32 = 4;
    pub const WITHOUT_LOGIN: u32 = 8;
    pub const TRY_DIFFERENT_DC: u32 = 16;
    pub const FORCE_DOWNLOAD: u32 = 32;
    pub const INVOKE_AFTER: u32 = 64;
    pub const NEED_QUICK_ACK: u32 = 128;
    pub const USE_UNBOUND_KEY: u32 = 256;
    pub const RESEND_AFTER: u32 = 512;
    pub const IGNORE_FLOOD_WAIT: u32 = 1024;
    pub const LISTEN_AFTER_CANCEL: u32 = 2048;
    pub const IS_CANCEL: u32 = 32768;
    pub const FAIL_ON_SERVER_ERRORS_EXCEPT_FLOOD_WAIT: u32 = 65536;
    pub const SMALL_DOWNLOAD: u32 = 131072;
    pub const DOWNLOAD_BYTE_BUDGET: u32 = 262144;
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TcpAddress {
    pub address: String,
    pub flags: i32,
    pub port: i32,
    pub secret: String,
}

impl TcpAddress {
    pub fn new(address: impl Into<String>, port: i32, flags: i32, secret: impl Into<String>) -> Self {
        Self {
            address: address.into(),
            flags,
            port,
            secret: secret.into(),
        }
    }
}

/// Rebuilt from running requests on each scheduling pass, so cancellation,
/// retries and DC migration cannot leak reservations.
#[derive(Debug, Clone)]
pub struct DownloadRequestBudget {
    limit: u32,
    used: BTreeMap<(u32, bool), u64>,
}

impl DownloadRequestBudget {
    pub fn new(premium: bool) -> Self {
        Self {
            limit: (if premium { 16 } else { 8 }) * 1024 * 1024,
            used: BTreeMap::new(),
        }
    }

    pub fn account(&mut self, dc: u32, small: bool, bytes: u32) {
        *self.used.entry((dc, small)).or_insert(0) += u64::from(bytes);
    }

    pub fn can_fit(&self, bytes: u32) -> bool {
        bytes <= self.limit
    }

    pub fn acquire(&mut self, dc: u32, small: bool, bytes: u32) -> bool {
        if bytes == 0 {
            return true;
        }
        let current = self.used.entry((dc, small)).or_insert(0);
        let limit = u64::from(self.limit);
        let bytes = u64::from(bytes);
        if bytes > limit || *current > limit - bytes {
            return false;
        }
        *current += bytes;
        true
    }
}

#[inline]
pub fn char2int(input: u8) -> i32 {
    match input {
        b'0'..=b'9' => i32::from(input - b'0'),
        b'A'..=b'F' => i32::from(input - b'A' + 10),
        b'a'..=b'f' => i32::from(input - b'a' + 10),
        _ => 0,
    }
}
