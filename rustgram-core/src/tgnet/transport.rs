//! Obfuscated2 (AES-256-CTR + abridged/intermediate/padded/FakeTLS), SOCKS5 proxy
//! negotiation, and incremental packet reassembly mirrored from `Connection.cpp` &
//! `ConnectionSocket.cpp`, plus async `tokio::net::TcpStream` socket tasks.

use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};

use aes::cipher::{BlockEncrypt, KeyInit};
use aes::{Aes256, Block};
use rand::RngCore;
use sha2::{Digest, Sha256};

use super::buffers::{BuffersStorage, PooledBuffer};
use super::defines::ConnectionType;
use super::tls_hello::{hmac_sha256, TlsHello};
use super::TgNetError;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ProtocolType {
    Ef,
    Ee,
    Dd,
    Tls,
}

impl ProtocolType {
    pub fn from_secret(secret: &[u8]) -> Self {
        if secret.len() > 17 && secret[0] == 0xee {
            Self::Tls
        } else if secret.len() >= 17 && secret[0] == 0xdd {
            Self::Dd
        } else {
            Self::Ef
        }
    }

    pub fn allows_custom_padding(self) -> bool {
        matches!(self, Self::Tls | Self::Dd | Self::Ef)
    }
}

/// Exact OpenSSL `AES_ctr128_encrypt` state machine (big-endian 128-bit counter).
#[derive(Clone)]
pub struct Aes256CtrStream {
    cipher: Aes256,
    iv: [u8; 16],
    ecount: [u8; 16],
    num: usize,
}

impl Aes256CtrStream {
    pub fn new(key: &[u8; 32], iv: &[u8; 16]) -> Self {
        Self {
            cipher: Aes256::new_from_slice(key).expect("32-byte AES key"),
            iv: *iv,
            ecount: [0u8; 16],
            num: 0,
        }
    }

    #[inline]
    fn increment_be_128(counter: &mut [u8; 16]) {
        for b in counter.iter_mut().rev() {
            let (next, overflow) = b.overflowing_add(1);
            *b = next;
            if !overflow {
                break;
            }
        }
    }

    pub fn apply_keystream(&mut self, data: &mut [u8]) {
        let mut n = self.num;
        for byte in data.iter_mut() {
            if n == 0 {
                let mut block = Block::clone_from_slice(&self.iv);
                self.cipher.encrypt_block(&mut block);
                self.ecount.copy_from_slice(&block);
                Self::increment_be_128(&mut self.iv);
            }
            *byte ^= self.ecount[n];
            n = (n + 1) % 16;
        }
        self.num = n;
    }
}

fn derive_key_with_secret(key32: &[u8], secret: Option<&[u8]>) -> [u8; 32] {
    let mut out = [0u8; 32];
    let Some(secret_bytes) = secret else {
        out.copy_from_slice(key32);
        return out;
    };
    if secret_bytes.is_empty() {
        out.copy_from_slice(key32);
        return out;
    }
    let slice = if secret_bytes.len() >= 17 && (secret_bytes[0] == 0xdd || secret_bytes[0] == 0xee) {
        &secret_bytes[1..17]
    } else {
        &secret_bytes[..secret_bytes.len().min(16)]
    };
    let mut hasher = Sha256::new();
    hasher.update(key32);
    hasher.update(slice);
    out.copy_from_slice(&hasher.finalize());
    out
}

#[derive(Debug)]
pub enum DecodedFrame {
    QuickAck(i32),
    Packet(PooledBuffer),
}

/// Bidirectional MTProto Obfuscated2 codec + stream packet assembler matching `Connection.cpp`.
pub struct ObfuscatedTransport {
    pub protocol: ProtocolType,
    encrypt: Aes256CtrStream,
    decrypt: Aes256CtrStream,
    first_packet_pending: bool,
    init_header: [u8; 64],
    partial: Option<PooledBuffer>,
    expected_total_len: usize,
}

