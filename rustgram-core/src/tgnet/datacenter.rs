//! Datacenter state, binary `tgnet.dat` / `dc*conf.dat` persistence, salt & auth-key
//! management, MTProto v1/v2 encryption, and DNS TXT `decodeSimpleConfig` mirrored from
//! `TMessagesProj/jni/tgnet/Datacenter.cpp`.

use num_bigint::BigUint;
use rand::RngCore;
use sha1::{Digest as Sha1Digest, Sha1};
use sha2::Sha256;

use crate::jni_utilities::{aes_cbc_in_place, aes_ige_in_place};

use super::buffers::{BuffersStorage, NativeByteBuffer, PooledBuffer};
use super::config::Config;
use super::connection::Connection;
use super::defines::{
    char2int, tcp_address_flag, ConnectionType, HandshakeType, TcpAddress, PFS_ENABLED,
    PROXY_CONNECTIONS_COUNT, DOWNLOAD_CONNECTIONS_COUNT, UPLOAD_CONNECTIONS_COUNT,
    USE_IPV4_IPV6_RANDOM, USE_IPV6_ONLY,
};
use super::handshake::{parse_rsa_public_key_pem, HandshakeCompleted, HandshakeStateMachine};
use super::mtproto_scheme::{TlFutureSalt, TlFutureSalts, TlHelpConfigSimple};
use super::TgNetError;

pub const DATACENTER_CONFIG_VERSION: u32 = 13;
const PARAMS_CONFIG_VERSION: u32 = 1;
const DEFAULT_PORTS: [i32; 4] = [-1, 443, 5222, -1];

const SIMPLE_CONFIG_RSA_PUBLIC_KEY_PEM: &str = "\
-----BEGIN RSA PUBLIC KEY-----\n\
MIIBCgKCAQEAyr+18Rex2ohtVy8sroGPBwXD3DOoKCSpjDqYoXgCqB7ioln4eDCF\n\
fOBUlfXUEvM/fnKCpF46VkAftlb4VuPDeQSS/ZxZYEGqHaywlroVnXHIjgqoxiAd\n\
192xRGreuXIaUKmkwlM9JID9WS2jUsTpzQ91L8MEPLJ/4zrBwZua8W5fECwCCh2c\n\
9G5IzzBm+otMS/YKwmR1olzRCyEkyAEjXWqBI9Ftv5eG8m0VkBzOG655WIYdyV0H\n\
fDK/NWcvGqa0w/nriMD6mDjKOryamw0OP9QuYgMN0C9xMW9y8SmP4h92OAWodTYg\n\
Y1hZCxdv6cs5UnW9+PWvS+WIbkh+GaWYxwIDAQAB\n\
-----END RSA PUBLIC KEY-----";

pub struct OutboundFrame {
    pub msg_id: i64,
    pub seq_no: i32,
    pub body: PooledBuffer,
}

#[derive(Default)]
pub struct ConnectionSlots {
    pub generic: Option<Connection>,
    pub generic_media: Option<Connection>,
    pub temp: Option<Connection>,
    pub push: Option<Connection>,
    pub download: [Option<Connection>; DOWNLOAD_CONNECTIONS_COUNT],
    pub upload: [Option<Connection>; UPLOAD_CONNECTIONS_COUNT],
    pub proxy: [Option<Connection>; PROXY_CONNECTIONS_COUNT],
}

impl ConnectionSlots {
    pub fn iter_all(&self) -> impl Iterator<Item = &Connection> {
        self.generic
            .iter()
            .chain(self.generic_media.iter())
            .chain(self.temp.iter())
            .chain(self.push.iter())
            .chain(self.download.iter().filter_map(|c| c.as_ref()))
            .chain(self.upload.iter().filter_map(|c| c.as_ref()))
            .chain(self.proxy.iter().filter_map(|c| c.as_ref()))
    }

    pub fn iter_all_mut(&mut self) -> impl Iterator<Item = &mut Connection> {
        self.generic
            .iter_mut()
            .chain(self.generic_media.iter_mut())
            .chain(self.temp.iter_mut())
            .chain(self.push.iter_mut())
            .chain(self.download.iter_mut().filter_map(|c| c.as_mut()))
            .chain(self.upload.iter_mut().filter_map(|c| c.as_mut()))
            .chain(self.proxy.iter_mut().filter_map(|c| c.as_mut()))
    }

    pub fn get(&self, conn_type: ConnectionType, num: u8) -> Option<&Connection> {
        match conn_type {
            ConnectionType::Generic => self.generic.as_ref(),
            ConnectionType::GenericMedia => self.generic_media.as_ref(),
            ConnectionType::Temp => self.temp.as_ref(),
            ConnectionType::Push => self.push.as_ref(),
            ConnectionType::Download => self.download.get(usize::from(num)).and_then(|c| c.as_ref()),
            ConnectionType::Upload => self.upload.get(usize::from(num)).and_then(|c| c.as_ref()),
            ConnectionType::Proxy => self.proxy.get(usize::from(num)).and_then(|c| c.as_ref()),
        }
    }

    pub fn get_mut(&mut self, conn_type: ConnectionType, num: u8) -> Option<&mut Connection> {
        match conn_type {
            ConnectionType::Generic => self.generic.as_mut(),
            ConnectionType::GenericMedia => self.generic_media.as_mut(),
            ConnectionType::Temp => self.temp.as_mut(),
            ConnectionType::Push => self.push.as_mut(),
            ConnectionType::Download => self.download.get_mut(usize::from(num)).and_then(|c| c.as_mut()),
            ConnectionType::Upload => self.upload.get_mut(usize::from(num)).and_then(|c| c.as_mut()),
            ConnectionType::Proxy => self.proxy.get_mut(usize::from(num)).and_then(|c| c.as_mut()),
        }
    }

