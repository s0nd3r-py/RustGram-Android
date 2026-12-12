//! Complete port of `TMessagesProj/jni/tgnet/MTProtoScheme.h` & `MTProtoScheme.cpp`.

use std::io::{Read, Write};
use std::net::Ipv4Addr;

use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;

use super::api_scheme::{read_vector_count, write_vector_header, TlUpdatesTooLong};
use super::buffers::{NativeByteBuffer, PooledBuffer, TlObject};
use super::defines::MAX_DESERIALIZE_DEPTH;
use super::TgNetError;

pub struct TlApiRequest {
    pub request: PooledBuffer,
    pub download_size: u32,
}

impl TlObject for TlApiRequest {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_bytes(self.request.as_bytes())
    }
}

pub struct TlApiResponse {
    pub response: PooledBuffer,
}

impl TlApiResponse {
    pub fn read_params_ex(stream: &mut NativeByteBuffer, bytes: usize) -> Result<Self, TgNetError> {
        if bytes < 4 || stream.position() < 4 || bytes - 4 > stream.remaining() {
            return Err(TgNetError::BufferUnderflow("TL_api_response size out of bounds"));
        }
        let start = stream.position() - 4;
        let mut out = PooledBuffer::allocate(bytes);
        out.as_full_bytes_mut()[..bytes].copy_from_slice(&stream.as_bytes()[start..start + bytes]);
        stream.skip(bytes - 4);
        Ok(Self { response: out })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlFutureSalt {
    pub valid_since: i32,
    pub valid_until: i32,
    pub salt: i64,
}

impl TlFutureSalt {
    pub const CONSTRUCTOR: u32 = 0x0949d9dc;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Self::read_params(stream)
    }

    pub fn read_params(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        Ok(Self {
            valid_since: stream.read_int32()?,
            valid_until: stream.read_int32()?,
            salt: stream.read_int64()?,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlFutureSalts {
    pub req_msg_id: i64,
    pub now: i32,
    pub salts: Vec<TlFutureSalt>,
}

impl TlFutureSalts {
    pub const CONSTRUCTOR: u32 = 0xae500895;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Self::read_params(stream)
    }

    pub fn read_params(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        let req_msg_id = stream.read_int64()?;
        let now = stream.read_int32()?;
        // Bare vector count in MTProto TL_future_salts (no Vector constructor).
        let count = stream.read_uint32()? as usize;
        if count > stream.remaining() / 16 {
            return Err(TgNetError::BufferUnderflow("TL_future_salts count"));
        }
        let mut salts = Vec::with_capacity(count);
        for _ in 0..count {
            salts.push(TlFutureSalt::read_params(stream)?);
        }
        Ok(Self {
            req_msg_id,
            now,
            salts,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlMsgsStateInfo {
    pub req_msg_id: i64,
    pub info: Vec<u8>,
}

impl TlMsgsStateInfo {
    pub const CONSTRUCTOR: u32 = 0x04deb57d;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Ok(Self {
            req_msg_id: stream.read_int64()?,
            info: stream.read_byte_array()?,
        })
    }
}

impl TlObject for TlMsgsStateInfo {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.req_msg_id)?;
        stream.write_byte_array(&self.info)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MsgsStateInfo {
    pub req_msg_id: i64,
    pub info: String,
}

impl MsgsStateInfo {
    pub const CONSTRUCTOR: u32 = 0x04deb57d;

    pub fn read_params(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        Ok(Self {
            req_msg_id: stream.read_int64()?,
            info: stream.read_string()?,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ServerDhParams {
    Fail {
        nonce: [u8; 16],
        server_nonce: [u8; 16],
        new_nonce_hash: [u8; 16],
    },
    Ok {
        nonce: [u8; 16],
        server_nonce: [u8; 16],
        encrypted_answer: Vec<u8>,
    },
}

impl ServerDhParams {
    pub const FAIL_CONSTRUCTOR: u32 = 0x79cb045d;
    pub const OK_CONSTRUCTOR: u32 = 0xd0e8075c;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::FAIL_CONSTRUCTOR => {
                let mut nonce = [0u8; 16];
                let mut server_nonce = [0u8; 16];
                let mut new_nonce_hash = [0u8; 16];
                stream.read_bytes_into(&mut nonce)?;
                stream.read_bytes_into(&mut server_nonce)?;
                stream.read_bytes_into(&mut new_nonce_hash)?;
                Ok(Self::Fail {
                    nonce,
                    server_nonce,
                    new_nonce_hash,
                })
            }
            Self::OK_CONSTRUCTOR => {
                let mut nonce = [0u8; 16];
                let mut server_nonce = [0u8; 16];
                stream.read_bytes_into(&mut nonce)?;
                stream.read_bytes_into(&mut server_nonce)?;
                let encrypted_answer = stream.read_byte_array()?;
                Ok(Self::Ok {
                    nonce,
                    server_nonce,
                    encrypted_answer,
                })
            }
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlResPq {
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub pq: Vec<u8>,
    pub server_public_key_fingerprints: Vec<i64>,
}

impl TlResPq {
    pub const CONSTRUCTOR: u32 = 0x05162463;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let mut nonce = [0u8; 16];
        let mut server_nonce = [0u8; 16];
        stream.read_bytes_into(&mut nonce)?;
        stream.read_bytes_into(&mut server_nonce)?;
        let pq = stream.read_byte_array()?;
        let count = read_vector_count(stream, 8)?;
        let mut fingerprints = Vec::with_capacity(count);
        for _ in 0..count {
            fingerprints.push(stream.read_int64()?);
        }
        Ok(Self {
            nonce,
            server_nonce,
            pq,
            server_public_key_fingerprints: fingerprints,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlPQInnerData {
    pub pq: Vec<u8>,
    pub p: Vec<u8>,
    pub q: Vec<u8>,
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub new_nonce: [u8; 32],
}

impl TlPQInnerData {
    pub const CONSTRUCTOR: u32 = 0x83c95aec;
}

impl TlObject for TlPQInnerData {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_byte_array(&self.pq)?;
        stream.write_byte_array(&self.p)?;
        stream.write_byte_array(&self.q)?;
        stream.write_bytes(&self.nonce)?;
        stream.write_bytes(&self.server_nonce)?;
        stream.write_bytes(&self.new_nonce)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlPQInnerDataDc {
    pub pq: Vec<u8>,
    pub p: Vec<u8>,
    pub q: Vec<u8>,
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub new_nonce: [u8; 32],
    pub dc: i32,
}

impl TlPQInnerDataDc {
    pub const CONSTRUCTOR: u32 = 0xa9f55f95;
}

impl TlObject for TlPQInnerDataDc {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_byte_array(&self.pq)?;
        stream.write_byte_array(&self.p)?;
        stream.write_byte_array(&self.q)?;
        stream.write_bytes(&self.nonce)?;
        stream.write_bytes(&self.server_nonce)?;
        stream.write_bytes(&self.new_nonce)?;
        stream.write_int32(self.dc)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlPQInnerDataTemp {
    pub pq: Vec<u8>,
    pub p: Vec<u8>,
    pub q: Vec<u8>,
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub new_nonce: [u8; 32],
    pub expires_in: i32,
}

impl TlPQInnerDataTemp {
    pub const CONSTRUCTOR: u32 = 0x3c6a84d4;
}

impl TlObject for TlPQInnerDataTemp {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_byte_array(&self.pq)?;
        stream.write_byte_array(&self.p)?;
        stream.write_byte_array(&self.q)?;
        stream.write_bytes(&self.nonce)?;
        stream.write_bytes(&self.server_nonce)?;
        stream.write_bytes(&self.new_nonce)?;
        stream.write_int32(self.expires_in)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlPQInnerDataTempDc {
    pub pq: Vec<u8>,
    pub p: Vec<u8>,
    pub q: Vec<u8>,
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub new_nonce: [u8; 32],
    pub dc: i32,
    pub expires_in: i32,
}

impl TlPQInnerDataTempDc {
    pub const CONSTRUCTOR: u32 = 0x56fddf88;
}

impl TlObject for TlPQInnerDataTempDc {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_byte_array(&self.pq)?;
        stream.write_byte_array(&self.p)?;
        stream.write_byte_array(&self.q)?;
        stream.write_bytes(&self.nonce)?;
        stream.write_bytes(&self.server_nonce)?;
        stream.write_bytes(&self.new_nonce)?;
        stream.write_int32(self.dc)?;
        stream.write_int32(self.expires_in)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlBindAuthKeyInner {
    pub nonce: i64,
    pub temp_auth_key_id: i64,
    pub perm_auth_key_id: i64,
    pub temp_session_id: i64,
    pub expires_at: i32,
}

impl TlBindAuthKeyInner {
    pub const CONSTRUCTOR: u32 = 0x75a3f765;
}

impl TlObject for TlBindAuthKeyInner {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.nonce)?;
        stream.write_int64(self.temp_auth_key_id)?;
        stream.write_int64(self.perm_auth_key_id)?;
        stream.write_int64(self.temp_session_id)?;
        stream.write_int32(self.expires_at)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlAuthBindTempAuthKey {
    pub perm_auth_key_id: i64,
    pub nonce: i64,
    pub expires_at: i32,
    pub encrypted_message: Vec<u8>,
}

impl TlAuthBindTempAuthKey {
    pub const CONSTRUCTOR: u32 = 0xcdd42a05;
}

impl TlObject for TlAuthBindTempAuthKey {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.perm_auth_key_id)?;
        stream.write_int64(self.nonce)?;
        stream.write_int32(self.expires_at)?;
        stream.write_byte_array(&self.encrypted_message)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlAuthDropTempAuthKeys {
    pub except_auth_keys: Vec<i64>,
}

impl TlAuthDropTempAuthKeys {
    pub const CONSTRUCTOR: u32 = 0x8e48a188;
}

impl TlObject for TlAuthDropTempAuthKeys {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        write_vector_header(stream, self.except_auth_keys.len())?;
        for k in &self.except_auth_keys {
            stream.write_int64(*k)?;
        }
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlPong {
    pub msg_id: i64,
    pub ping_id: i64,
}

impl TlPong {
    pub const CONSTRUCTOR: u32 = 0x347773c5;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Ok(Self {
            msg_id: stream.read_int64()?,
            ping_id: stream.read_int64()?,
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RpcDropAnswer {
    Unknown,
    Dropped { msg_id: i64, seq_no: i32, bytes: i32 },
    DroppedRunning,
}

impl RpcDropAnswer {
    pub const UNKNOWN_CONSTRUCTOR: u32 = 0x5e2ad36e;
    pub const DROPPED_CONSTRUCTOR: u32 = 0xa43ad8b7;
    pub const DROPPED_RUNNING_CONSTRUCTOR: u32 = 0xcd78e586;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::UNKNOWN_CONSTRUCTOR => Ok(Self::Unknown),
            Self::DROPPED_CONSTRUCTOR => Ok(Self::Dropped {
                msg_id: stream.read_int64()?,
                seq_no: stream.read_int32()?,
                bytes: stream.read_int32()?,
            }),
            Self::DROPPED_RUNNING_CONSTRUCTOR => Ok(Self::DroppedRunning),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for RpcDropAnswer {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::Unknown => stream.write_uint32(Self::UNKNOWN_CONSTRUCTOR),
            Self::Dropped { msg_id, seq_no, bytes } => {
                stream.write_uint32(Self::DROPPED_CONSTRUCTOR)?;
                stream.write_int64(*msg_id)?;
                stream.write_int32(*seq_no)?;
                stream.write_int32(*bytes)
            }
            Self::DroppedRunning => stream.write_uint32(Self::DROPPED_RUNNING_CONSTRUCTOR),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum SetClientDhParamsAnswer {
    Retry {
        nonce: [u8; 16],
        server_nonce: [u8; 16],
        new_nonce_hash2: [u8; 16],
    },
    Fail {
        nonce: [u8; 16],
        server_nonce: [u8; 16],
        new_nonce_hash3: [u8; 16],
    },
    Ok {
        nonce: [u8; 16],
        server_nonce: [u8; 16],
        new_nonce_hash1: [u8; 16],
    },
}

impl SetClientDhParamsAnswer {
    pub const RETRY_CONSTRUCTOR: u32 = 0x46dc1fb9;
    pub const FAIL_CONSTRUCTOR: u32 = 0xa69dae02;
    pub const OK_CONSTRUCTOR: u32 = 0x3bcbf734;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        let mut read_three = || -> Result<([u8; 16], [u8; 16], [u8; 16]), TgNetError> {
            let mut a = [0u8; 16];
            let mut b = [0u8; 16];
            let mut c = [0u8; 16];
            stream.read_bytes_into(&mut a)?;
            stream.read_bytes_into(&mut b)?;
            stream.read_bytes_into(&mut c)?;
            Ok((a, b, c))
        };
        match constructor {
            Self::RETRY_CONSTRUCTOR => {
                let (nonce, server_nonce, new_nonce_hash2) = read_three()?;
                Ok(Self::Retry {
                    nonce,
                    server_nonce,
                    new_nonce_hash2,
                })
            }
            Self::FAIL_CONSTRUCTOR => {
                let (nonce, server_nonce, new_nonce_hash3) = read_three()?;
                Ok(Self::Fail {
                    nonce,
                    server_nonce,
                    new_nonce_hash3,
                })
            }
            Self::OK_CONSTRUCTOR => {
                let (nonce, server_nonce, new_nonce_hash1) = read_three()?;
                Ok(Self::Ok {
                    nonce,
                    server_nonce,
                    new_nonce_hash1,
                })
            }
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BadMsgNotification {
    Notification {
        bad_msg_id: i64,
        bad_msg_seqno: i32,
        error_code: i32,
    },
    BadServerSalt {
        bad_msg_id: i64,
        bad_msg_seqno: i32,
        error_code: i32,
        new_server_salt: i64,
    },
}

impl BadMsgNotification {
    pub const NOTIFICATION_CONSTRUCTOR: u32 = 0xa7eff811;
    pub const BAD_SERVER_SALT_CONSTRUCTOR: u32 = 0xedab447b;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::NOTIFICATION_CONSTRUCTOR => Ok(Self::Notification {
                bad_msg_id: stream.read_int64()?,
                bad_msg_seqno: stream.read_int32()?,
                error_code: stream.read_int32()?,
            }),
            Self::BAD_SERVER_SALT_CONSTRUCTOR => Ok(Self::BadServerSalt {
                bad_msg_id: stream.read_int64()?,
                bad_msg_seqno: stream.read_int32()?,
                error_code: stream.read_int32()?,
                new_server_salt: stream.read_int64()?,
            }),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlMsgsStateReq {
    pub msg_ids: Vec<i64>,
}

impl TlMsgsStateReq {
    pub const CONSTRUCTOR: u32 = 0xda69fb52;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let count = read_vector_count(stream, 8)?;
        let mut msg_ids = Vec::with_capacity(count);
        for _ in 0..count {
            msg_ids.push(stream.read_int64()?);
        }
        Ok(Self { msg_ids })
    }
}

impl TlObject for TlMsgsStateReq {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        write_vector_header(stream, self.msg_ids.len())?;
        for id in &self.msg_ids {
            stream.write_int64(*id)?;
        }
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MsgDetailedInfo {
    NewDetailedInfo {
        answer_msg_id: i64,
        bytes: i32,
        status: i32,
    },
    DetailedInfo {
        msg_id: i64,
        answer_msg_id: i64,
        bytes: i32,
        status: i32,
    },
}

impl MsgDetailedInfo {
    pub const NEW_CONSTRUCTOR: u32 = 0x809db6df;
    pub const DETAILED_CONSTRUCTOR: u32 = 0x276d3ec6;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::NEW_CONSTRUCTOR => Ok(Self::NewDetailedInfo {
                answer_msg_id: stream.read_int64()?,
                bytes: stream.read_int32()?,
                status: stream.read_int32()?,
            }),
            Self::DETAILED_CONSTRUCTOR => Ok(Self::DetailedInfo {
                msg_id: stream.read_int64()?,
                answer_msg_id: stream.read_int64()?,
                bytes: stream.read_int32()?,
                status: stream.read_int32()?,
            }),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlMsgsAllInfo {
    pub msg_ids: Vec<i64>,
    pub info: Vec<u8>,
}

impl TlMsgsAllInfo {
    pub const CONSTRUCTOR: u32 = 0x8cc0d131;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let count = read_vector_count(stream, 8)?;
        let mut msg_ids = Vec::with_capacity(count);
        for _ in 0..count {
            msg_ids.push(stream.read_int64()?);
        }
        let info = stream.read_byte_array()?;
        Ok(Self { msg_ids, info })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlNewSessionCreated {
    pub first_msg_id: i64,
    pub unique_id: i64,
    pub server_salt: i64,
}

impl TlNewSessionCreated {
    pub const CONSTRUCTOR: u32 = 0x9ec20908;

    pub fn read_params(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        Ok(Self {
            first_msg_id: stream.read_int64()?,
            unique_id: stream.read_int64()?,
            server_salt: stream.read_int64()?,
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DestroySessionRes {
    Ok { session_id: i64 },
    None { session_id: i64 },
}

impl DestroySessionRes {
    pub const OK_CONSTRUCTOR: u32 = 0xe22045fc;
    pub const NONE_CONSTRUCTOR: u32 = 0x62d350c9;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        match constructor {
            Self::OK_CONSTRUCTOR => Ok(Self::Ok {
                session_id: stream.read_int64()?,
            }),
            Self::NONE_CONSTRUCTOR => Ok(Self::None {
                session_id: stream.read_int64()?,
            }),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlMsgsAck {
    pub msg_ids: Vec<i64>,
}

impl TlMsgsAck {
    pub const CONSTRUCTOR: u32 = 0x62d6b459;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let count = read_vector_count(stream, 8)?;
        let mut msg_ids = Vec::with_capacity(count);
        for _ in 0..count {
            msg_ids.push(stream.read_int64()?);
        }
        Ok(Self { msg_ids })
    }
}

impl TlObject for TlMsgsAck {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        write_vector_header(stream, self.msg_ids.len())?;
        for id in &self.msg_ids {
            stream.write_int64(*id)?;
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlMsgResendReq {
    pub msg_ids: Vec<i64>,
}

impl TlMsgResendReq {
    pub const CONSTRUCTOR: u32 = 0x7d861a08;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let count = read_vector_count(stream, 8)?;
        let mut msg_ids = Vec::with_capacity(count);
        for _ in 0..count {
            msg_ids.push(stream.read_int64()?);
        }
        Ok(Self { msg_ids })
    }
}

impl TlObject for TlMsgResendReq {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        write_vector_header(stream, self.msg_ids.len())?;
        for id in &self.msg_ids {
            stream.write_int64(*id)?;
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlRpcError {
    pub error_code: i32,
    pub error_message: String,
    pub query_id: i64,
}

impl TlRpcError {
    pub const CONSTRUCTOR: u32 = 0x2144ca19;
    pub const REQ_CONSTRUCTOR: u32 = 0x7ae432f5;

    pub fn read_rpc_error(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        Ok(Self {
            error_code: stream.read_int32()?,
            error_message: stream.read_string()?,
            query_id: 0,
        })
    }

    pub fn read_rpc_req_error(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        Ok(Self {
            query_id: stream.read_int64()?,
            error_code: stream.read_int32()?,
            error_message: stream.read_string()?,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlClientDhInnerData {
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub retry_id: i64,
    pub g_b: Vec<u8>,
}

impl TlClientDhInnerData {
    pub const CONSTRUCTOR: u32 = 0x6643b654;
}

impl TlObject for TlClientDhInnerData {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_bytes(&self.nonce)?;
        stream.write_bytes(&self.server_nonce)?;
        stream.write_int64(self.retry_id)?;
        stream.write_byte_array(&self.g_b)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlServerDhInnerData {
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub g: u32,
    pub dh_prime: Vec<u8>,
    pub g_a: Vec<u8>,
    pub server_time: i32,
}

impl TlServerDhInnerData {
    pub const CONSTRUCTOR: u32 = 0xb5890dba;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let mut nonce = [0u8; 16];
        let mut server_nonce = [0u8; 16];
        stream.read_bytes_into(&mut nonce)?;
        stream.read_bytes_into(&mut server_nonce)?;
        let g = stream.read_uint32()?;
        let dh_prime = stream.read_byte_array()?;
        let g_a = stream.read_byte_array()?;
        let server_time = stream.read_int32()?;
        Ok(Self {
            nonce,
            server_nonce,
            g,
            dh_prime,
            g_a,
            server_time,
        })
    }
}

impl TlObject for TlServerDhInnerData {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_bytes(&self.nonce)?;
        stream.write_bytes(&self.server_nonce)?;
        stream.write_uint32(self.g)?;
        stream.write_byte_array(&self.dh_prime)?;
        stream.write_byte_array(&self.g_a)?;
        stream.write_int32(self.server_time)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlReqPq {
    pub nonce: [u8; 16],
}

impl TlReqPq {
    pub const CONSTRUCTOR: u32 = 0x60469778;
}

impl TlObject for TlReqPq {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_bytes(&self.nonce)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlReqPqMulti {
    pub nonce: [u8; 16],
}

impl TlReqPqMulti {
    pub const CONSTRUCTOR: u32 = 0xbe7e8ef1;
}

impl TlObject for TlReqPqMulti {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_bytes(&self.nonce)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlReqDhParams {
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub p: Vec<u8>,
    pub q: Vec<u8>,
    pub public_key_fingerprint: i64,
    pub encrypted_data: Vec<u8>,
}

impl TlReqDhParams {
    pub const CONSTRUCTOR: u32 = 0xd712e4be;
}

impl TlObject for TlReqDhParams {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_bytes(&self.nonce)?;
        stream.write_bytes(&self.server_nonce)?;
        stream.write_byte_array(&self.p)?;
        stream.write_byte_array(&self.q)?;
        stream.write_int64(self.public_key_fingerprint)?;
        stream.write_byte_array(&self.encrypted_data)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlSetClientDhParams {
    pub nonce: [u8; 16],
    pub server_nonce: [u8; 16],
    pub encrypted_data: Vec<u8>,
}

impl TlSetClientDhParams {
    pub const CONSTRUCTOR: u32 = 0xf5045f1f;
}

impl TlObject for TlSetClientDhParams {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_bytes(&self.nonce)?;
        stream.write_bytes(&self.server_nonce)?;
        stream.write_byte_array(&self.encrypted_data)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlRpcDropAnswer {
    pub req_msg_id: i64,
}

impl TlRpcDropAnswer {
    pub const CONSTRUCTOR: u32 = 0x58e4a740;
}

impl TlObject for TlRpcDropAnswer {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.req_msg_id)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlGetFutureSalts {
    pub num: i32,
}

impl TlGetFutureSalts {
    pub const CONSTRUCTOR: u32 = 0xb921bd04;
}

impl TlObject for TlGetFutureSalts {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int32(self.num)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlPing {
    pub ping_id: i64,
}

impl TlPing {
    pub const CONSTRUCTOR: u32 = 0x7abe77ec;
}

impl TlObject for TlPing {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.ping_id)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlPingDelayDisconnect {
    pub ping_id: i64,
    pub disconnect_delay: i32,
}

impl TlPingDelayDisconnect {
    pub const CONSTRUCTOR: u32 = 0xf3427b8c;
}

impl TlObject for TlPingDelayDisconnect {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.ping_id)?;
        stream.write_int32(self.disconnect_delay)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlDestroySession {
    pub session_id: i64,
}

impl TlDestroySession {
    pub const CONSTRUCTOR: u32 = 0xe7512126;
}

impl TlObject for TlDestroySession {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.session_id)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlError {
    pub code: i32,
    pub text: String,
}

impl TlError {
    pub const CONSTRUCTOR: u32 = 0xc4b9f9bb;

    pub fn new(code: i32, text: impl Into<String>) -> Self {
        Self {
            code,
            text: text.into(),
        }
    }

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Ok(Self {
            code: stream.read_int32()?,
            text: stream.read_string()?,
        })
    }
}

impl TlObject for TlError {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int32(self.code)?;
        stream.write_string(&self.text)
    }
}

pub struct TlGzipPacked;

impl TlGzipPacked {
    pub const CONSTRUCTOR: u32 = 0x3072cfa1;

    pub fn compress(raw: &[u8]) -> Result<Vec<u8>, TgNetError> {
        let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
        encoder
            .write_all(raw)
            .map_err(|e| TgNetError::Io(format!("gzip compress write: {e}")))?;
        encoder
            .finish()
            .map_err(|e| TgNetError::Io(format!("gzip compress finish: {e}")))
    }

    pub fn decompress(compressed: &[u8], max_bytes: usize) -> Result<Vec<u8>, TgNetError> {
        let decoder = GzDecoder::new(compressed);
        let mut limited = decoder.take(max_bytes as u64 + 1);
        let mut out = Vec::new();
        limited
            .read_to_end(&mut out)
            .map_err(|e| TgNetError::DecompressionFailed(e.to_string()))?;
        if out.len() > max_bytes {
            return Err(TgNetError::DecompressionFailed(
                "gzip decompressed payload exceeded safety limit".to_string(),
            ));
        }
        Ok(out)
    }

    pub fn read_packed(stream: &mut NativeByteBuffer) -> Result<PooledBuffer, TgNetError> {
        stream.read_byte_buffer_copy()
    }

    pub fn write_packed(stream: &mut NativeByteBuffer, compressed: &[u8]) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_byte_array(compressed)
    }
}

pub struct TlInvokeAfterMsg<'a, T: TlObject + ?Sized> {
    pub msg_id: i64,
    pub query: &'a T,
}

impl<'a, T: TlObject + ?Sized> TlInvokeAfterMsg<'a, T> {
    pub const CONSTRUCTOR: u32 = 0xcb9f372d;
}

impl<'a, T: TlObject + ?Sized> TlObject for TlInvokeAfterMsg<'a, T> {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int64(self.msg_id)?;
        self.query.serialize_to_stream(stream)
    }
}

pub struct InvokeWithLayer<'a, T: TlObject + ?Sized> {
    pub layer: i32,
    pub query: &'a T,
}

impl<'a, T: TlObject + ?Sized> InvokeWithLayer<'a, T> {
    pub const CONSTRUCTOR: u32 = 0xda9b0d0d;
}

impl<'a, T: TlObject + ?Sized> TlObject for InvokeWithLayer<'a, T> {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int32(self.layer)?;
        self.query.serialize_to_stream(stream)
    }
}

pub struct InvokeWithGooglePlayIntegrity<'a, T: TlObject + ?Sized> {
    pub nonce: &'a str,
    pub token: &'a str,
    pub query: &'a T,
}

impl<'a, T: TlObject + ?Sized> InvokeWithGooglePlayIntegrity<'a, T> {
    pub const CONSTRUCTOR: u32 = 0x1df92984;
}

impl<'a, T: TlObject + ?Sized> TlObject for InvokeWithGooglePlayIntegrity<'a, T> {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_string(self.nonce)?;
        stream.write_string(self.token)?;
        self.query.serialize_to_stream(stream)
    }
}

pub struct InvokeWithReCaptcha<'a, T: TlObject + ?Sized> {
    pub token: &'a str,
    pub query: &'a T,
}

impl<'a, T: TlObject + ?Sized> InvokeWithReCaptcha<'a, T> {
    pub const CONSTRUCTOR: u32 = 0xadbb0f94;
}

impl<'a, T: TlObject + ?Sized> TlObject for InvokeWithReCaptcha<'a, T> {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_string(self.token)?;
        self.query.serialize_to_stream(stream)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlInputClientProxy {
    pub address: String,
    pub port: i32,
}

impl TlInputClientProxy {
    pub const CONSTRUCTOR: u32 = 0x75588b3f;
}

impl TlObject for TlInputClientProxy {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_string(&self.address)?;
        stream.write_int32(self.port)
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct TlJsonObjectValue {
    pub key: String,
    pub value: JsonValue,
}

impl TlJsonObjectValue {
    pub const CONSTRUCTOR: u32 = 0xc0de1bd9;

    pub fn deserialize_depth(
        stream: &mut NativeByteBuffer,
        constructor: u32,
        depth: usize,
    ) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let key = stream.read_string()?;
        let vc = stream.read_uint32()?;
        let value = JsonValue::deserialize_depth(stream, vc, depth + 1)?;
        Ok(Self { key, value })
    }
}

impl TlObject for TlJsonObjectValue {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_string(&self.key)?;
        self.value.serialize_to_stream(stream)
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum JsonValue {
    Bool(bool),
    Null,
    String(String),
    Array(Vec<JsonValue>),
    Object(Vec<TlJsonObjectValue>),
    Number(f64),
}

impl JsonValue {
    pub const BOOL_CONSTRUCTOR: u32 = 0xc7345e6a;
    pub const NULL_CONSTRUCTOR: u32 = 0x3f6d7b68;
    pub const STRING_CONSTRUCTOR: u32 = 0xb71e767a;
    pub const ARRAY_CONSTRUCTOR: u32 = 0xf7444763;
    pub const OBJECT_CONSTRUCTOR: u32 = 0x99c1d49d;
    pub const NUMBER_CONSTRUCTOR: u32 = 0x2be0dfa4;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        Self::deserialize_depth(stream, constructor, 0)
    }

    pub fn deserialize_depth(
        stream: &mut NativeByteBuffer,
        constructor: u32,
        depth: usize,
    ) -> Result<Self, TgNetError> {
        if depth >= MAX_DESERIALIZE_DEPTH {
            return Err(TgNetError::MaxDepthExceeded);
        }
        match constructor {
            Self::BOOL_CONSTRUCTOR => Ok(Self::Bool(stream.read_bool()?)),
            Self::NULL_CONSTRUCTOR => Ok(Self::Null),
            Self::STRING_CONSTRUCTOR => Ok(Self::String(stream.read_string()?)),
            Self::ARRAY_CONSTRUCTOR => {
                let count = read_vector_count(stream, 4)?;
                let mut v = Vec::with_capacity(count);
                for _ in 0..count {
                    let c = stream.read_uint32()?;
                    v.push(Self::deserialize_depth(stream, c, depth + 1)?);
                }
                Ok(Self::Array(v))
            }
            Self::OBJECT_CONSTRUCTOR => {
                let count = read_vector_count(stream, 8)?;
                let mut v = Vec::with_capacity(count);
                for _ in 0..count {
                    let c = stream.read_uint32()?;
                    v.push(TlJsonObjectValue::deserialize_depth(stream, c, depth + 1)?);
                }
                Ok(Self::Object(v))
            }
            Self::NUMBER_CONSTRUCTOR => Ok(Self::Number(stream.read_double()?)),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

impl TlObject for JsonValue {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        match self {
            Self::Bool(v) => {
                stream.write_uint32(Self::BOOL_CONSTRUCTOR)?;
                stream.write_bool(*v)
            }
            Self::Null => stream.write_uint32(Self::NULL_CONSTRUCTOR),
            Self::String(v) => {
                stream.write_uint32(Self::STRING_CONSTRUCTOR)?;
                stream.write_string(v)
            }
            Self::Array(items) => {
                stream.write_uint32(Self::ARRAY_CONSTRUCTOR)?;
                write_vector_header(stream, items.len())?;
                for item in items {
                    item.serialize_to_stream(stream)?;
                }
                Ok(())
            }
            Self::Object(entries) => {
                stream.write_uint32(Self::OBJECT_CONSTRUCTOR)?;
                write_vector_header(stream, entries.len())?;
                for entry in entries {
                    entry.serialize_to_stream(stream)?;
                }
                Ok(())
            }
            Self::Number(v) => {
                stream.write_uint32(Self::NUMBER_CONSTRUCTOR)?;
                stream.write_double(*v)
            }
        }
    }
}

pub struct InitConnection<'a, T: TlObject + ?Sized> {
    pub flags: i32,
    pub api_id: i32,
    pub device_model: &'a str,
    pub system_version: &'a str,
    pub app_version: &'a str,
    pub system_lang_code: &'a str,
    pub lang_pack: &'a str,
    pub lang_code: &'a str,
    pub proxy: Option<&'a TlInputClientProxy>,
    pub params: Option<&'a JsonValue>,
    pub query: &'a T,
}

impl<'a, T: TlObject + ?Sized> InitConnection<'a, T> {
    pub const CONSTRUCTOR: u32 = 0xc1cd5ea9;
}

impl<'a, T: TlObject + ?Sized> TlObject for InitConnection<'a, T> {
    fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(Self::CONSTRUCTOR)?;
        stream.write_int32(self.flags)?;
        stream.write_int32(self.api_id)?;
        stream.write_string(self.device_model)?;
        stream.write_string(self.system_version)?;
        stream.write_string(self.app_version)?;
        stream.write_string(self.system_lang_code)?;
        stream.write_string(self.lang_pack)?;
        stream.write_string(self.lang_code)?;
        if (self.flags & 1) != 0 {
            if let Some(p) = self.proxy {
                p.serialize_to_stream(stream)?;
            }
        }
        if (self.flags & 2) != 0 {
            if let Some(p) = self.params {
                p.serialize_to_stream(stream)?;
            }
        }
        self.query.serialize_to_stream(stream)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum IpPort {
    Plain {
        ipv4: String,
        port: u32,
    },
    Secret {
        ipv4: String,
        port: u32,
        secret: Vec<u8>,
    },
}

impl IpPort {
    pub const PLAIN_CONSTRUCTOR: u32 = 0xd433ad73;
    pub const SECRET_CONSTRUCTOR: u32 = 0x37982646;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        let ipv4_bits = stream.read_uint32()?;
        // Matches `ip_addr.s_addr = htonl(stream->readUint32()); inet_ntoa(ip_addr)`.
        let ipv4 = Ipv4Addr::from(ipv4_bits).to_string();
        let port = stream.read_uint32()?;
        match constructor {
            Self::PLAIN_CONSTRUCTOR => Ok(Self::Plain { ipv4, port }),
            Self::SECRET_CONSTRUCTOR => Ok(Self::Secret {
                ipv4,
                port,
                secret: stream.read_byte_array()?,
            }),
            other => Err(TgNetError::InvalidConstructor(other)),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlAccessPointRule {
    pub phone_prefix_rules: String,
    pub dc_id: u32,
    pub ips: Vec<IpPort>,
}

impl TlAccessPointRule {
    pub const CONSTRUCTOR: u32 = 0x4679b65f;

    pub fn read_params(stream: &mut NativeByteBuffer) -> Result<Self, TgNetError> {
        let phone_prefix_rules = stream.read_string()?;
        let dc_id = stream.read_uint32()?;
        let count = stream.read_uint32()? as usize;
        if count > stream.remaining() / 12 {
            return Err(TgNetError::BufferUnderflow("TL_accessPointRule ips count"));
        }
        let mut ips = Vec::with_capacity(count);
        for _ in 0..count {
            let c = stream.read_uint32()?;
            ips.push(IpPort::deserialize(stream, c)?);
        }
        Ok(Self {
            phone_prefix_rules,
            dc_id,
            ips,
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TlHelpConfigSimple {
    pub date: i32,
    pub expires: i32,
    pub rules: Vec<TlAccessPointRule>,
}

impl TlHelpConfigSimple {
    pub const CONSTRUCTOR: u32 = 0x5a592a6c;

    pub fn deserialize(stream: &mut NativeByteBuffer, constructor: u32) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        let date = stream.read_int32()?;
        let expires = stream.read_int32()?;
        let count = stream.read_uint32()? as usize;
        if count > stream.remaining() / 8 {
            return Err(TgNetError::BufferUnderflow("TL_help_configSimple rules count"));
        }
        let mut rules = Vec::with_capacity(count);
        for _ in 0..count {
            // Mirrors C++ `object->readParams(stream, stream->readUint32(&error), error)`.
            let _item_ctor = stream.read_uint32()?;
            rules.push(TlAccessPointRule::read_params(stream)?);
        }
        Ok(Self {
            date,
            expires,
            rules,
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TlMessageHeader;

impl TlMessageHeader {
    pub const CONSTRUCTOR: u32 = 0x5bb8e511;
    pub const MSG_COPY_CONSTRUCTOR: u32 = 0xe06046b2;
    pub const MSG_CONTAINER_CONSTRUCTOR: u32 = 0x73f1f8dc;
    pub const RPC_RESULT_CONSTRUCTOR: u32 = 0xf35c6d01;
}

/// Decoded MTProto server message frame returned by `TlMessage::parse`.
pub enum ParsedMtprotoObject {
    MsgsAck(TlMsgsAck),
    MsgContainer(Vec<TlMessage>),
    Pong(TlPong),
    NewSessionCreated(TlNewSessionCreated),
    MsgsStateInfo(MsgsStateInfo),
    RpcResult {
        req_msg_id: i64,
        body_bytes: usize,
        raw_payload: PooledBuffer,
    },
    BadMsgNotification(BadMsgNotification),
    MsgDetailedInfo(MsgDetailedInfo),
    GzipPacked(PooledBuffer),
    Error(TlError),
    RpcError(TlRpcError),
    FutureSalts(TlFutureSalts),
    DestroySessionRes(DestroySessionRes),
    UpdatesTooLong(TlUpdatesTooLong),
    Unparsed(PooledBuffer),
}

pub struct TlMessage {
    pub msg_id: i64,
    pub seqno: i32,
    pub bytes: usize,
    pub body: ParsedMtprotoObject,
}

impl TlMessage {
    pub const CONSTRUCTOR: u32 = 0x5bb8e511;

    pub fn deserialize(
        stream: &mut NativeByteBuffer,
        constructor: u32,
        depth: usize,
    ) -> Result<Self, TgNetError> {
        if constructor != Self::CONSTRUCTOR {
            return Err(TgNetError::InvalidConstructor(constructor));
        }
        Self::read_params(stream, depth)
    }

    pub fn read_params(stream: &mut NativeByteBuffer, depth: usize) -> Result<Self, TgNetError> {
        if depth >= MAX_DESERIALIZE_DEPTH {
            return Err(TgNetError::MaxDepthExceeded);
        }
        let msg_id = stream.read_int64()?;
        let seqno = stream.read_int32()?;
        let bytes_raw = stream.read_int32()?;
        if bytes_raw < 0 || (bytes_raw as usize) > stream.remaining() {
            return Err(TgNetError::BufferUnderflow("TL_message body length"));
        }
        let bytes = bytes_raw as usize;
        let body = deserialize_server_message(stream, bytes, depth + 1)?;
        Ok(Self {
            msg_id,
            seqno,
            bytes,
            body,
        })
    }
}

pub fn deserialize_server_message(
    stream: &mut NativeByteBuffer,
    bytes: usize,
    depth: usize,
) -> Result<ParsedMtprotoObject, TgNetError> {
    if depth >= MAX_DESERIALIZE_DEPTH {
        return Err(TgNetError::MaxDepthExceeded);
    }
    if bytes < 4 || bytes > stream.remaining() || bytes % 4 != 0 {
        return Err(TgNetError::BufferUnderflow("server message bytes"));
    }
    // Every nested message has its own byte boundary. Without narrowing the
    // limit, a truncated known constructor can consume the next container entry
    // (or encrypted padding) and accidentally parse it as part of its body.
    let previous_limit = stream.limit();
    let end_pos = stream.position() + bytes;
    stream.set_limit(end_pos);
    let parsed = deserialize_server_message_body(stream, bytes, depth);
    stream.set_limit(previous_limit);
    match parsed {
        Ok(_) if stream.position() != end_pos => Err(TgNetError::Protocol(
            "server message has trailing bytes".into(),
        )),
        result => result,
    }
}

fn deserialize_server_message_body(
    stream: &mut NativeByteBuffer,
    bytes: usize,
    depth: usize,
) -> Result<ParsedMtprotoObject, TgNetError> {
    let start_pos = stream.position();
    let constructor = stream.read_uint32()?;
    match constructor {
        TlMsgsAck::CONSTRUCTOR => Ok(ParsedMtprotoObject::MsgsAck(TlMsgsAck::deserialize(
            stream,
            constructor,
        )?)),
        TlMessageHeader::MSG_CONTAINER_CONSTRUCTOR => {
            let count = stream.read_uint32()? as usize;
            if count > stream.remaining() / 20 {
                return Err(TgNetError::BufferUnderflow("TL_msg_container count"));
            }
            let mut msgs = Vec::with_capacity(count);
            for _ in 0..count {
                msgs.push(TlMessage::read_params(stream, depth + 1)?);
            }
            Ok(ParsedMtprotoObject::MsgContainer(msgs))
        }
        TlPong::CONSTRUCTOR => Ok(ParsedMtprotoObject::Pong(TlPong::deserialize(
            stream,
            constructor,
        )?)),
        TlNewSessionCreated::CONSTRUCTOR => Ok(ParsedMtprotoObject::NewSessionCreated(
            TlNewSessionCreated::read_params(stream)?,
        )),
        MsgsStateInfo::CONSTRUCTOR => Ok(ParsedMtprotoObject::MsgsStateInfo(
            MsgsStateInfo::read_params(stream)?,
        )),
        TlMessageHeader::RPC_RESULT_CONSTRUCTOR => {
            let req_msg_id = stream.read_int64()?;
            let body_bytes = bytes.saturating_sub(12);
            if body_bytes > stream.remaining() {
                return Err(TgNetError::BufferUnderflow("TL_rpc_result payload"));
            }
            let mut raw_payload = PooledBuffer::allocate(body_bytes);
            stream.read_bytes_into(raw_payload.as_bytes_mut())?;
            Ok(ParsedMtprotoObject::RpcResult {
                req_msg_id,
                body_bytes,
                raw_payload,
            })
        }
        BadMsgNotification::NOTIFICATION_CONSTRUCTOR
        | BadMsgNotification::BAD_SERVER_SALT_CONSTRUCTOR => {
            Ok(ParsedMtprotoObject::BadMsgNotification(
                BadMsgNotification::deserialize(stream, constructor)?,
            ))
        }
        MsgDetailedInfo::NEW_CONSTRUCTOR | MsgDetailedInfo::DETAILED_CONSTRUCTOR => {
            Ok(ParsedMtprotoObject::MsgDetailedInfo(
                MsgDetailedInfo::deserialize(stream, constructor)?,
            ))
        }
        TlGzipPacked::CONSTRUCTOR => Ok(ParsedMtprotoObject::GzipPacked(
            TlGzipPacked::read_packed(stream)?,
        )),
        TlError::CONSTRUCTOR => Ok(ParsedMtprotoObject::Error(TlError::deserialize(
            stream,
            constructor,
        )?)),
        TlRpcError::CONSTRUCTOR => Ok(ParsedMtprotoObject::RpcError(TlRpcError::read_rpc_error(
            stream,
        )?)),
        TlRpcError::REQ_CONSTRUCTOR => Ok(ParsedMtprotoObject::RpcError(
            TlRpcError::read_rpc_req_error(stream)?,
        )),
        TlFutureSalts::CONSTRUCTOR => Ok(ParsedMtprotoObject::FutureSalts(
            TlFutureSalts::deserialize(stream, constructor)?,
        )),
        DestroySessionRes::OK_CONSTRUCTOR | DestroySessionRes::NONE_CONSTRUCTOR => {
            Ok(ParsedMtprotoObject::DestroySessionRes(
                DestroySessionRes::deserialize(stream, constructor)?,
            ))
        }
        TlUpdatesTooLong::CONSTRUCTOR => Ok(ParsedMtprotoObject::UpdatesTooLong(TlUpdatesTooLong)),
        _ => {
            stream.set_position(start_pos);
            let mut unparsed = PooledBuffer::allocate(bytes);
            stream.read_bytes_into(unparsed.as_bytes_mut())?;
            Ok(ParsedMtprotoObject::Unparsed(unparsed))
        }
    }
}

#[cfg(test)]
mod message_boundary_tests {
    use super::*;

    #[test]
    fn truncated_pong_cannot_read_from_the_following_message() {
        let mut stream = NativeByteBuffer::new(20);
        stream.write_uint32(TlPong::CONSTRUCTOR).unwrap();
        stream.write_int64(123).unwrap();
        stream.write_int64(456).unwrap();
        stream.flip();
        let limit = stream.limit();
        assert!(deserialize_server_message(&mut stream, 4, 0).is_err());
        assert_eq!(stream.position(), 4);
        assert_eq!(stream.limit(), limit);
        assert_eq!(stream.read_int64().unwrap(), 123);
    }

    #[test]
    fn nested_message_does_not_consume_the_next_container_header() {
        let mut stream = NativeByteBuffer::new(64);
        stream
            .write_uint32(TlMessageHeader::MSG_CONTAINER_CONSTRUCTOR)
            .unwrap();
        stream.write_int32(2).unwrap();
        stream.write_int64(101).unwrap();
        stream.write_int32(1).unwrap();
        stream.write_int32(4).unwrap();
        stream.write_uint32(TlPong::CONSTRUCTOR).unwrap();
        // These bytes used to be accepted as the truncated pong's two longs.
        stream.write_int64(103).unwrap();
        stream.write_int32(1).unwrap();
        stream.write_int32(20).unwrap();
        stream.write_uint32(TlPong::CONSTRUCTOR).unwrap();
        stream.write_int64(999).unwrap();
        stream.write_int64(888).unwrap();
        stream.flip();
        let limit = stream.limit();
        assert!(deserialize_server_message(&mut stream, limit, 0).is_err());
        assert_eq!(stream.position(), 28);
        assert_eq!(stream.limit(), limit);
        assert_eq!(stream.read_int64().unwrap(), 103);
    }

    #[test]
    fn a_valid_pong_leaves_following_bytes_untouched() {
        let mut stream = NativeByteBuffer::new(24);
        stream.write_uint32(TlPong::CONSTRUCTOR).unwrap();
        stream.write_int64(123).unwrap();
        stream.write_int64(456).unwrap();
        stream.write_int32(0x11223344).unwrap();
        stream.flip();
        let ParsedMtprotoObject::Pong(pong) =
            deserialize_server_message(&mut stream, 20, 0).unwrap()
        else {
            panic!("expected pong")
        };
        assert_eq!(pong.msg_id, 123);
        assert_eq!(pong.ping_id, 456);
        assert_eq!(stream.read_int32().unwrap(), 0x11223344);
    }

    #[test]
    fn known_messages_reject_trailing_data_within_their_boundary() {
        let mut stream = NativeByteBuffer::new(8);
        stream.write_uint32(TlUpdatesTooLong::CONSTRUCTOR).unwrap();
        stream.write_int32(42).unwrap();
        stream.flip();
        assert!(matches!(
            deserialize_server_message(&mut stream, 8, 0),
            Err(TgNetError::Protocol(_))
        ));
        assert_eq!(stream.limit(), 8);
    }
}