impl ObfuscatedTransport {
    pub fn new(
        protocol: ProtocolType,
        secret: Option<&[u8]>,
        dc_id: u32,
        is_media: bool,
        test_backend: bool,
    ) -> Self {
        let mut bytes = [0u8; 64];
        let mut rng = rand::thread_rng();
        loop {
            rng.fill_bytes(&mut bytes);
            let val = u32::from_le_bytes(bytes[0..4].try_into().unwrap());
            let val2 = u32::from_le_bytes(bytes[4..8].try_into().unwrap());
            if protocol == ProtocolType::Tls
                || (bytes[0] != 0xef
                    && val != 0x4441_4548
                    && val != 0x5453_4f50
                    && val != 0x2054_4547
                    && val != 0x4954_504f
                    && val != 0xeeee_eeee
                    && val != 0xdddd_dddd
                    && val != 0x0201_0316
                    && val2 != 0x0000_0000)
            {
                let tag = match protocol {
                    ProtocolType::Ef => 0xef,
                    ProtocolType::Dd | ProtocolType::Tls => 0xdd,
                    ProtocolType::Ee => 0xee,
                };
                bytes[56..60].fill(tag);

                if secret.map_or(false, |s| !s.is_empty()) {
                    let base = if test_backend {
                        (10000 + dc_id) as i16
                    } else {
                        dc_id as i16
                    };
                    let signed_dc = if is_media { -base } else { base };
                    let dc_bytes = signed_dc.to_le_bytes();
                    bytes[60] = dc_bytes[0];
                    bytes[61] = dc_bytes[1];
                }
                break;
            }
        }

        let enc_key = derive_key_with_secret(&bytes[8..40], secret);
        let enc_iv: [u8; 16] = bytes[40..56].try_into().unwrap();
        let mut encrypt = Aes256CtrStream::new(&enc_key, &enc_iv);

        let mut rev = [0u8; 48];
        for a in 0..48 {
            rev[a] = bytes[55 - a];
        }
        let dec_key = derive_key_with_secret(&rev[0..32], secret);
        let dec_iv: [u8; 16] = rev[32..48].try_into().unwrap();
        let decrypt = Aes256CtrStream::new(&dec_key, &dec_iv);

        let mut encrypted_init = bytes;
        encrypt.apply_keystream(&mut encrypted_init);
        bytes[56..64].copy_from_slice(&encrypted_init[56..64]);

        Self {
            protocol,
            encrypt,
            decrypt,
            first_packet_pending: true,
            init_header: bytes,
            partial: None,
            expected_total_len: 0,
        }
    }

    pub fn encode_packet(&mut self, payload: &mut [u8], report_ack: bool, encrypted_mtproto: bool) -> Vec<u8> {
        let mut rng = rand::thread_rng();
        let mut additional_len = 0usize;
        if self.protocol != ProtocolType::Ef {
            let mut r = rng.next_u32() as usize;
            if self.protocol == ProtocolType::Dd || self.protocol == ProtocolType::Tls {
                additional_len = r % if encrypted_mtproto { 16 } else { 257 };
            } else if !encrypted_mtproto {
                r %= 257;
                let rem = r % 4;
                if rem != 0 {
                    r += 4 - rem;
                }
                additional_len = r;
            }
        }

        let mut out = Vec::with_capacity(
            (if self.first_packet_pending { 64 } else { 0 }) + 4 + payload.len() + additional_len,
        );
        if self.first_packet_pending {
            out.extend_from_slice(&self.init_header);
            self.first_packet_pending = false;
        }

        if self.protocol == ProtocolType::Ef {
            let pkt_words = payload.len() / 4;
            if pkt_words < 0x7f {
                let mut b = [pkt_words as u8];
                if report_ack {
                    b[0] |= 1 << 7;
                }
                self.encrypt.apply_keystream(&mut b);
                out.extend_from_slice(&b);
            } else {
                let mut word = ((pkt_words as u32) << 8) + 0x7f;
                if report_ack {
                    word |= 1 << 7;
                }
                let mut hdr = word.to_le_bytes();
                self.encrypt.apply_keystream(&mut hdr);
                out.extend_from_slice(&hdr);
            }
        } else {
            let mut pkt_len = (payload.len() + additional_len) as u32;
            if report_ack {
                pkt_len |= 0x8000_0000;
            }
            let mut hdr = pkt_len.to_le_bytes();
            self.encrypt.apply_keystream(&mut hdr);
            out.extend_from_slice(&hdr);
        }

        self.encrypt.apply_keystream(payload);
        out.extend_from_slice(payload);

        if additional_len > 0 {
            let mut pad = vec![0u8; additional_len];
            rng.fill_bytes(&mut pad);
            self.encrypt.apply_keystream(&mut pad);
            out.extend_from_slice(&pad);
        }

        out
    }