    pub fn get_or_create(&mut self, dc_id: u32, conn_type: ConnectionType, num: u8) -> Option<&mut Connection> {
        let slot = match conn_type {
            ConnectionType::Generic => &mut self.generic,
            ConnectionType::GenericMedia => &mut self.generic_media,
            ConnectionType::Temp => &mut self.temp,
            ConnectionType::Push => &mut self.push,
            ConnectionType::Download => self.download.get_mut(usize::from(num))?,
            ConnectionType::Upload => self.upload.get_mut(usize::from(num))?,
            ConnectionType::Proxy => self.proxy.get_mut(usize::from(num))?,
        };
        if slot.is_none() {
            *slot = Some(Connection::new(dc_id, conn_type, num));
        }
        slot.as_mut()
    }
}

pub struct Datacenter {
    pub instance_num: i32,
    pub datacenter_id: u32,
    pub config_base_dir: String,
    pub last_init_version: u32,
    pub last_init_media_version: u32,
    pub authorized: bool,
    pub is_cdn_datacenter: bool,
    pub exporting_authorization: bool,
    pub repeat_checking_addresses: bool,

    pub addresses_ipv4: Vec<TcpAddress>,
    pub addresses_ipv6: Vec<TcpAddress>,
    pub addresses_ipv4_download: Vec<TcpAddress>,
    pub addresses_ipv6_download: Vec<TcpAddress>,
    pub addresses_ipv4_temp: Vec<TcpAddress>,

    pub current_port_num_ipv4: usize,
    pub current_address_num_ipv4: usize,
    pub current_port_num_ipv4_temp: usize,
    pub current_address_num_ipv4_temp: usize,
    pub current_port_num_ipv6: usize,
    pub current_address_num_ipv6: usize,
    pub current_port_num_ipv4_download: usize,
    pub current_address_num_ipv4_download: usize,
    pub current_port_num_ipv6_download: usize,
    pub current_address_num_ipv6_download: usize,

    pub auth_key_perm: Option<Vec<u8>>,
    pub auth_key_perm_id: i64,
    pub auth_key_temp: Option<Vec<u8>>,
    pub auth_key_temp_id: i64,
    pub auth_key_media_temp: Option<Vec<u8>>,
    pub auth_key_media_temp_id: i64,

    pub server_salts: Vec<TlFutureSalt>,
    pub media_server_salts: Vec<TlFutureSalt>,

    pub handshakes: Vec<HandshakeStateMachine>,
    pub connections: ConnectionSlots,
}

impl Datacenter {
    pub fn new(instance_num: i32, datacenter_id: u32, config_base_dir: impl Into<String>) -> Self {
        Self {
            instance_num,
            datacenter_id,
            config_base_dir: config_base_dir.into(),
            last_init_version: 0,
            last_init_media_version: 0,
            authorized: false,
            is_cdn_datacenter: false,
            exporting_authorization: false,
            repeat_checking_addresses: false,
            addresses_ipv4: Vec::new(),
            addresses_ipv6: Vec::new(),
            addresses_ipv4_download: Vec::new(),
            addresses_ipv6_download: Vec::new(),
            addresses_ipv4_temp: Vec::new(),
            current_port_num_ipv4: 0,
            current_address_num_ipv4: 0,
            current_port_num_ipv4_temp: 0,
            current_address_num_ipv4_temp: 0,
            current_port_num_ipv6: 0,
            current_address_num_ipv6: 0,
            current_port_num_ipv4_download: 0,
            current_address_num_ipv4_download: 0,
            current_port_num_ipv6_download: 0,
            current_address_num_ipv6_download: 0,
            auth_key_perm: None,
            auth_key_perm_id: 0,
            auth_key_temp: None,
            auth_key_temp_id: 0,
            auth_key_media_temp: None,
            auth_key_media_temp_id: 0,
            server_salts: Vec::new(),
            media_server_salts: Vec::new(),
            handshakes: Vec::new(),
            connections: ConnectionSlots::default(),
        }
    }

