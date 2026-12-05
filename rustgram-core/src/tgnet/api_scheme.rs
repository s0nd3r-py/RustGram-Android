//! Complete port of `TMessagesProj/jni/tgnet/ApiScheme.h` & `ApiScheme.cpp`.

use super::buffers::{NativeByteBuffer, TlObject};
use super::TgNetError;

pub const VECTOR_CONSTRUCTOR: u32 = 0x1cb5c415;

pub(crate) fn read_vector_count(
    stream: &mut NativeByteBuffer,
    min_item_bytes: usize,
) -> Result<usize, TgNetError> {
    let magic = stream.read_uint32()?;
    if magic != VECTOR_CONSTRUCTOR {
        return Err(TgNetError::InvalidConstructor(magic));
    }
    let count = stream.read_int32()?;
    if count < 0 {
        return Err(TgNetError::BufferUnderflow("negative vector count"));
    }
    let count = count as usize;
    if min_item_bytes > 0 && count > stream.remaining() / min_item_bytes {
        return Err(TgNetError::BufferUnderflow("vector count exceeds remaining bytes"));
    }
    Ok(count)
}

pub(crate) fn write_vector_header(stream: &mut NativeByteBuffer, len: usize) -> Result<(), TgNetError> {
    stream.write_uint32(VECTOR_CONSTRUCTOR)?;
    stream.write_int32(len as i32)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TlBool {
    True,
    False,
}

impl TlBool {
    pub const TRUE_CONSTRUCTOR: u32 = 0x9972_75b5;
    pub const FALSE_CONSTRUCTOR: u32 = 0xbc79_9737;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        let _ = stream;
        match constructor {
            Self::TRUE_CONSTRUCTOR => Ok(Self::True),
            Self::FALSE_CONSTRUCTOR => Ok(Self::False),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }

    pub fn as_bool(self) -> bool {
        matches!(self, Self::True)
    }
}

impl TlObject for TlBool {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::True => stream.write_uint32(Self::TRUE_CONSTRUCTOR),
            Self::False => stream.write_uint32(Self::FALSE_CONSTRUCTOR),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlDcOption {
    pub flags: i32,
    pub ipv6: bool,
    pub media_only: bool,
    pub tcpo_only: bool,
    pub cdn: bool,
    pub is_static: bool,
    pub this_port_only: bool,
    pub force_try_ipv6: bool,
    pub id: i32,
    pub ip_address: String,
    pub port: i32,
    pub secret: Option<Vec<u8>>,
}

impl TlDcOption {
    pub const CONSTRUCTOR: u32 = 0x18b7a10d;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Self::read_params(stream)
    }

    pub fn read_params(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        let flags = stream.read_int32()?;
        let ipv6 = (flags & 1) != 0;
        let media_only = (flags & 2) != 0;
        let tcpo_only = (flags & 4) != 0;
        let cdn = (flags & 8) != 0;
        let is_static = (flags & 16) != 0;
        let this_port_only = (flags & 32) != 0;
        let force_try_ipv6 = (flags & 16384) != 0;
        let id = stream.read_int32()?;
        let ip_address = stream.read_string()?;
        let port = stream.read_int32()?;
        let secret = if (flags & 1024) != 0 {
            Some(stream.read_byte_array()?)
        } else {
            None
        };
        Ok(Self {
            flags,
            ipv6,
            media_only,
            tcpo_only,
            cdn,
            is_static,
            this_port_only,
            force_try_ipv6,
            id,
            ip_address,
            port,
            secret,
        })
    }

    pub fn computed_flags(&self) -> i32 {
        let mut flags = self.flags;
        flags = if self.ipv6 { flags | 1 } else { flags & !1 };
        flags = if self.media_only { flags | 2 } else { flags & !2 };
        flags = if self.tcpo_only { flags | 4 } else { flags & !4 };
        flags = if self.cdn { flags | 8 } else { flags & !8 };
        flags = if self.is_static { flags | 16 } else { flags & !16 };
        flags = if self.this_port_only { flags | 32 } else { flags & !32 };
        flags = if self.force_try_ipv6 { flags | 16384 } else { flags & !16384 };
        flags
    }
}

impl TlObject for TlDcOption {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        let flags = self.computed_flags();
        stream.write_int32(flags)?;
        stream.write_int32(self.id)?;
        stream.write_string(&self.ip_address)?;
        stream.write_int32(self.port)?;
        if (flags & 1024) != 0 {
            stream.write_byte_array(self.secret.as_deref().unwrap_or(&[]))?;
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlCdnPublicKey {
    pub dc_id: i32,
    pub public_key: String,
}

impl TlCdnPublicKey {
    pub const CONSTRUCTOR: u32 = 0xc982eaba;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Ok(Self {
            dc_id: stream.read_int32()?,
            public_key: stream.read_string()?,
        })
    }
}

impl TlObject for TlCdnPublicKey {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int32(self.dc_id)?;
        stream.write_string(&self.public_key)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlCdnConfig {
    pub public_keys: Vec<TlCdnPublicKey>,
}

impl TlCdnConfig {
    pub const CONSTRUCTOR: u32 = 0x5725e40a;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Self::read_params(stream)
    }

    pub fn read_params(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        let count = read_vector_count(stream, 8)?;
        let mut public_keys = Vec::with_capacity(count);
        for _ in 0..count {
            let c = stream.read_uint32()?;
            public_keys.push(TlCdnPublicKey::deserialize(stream, c)?);
        }
        Ok(Self { public_keys })
    }
}

impl TlObject for TlCdnConfig {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        write_vector_header(stream, self.public_keys.len())?;
        for k in &self.public_keys {
            k.serialize_to_stream(stream)?;
        }
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct TlHelpGetCdnConfig;

impl TlHelpGetCdnConfig {
    pub const CONSTRUCTOR: u32 = 0x52029342;
}

impl TlObject for TlHelpGetCdnConfig {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Reaction {
    Empty,
    CustomEmoji { document_id: i64 },
    Emoji { emoticon: String },
}

impl Reaction {
    pub const EMPTY_CONSTRUCTOR: u32 = 0x79f5d419;
    pub const CUSTOM_EMOJI_CONSTRUCTOR: u32 = 0x8935fc73;
    pub const EMOJI_CONSTRUCTOR: u32 = 0x1b2286b8;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::EMPTY_CONSTRUCTOR => Ok(Self::Empty),
            Self::CUSTOM_EMOJI_CONSTRUCTOR => Ok(Self::CustomEmoji {
                document_id: stream.read_int64()?,
            }),
            Self::EMOJI_CONSTRUCTOR => Ok(Self::Emoji {
                emoticon: stream.read_string()?,
            }),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for Reaction {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::Empty => stream.write_uint32(Self::EMPTY_CONSTRUCTOR),
            Self::CustomEmoji { document_id } => {
                stream.write_uint32(Self::CUSTOM_EMOJI_CONSTRUCTOR)?;
                stream.write_int64(*document_id)
            }
            Self::Emoji { emoticon } => {
                stream.write_uint32(Self::EMOJI_CONSTRUCTOR)?;
                stream.write_string(emoticon)
            }
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct TlConfig {
    pub flags: i32,
    pub date: i32,
    pub expires: i32,
    pub test_mode: bool,
    pub this_dc: i32,
    pub dc_options: Vec<TlDcOption>,
    pub dc_txt_domain_name: String,
    pub chat_size_max: i32,
    pub megagroup_size_max: i32,
    pub forwarded_count_max: i32,
    pub online_update_period_ms: i32,
    pub offline_blur_timeout_ms: i32,
    pub offline_idle_timeout_ms: i32,
    pub online_cloud_timeout_ms: i32,
    pub notify_cloud_delay_ms: i32,
    pub notify_default_delay_ms: i32,
    pub push_chat_period_ms: i32,
    pub push_chat_limit: i32,
    pub edit_time_limit: i32,
    pub revoke_time_limit: i32,
    pub revoke_pm_time_limit: i32,
    pub rating_e_decay: i32,
    pub stickers_recent_limit: i32,
    pub channels_read_media_period: i32,
    pub tmp_sessions: i32,
    pub call_receive_timeout_ms: i32,
    pub call_ring_timeout_ms: i32,
    pub call_connect_timeout_ms: i32,
    pub call_packet_timeout_ms: i32,
    pub me_url_prefix: String,
    pub autoupdate_url_prefix: String,
    pub gif_search_username: String,
    pub venue_search_username: String,
    pub img_search_username: String,
    pub static_maps_provider: String,
    pub caption_length_max: i32,
    pub message_length_max: i32,
    pub webfile_dc_id: i32,
    pub suggested_lang_code: String,
    pub lang_pack_version: i32,
    pub base_lang_pack_version: i32,
    pub reactions_default: Option<Reaction>,
    pub autologin_token: String,
}

impl TlConfig {
    pub const CONSTRUCTOR: u32 = 0xcc1a241e;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Self::read_params(stream)
    }

    pub fn read_params(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        let mut cfg = Self::default();
        cfg.flags = stream.read_int32()?;
        cfg.date = stream.read_int32()?;
        cfg.expires = stream.read_int32()?;
        cfg.test_mode = stream.read_bool()?;
        cfg.this_dc = stream.read_int32()?;

        let count = read_vector_count(stream, 12)?;
        cfg.dc_options = Vec::with_capacity(count);
        for _ in 0..count {
            let c = stream.read_uint32()?;
            cfg.dc_options.push(TlDcOption::deserialize(stream, c)?);
        }

        cfg.dc_txt_domain_name = stream.read_string()?;
        cfg.chat_size_max = stream.read_int32()?;
        cfg.megagroup_size_max = stream.read_int32()?;
        cfg.forwarded_count_max = stream.read_int32()?;
        cfg.online_update_period_ms = stream.read_int32()?;
        cfg.offline_blur_timeout_ms = stream.read_int32()?;
        cfg.offline_idle_timeout_ms = stream.read_int32()?;
        cfg.online_cloud_timeout_ms = stream.read_int32()?;
        cfg.notify_cloud_delay_ms = stream.read_int32()?;
        cfg.notify_default_delay_ms = stream.read_int32()?;
        cfg.push_chat_period_ms = stream.read_int32()?;
        cfg.push_chat_limit = stream.read_int32()?;
        cfg.edit_time_limit = stream.read_int32()?;
        cfg.revoke_time_limit = stream.read_int32()?;
        cfg.revoke_pm_time_limit = stream.read_int32()?;
        cfg.rating_e_decay = stream.read_int32()?;
        cfg.stickers_recent_limit = stream.read_int32()?;
        cfg.channels_read_media_period = stream.read_int32()?;
        if (cfg.flags & 1) != 0 {
            cfg.tmp_sessions = stream.read_int32()?;
        }
        cfg.call_receive_timeout_ms = stream.read_int32()?;
        cfg.call_ring_timeout_ms = stream.read_int32()?;
        cfg.call_connect_timeout_ms = stream.read_int32()?;
        cfg.call_packet_timeout_ms = stream.read_int32()?;
        cfg.me_url_prefix = stream.read_string()?;
        if (cfg.flags & 128) != 0 {
            cfg.autoupdate_url_prefix = stream.read_string()?;
        }
        if (cfg.flags & 512) != 0 {
            cfg.gif_search_username = stream.read_string()?;
        }
        if (cfg.flags & 1024) != 0 {
            cfg.venue_search_username = stream.read_string()?;
        }
        if (cfg.flags & 2048) != 0 {
            cfg.img_search_username = stream.read_string()?;
        }
        if (cfg.flags & 4096) != 0 {
            cfg.static_maps_provider = stream.read_string()?;
        }
        cfg.caption_length_max = stream.read_int32()?;
        cfg.message_length_max = stream.read_int32()?;
        cfg.webfile_dc_id = stream.read_int32()?;
        if (cfg.flags & 4) != 0 {
            cfg.suggested_lang_code = stream.read_string()?;
            cfg.lang_pack_version = stream.read_int32()?;
            cfg.base_lang_pack_version = stream.read_int32()?;
        }
        if (cfg.flags & 32768) != 0 {
            let c = stream.read_uint32()?;
            cfg.reactions_default = Some(Reaction::deserialize(stream, c)?);
        }
        if (cfg.flags & 65536) != 0 {
            cfg.autologin_token = stream.read_string()?;
        }
        Ok(cfg)
    }
}

impl TlObject for TlConfig {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int32(self.flags)?;
        stream.write_int32(self.date)?;
        stream.write_int32(self.expires)?;
        stream.write_bool(self.test_mode)?;
        stream.write_int32(self.this_dc)?;
        write_vector_header(stream, self.dc_options.len())?;
        for opt in &self.dc_options {
            opt.serialize_to_stream(stream)?;
        }
        stream.write_string(&self.dc_txt_domain_name)?;
        stream.write_int32(self.chat_size_max)?;
        stream.write_int32(self.megagroup_size_max)?;
        stream.write_int32(self.forwarded_count_max)?;
        stream.write_int32(self.online_update_period_ms)?;
        stream.write_int32(self.offline_blur_timeout_ms)?;
        stream.write_int32(self.offline_idle_timeout_ms)?;
        stream.write_int32(self.online_cloud_timeout_ms)?;
        stream.write_int32(self.notify_cloud_delay_ms)?;
        stream.write_int32(self.notify_default_delay_ms)?;
        stream.write_int32(self.push_chat_period_ms)?;
        stream.write_int32(self.push_chat_limit)?;
        stream.write_int32(self.edit_time_limit)?;
        stream.write_int32(self.revoke_time_limit)?;
        stream.write_int32(self.revoke_pm_time_limit)?;
        stream.write_int32(self.rating_e_decay)?;
        stream.write_int32(self.stickers_recent_limit)?;
        stream.write_int32(self.channels_read_media_period)?;
        if (self.flags & 1) != 0 {
            stream.write_int32(self.tmp_sessions)?;
        }
        stream.write_int32(self.call_receive_timeout_ms)?;
        stream.write_int32(self.call_ring_timeout_ms)?;
        stream.write_int32(self.call_connect_timeout_ms)?;
        stream.write_int32(self.call_packet_timeout_ms)?;
        stream.write_string(&self.me_url_prefix)?;
        if (self.flags & 128) != 0 {
            stream.write_string(&self.autoupdate_url_prefix)?;
        }
        if (self.flags & 512) != 0 {
            stream.write_string(&self.gif_search_username)?;
        }
        if (self.flags & 1024) != 0 {
            stream.write_string(&self.venue_search_username)?;
        }
        if (self.flags & 2048) != 0 {
            stream.write_string(&self.img_search_username)?;
        }
        if (self.flags & 4096) != 0 {
            stream.write_string(&self.static_maps_provider)?;
        }
        stream.write_int32(self.caption_length_max)?;
        stream.write_int32(self.message_length_max)?;
        stream.write_int32(self.webfile_dc_id)?;
        if (self.flags & 4) != 0 {
            stream.write_string(&self.suggested_lang_code)?;
            stream.write_int32(self.lang_pack_version)?;
            stream.write_int32(self.base_lang_pack_version)?;
        }
        if (self.flags & 32768) != 0 {
            if let Some(ref reaction) = self.reactions_default {
                reaction.serialize_to_stream(stream)?;
            }
        }
        if (self.flags & 65536) != 0 {
            stream.write_string(&self.autologin_token)?;
        }
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct TlHelpGetConfig;

impl TlHelpGetConfig {
    pub const CONSTRUCTOR: u32 = 0xc4f9186b;
}

impl TlObject for TlHelpGetConfig {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlAccountRegisterDevice {
    pub token_type: i32,
    pub token: String,
}

impl TlAccountRegisterDevice {
    pub const CONSTRUCTOR: u32 = 0x637ea878;
}

impl TlObject for TlAccountRegisterDevice {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int32(self.token_type)?;
        stream.write_string(&self.token)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum UserStatus {
    Offline { expires: i32 },
    Empty,
    Online { expires: i32 },
    Recently { flags: u32, by_me: bool },
    LastWeek { flags: u32, by_me: bool },
    LastMonth { flags: u32, by_me: bool },
    RecentlyLayer171,
    LastWeekLayer171,
    LastMonthLayer171,
    Hidden,
}

impl UserStatus {
    pub const OFFLINE_CONSTRUCTOR: u32 = 0x008c703f;
    pub const EMPTY_CONSTRUCTOR: u32 = 0x09d05049;
    pub const ONLINE_CONSTRUCTOR: u32 = 0xedb93949;
    pub const RECENTLY_CONSTRUCTOR: u32 = 0x7b197dc8;
    pub const LAST_WEEK_CONSTRUCTOR: u32 = 0x541a1d1a;
    pub const LAST_MONTH_CONSTRUCTOR: u32 = 0x65899777;
    pub const RECENTLY_L171_CONSTRUCTOR: u32 = 0xe26f42f1;
    pub const LAST_WEEK_L171_CONSTRUCTOR: u32 = 0x07bf09fc;
    pub const LAST_MONTH_L171_CONSTRUCTOR: u32 = 0x77ebc742;
    pub const HIDDEN_CONSTRUCTOR: u32 = 0xcf7d64b1;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::OFFLINE_CONSTRUCTOR => Ok(Self::Offline {
                expires: stream.read_int32()?,
            }),
            Self::EMPTY_CONSTRUCTOR => Ok(Self::Empty),
            Self::ONLINE_CONSTRUCTOR => Ok(Self::Online {
                expires: stream.read_int32()?,
            }),
            Self::RECENTLY_CONSTRUCTOR => {
                let flags = stream.read_uint32()?;
                Ok(Self::Recently {
                    flags,
                    by_me: (flags & 1) != 0,
                })
            }
            Self::LAST_WEEK_CONSTRUCTOR => {
                let flags = stream.read_uint32()?;
                Ok(Self::LastWeek {
                    flags,
                    by_me: (flags & 1) != 0,
                })
            }
            Self::LAST_MONTH_CONSTRUCTOR => {
                let flags = stream.read_uint32()?;
                Ok(Self::LastMonth {
                    flags,
                    by_me: (flags & 1) != 0,
                })
            }
            Self::RECENTLY_L171_CONSTRUCTOR => Ok(Self::RecentlyLayer171),
            Self::LAST_WEEK_L171_CONSTRUCTOR => Ok(Self::LastWeekLayer171),
            Self::LAST_MONTH_L171_CONSTRUCTOR => Ok(Self::LastMonthLayer171),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for UserStatus {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::Offline { expires } => {
                stream.write_uint32(Self::OFFLINE_CONSTRUCTOR)?;
                stream.write_int32(*expires)
            }
            Self::Empty => stream.write_uint32(Self::EMPTY_CONSTRUCTOR),
            Self::Online { expires } => {
                stream.write_uint32(Self::ONLINE_CONSTRUCTOR)?;
                stream.write_int32(*expires)
            }
            Self::Recently { flags, by_me } => {
                stream.write_uint32(Self::RECENTLY_CONSTRUCTOR)?;
                let f = if *by_me { flags | 1 } else { flags & !1 };
                stream.write_uint32(f)
            }
            Self::LastWeek { flags, by_me } => {
                stream.write_uint32(Self::LAST_WEEK_CONSTRUCTOR)?;
                let f = if *by_me { flags | 1 } else { flags & !1 };
                stream.write_uint32(f)
            }
            Self::LastMonth { flags, by_me } => {
                stream.write_uint32(Self::LAST_MONTH_CONSTRUCTOR)?;
                let f = if *by_me { flags | 1 } else { flags & !1 };
                stream.write_uint32(f)
            }
            Self::RecentlyLayer171 => stream.write_uint32(Self::RECENTLY_L171_CONSTRUCTOR),
            Self::LastWeekLayer171 => stream.write_uint32(Self::LAST_WEEK_L171_CONSTRUCTOR),
            Self::LastMonthLayer171 => stream.write_uint32(Self::LAST_MONTH_L171_CONSTRUCTOR),
            Self::Hidden => stream.write_uint32(Self::HIDDEN_CONSTRUCTOR),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlFileLocationToBeDeprecated {
    pub volume_id: i64,
    pub local_id: i32,
}

impl TlFileLocationToBeDeprecated {
    pub const CONSTRUCTOR: u32 = 0xbc7fc6cd;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Ok(Self {
            volume_id: stream.read_int64()?,
            local_id: stream.read_int32()?,
        })
    }
}

impl TlObject for TlFileLocationToBeDeprecated {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.volume_id)?;
        stream.write_int32(self.local_id)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum UserProfilePhoto {
    Empty,
    Photo {
        flags: i32,
        has_video: bool,
        photo_id: i64,
        stripped_thumb: Option<Vec<u8>>,
        dc_id: i32,
    },
}

impl UserProfilePhoto {
    pub const EMPTY_CONSTRUCTOR: u32 = 0x4f11bae1;
    pub const PHOTO_CONSTRUCTOR: u32 = 0x82d1f706;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::EMPTY_CONSTRUCTOR => Ok(Self::Empty),
            Self::PHOTO_CONSTRUCTOR => {
                let flags = stream.read_int32()?;
                let has_video = (flags & 1) != 0;
                let photo_id = stream.read_int64()?;
                let stripped_thumb = if (flags & 2) != 0 {
                    Some(stream.read_byte_array()?)
                } else {
                    None
                };
                let dc_id = stream.read_int32()?;
                Ok(Self::Photo {
                    flags,
                    has_video,
                    photo_id,
                    stripped_thumb,
                    dc_id,
                })
            }
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for UserProfilePhoto {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::Empty => stream.write_uint32(Self::EMPTY_CONSTRUCTOR),
            Self::Photo {
                flags,
                has_video,
                photo_id,
                stripped_thumb,
                dc_id,
            } => {
                stream.write_uint32(Self::PHOTO_CONSTRUCTOR)?;
                let f = if *has_video { flags | 1 } else { flags & !1 };
                stream.write_int32(f)?;
                stream.write_int64(*photo_id)?;
                if (f & 2) != 0 {
                    stream.write_byte_array(stripped_thumb.as_deref().unwrap_or(&[]))?;
                }
                stream.write_int32(*dc_id)
            }
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlRestrictionReason {
    pub platform: String,
    pub reason: String,
    pub text: String,
}

impl TlRestrictionReason {
    pub const CONSTRUCTOR: u32 = 0xd072acb4;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Ok(Self {
            platform: stream.read_string()?,
            reason: stream.read_string()?,
            text: stream.read_string()?,
        })
    }
}

impl TlObject for TlRestrictionReason {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_string(&self.platform)?;
        stream.write_string(&self.reason)?;
        stream.write_string(&self.text)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlRecentStory {
    pub flags: i32,
    pub is_live: bool,
    pub max_id: i32,
}

impl TlRecentStory {
    pub const CONSTRUCTOR: u32 = 0x711d692d;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let flags = stream.read_int32()?;
        let is_live = (flags & 1) != 0;
        let max_id = if (flags & 2) != 0 {
            stream.read_int32()?
        } else {
            0
        };
        Ok(Self {
            flags,
            is_live,
            max_id,
        })
    }
}

impl TlObject for TlRecentStory {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        let f = if self.is_live {
            self.flags | 1
        } else {
            self.flags & !1
        };
        stream.write_int32(f)?;
        if (f & 2) != 0 {
            stream.write_int32(self.max_id)?;
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlUsername {
    pub flags: i32,
    pub editable: bool,
    pub active: bool,
    pub username: String,
}

impl TlUsername {
    pub const CONSTRUCTOR: u32 = 0xb4073647;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let flags = stream.read_int32()?;
        Ok(Self {
            flags,
            editable: (flags & 1) != 0,
            active: (flags & 2) != 0,
            username: stream.read_string()?,
        })
    }
}

impl TlObject for TlUsername {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        let mut f = if self.editable { self.flags | 1 } else { self.flags & !1 };
        f = if self.active { f | 2 } else { f & !2 };
        stream.write_int32(f)?;
        stream.write_string(&self.username)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum PeerColor {
    PeerColor {
        flags: i32,
        color: i32,
        background_emoji_id: i64,
    },
    Collectible {
        flags: i32,
        collectible_id: i64,
        gift_emoji_id: i64,
        background_emoji_id: i64,
        accent_color: i32,
        colors: Vec<i32>,
        dark_accent_color: i32,
        dark_colors: Vec<i32>,
    },
}

impl PeerColor {
    pub const PEER_COLOR_CONSTRUCTOR: u32 = 0xb54b5acf;
    pub const COLLECTIBLE_CONSTRUCTOR: u32 = 0xb9c0639a;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::PEER_COLOR_CONSTRUCTOR => {
                let flags = stream.read_int32()?;
                let color = if (flags & 1) != 0 { stream.read_int32()? } else { 0 };
                let background_emoji_id = if (flags & 2) != 0 { stream.read_int64()? } else { 0 };
                Ok(Self::PeerColor {
                    flags,
                    color,
                    background_emoji_id,
                })
            }
            Self::COLLECTIBLE_CONSTRUCTOR => {
                let flags = stream.read_int32()?;
                let collectible_id = stream.read_int64()?;
                let gift_emoji_id = stream.read_int64()?;
                let background_emoji_id = stream.read_int64()?;
                let accent_color = stream.read_int32()?;
                let count = read_vector_count(stream, 4)?;
                let mut colors = Vec::with_capacity(count);
                for _ in 0..count {
                    colors.push(stream.read_int32()?);
                }
                let dark_accent_color = if (flags & 1) != 0 { stream.read_int32()? } else { 0 };
                let dark_colors = if (flags & 2) != 0 {
                    let dc_count = read_vector_count(stream, 4)?;
                    let mut v = Vec::with_capacity(dc_count);
                    for _ in 0..dc_count {
                        v.push(stream.read_int32()?);
                    }
                    v
                } else {
                    Vec::new()
                };
                Ok(Self::Collectible {
                    flags,
                    collectible_id,
                    gift_emoji_id,
                    background_emoji_id,
                    accent_color,
                    colors,
                    dark_accent_color,
                    dark_colors,
                })
            }
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for PeerColor {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::PeerColor {
                flags,
                color,
                background_emoji_id,
            } => {
                stream.write_uint32(Self::PEER_COLOR_CONSTRUCTOR)?;
                stream.write_int32(*flags)?;
                if (flags & 1) != 0 {
                    stream.write_int32(*color)?;
                }
                if (flags & 2) != 0 {
                    stream.write_int64(*background_emoji_id)?;
                }
                Ok(())
            }
            Self::Collectible {
                flags,
                collectible_id,
                gift_emoji_id,
                background_emoji_id,
                accent_color,
                colors,
                dark_accent_color,
                dark_colors,
            } => {
                stream.write_uint32(Self::COLLECTIBLE_CONSTRUCTOR)?;
                stream.write_int32(*flags)?;
                stream.write_int64(*collectible_id)?;
                stream.write_int64(*gift_emoji_id)?;
                stream.write_int64(*background_emoji_id)?;
                stream.write_int32(*accent_color)?;
                write_vector_header(stream, colors.len())?;
                for c in colors {
                    stream.write_int32(*c)?;
                }
                if (flags & 1) != 0 {
                    stream.write_int32(*dark_accent_color)?;
                }
                if (flags & 2) != 0 {
                    write_vector_header(stream, dark_colors.len())?;
                    for c in dark_colors {
                        stream.write_int32(*c)?;
                    }
                }
                Ok(())
            }
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum EmojiStatus {
    Empty,
    Status {
        flags: i32,
        document_id: i64,
        until: i32,
    },
    Layer197 { document_id: i64 },
    UntilLayer197 { document_id: i64, until: i32 },
    Collectible {
        flags: i32,
        collectible_id: i64,
        document_id: i64,
        title: String,
        slug: String,
        pattern_document_id: i64,
        center_color: i32,
        edge_color: i32,
        pattern_color: i32,
        text_color: i32,
        until: i32,
    },
    InputCollectible {
        flags: i32,
        collectible_id: i64,
        until: i32,
    },
}

impl EmojiStatus {
    pub const EMPTY_CONSTRUCTOR: u32 = 0x2de11aae;
    pub const STATUS_CONSTRUCTOR: u32 = 0xe7ff068a;
    pub const LAYER197_CONSTRUCTOR: u32 = 0x929b619d;
    pub const UNTIL_L197_CONSTRUCTOR: u32 = 0xfa30a8c7;
    pub const COLLECTIBLE_CONSTRUCTOR: u32 = 0x7184603b;
    pub const INPUT_COLLECTIBLE_CONSTRUCTOR: u32 = 0x07141dbf;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::EMPTY_CONSTRUCTOR => Ok(Self::Empty),
            Self::STATUS_CONSTRUCTOR => {
                let flags = stream.read_int32()?;
                let document_id = stream.read_int64()?;
                let until = if (flags & 1) != 0 { stream.read_int32()? } else { 0 };
                Ok(Self::Status {
                    flags,
                    document_id,
                    until,
                })
            }
            Self::LAYER197_CONSTRUCTOR => Ok(Self::Layer197 {
                document_id: stream.read_int64()?,
            }),
            Self::UNTIL_L197_CONSTRUCTOR => Ok(Self::UntilLayer197 {
                document_id: stream.read_int64()?,
                until: stream.read_int32()?,
            }),
            Self::COLLECTIBLE_CONSTRUCTOR => {
                let flags = stream.read_int32()?;
                let collectible_id = stream.read_int64()?;
                let document_id = stream.read_int64()?;
                let title = stream.read_string()?;
                let slug = stream.read_string()?;
                let pattern_document_id = stream.read_int64()?;
                let center_color = stream.read_int32()?;
                let edge_color = stream.read_int32()?;
                let pattern_color = stream.read_int32()?;
                let text_color = stream.read_int32()?;
                let until = if (flags & 1) != 0 { stream.read_int32()? } else { 0 };
                Ok(Self::Collectible {
                    flags,
                    collectible_id,
                    document_id,
                    title,
                    slug,
                    pattern_document_id,
                    center_color,
                    edge_color,
                    pattern_color,
                    text_color,
                    until,
                })
            }
            Self::INPUT_COLLECTIBLE_CONSTRUCTOR => {
                let flags = stream.read_int32()?;
                let collectible_id = stream.read_int64()?;
                let until = if (flags & 1) != 0 { stream.read_int32()? } else { 0 };
                Ok(Self::InputCollectible {
                    flags,
                    collectible_id,
                    until,
                })
            }
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for EmojiStatus {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::Empty => stream.write_uint32(Self::EMPTY_CONSTRUCTOR),
            Self::Status {
                flags,
                document_id,
                until,
            } => {
                stream.write_uint32(Self::STATUS_CONSTRUCTOR)?;
                stream.write_int32(*flags)?;
                stream.write_int64(*document_id)?;
                if (flags & 1) != 0 {
                    stream.write_int32(*until)?;
                }
                Ok(())
            }
            Self::Layer197 { document_id } => {
                stream.write_uint32(Self::LAYER197_CONSTRUCTOR)?;
                stream.write_int64(*document_id)
            }
            Self::UntilLayer197 { document_id, until } => {
                stream.write_uint32(Self::UNTIL_L197_CONSTRUCTOR)?;
                stream.write_int64(*document_id)?;
                stream.write_int32(*until)
            }
            Self::Collectible {
                flags,
                collectible_id,
                document_id,
                title,
                slug,
                pattern_document_id,
                center_color,
                edge_color,
                pattern_color,
                text_color,
                until,
            } => {
                stream.write_uint32(Self::COLLECTIBLE_CONSTRUCTOR)?;
                stream.write_int32(*flags)?;
                stream.write_int64(*collectible_id)?;
                stream.write_int64(*document_id)?;
                stream.write_string(title)?;
                stream.write_string(slug)?;
                stream.write_int64(*pattern_document_id)?;
                stream.write_int32(*center_color)?;
                stream.write_int32(*edge_color)?;
                stream.write_int32(*pattern_color)?;
                stream.write_int32(*text_color)?;
                if (flags & 1) != 0 {
                    stream.write_int32(*until)?;
                }
                Ok(())
            }
            Self::InputCollectible {
                flags,
                collectible_id,
                until,
            } => {
                stream.write_uint32(Self::INPUT_COLLECTIBLE_CONSTRUCTOR)?;
                stream.write_int32(*flags)?;
                stream.write_int64(*collectible_id)?;
                if (flags & 1) != 0 {
                    stream.write_int32(*until)?;
                }
                Ok(())
            }
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct TlUserData {
    pub id: i64,
    pub flags: i32,
    pub flags2: i32,
    pub access_hash: i64,
    pub first_name: String,
    pub last_name: String,
    pub username: String,
    pub phone: String,
    pub photo: Option<UserProfilePhoto>,
    pub status: Option<UserStatus>,
    pub bot_info_version: i32,
    pub restriction_reason: Vec<TlRestrictionReason>,
    pub bot_inline_placeholder: String,
    pub lang_code: String,
    pub emoji_status: Option<EmojiStatus>,
    pub usernames: Vec<TlUsername>,
    pub stories_max_id: Option<TlRecentStory>,
    pub color: Option<PeerColor>,
    pub profile_color: Option<PeerColor>,
    pub bot_active_users: i32,
    pub bot_verification_icon: i64,
    pub send_paid_messages_stars: i64,
    pub linked_community_id: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum UserLayer {
    Empty,
    Current,
    Layer227,
    Layer216,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlUser {
    pub layer: UserLayer,
    pub data: TlUserData,
}

impl TlUser {
    pub const EMPTY_CONSTRUCTOR: u32 = 0xd3bc4b7a;
    pub const CURRENT_CONSTRUCTOR: u32 = 0xb1b8cc83;
    pub const LAYER227_CONSTRUCTOR: u32 = 0x31774388;
    pub const LAYER216_CONSTRUCTOR: u32 = 0x020b1422;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        let layer = match constructor {
            Self::EMPTY_CONSTRUCTOR => {
                let mut data = TlUserData::default();
                data.id = stream.read_int64()?;
                return Ok(Self {
                    layer: UserLayer::Empty,
                    data,
                });
            }
            Self::CURRENT_CONSTRUCTOR => UserLayer::Current,
            Self::LAYER227_CONSTRUCTOR => UserLayer::Layer227,
            Self::LAYER216_CONSTRUCTOR => UserLayer::Layer216,
            other => return Err(TgNetError::InvalidConstructor(other)),
        };

        let mut d = TlUserData::default();
        d.flags = stream.read_int32()?;
        d.flags2 = stream.read_int32()?;
        d.id = stream.read_int64()?;
        if (d.flags & 1) != 0 {
            d.access_hash = stream.read_int64()?;
        }
        if (d.flags & 2) != 0 {
            d.first_name = stream.read_string()?;
        }
        if (d.flags & 4) != 0 {
            d.last_name = stream.read_string()?;
        }
        if (d.flags & 8) != 0 {
            d.username = stream.read_string()?;
        }
        if (d.flags & 16) != 0 {
            d.phone = stream.read_string()?;
        }
        if (d.flags & 32) != 0 {
            let c = stream.read_uint32()?;
            d.photo = Some(UserProfilePhoto::deserialize(stream, c)?);
        }
        if (d.flags & 64) != 0 {
            let c = stream.read_uint32()?;
            d.status = Some(UserStatus::deserialize(stream, c)?);
        }
        if (d.flags & 16384) != 0 {
            d.bot_info_version = stream.read_int32()?;
        }
        if (d.flags & 262144) != 0 {
            let count = read_vector_count(stream, 8)?;
            for _ in 0..count {
                let c = stream.read_uint32()?;
                d.restriction_reason.push(TlRestrictionReason::deserialize(stream, c)?);
            }
        }
        if (d.flags & 524288) != 0 {
            d.bot_inline_placeholder = stream.read_string()?;
        }
        if (d.flags & 4194304) != 0 {
            d.lang_code = stream.read_string()?;
        }
        if (d.flags & 1073741824) != 0 {
            let c = stream.read_uint32()?;
            d.emoji_status = Some(EmojiStatus::deserialize(stream, c)?);
        }
        if (d.flags2 & 1) != 0 {
            let count = read_vector_count(stream, 8)?;
            for _ in 0..count {
                let c = stream.read_uint32()?;
                d.usernames.push(TlUsername::deserialize(stream, c)?);
            }
        }
        if (d.flags2 & 32) != 0 {
            if layer == UserLayer::Layer216 {
                d.stories_max_id = Some(TlRecentStory {
                    flags: 2,
                    is_live: false,
                    max_id: stream.read_int32()?,
                });
            } else {
                let c = stream.read_uint32()?;
                d.stories_max_id = Some(TlRecentStory::deserialize(stream, c)?);
            }
        }
        if (d.flags2 & 256) != 0 {
            let c = stream.read_uint32()?;
            d.color = Some(PeerColor::deserialize(stream, c)?);
        }
        if (d.flags2 & 512) != 0 {
            let c = stream.read_uint32()?;
            d.profile_color = Some(PeerColor::deserialize(stream, c)?);
        }
        if (d.flags2 & 4096) != 0 {
            d.bot_active_users = stream.read_int32()?;
        }
        if (d.flags2 & 16384) != 0 {
            d.bot_verification_icon = stream.read_int64()?;
        }
        if (d.flags2 & 32768) != 0 {
            d.send_paid_messages_stars = stream.read_int64()?;
        }
        if layer == UserLayer::Current && (d.flags2 & 2097152) != 0 {
            d.linked_community_id = stream.read_int64()?;
        }
        Ok(Self { layer, data: d })
    }
}

impl TlObject for TlUser {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        let d = &self.data;
        let constructor = match self.layer {
            UserLayer::Empty => {
                stream.write_uint32(Self::EMPTY_CONSTRUCTOR)?;
                return stream.write_int64(d.id);
            }
            UserLayer::Current => Self::CURRENT_CONSTRUCTOR,
            UserLayer::Layer227 => Self::LAYER227_CONSTRUCTOR,
            UserLayer::Layer216 => Self::LAYER216_CONSTRUCTOR,
        };
        stream.write_uint32(constructor)?;
        stream.write_int32(d.flags)?;
        stream.write_int32(d.flags2)?;
        stream.write_int64(d.id)?;
        if (d.flags & 1) != 0 {
            stream.write_int64(d.access_hash)?;
        }
        if (d.flags & 2) != 0 {
            stream.write_string(&d.first_name)?;
        }
        if (d.flags & 4) != 0 {
            stream.write_string(&d.last_name)?;
        }
        if (d.flags & 8) != 0 {
            stream.write_string(&d.username)?;
        }
        if (d.flags & 16) != 0 {
            stream.write_string(&d.phone)?;
        }
        if (d.flags & 32) != 0 {
            if let Some(ref p) = d.photo {
                p.serialize_to_stream(stream)?;
            }
        }
        if (d.flags & 64) != 0 {
            if let Some(ref s) = d.status {
                s.serialize_to_stream(stream)?;
            }
        }
        if (d.flags & 16384) != 0 {
            stream.write_int32(d.bot_info_version)?;
        }
        if (d.flags & 262144) != 0 {
            write_vector_header(stream, d.restriction_reason.len())?;
            for r in &d.restriction_reason {
                r.serialize_to_stream(stream)?;
            }
        }
        if (d.flags & 524288) != 0 {
            stream.write_string(&d.bot_inline_placeholder)?;
        }
        if (d.flags & 4194304) != 0 {
            stream.write_string(&d.lang_code)?;
        }
        if (d.flags & 1073741824) != 0 {
            if let Some(ref e) = d.emoji_status {
                e.serialize_to_stream(stream)?;
            }
        }
        if (d.flags2 & 1) != 0 {
            write_vector_header(stream, d.usernames.len())?;
            for u in &d.usernames {
                u.serialize_to_stream(stream)?;
            }
        }
        if (d.flags2 & 32) != 0 {
            if self.layer == UserLayer::Layer216 {
                stream.write_int32(d.stories_max_id.as_ref().map_or(0, |s| s.max_id))?;
            } else if let Some(ref s) = d.stories_max_id {
                s.serialize_to_stream(stream)?;
            }
        }
        if (d.flags2 & 256) != 0 {
            if let Some(ref c) = d.color {
                c.serialize_to_stream(stream)?;
            }
        }
        if (d.flags2 & 512) != 0 {
            if let Some(ref c) = d.profile_color {
                c.serialize_to_stream(stream)?;
            }
        }
        if (d.flags2 & 4096) != 0 {
            stream.write_int32(d.bot_active_users)?;
        }
        if (d.flags2 & 16384) != 0 {
            stream.write_int64(d.bot_verification_icon)?;
        }
        if (d.flags2 & 32768) != 0 {
            stream.write_int64(d.send_paid_messages_stars)?;
        }
        if self.layer == UserLayer::Current && (d.flags2 & 2097152) != 0 {
            stream.write_int64(d.linked_community_id)?;
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum InputPeer {
    SelfPeer,
    User { user_id: i64, access_hash: i64 },
    Chat { chat_id: i64 },
    UserFromMessage { peer: Box<InputPeer>, msg_id: i32, user_id: i64 },
    ChannelFromMessage { peer: Box<InputPeer>, msg_id: i32, channel_id: i64 },
    Channel { channel_id: i64, access_hash: i64 },
    Empty,
}

impl InputPeer {
    pub const SELF_CONSTRUCTOR: u32 = 0x7da07ec9;
    pub const USER_CONSTRUCTOR: u32 = 0xdde8a54c;
    pub const CHAT_CONSTRUCTOR: u32 = 0x35a95cb9;
    pub const USER_FROM_MESSAGE_CONSTRUCTOR: u32 = 0xa87b0a1c;
    pub const CHANNEL_FROM_MESSAGE_CONSTRUCTOR: u32 = 0xbd2a0840;
    pub const CHANNEL_CONSTRUCTOR: u32 = 0x27bcbbfc;
    pub const EMPTY_CONSTRUCTOR: u32 = 0x7f3b18ea;

    pub fn deserialize(
        stream: &mut NativeByteBuffer,
        constructor: u32,
        depth: usize,
    ) -> Result<Self, TgNetError> {
        if depth >= super::defines::MAX_DESERIALIZE_DEPTH {
            return Err(TgNetError::MaxDepthExceeded);
        }
        match constructor {
            Self::SELF_CONSTRUCTOR => Ok(Self::SelfPeer),
            Self::USER_CONSTRUCTOR => Ok(Self::User {
                user_id: stream.read_int64()?,
                access_hash: stream.read_int64()?,
            }),
            Self::CHAT_CONSTRUCTOR => Ok(Self::Chat {
                chat_id: stream.read_int64()?,
            }),
            Self::USER_FROM_MESSAGE_CONSTRUCTOR => {
                let c = stream.read_uint32()?;
                let peer = Box::new(Self::deserialize(stream, c, depth + 1)?);
                let msg_id = stream.read_int32()?;
                let user_id = stream.read_int64()?;
                Ok(Self::UserFromMessage { peer, msg_id, user_id })
            }
            Self::CHANNEL_FROM_MESSAGE_CONSTRUCTOR => {
                let c = stream.read_uint32()?;
                let peer = Box::new(Self::deserialize(stream, c, depth + 1)?);
                let msg_id = stream.read_int32()?;
                let channel_id = stream.read_int64()?;
                Ok(Self::ChannelFromMessage { peer, msg_id, channel_id })
            }
            Self::CHANNEL_CONSTRUCTOR => Ok(Self::Channel {
                channel_id: stream.read_int64()?,
                access_hash: stream.read_int64()?,
            }),
            Self::EMPTY_CONSTRUCTOR => Ok(Self::Empty),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for InputPeer {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::SelfPeer => stream.write_uint32(Self::SELF_CONSTRUCTOR),
            Self::User { user_id, access_hash } => {
                stream.write_uint32(Self::USER_CONSTRUCTOR)?;
                stream.write_int64(*user_id)?;
                stream.write_int64(*access_hash)
            }
            Self::Chat { chat_id } => {
                stream.write_uint32(Self::CHAT_CONSTRUCTOR)?;
                stream.write_int64(*chat_id)
            }
            Self::UserFromMessage { peer, msg_id, user_id } => {
                stream.write_uint32(Self::USER_FROM_MESSAGE_CONSTRUCTOR)?;
                peer.serialize_to_stream(stream)?;
                stream.write_int32(*msg_id)?;
                stream.write_int64(*user_id)
            }
            Self::ChannelFromMessage { peer, msg_id, channel_id } => {
                stream.write_uint32(Self::CHANNEL_FROM_MESSAGE_CONSTRUCTOR)?;
                peer.serialize_to_stream(stream)?;
                stream.write_int32(*msg_id)?;
                stream.write_int64(*channel_id)
            }
            Self::Channel { channel_id, access_hash } => {
                stream.write_uint32(Self::CHANNEL_CONSTRUCTOR)?;
                stream.write_int64(*channel_id)?;
                stream.write_int64(*access_hash)
            }
            Self::Empty => stream.write_uint32(Self::EMPTY_CONSTRUCTOR),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum InputUser {
    SelfUser,
    User { user_id: i64, access_hash: i64 },
    Empty,
    FromMessage { peer: Box<InputPeer>, msg_id: i32, user_id: i64 },
}

impl InputUser {
    pub const SELF_CONSTRUCTOR: u32 = 0xf7c1b13f;
    pub const USER_CONSTRUCTOR: u32 = 0xf21158c6;
    pub const EMPTY_CONSTRUCTOR: u32 = 0xb98886cf;
    pub const FROM_MESSAGE_CONSTRUCTOR: u32 = 0x1da448e2;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::SELF_CONSTRUCTOR => Ok(Self::SelfUser),
            Self::USER_CONSTRUCTOR => Ok(Self::User {
                user_id: stream.read_int64()?,
                access_hash: stream.read_int64()?,
            }),
            Self::EMPTY_CONSTRUCTOR => Ok(Self::Empty),
            Self::FROM_MESSAGE_CONSTRUCTOR => {
                let c = stream.read_uint32()?;
                let peer = Box::new(InputPeer::deserialize(stream, c, 0)?);
                let msg_id = stream.read_int32()?;
                let user_id = stream.read_int64()?;
                Ok(Self::FromMessage { peer, msg_id, user_id })
            }
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for InputUser {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::SelfUser => stream.write_uint32(Self::SELF_CONSTRUCTOR),
            Self::User { user_id, access_hash } => {
                stream.write_uint32(Self::USER_CONSTRUCTOR)?;
                stream.write_int64(*user_id)?;
                stream.write_int64(*access_hash)
            }
            Self::Empty => stream.write_uint32(Self::EMPTY_CONSTRUCTOR),
            Self::FromMessage { peer, msg_id, user_id } => {
                stream.write_uint32(Self::FROM_MESSAGE_CONSTRUCTOR)?;
                peer.serialize_to_stream(stream)?;
                stream.write_int32(*msg_id)?;
                stream.write_int64(*user_id)
            }
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum MessageEntity {
    TextUrl { offset: i32, length: i32, url: String },
    BotCommand { offset: i32, length: i32 },
    Email { offset: i32, length: i32 },
    Pre { offset: i32, length: i32, language: String },
    Unknown { offset: i32, length: i32 },
    Url { offset: i32, length: i32 },
    Italic { offset: i32, length: i32 },
    Mention { offset: i32, length: i32 },
    MentionName { offset: i32, length: i32, user_id: i64 },
    InputMentionName { offset: i32, length: i32, user_id: InputUser },
    Cashtag { offset: i32, length: i32 },
    Bold { offset: i32, length: i32 },
    Hashtag { offset: i32, length: i32 },
    Code { offset: i32, length: i32 },
    Strike { offset: i32, length: i32 },
    BlockquoteLayer180 { offset: i32, length: i32 },
    Blockquote { flags: i32, offset: i32, length: i32 },
    Underline { offset: i32, length: i32 },
    Phone { offset: i32, length: i32 },
}

impl MessageEntity {
    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            0x76a6d327 => Ok(Self::TextUrl {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
                url: stream.read_string()?,
            }),
            0x6cef8ac7 => Ok(Self::BotCommand {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x64e475c2 => Ok(Self::Email {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x73924be0 => Ok(Self::Pre {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
                language: stream.read_string()?,
            }),
            0xbb92ba95 => Ok(Self::Unknown {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x6ed02538 => Ok(Self::Url {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x826f8b60 => Ok(Self::Italic {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0xfa04579d => Ok(Self::Mention {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0xdc7b1140 => Ok(Self::MentionName {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
                user_id: stream.read_int64()?,
            }),
            0x208e68c9 => {
                let offset = stream.read_int32()?;
                let length = stream.read_int32()?;
                let c = stream.read_uint32()?;
                let user_id = InputUser::deserialize(stream, c)?;
                Ok(Self::InputMentionName { offset, length, user_id })
            }
            0x4c4e743f => Ok(Self::Cashtag {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0xbd610bc9 => Ok(Self::Bold {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x6f635b0d => Ok(Self::Hashtag {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x28a20571 => Ok(Self::Code {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0xbf0693d4 => Ok(Self::Strike {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x020df5d0 => Ok(Self::BlockquoteLayer180 {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0xf1ccaaac => Ok(Self::Blockquote {
                flags: stream.read_int32()?,
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x9c4e7e8b => Ok(Self::Underline {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            0x9b69e34b => Ok(Self::Phone {
                offset: stream.read_int32()?,
                length: stream.read_int32()?,
            }),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for MessageEntity {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::TextUrl { offset, length, url } => {
                stream.write_uint32(0x76a6d327)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)?;
                stream.write_string(url)
            }
            Self::BotCommand { offset, length } => {
                stream.write_uint32(0x6cef8ac7)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Email { offset, length } => {
                stream.write_uint32(0x64e475c2)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Pre { offset, length, language } => {
                stream.write_uint32(0x73924be0)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)?;
                stream.write_string(language)
            }
            Self::Unknown { offset, length } => {
                stream.write_uint32(0xbb92ba95)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Url { offset, length } => {
                stream.write_uint32(0x6ed02538)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Italic { offset, length } => {
                stream.write_uint32(0x826f8b60)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Mention { offset, length } => {
                stream.write_uint32(0xfa04579d)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::MentionName { offset, length, user_id } => {
                stream.write_uint32(0xdc7b1140)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)?;
                stream.write_int64(*user_id)
            }
            Self::InputMentionName { offset, length, user_id } => {
                stream.write_uint32(0x208e68c9)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)?;
                user_id.serialize_to_stream(stream)
            }
            Self::Cashtag { offset, length } => {
                stream.write_uint32(0x4c4e743f)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Bold { offset, length } => {
                stream.write_uint32(0xbd610bc9)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Hashtag { offset, length } => {
                stream.write_uint32(0x6f635b0d)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Code { offset, length } => {
                stream.write_uint32(0x28a20571)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Strike { offset, length } => {
                stream.write_uint32(0xbf0693d4)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::BlockquoteLayer180 { offset, length } => {
                stream.write_uint32(0x020df5d0)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Blockquote { flags, offset, length } => {
                stream.write_uint32(0xf1ccaaac)?;
                stream.write_int32(*flags)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Underline { offset, length } => {
                stream.write_uint32(0x9c4e7e8b)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
            Self::Phone { offset, length } => {
                stream.write_uint32(0x9b69e34b)?;
                stream.write_int32(*offset)?;
                stream.write_int32(*length)
            }
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlDataJson {
    pub data: String,
}

impl TlDataJson {
    pub const CONSTRUCTOR: u32 = 0x7d748d04;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Ok(Self {
            data: stream.read_string()?,
        })
    }
}

impl TlObject for TlDataJson {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_string(&self.data)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlHelpTermsOfService {
    pub flags: i32,
    pub popup: bool,
    pub id: TlDataJson,
    pub text: String,
    pub entities: Vec<MessageEntity>,
    pub min_age_confirm: i32,
}

impl TlHelpTermsOfService {
    pub const CONSTRUCTOR: u32 = 0x780a0310;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let flags = stream.read_int32()?;
        let popup = (flags & 1) != 0;
        let id_c = stream.read_uint32()?;
        let id = TlDataJson::deserialize(stream, id_c)?;
        let text = stream.read_string()?;
        let count = read_vector_count(stream, 8)?;
        let mut entities = Vec::with_capacity(count);
        for _ in 0..count {
            let c = stream.read_uint32()?;
            entities.push(MessageEntity::deserialize(stream, c)?);
        }
        let min_age_confirm = if (flags & 2) != 0 {
            stream.read_int32()?
        } else {
            0
        };
        Ok(Self {
            flags,
            popup,
            id,
            text,
            entities,
            min_age_confirm,
        })
    }
}

impl TlObject for TlHelpTermsOfService {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        let f = if self.popup {
            self.flags | 1
        } else {
            self.flags & !1
        };
        stream.write_int32(f)?;
        self.id.serialize_to_stream(stream)?;
        stream.write_string(&self.text)?;
        write_vector_header(stream, self.entities.len())?;
        for e in &self.entities {
            e.serialize_to_stream(stream)?;
        }
        if (f & 2) != 0 {
            stream.write_int32(self.min_age_confirm)?;
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum AuthAuthorization {
    SignUpRequired {
        flags: i32,
        terms_of_service: Option<TlHelpTermsOfService>,
    },
    Authorization {
        flags: i32,
        otherwise_relogin_days: i32,
        tmp_sessions: i32,
        future_auth_token: Option<Vec<u8>>,
        user: TlUser,
    },
}

impl AuthAuthorization {
    pub const SIGN_UP_REQUIRED_CONSTRUCTOR: u32 = 0x44747e9a;
    pub const AUTHORIZATION_CONSTRUCTOR: u32 = 0x2ea2c0d4;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::SIGN_UP_REQUIRED_CONSTRUCTOR => {
                let flags = stream.read_int32()?;
                let terms_of_service = if (flags & 1) != 0 {
                    let c = stream.read_uint32()?;
                    Some(TlHelpTermsOfService::deserialize(stream, c)?)
                } else {
                    None
                };
                Ok(Self::SignUpRequired {
                    flags,
                    terms_of_service,
                })
            }
            Self::AUTHORIZATION_CONSTRUCTOR => {
                let flags = stream.read_int32()?;
                let otherwise_relogin_days = if (flags & 2) != 0 { stream.read_int32()? } else { 0 };
                let tmp_sessions = if (flags & 1) != 0 { stream.read_int32()? } else { 0 };
                let future_auth_token = if (flags & 4) != 0 {
                    Some(stream.read_byte_array()?)
                } else {
                    None
                };
                let uc = stream.read_uint32()?;
                let user = TlUser::deserialize(stream, uc)?;
                Ok(Self::Authorization {
                    flags,
                    otherwise_relogin_days,
                    tmp_sessions,
                    future_auth_token,
                    user,
                })
            }
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for AuthAuthorization {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::SignUpRequired {
                flags,
                terms_of_service,
            } => {
                stream.write_uint32(Self::SIGN_UP_REQUIRED_CONSTRUCTOR)?;
                stream.write_int32(*flags)?;
                if (flags & 1) != 0 {
                    if let Some(ref tos) = terms_of_service {
                        tos.serialize_to_stream(stream)?;
                    }
                }
                Ok(())
            }
            Self::Authorization {
                flags,
                tmp_sessions,
                user,
                ..
            } => {
                stream.write_uint32(Self::AUTHORIZATION_CONSTRUCTOR)?;
                stream.write_int32(*flags)?;
                if (flags & 1) != 0 {
                    stream.write_int32(*tmp_sessions)?;
                }
                user.serialize_to_stream(stream)
            }
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlAuthExportedAuthorization {
    pub id: i64,
    pub bytes: Vec<u8>,
}

impl TlAuthExportedAuthorization {
    pub const CONSTRUCTOR: u32 = 0xb434e2b8;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Ok(Self {
            id: stream.read_int64()?,
            bytes: stream.read_byte_array()?,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlAuthExportAuthorization {
    pub dc_id: i32,
}

impl TlAuthExportAuthorization {
    pub const CONSTRUCTOR: u32 = 0xe5bfffcd;
}

impl TlObject for TlAuthExportAuthorization {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int32(self.dc_id)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlAuthImportAuthorization {
    pub id: i64,
    pub bytes: Vec<u8>,
}

impl TlAuthImportAuthorization {
    pub const CONSTRUCTOR: u32 = 0xa57a7dad;
}

impl TlObject for TlAuthImportAuthorization {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.id)?;
        stream.write_byte_array(&self.bytes)
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct TlUpdatesTooLong;

impl TlUpdatesTooLong {
    pub const CONSTRUCTOR: u32 = 0xe317af7e;
}

impl TlObject for TlUpdatesTooLong {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)
    }
}