    pub fn feed_received(&mut self, incoming: &[u8]) -> Result<Vec<DecodedFrame>, TgNetError> {
        let mut decrypted = BuffersStorage::global().get_free_buffer(incoming.len());
        decrypted.as_full_bytes_mut()[..incoming.len()].copy_from_slice(incoming);
        self.decrypt.apply_keystream(&mut decrypted.as_full_bytes_mut()[..incoming.len()]);

        // Combine any carried over partial packet header/body.
        let mut combined = if let Some(mut prev) = self.partial.take() {
            let prev_len = prev.position();
            let total = prev_len + incoming.len();
            let mut merged = BuffersStorage::global().get_free_buffer(total);
            merged.as_full_bytes_mut()[..prev_len].copy_from_slice(&prev.as_full_bytes()[..prev_len]);
            merged.as_full_bytes_mut()[prev_len..total]
                .copy_from_slice(&decrypted.as_full_bytes()[..incoming.len()]);
            prev.clear();
            merged
        } else {
            decrypted
        };
        combined.set_position(0);

        let mut frames = Vec::new();
        while combined.has_remaining() {
            let mark = combined.position();
            let packet_len = if self.protocol == ProtocolType::Ef {
                let first = combined.read_byte()?;
                if (first & (1 << 7)) != 0 {
                    combined.set_position(mark);
                    if combined.remaining() < 4 {
                        self.stash_partial(&combined, mark);
                        break;
                    }
                    let ack_id = combined.read_big_int32()? & !(1 << 31);
                    frames.push(DecodedFrame::QuickAck(ack_id));
                    continue;
                }
                if first != 0x7f {
                    usize::from(first) * 4
                } else {
                    combined.set_position(mark);
                    if combined.remaining() < 4 {
                        self.stash_partial(&combined, mark);
                        break;
                    }
                    ((combined.read_uint32()? >> 8) as usize) * 4
                }
            } else {
                if combined.remaining() < 4 {
                    self.stash_partial(&combined, mark);
                    break;
                }
                let f_int = combined.read_uint32()?;
                if (f_int & 0x8000_0000) != 0 {
                    frames.push(DecodedFrame::QuickAck((f_int & 0x7fff_ffff) as i32));
                    continue;
                }
                f_int as usize
            };

            if ((self.protocol != ProtocolType::Dd && self.protocol != ProtocolType::Tls)
                && packet_len % 4 != 0)
                || packet_len > 2 * 1024 * 1024
            {
                return Err(TgNetError::Protocol(format!(
                    "invalid packet length {packet_len}"
                )));
            }

            if packet_len > combined.remaining() {
                self.expected_total_len = (combined.position() - mark) + packet_len;
                self.stash_partial(&combined, mark);
                break;
            }

            let mut pkt = BuffersStorage::global().get_free_buffer(packet_len);
            combined.read_bytes_into(pkt.as_bytes_mut())?;
            pkt.set_position(0);
            pkt.set_limit(packet_len);
            frames.push(DecodedFrame::Packet(pkt));
        }

        self.expected_total_len = 0;
        Ok(frames)
    }