    pub fn from_stream(
        instance_num: i32,
        config_base_dir: &str,
        data: &mut NativeByteBuffer,
    ) -> Result<Self, TgNetError> {
        let mut dc = Self::new(instance_num, 0, config_base_dir);
        let current_version = data.read_uint32()?;
        if (2..=DATACENTER_CONFIG_VERSION).contains(&current_version) {
            dc.datacenter_id = data.read_uint32()?;
            if current_version >= 3 {
                dc.last_init_version = data.read_uint32()?;
            }
            if current_version >= 10 {
                dc.last_init_media_version = data.read_uint32()?;
            }
            let count = if current_version >= 5 { 4 } else { 1 };
            for b in 0..count {
                let len = data.read_uint32()? as usize;
                let mut list = Vec::with_capacity(len.min(64));
                for _ in 0..len {
                    let address = data.read_string()?;
                    let port = data.read_int32()?;
                    let flags = if current_version >= 7 { data.read_int32()? } else { 0 };
                    let secret = if current_version >= 11 {
                        data.read_string()?
                    } else if current_version >= 9 {
                        let hex = data.read_string()?;
                        decode_hex_secret(&hex)
                    } else {
                        String::new()
                    };
                    list.push(TcpAddress::new(address, port, flags, secret));
                }
                match b {
                    0 => dc.addresses_ipv4 = list,
                    1 => dc.addresses_ipv6 = list,
                    2 => dc.addresses_ipv4_download = list,
                    3 => dc.addresses_ipv6_download = list,
                    _ => {}
                }
            }
            if current_version >= 6 {
                dc.is_cdn_datacenter = data.read_bool()?;
            }
            let perm_len = data.read_uint32()? as usize;
            if perm_len != 0 {
                if perm_len != 256 {
                    return Err(TgNetError::Protocol("invalid permanent auth key length".into()));
                }
                dc.auth_key_perm = Some(data.read_bytes_vec(perm_len)?);
            }
            if current_version >= 4 {
                dc.auth_key_perm_id = data.read_int64()?;
            } else {
                let len_id = data.read_uint32()?;
                if len_id != 0 {
                    dc.auth_key_perm_id = data.read_int64()?;
                }
            }
            if current_version >= 8 {
                let tlen = data.read_uint32()? as usize;
                dc.auth_key_temp = read_temporary_auth_key(data, tlen)?;
                dc.auth_key_temp_id = data.read_int64()?;
                if dc.auth_key_temp.is_none() {
                    dc.auth_key_temp_id = 0;
                }
            }
            if current_version >= 12 {
                let mtlen = data.read_uint32()? as usize;
                dc.auth_key_media_temp = read_temporary_auth_key(data, mtlen)?;
                dc.auth_key_media_temp_id = data.read_int64()?;
                if dc.auth_key_media_temp.is_none() {
                    dc.auth_key_media_temp_id = 0;
                }
            }
            dc.authorized = data.read_int32()? != 0;
            let salt_len = data.read_uint32()? as usize;
            for _ in 0..salt_len {
                dc.server_salts.push(TlFutureSalt {
                    valid_since: data.read_int32()?,
                    valid_until: data.read_int32()?,
                    salt: data.read_int64()?,
                });
            }
            if current_version >= 13 {
                let msalt_len = data.read_uint32()? as usize;
                for _ in 0..msalt_len {
                    dc.media_server_salts.push(TlFutureSalt {
                        valid_since: data.read_int32()?,
                        valid_until: data.read_int32()?,
                        salt: data.read_int64()?,
                    });
                }
            }
        }
        dc.load_port_config();
        Ok(dc)
    }

    pub fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        stream.write_uint32(DATACENTER_CONFIG_VERSION)?;
        stream.write_uint32(self.datacenter_id)?;
        stream.write_uint32(self.last_init_version)?;
        stream.write_uint32(self.last_init_media_version)?;
        for array in [
            &self.addresses_ipv4,
            &self.addresses_ipv6,
            &self.addresses_ipv4_download,
            &self.addresses_ipv6_download,
        ] {
            stream.write_int32(array.len() as i32)?;
            for addr in array {
                stream.write_string(&addr.address)?;
                stream.write_int32(addr.port)?;
                stream.write_int32(addr.flags)?;
                stream.write_string(&addr.secret)?;
            }
        }
        stream.write_bool(self.is_cdn_datacenter)?;
        write_opt_key(stream, self.auth_key_perm.as_deref(), self.auth_key_perm_id)?;
        write_opt_key(stream, self.auth_key_temp.as_deref(), self.auth_key_temp_id)?;
        write_opt_key(stream, self.auth_key_media_temp.as_deref(), self.auth_key_media_temp_id)?;
        stream.write_int32(if self.authorized { 1 } else { 0 })?;