    fn stash_partial(&mut self, buf: &PooledBuffer, from: usize) {
        let rem = buf.limit().saturating_sub(from);
        let mut p = BuffersStorage::global().get_free_buffer(rem.max(16384));
        p.as_full_bytes_mut()[..rem].copy_from_slice(&buf.as_bytes()[from..buf.limit()]);
        p.set_position(rem);
        p.set_limit(rem);
        self.partial = Some(p);
    }
}

/// FakeTLS record wrapper + ServerHello HMAC verifier matching `ConnectionSocket.cpp`.
pub struct FakeTlsFramer {
    secret_key: [u8; 16],
    client_random: [u8; 32],
    server_hello_verified: bool,
    first_send_ccs: bool,
    handshake_buf: Vec<u8>,
    rx_record_buf: Vec<u8>,
}

impl FakeTlsFramer {
    pub fn from_secret(secret: &[u8]) -> Option<(Self, String)> {
        if secret.len() <= 17 || secret[0] != 0xee {
            return None;
        }
        let mut secret_key = [0u8; 16];
        secret_key.copy_from_slice(&secret[1..17]);
        let domain = String::from_utf8_lossy(&secret[17..]).into_owned();
        Some((
            Self {
                secret_key,
                client_random: [0u8; 32],
                server_hello_verified: false,
                first_send_ccs: true,
                handshake_buf: Vec::new(),
                rx_record_buf: Vec::new(),
            },
            domain,
        ))
    }

    pub fn build_client_hello(&mut self, domain: &str, current_time: i32) -> Vec<u8> {
        let (hello, client_random) =
            TlsHello::build_signed_client_hello(domain, &self.secret_key, current_time);
        self.client_random = client_random;
        hello
    }

    pub fn is_handshake_complete(&self) -> bool {
        self.server_hello_verified
    }

    /// Consumes server bytes during TLS ServerHello phase. Returns leftover application bytes once verified.
    pub fn feed_server_hello(&mut self, data: &[u8]) -> Result<Option<Vec<u8>>, TgNetError> {
        self.handshake_buf.extend_from_slice(data);
        if self.handshake_buf.len() > 64 * 1024 {
            return Err(TgNetError::Protocol("FakeTLS server hello too large".into()));
        }
        if self.handshake_buf.len() < 16 {
            return Ok(None);
        }
        if &self.handshake_buf[0..3] != b"\x16\x03\x03" {
            return Err(TgNetError::Protocol("FakeTLS hello1 mismatch".into()));
        }
        let len1 = ((self.handshake_buf[3] as usize) << 8) | (self.handshake_buf[4] as usize);
        if len1 > 64 * 1024 - 5 {
            return Err(TgNetError::Protocol("FakeTLS len1 invalid".into()));
        }
        if self.handshake_buf.len() < 5 + len1 + 11 {
            return Ok(None);
        }
        if &self.handshake_buf[5 + len1..5 + len1 + 9] != b"\x14\x03\x03\x00\x01\x01\x17\x03\x03" {
            return Err(TgNetError::Protocol("FakeTLS hello2 mismatch".into()));
        }
        let len2 = ((self.handshake_buf[5 + len1 + 9] as usize) << 8)
            | (self.handshake_buf[5 + len1 + 10] as usize);
        if len2 > 64 * 1024 - len1 - 5 - 11 {
            return Err(TgNetError::Protocol("FakeTLS len2 invalid".into()));
        }
        let total = 5 + len1 + 11 + len2;
        if self.handshake_buf.len() < total {
            return Ok(None);
        }

        let mut verify_buf = self.handshake_buf[..total].to_vec();
        let expected_hmac: [u8; 32] = verify_buf[11..43].try_into().unwrap();
        verify_buf[11..43].fill(0);

        let mut mac_input = Vec::with_capacity(32 + total);
        mac_input.extend_from_slice(&self.client_random);
        mac_input.extend_from_slice(&verify_buf);
        let computed = hmac_sha256(&self.secret_key, &mac_input);
        if computed != expected_hmac {
            return Err(TgNetError::Protocol("FakeTLS HMAC mismatch".into()));
        }

        self.server_hello_verified = true;
        let leftover = self.handshake_buf[total..].to_vec();
        self.handshake_buf.clear();
        Ok(Some(leftover))
    }

    pub fn wrap_outgoing(&mut self, mut payload: &[u8]) -> Vec<u8> {
        let mut out = Vec::with_capacity(payload.len() + 32);
        while !payload.is_empty() {
            let chunk_len = payload.len().min(2878);
            if self.first_send_ccs {
                out.extend_from_slice(b"\x14\x03\x03\x00\x01\x01");
                self.first_send_ccs = false;
            }
            out.extend_from_slice(b"\x17\x03\x03");
            out.push(((chunk_len >> 8) & 0xff) as u8);
            out.push((chunk_len & 0xff) as u8);
            out.extend_from_slice(&payload[..chunk_len]);
            payload = &payload[chunk_len..];
        }
        out
    }

    pub fn unwrap_incoming(&mut self, data: &[u8]) -> Result<Vec<u8>, TgNetError> {
        self.rx_record_buf.extend_from_slice(data);
        let mut app_data = Vec::new();
        while self.rx_record_buf.len() >= 5 {
            if &self.rx_record_buf[0..3] != b"\x17\x03\x03" {
                return Err(TgNetError::Protocol("FakeTLS record header mismatch".into()));
            }
            let len = ((self.rx_record_buf[3] as usize) << 8) | (self.rx_record_buf[4] as usize);
            if len > 64 * 1024 {
                return Err(TgNetError::Protocol("FakeTLS record length invalid".into()));
            }
            if self.rx_record_buf.len() < 5 + len {
                break;
            }
            app_data.extend_from_slice(&self.rx_record_buf[5..5 + len]);
            self.rx_record_buf.drain(0..5 + len);
        }
        Ok(app_data)
    }
}

/// Pure SOCKS5 helper matching `ConnectionSocket.cpp:540-589`.
pub fn build_socks5_greeting() -> [u8; 4] {
    [0x05, 0x02, 0x00, 0x02]
}

pub fn build_socks5_auth(username: &str, password: &str) -> Vec<u8> {
    let u = &username.as_bytes()[..username.len().min(255)];
    let p = &password.as_bytes()[..password.len().min(255)];
    let mut buf = Vec::with_capacity(3 + u.len() + p.len());
    buf.push(0x01);
    buf.push(u.len() as u8);
    buf.extend_from_slice(u);
    buf.push(p.len() as u8);
    buf.extend_from_slice(p);
    buf
}

pub fn build_socks5_connect(target_ip: &str, target_port: u16) -> Result<Vec<u8>, TgNetError> {
    let ip: IpAddr = target_ip
        .parse()
        .map_err(|_| TgNetError::Protocol(format!("invalid SOCKS5 target IP: {target_ip}")))?;
    let mut buf = Vec::with_capacity(22);
    buf.push(0x05);
    buf.push(0x01);
    buf.push(0x00);
    match ip {
        IpAddr::V4(v4) => {
            buf.push(0x01);
            buf.extend_from_slice(&v4.octets());
        }
        IpAddr::V6(v6) => {
            buf.push(0x04);
            buf.extend_from_slice(&v6.octets());
        }
    }
    buf.extend_from_slice(&target_port.to_be_bytes());
    Ok(buf)
}

pub fn parse_socket_addr(ip_or_host: &str, port: u16) -> Option<SocketAddr> {
    if let Ok(v4) = ip_or_host.parse::<Ipv4Addr>() {
        return Some(SocketAddr::new(IpAddr::V4(v4), port));
    }
    if let Ok(v6) = ip_or_host.parse::<Ipv6Addr>() {
        return Some(SocketAddr::new(IpAddr::V6(v6), port));
    }
    None
}

pub fn is_media_connection_type(conn_type: ConnectionType) -> bool {
    matches!(conn_type, ConnectionType::GenericMedia | ConnectionType::Download)
}