        stream.write_int32(self.server_salts.len() as i32)?;
        for s in &self.server_salts {
            stream.write_int32(s.valid_since)?;
            stream.write_int32(s.valid_until)?;
            stream.write_int64(s.salt)?;
        }
        stream.write_int32(self.media_server_salts.len() as i32)?;
        for s in &self.media_server_salts {
            stream.write_int32(s.valid_since)?;
            stream.write_int32(s.valid_until)?;
            stream.write_int64(s.salt)?;
        }
        Ok(())
    }

    fn port_config(&self) -> Config {
        Config::new(&self.config_base_dir, &format!("dc{}conf.dat", self.datacenter_id))
    }

    pub fn load_port_config(&mut self) {
        if self.config_base_dir.is_empty() {
            return;
        }
        if let Some(mut buf) = self.port_config().read_config() {
            if buf.read_uint32().unwrap_or(0) >= 1 {
                self.current_port_num_ipv4 = buf.read_uint32().unwrap_or(0) as usize;
                self.current_address_num_ipv4 = buf.read_uint32().unwrap_or(0) as usize;
                self.current_port_num_ipv6 = buf.read_uint32().unwrap_or(0) as usize;
                self.current_address_num_ipv6 = buf.read_uint32().unwrap_or(0) as usize;
                self.current_port_num_ipv4_download = buf.read_uint32().unwrap_or(0) as usize;
                self.current_address_num_ipv4_download = buf.read_uint32().unwrap_or(0) as usize;
                self.current_port_num_ipv6_download = buf.read_uint32().unwrap_or(0) as usize;
                self.current_address_num_ipv6_download = buf.read_uint32().unwrap_or(0) as usize;
            }
        }
    }

    pub fn store_current_address_and_port_num(&self) {
        if self.config_base_dir.is_empty() {
            return;
        }
        let mut buf = BuffersStorage::global().get_free_buffer(128);
        let _ = buf.write_uint32(PARAMS_CONFIG_VERSION);
        let _ = buf.write_uint32(self.current_port_num_ipv4 as u32);
        let _ = buf.write_uint32(self.current_address_num_ipv4 as u32);
        let _ = buf.write_uint32(self.current_port_num_ipv6 as u32);
        let _ = buf.write_uint32(self.current_address_num_ipv6 as u32);
        let _ = buf.write_uint32(self.current_port_num_ipv4_download as u32);
        let _ = buf.write_uint32(self.current_address_num_ipv4_download as u32);
        let _ = buf.write_uint32(self.current_port_num_ipv6_download as u32);
        let _ = buf.write_uint32(self.current_address_num_ipv6_download as u32);
        self.port_config().write_buffer(&buf);
    }

    pub fn reset_address_and_port_num(&mut self) {
        self.current_port_num_ipv4 = 0;
        self.current_address_num_ipv4 = 0;
        self.current_port_num_ipv6 = 0;
        self.current_address_num_ipv6 = 0;
        self.current_port_num_ipv4_download = 0;
        self.current_address_num_ipv4_download = 0;
        self.current_port_num_ipv6_download = 0;
        self.current_address_num_ipv6_download = 0;
        self.store_current_address_and_port_num();
    }

    fn effective_address_flags(&self, mut flags: i32) -> i32 {
        if flags == 0
            && (self.auth_key_perm.is_none() || (PFS_ENABLED && self.auth_key_temp.is_none()))
            && !self.addresses_ipv4_temp.is_empty()
        {
            flags = tcp_address_flag::TEMP;
        }
        flags
    }

    pub fn get_current_address(&mut self, flags: i32) -> Option<TcpAddress> {
        let flags = self.effective_address_flags(flags);
        let (list, cur_addr) = self.address_list_and_indices_mut(flags);
        if list.is_empty() {
            return None;
        }
        if (flags & tcp_address_flag::STATIC) != 0 {
            if let Some(found) = list.iter().find(|a| (a.flags & tcp_address_flag::STATIC) != 0) {
                return Some(found.clone());
            }
        }
        if *cur_addr >= list.len() {
            *cur_addr = 0;
        }
        Some(list[*cur_addr].clone())
    }

    pub fn get_current_port(&mut self, flags: i32) -> i32 {
        let flags = self.effective_address_flags(flags);
        let (list_len, static_idx) = {
            let list = self.address_list(flags);
            if list.is_empty() {
                return 443;
            }
            let st = if (flags & tcp_address_flag::STATIC) != 0 {
                list.iter().position(|a| (a.flags & tcp_address_flag::STATIC) != 0)
            } else {
                None
            };
            (list.len(), st)
        };
        let mut cur_addr = self.current_address_index(flags);
        if let Some(st) = static_idx {
            cur_addr = st;
        }
        if cur_addr >= list_len {
            cur_addr = 0;
            self.set_current_address_index(flags, 0);
        }
        let mut cur_port = self.current_port_index(flags);
        if cur_port >= 4 {
            cur_port = 0;
            self.set_current_port_index(flags, 0);
        }
        let addr = &self.address_list(flags)[cur_addr];
        let port = if !addr.secret.is_empty() {
            -1
        } else {
            DEFAULT_PORTS[cur_port]
        };
        if port == -1 { addr.port } else { port }
    }

    pub fn next_address_or_port(&mut self, flags: i32) {
        let flags = self.effective_address_flags(flags);
        let list_len = self.address_list(flags).len();
        let mut cur_addr = self.current_address_index(flags);
        let mut cur_port = self.current_port_index(flags);

        let try_next_port = if (flags & tcp_address_flag::STATIC) == 0 && cur_addr < list_len {
            (self.address_list(flags)[cur_addr].flags & tcp_address_flag::STATIC) == 0
        } else {
            true
        };
        if try_next_port && cur_port + 1 < 4 {
            cur_port += 1;
        } else {
            if cur_addr + 1 < list_len {
                cur_addr += 1;
            } else {
                self.repeat_checking_addresses = true;
                cur_addr = 0;
            }
            cur_port = 0;
        }
        self.set_current_address_index(flags, cur_addr);
        self.set_current_port_index(flags, cur_port);
    }

    pub fn is_custom_port(&self, flags: i32) -> bool {
        let flags = self.effective_address_flags(flags);
        let idx = self.current_port_index(flags).min(3);
        DEFAULT_PORTS[idx] != -1
    }

    pub fn add_address_and_port(&mut self, address: &str, port: i32, flags: i32, secret: &str) {
        let (list, _) = self.address_list_and_indices_mut(flags);
        if list.iter().any(|a| a.address == address && a.port == port) {
            return;
        }
        list.push(TcpAddress::new(address, port, flags, secret));
    }

    pub fn replace_addresses(&mut self, new_addresses: Vec<TcpAddress>, flags: i32) {
        self.is_cdn_datacenter = (flags & tcp_address_flag::CDN) != 0;
        let prev = self.get_current_address(flags).map(|a| a.address).unwrap_or_default();
        let (list, _) = self.address_list_and_indices_mut(flags);
        *list = new_addresses;
        let next = self.get_current_address(flags).map(|a| a.address).unwrap_or_default();
        if prev != next {
            self.set_current_port_index(flags, 0);
        }
    }

    pub fn clear_auth_key(&mut self, htype: HandshakeType) {
        if htype == HandshakeType::All || self.is_cdn_datacenter {
            self.auth_key_perm = None;
            self.auth_key_perm_id = 0;
            self.server_salts.clear();
        }
        if htype == HandshakeType::MediaTemp || htype == HandshakeType::All {
            self.auth_key_media_temp = None;
            self.auth_key_media_temp_id = 0;
            self.last_init_media_version = 0;
            self.media_server_salts.clear();
        }
        if htype == HandshakeType::Temp || htype == HandshakeType::All {
            self.auth_key_temp = None;
            self.auth_key_temp_id = 0;
            self.last_init_version = 0;
        }
        self.handshakes.clear();
    }

    pub fn clear_server_salts(&mut self, media: bool) {
        if media {
            self.media_server_salts.clear();
        } else {
            self.server_salts.clear();
        }
    }

    pub fn get_server_salt(&mut self, media: bool, now_sec: i32) -> i64 {
        let salts = if media { &mut self.media_server_salts } else { &mut self.server_salts };
        let mut result = 0i64;
        let mut max_rem = 0i32;
        salts.retain(|s| s.valid_until >= now_sec);
        for s in salts.iter() {
            if s.valid_since <= now_sec && s.valid_until > now_sec {
                let rem = (s.valid_until - now_sec).abs();
                if max_rem == 0 || rem > max_rem {
                    max_rem = rem;
                    result = s.salt;
                }
            }
        }
        result
    }

    pub fn merge_server_salts(&mut self, future_salts: &TlFutureSalts, media: bool, now_sec: i32) {
        if future_salts.salts.is_empty() {
            return;
        }
        let salts = if media { &mut self.media_server_salts } else { &mut self.server_salts };
        let mut added = false;
        for s in &future_salts.salts {
            if s.valid_until > now_sec && !salts.iter().any(|e| e.salt == s.salt) {
                salts.push(*s);
                added = true;
            }
        }
        if added {
            salts.sort_by_key(|s| s.valid_since);
        }
    }

    pub fn add_server_salt(&mut self, salt: TlFutureSalt, media: bool) {
        let salts = if media { &mut self.media_server_salts } else { &mut self.server_salts };
        if salts.iter().any(|e| e.salt == salt.salt) {
            return;
        }
        salts.push(salt);
        salts.sort_by_key(|s| s.valid_since);
    }

    pub fn contains_server_salt(&self, value: i64, media: bool) -> bool {
        let salts = if media { &self.media_server_salts } else { &self.server_salts };
        salts.iter().any(|s| s.salt == value)
    }

    pub fn is_handshaking_any(&self) -> bool {
        !self.handshakes.is_empty()
    }

    pub fn is_handshaking(&self, mut media: bool) -> bool {
        if self.handshakes.is_empty() {
            return false;
        }
        if media && (self.is_cdn_datacenter || !PFS_ENABLED) {
            media = false;
        }
        self.handshakes.iter().any(|h| {
            h.handshake_type == HandshakeType::Perm
                || (media && h.handshake_type == HandshakeType::MediaTemp)
                || (!media && h.handshake_type != HandshakeType::MediaTemp)
        })
    }

    pub fn is_handshaking_type(&self, htype: HandshakeType) -> bool {
        self.handshakes.iter().any(|h| h.handshake_type == htype)
    }

    pub fn has_permanent_auth_key(&self) -> bool {
        self.auth_key_perm.is_some()
    }

    pub fn has_media_address(&self, ip_strategy: i32) -> bool {
        if ip_strategy == USE_IPV6_ONLY {
            !self.addresses_ipv6_download.is_empty()
        } else if ip_strategy == USE_IPV4_IPV6_RANDOM {
            !self.addresses_ipv4_download.is_empty() || !self.addresses_ipv6_download.is_empty()
        } else {
            !self.addresses_ipv4_download.is_empty()
        }
    }

    pub fn has_auth_key(&self, conn_type: ConnectionType, allow_pending_key: i32, ip_strategy: i32) -> bool {
        self.get_auth_key(conn_type, false, allow_pending_key, ip_strategy).is_some()
    }

    pub fn get_auth_key(
        &self,
        conn_type: ConnectionType,
        perm: bool,
        allow_pending_key: i32,
        ip_strategy: i32,
    ) -> Option<(&[u8], i64)> {
        let media = conn_type.is_media() && self.has_media_address(ip_strategy);
        self.get_auth_key_for_media(media, perm, allow_pending_key)
    }

    pub fn get_auth_key_for_media(
        &self,
        media: bool,
        perm: bool,
        allow_pending_key: i32,
    ) -> Option<(&[u8], i64)> {
        if self.is_cdn_datacenter || perm || !PFS_ENABLED {
            return self.auth_key_perm.as_deref().map(|k| (k, self.auth_key_perm_id));
        }
        if (allow_pending_key & 1) != 0 {
            for h in &self.handshakes {
                if (media && h.handshake_type == HandshakeType::MediaTemp)
                    || (!media && h.handshake_type == HandshakeType::Temp)
                {
                    if let Some(ref pending) = h.temp_pending_key {
                        return Some((pending.as_slice(), h.temp_pending_key_id));
                    }
                }
            }
        }
        if media {
            self.auth_key_media_temp
                .as_deref()
                .map(|k| (k, self.auth_key_media_temp_id))
        } else {
            self.auth_key_temp.as_deref().map(|k| (k, self.auth_key_temp_id))
        }
    }

    pub fn on_handshake_complete(&mut self, completed: HandshakeCompleted) {
        self.handshakes
            .retain(|h| h.handshake_type != completed.handshake_type);
        let key_vec = completed.auth_key.to_vec();
        match completed.handshake_type {
            HandshakeType::Perm => {
                self.auth_key_perm_id = completed.key_id;
                self.auth_key_perm = Some(key_vec);
            }
            HandshakeType::Temp => {
                self.auth_key_temp_id = completed.key_id;
                self.auth_key_temp = Some(key_vec);
                self.last_init_version = 0;
            }
            HandshakeType::MediaTemp => {
                self.auth_key_media_temp_id = completed.key_id;
                self.auth_key_media_temp = Some(key_vec);
                self.last_init_media_version = 0;
            }
            _ => {}
        }
    }

    pub fn encrypt_packet(
        &self,
        auth_key: &[u8],
        auth_key_id: i64,
        salt: i64,
        session_id: i64,
        msg_id: i64,
        seq_no: i32,
        body: &[u8],
        pfs_init: bool,
    ) -> Result<(PooledBuffer, i32), TgNetError> {
        if auth_key.len() != 256 {
            return Err(TgNetError::Protocol("invalid encryption auth key length".into()));
        }
        let mtproto_version = if pfs_init { 1 } else { 2 };
        let message_size = body.len();
        let rem = (32 + message_size) % 16;
        let mut additional_size = if rem != 0 { 16 - rem } else { 0 };
        if mtproto_version == 2 {
            let mut idx = [0u8; 1];
            rand::thread_rng().fill_bytes(&mut idx);
            additional_size += (2 + usize::from(idx[0] % 14)) * 16;
        }
        let total = 24 + 32 + message_size + additional_size;
        let mut buf = BuffersStorage::global().get_free_buffer(total);
        buf.write_int64(auth_key_id)?;
        buf.set_position(24);

        if pfs_init {
            let mut r = [0u8; 16];
            rand::thread_rng().fill_bytes(&mut r);
            buf.write_bytes(&r)?;
        } else {
            buf.write_int64(salt)?;
            buf.write_int64(session_id)?;
        }
        buf.write_int64(msg_id)?;
        buf.write_int32(seq_no)?;
        buf.write_int32(message_size as i32)?;
        buf.write_bytes(body)?;
        if additional_size > 0 {
            let start = buf.position();
            rand::thread_rng().fill_bytes(&mut buf.as_full_bytes_mut()[start..start + additional_size]);
        }

        let mut msg_key_hash = [0u8; 32];
        let quick_ack_id: i32;
        if mtproto_version == 2 {
            let mut h = Sha256::new();
            h.update(&auth_key[88..120]);
            h.update(&buf.as_full_bytes()[24..total]);
            msg_key_hash.copy_from_slice(&h.finalize());
            quick_ack_id = (i32::from_le_bytes(msg_key_hash[0..4].try_into().unwrap())) & 0x7fff_ffff;
        } else {
            let s1 = Sha1::digest(&buf.as_full_bytes()[24..24 + 32 + message_size]);
            msg_key_hash[4..24].copy_from_slice(&s1);
            quick_ack_id = (i32::from_le_bytes(msg_key_hash[4..8].try_into().unwrap())) & 0x7fff_ffff;
        }

        let msg_key: [u8; 16] = msg_key_hash[8..24].try_into().unwrap();
        buf.as_full_bytes_mut()[8..24].copy_from_slice(&msg_key);

        let (aes_key, mut aes_iv) = generate_message_key(auth_key, &msg_key, false, mtproto_version);
        aes_ige_in_place(&mut buf.as_full_bytes_mut()[24..total], &aes_key, &mut aes_iv, true);
        buf.set_position(0);
        buf.set_limit(total);
        Ok((buf, quick_ack_id))
    }

    pub fn decrypt_server_response(
        &self,
        auth_key: &[u8],
        auth_key_id: i64,
        packet_key_id: i64,
        msg_key: &[u8; 16],
        encrypted_data: &mut [u8],
    ) -> bool {
        self.decrypt_server_response_reason(auth_key, auth_key_id, packet_key_id, msg_key, encrypted_data).is_ok()
    }

    pub fn decrypt_server_response_reason(
        &self,
        auth_key: &[u8],
        auth_key_id: i64,
        packet_key_id: i64,
        msg_key: &[u8; 16],
        encrypted_data: &mut [u8],
    ) -> Result<(), &'static str> {
        if auth_key.len() != 256 {
            return Err("key_len");
        }
        if auth_key_id != packet_key_id {
            return Err("key_id");
        }
        if encrypted_data.len() < 32 {
            return Err("enc_len");
        }
        let (aes_key, mut aes_iv) = generate_message_key(auth_key, msg_key, true, 2);
        if !aes_ige_in_place(encrypted_data, &aes_key, &mut aes_iv, false) {
            return Err("ige");
        }
        let msg_len = u32::from_le_bytes(encrypted_data[28..32].try_into().unwrap()) as usize;
        if msg_len > encrypted_data.len().saturating_sub(32) {
            return Err("msg_len");
        }
        let padding_len = encrypted_data.len() - (msg_len + 32);
        if !(12..=1024).contains(&padding_len) {
            return Err("pad_len");
        }
        let mut h = Sha256::new();
        h.update(&auth_key[88 + 8..88 + 40]);
        h.update(&encrypted_data);
        let computed = h.finalize();
        if &computed[8..24] == msg_key {
            Ok(())
        } else {
            Err("msg_key")
        }
    }

    fn address_list(&self, flags: i32) -> &Vec<TcpAddress> {
        if (flags & tcp_address_flag::TEMP) != 0 {
            &self.addresses_ipv4_temp
        } else if (flags & tcp_address_flag::DOWNLOAD) != 0 {
            if (flags & tcp_address_flag::IPV6) != 0 {
                &self.addresses_ipv6_download
            } else {
                &self.addresses_ipv4_download
            }
        } else if (flags & tcp_address_flag::IPV6) != 0 {
            &self.addresses_ipv6
        } else {
            &self.addresses_ipv4
        }
    }

    fn address_list_and_indices_mut(&mut self, flags: i32) -> (&mut Vec<TcpAddress>, &mut usize) {
        if (flags & tcp_address_flag::TEMP) != 0 {
            (&mut self.addresses_ipv4_temp, &mut self.current_address_num_ipv4_temp)
        } else if (flags & tcp_address_flag::DOWNLOAD) != 0 {
            if (flags & tcp_address_flag::IPV6) != 0 {
                (&mut self.addresses_ipv6_download, &mut self.current_address_num_ipv6_download)
            } else {
                (&mut self.addresses_ipv4_download, &mut self.current_address_num_ipv4_download)
            }
        } else if (flags & tcp_address_flag::IPV6) != 0 {
            (&mut self.addresses_ipv6, &mut self.current_address_num_ipv6)
        } else {
            (&mut self.addresses_ipv4, &mut self.current_address_num_ipv4)
        }
    }

    fn current_address_index(&self, flags: i32) -> usize {
        if (flags & tcp_address_flag::TEMP) != 0 {
            self.current_address_num_ipv4_temp
        } else if (flags & tcp_address_flag::DOWNLOAD) != 0 {
            if (flags & tcp_address_flag::IPV6) != 0 {
                self.current_address_num_ipv6_download
            } else {
                self.current_address_num_ipv4_download
            }
        } else if (flags & tcp_address_flag::IPV6) != 0 {
            self.current_address_num_ipv6
        } else {
            self.current_address_num_ipv4
        }
    }

    fn set_current_address_index(&mut self, flags: i32, val: usize) {
        if (flags & tcp_address_flag::TEMP) != 0 {
            self.current_address_num_ipv4_temp = val;
        } else if (flags & tcp_address_flag::DOWNLOAD) != 0 {
            if (flags & tcp_address_flag::IPV6) != 0 {
                self.current_address_num_ipv6_download = val;
            } else {
                self.current_address_num_ipv4_download = val;
            }
        } else if (flags & tcp_address_flag::IPV6) != 0 {
            self.current_address_num_ipv6 = val;
        } else {
            self.current_address_num_ipv4 = val;
        }
    }

    fn current_port_index(&self, flags: i32) -> usize {
        if (flags & tcp_address_flag::TEMP) != 0 {
            self.current_port_num_ipv4_temp
        } else if (flags & tcp_address_flag::DOWNLOAD) != 0 {
            if (flags & tcp_address_flag::IPV6) != 0 {
                self.current_port_num_ipv6_download
            } else {
                self.current_port_num_ipv4_download
            }
        } else if (flags & tcp_address_flag::IPV6) != 0 {
            self.current_port_num_ipv6
        } else {
            self.current_port_num_ipv4
        }
    }

    fn set_current_port_index(&mut self, flags: i32, val: usize) {
        if (flags & tcp_address_flag::TEMP) != 0 {
            self.current_port_num_ipv4_temp = val;
        } else if (flags & tcp_address_flag::DOWNLOAD) != 0 {
            if (flags & tcp_address_flag::IPV6) != 0 {
                self.current_port_num_ipv6_download = val;
            } else {
                self.current_port_num_ipv4_download = val;
            }
        } else if (flags & tcp_address_flag::IPV6) != 0 {
            self.current_port_num_ipv6 = val;
        } else {
            self.current_port_num_ipv4 = val;
        }
    }
}

pub fn generate_message_key(
    auth_key: &[u8],
    message_key: &[u8; 16],
    incoming: bool,
    mtproto_version: i32,
) -> ([u8; 32], [u8; 32]) {
    let x = if incoming { 8 } else { 0 };
    let mut aes_key = [0u8; 32];
    let mut aes_iv = [0u8; 32];
    if mtproto_version == 2 {
        let mut h1 = Sha256::new();
        h1.update(message_key);
        h1.update(&auth_key[x..x + 36]);
        let sha_a = h1.finalize();

        let mut h2 = Sha256::new();
        h2.update(&auth_key[40 + x..40 + x + 36]);
        h2.update(message_key);
        let sha_b = h2.finalize();

        aes_key[0..8].copy_from_slice(&sha_a[0..8]);
        aes_key[8..24].copy_from_slice(&sha_b[8..24]);
        aes_key[24..32].copy_from_slice(&sha_a[24..32]);

        aes_iv[0..8].copy_from_slice(&sha_b[0..8]);
        aes_iv[8..24].copy_from_slice(&sha_a[8..24]);
        aes_iv[24..32].copy_from_slice(&sha_b[24..32]);
    } else {
        let mut h1 = Sha1::new();
        h1.update(message_key);
        h1.update(&auth_key[x..x + 32]);
        let s1 = h1.finalize();
        aes_key[0..8].copy_from_slice(&s1[0..8]);
        aes_iv[0..12].copy_from_slice(&s1[8..20]);

        let mut h2 = Sha1::new();
        h2.update(&auth_key[32 + x..32 + x + 16]);
        h2.update(message_key);
        h2.update(&auth_key[48 + x..48 + x + 16]);
        let s2 = h2.finalize();
        aes_key[8..20].copy_from_slice(&s2[8..20]);
        aes_iv[12..20].copy_from_slice(&s2[0..8]);

        let mut h3 = Sha1::new();
        h3.update(&auth_key[64 + x..64 + x + 32]);
        h3.update(message_key);
        let s3 = h3.finalize();
        aes_key[20..32].copy_from_slice(&s3[4..16]);
        aes_iv[20..24].copy_from_slice(&s3[16..20]);

        let mut h4 = Sha1::new();
        h4.update(message_key);
        h4.update(&auth_key[96 + x..96 + x + 32]);
        let s4 = h4.finalize();
        aes_iv[24..32].copy_from_slice(&s4[0..8]);
    }
    (aes_key, aes_iv)
}

/// DNS TXT simple config RSA+AES-256-CBC+SHA-256 decoder matching `Datacenter::decodeSimpleConfig`.
pub fn decode_simple_config(buffer: &mut NativeByteBuffer) -> Option<TlHelpConfigSimple> {
    if buffer.limit() < 256 {
        return None;
    }
    let rsa = parse_rsa_public_key_pem(SIMPLE_CONFIG_RSA_PUBLIC_KEY_PEM)?;
    let bytes_in = &buffer.as_bytes()[..256];
    let x = BigUint::from_bytes_be(bytes_in);
    let y = x.modpow(&rsa.e, &rsa.n);
    let y_be = y.to_bytes_be();
    if y_be.len() > 256 {
        return None;
    }
    let mut dec = [0u8; 256];
    let pad = 256 - y_be.len();
    dec[pad..].copy_from_slice(&y_be);

    let key: [u8; 32] = dec[0..32].try_into().unwrap();
    let iv: [u8; 16] = dec[16..32].try_into().unwrap();
    if !aes_cbc_in_place(&mut dec[32..256], &key, &iv, false, 0) {
        return None;
    }
    let sha = Sha256::digest(&dec[32..256 - 16]);
    if &sha[..16] != &dec[256 - 16..256] {
        return None;
    }
    let data_len = u32::from_le_bytes(dec[32..36].try_into().unwrap()) as usize;
    if data_len == 0 || data_len > 256 - 32 - 16 || (data_len & 3) != 0 {
        return None;
    }
    let mut inner = NativeByteBuffer::from_slice(&dec[36..256 - 16]);
    let ctor = inner.read_uint32().ok()?;
    TlHelpConfigSimple::deserialize(&mut inner, ctor).ok()
}

fn write_opt_key(
    stream: &mut NativeByteBuffer,
    key: Option<&[u8]>,
    key_id: i64,
) -> Result<(), TgNetError> {
    if let Some(bytes) = key {
        stream.write_int32(bytes.len() as i32)?;
        stream.write_bytes(bytes)?;
    } else {
        stream.write_int32(0)?;
    }
    stream.write_int64(key_id)
}

fn read_temporary_auth_key(data: &mut NativeByteBuffer, length: usize) -> Result<Option<Vec<u8>>, TgNetError> {
    if length == 0 {
        return Ok(None);
    }
    if length == 256 {
        return data.read_bytes_vec(length).map(Some);
    }
    // Temporary keys can be regenerated from the permanent key. Preserve the
    // account when a malformed key has a bounded, safely skippable payload.
    if length > data.remaining() {
        return Err(TgNetError::BufferUnderflow("temporary auth key length"));
    }
    data.skip(length);
    Ok(None)
}

fn decode_hex_secret(hex: &str) -> String {
    let b = hex.as_bytes();
    let mut out = Vec::with_capacity(b.len() / 2);
    for pair in b.chunks_exact(2) {
        let v = (char2int(pair[0]) * 16 + char2int(pair[1])) as u8;
        out.push(v);
    }
    String::from_utf8_lossy(&out).into_owned()
}

#[cfg(test)]
mod auth_key_boundary_tests {
    use super::*;

    #[test]
    fn malformed_persisted_keys_cannot_become_active_or_discard_valid_permanent_keys() {
        for slot in 0..3 {
            for length in [1, 32, 120, 255, 257] {
                let mut dc = Datacenter::new(0, 2, "");
                dc.auth_key_perm = Some(vec![0x33; 256]);
                dc.auth_key_perm_id = 123;
                dc.auth_key_temp_id = 456;
                dc.auth_key_media_temp_id = 789;
                dc.authorized = true;
                dc.server_salts.push(TlFutureSalt { valid_since: 1, valid_until: 2, salt: 9 });
                let key = Some(vec![0x5a; length]);
                match slot {
                    0 => dc.auth_key_perm = key,
                    1 => dc.auth_key_temp = key,
                    _ => dc.auth_key_media_temp = key,
                }
                let mut buffer = NativeByteBuffer::new(2048);
                dc.serialize_to_stream(&mut buffer).unwrap();
                buffer.flip();
                let decoded = Datacenter::from_stream(0, "", &mut buffer);
                if slot == 0 {
                    assert!(decoded.is_err(), "permanent key length={length}");
                } else {
                    let decoded = decoded.unwrap();
                    assert_eq!(decoded.auth_key_perm, Some(vec![0x33; 256]));
                    assert_eq!(decoded.auth_key_perm_id, 123);
                    assert!(decoded.authorized);
                    assert!(decoded.auth_key_temp.is_none());
                    assert_eq!(decoded.auth_key_temp_id, 0);
                    assert!(decoded.auth_key_media_temp.is_none());
                    assert_eq!(decoded.auth_key_media_temp_id, 0);
                    assert_eq!(decoded.server_salts, dc.server_salts, "following fields must remain aligned");
                }
            }
        }
    }

    #[test]
    fn truncated_temporary_key_is_rejected_without_skipping_following_fields() {
        let mut data = NativeByteBuffer::from_slice(&[0x55; 32]);
        assert!(read_temporary_auth_key(&mut data, 255).is_err());
        assert_eq!(data.position(), 0);
    }

    #[test]
    fn invalid_keys_cannot_panic_or_mutate_incoming_packets() {
        let dc = Datacenter::new(0, 2, "");
        for length in [0, 1, 32, 120, 255, 257] {
            let key = vec![0x5a; length];
            for pfs_init in [false, true] {
                assert!(dc.encrypt_packet(&key, 123, 0, 0, 101, 1, &[0; 16], pfs_init).is_err());
            }
            let mut encrypted = [0x77; 64];
            assert!(!dc.decrypt_server_response(&key, 123, 123, &[0; 16], &mut encrypted));
            assert_eq!(encrypted, [0x77; 64]);
        }
    }
}
