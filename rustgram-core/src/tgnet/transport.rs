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
            cipher: Aes256::new(key.into()),
            iv: *iv,
            ecount: [0u8; 16],
            num: 0,
        }
    }

    #[inline]
    fn increment_be_128(counter: &mut [u8; 16]) {
        let v = u128::from_be_bytes(*counter).wrapping_add(1);
        *counter = v.to_be_bytes();
    }

    pub fn apply_keystream(&mut self, data: &mut [u8]) {
        if data.is_empty() {
            return;
        }
        let mut idx = 0usize;
        let mut n = self.num;

        // Finish unaligned prefix from the current ecount block.
        if n != 0 {
            let take = (16 - n).min(data.len());
            for i in 0..take {
                data[i] ^= self.ecount[n + i];
            }
            n = (n + take) & 15;
            idx = take;
        }

        // CTR counter blocks are independent, so encrypt them in batches. The AES
        // crate dispatches these batches to its parallel hardware/software backend.
        // Eight blocks keep a 128-byte working set on the stack and amortize the
        // per-call block-encryption overhead without allocating.
        while data.len() - idx >= 16 {
            let block_count = ((data.len() - idx) / 16).min(8);
            let mut counter = self.iv;
            let mut blocks: [Block; 8] = core::array::from_fn(|_| Block::default());
            for block in blocks.iter_mut().take(block_count) {
                block.copy_from_slice(&counter);
                Self::increment_be_128(&mut counter);
            }
            self.cipher.encrypt_blocks(&mut blocks[..block_count]);
            for (block_idx, keystream) in blocks.iter().take(block_count).enumerate() {
                let start = idx + block_idx * 16;
                let dst = &mut data[start..start + 16];
                for (byte, key_byte) in dst.iter_mut().zip(keystream) {
                    *byte ^= *key_byte;
                }
            }
            self.iv = counter;
            idx += block_count * 16;
        }

        // Trailing partial block (< 16 bytes).
        if idx < data.len() {
            let mut block = Block::clone_from_slice(&self.iv);
            self.cipher.encrypt_block(&mut block);
            self.ecount.copy_from_slice(&block);
            Self::increment_be_128(&mut self.iv);
            let rem = data.len() - idx;
            for i in 0..rem {
                data[idx + i] ^= self.ecount[i];
            }
            n = rem;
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
    let slice = if secret_bytes.len() >= 17 && (secret_bytes[0] == 0xdd || secret_bytes[0] == 0xee)
    {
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
    rx_buf: Vec<u8>,
    rx_pos: usize,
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
            let val = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
            let val2 = u32::from_le_bytes([bytes[4], bytes[5], bytes[6], bytes[7]]);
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
            rx_buf: Vec::with_capacity(16 * 1024),
            rx_pos: 0,
            expected_total_len: 0,
        }
    }

    pub fn encode_packet(
        &mut self,
        payload: &mut [u8],
        report_ack: bool,
        encrypted_mtproto: bool,
    ) -> Vec<u8> {
        let mut out = Vec::with_capacity(
            (if self.first_packet_pending { 64 } else { 0 }) + 4 + payload.len() + 260,
        );
        self.encode_packet_into(payload, &mut out, report_ack, encrypted_mtproto);
        out
    }

    /// Encodes and encrypts one MTProto packet straight into caller's reusable `out` buffer (zero temp Vecs).
    pub fn encode_packet_into(
        &mut self,
        payload: &[u8],
        out: &mut Vec<u8>,
        report_ack: bool,
        encrypted_mtproto: bool,
    ) {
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

        out.reserve(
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

        let payload_start = out.len();
        out.extend_from_slice(payload);
        self.encrypt.apply_keystream(&mut out[payload_start..]);

        if additional_len > 0 {
            let mut pad = [0u8; 260];
            let pad_slice = &mut pad[..additional_len.min(260)];
            rng.fill_bytes(pad_slice);
            self.encrypt.apply_keystream(pad_slice);
            out.extend_from_slice(pad_slice);
        }
    }

    pub fn feed_received(&mut self, incoming: &[u8]) -> Result<Vec<DecodedFrame>, TgNetError> {
        let mut frames = Vec::new();
        self.feed_received_into(incoming, &mut frames)?;
        Ok(frames)
    }

    pub fn feed_received_into(
        &mut self,
        incoming: &[u8],
        frames: &mut Vec<DecodedFrame>,
    ) -> Result<(), TgNetError> {
        frames.clear();
        if incoming.is_empty() {
            return Ok(());
        }
        let append_start = self.rx_buf.len();
        self.rx_buf.extend_from_slice(incoming);
        self.decrypt
            .apply_keystream(&mut self.rx_buf[append_start..]);

        while self.rx_pos < self.rx_buf.len() {
            let avail = &self.rx_buf[self.rx_pos..];
            let mark = self.rx_pos;
            let (hdr_len, packet_len) = if self.protocol == ProtocolType::Ef {
                let first = avail[0];
                if (first & (1 << 7)) != 0 {
                    if avail.len() < 4 {
                        break;
                    }
                    let big = i32::from_be_bytes([avail[0], avail[1], avail[2], avail[3]]);
                    let ack_id = big & !(1 << 31);
                    frames.push(DecodedFrame::QuickAck(ack_id));
                    self.rx_pos += 4;
                    continue;
                }
                if first != 0x7f {
                    (1usize, usize::from(first) * 4)
                } else {
                    if avail.len() < 4 {
                        break;
                    }
                    let val = u32::from_le_bytes([avail[0], avail[1], avail[2], avail[3]]);
                    (4usize, ((val >> 8) as usize) * 4)
                }
            } else {
                if avail.len() < 4 {
                    break;
                }
                let f_int = u32::from_le_bytes([avail[0], avail[1], avail[2], avail[3]]);
                if (f_int & 0x8000_0000) != 0 {
                    frames.push(DecodedFrame::QuickAck((f_int & 0x7fff_ffff) as i32));
                    self.rx_pos += 4;
                    continue;
                }
                (4usize, f_int as usize)
            };

            if ((self.protocol != ProtocolType::Dd && self.protocol != ProtocolType::Tls)
                && packet_len % 4 != 0)
                || packet_len == 0
                || packet_len > 2 * 1024 * 1024
            {
                return Err(TgNetError::Protocol(format!(
                    "invalid packet length {packet_len}"
                )));
            }

            if avail.len() < hdr_len + packet_len {
                self.expected_total_len = hdr_len + packet_len;
                self.rx_pos = mark;
                break;
            }

            let body_start = self.rx_pos + hdr_len;
            let body_end = body_start + packet_len;
            let mut pkt = BuffersStorage::global().get_free_buffer(packet_len);
            pkt.as_bytes_mut()[..packet_len].copy_from_slice(&self.rx_buf[body_start..body_end]);
            pkt.set_position(0);
            pkt.set_limit(packet_len);
            frames.push(DecodedFrame::Packet(pkt));
            self.rx_pos = body_end;
        }

        // Compact once per batch. Retain capacity for the next media packet rather
        // than reallocating a multi-megabyte buffer for every download chunk.
        if self.rx_pos >= self.rx_buf.len() {
            self.rx_buf.clear();
            self.rx_pos = 0;
            self.expected_total_len = 0;
        } else if self.rx_pos > 16 * 1024 || self.rx_pos * 2 >= self.rx_buf.len() {
            let rem = self.rx_buf.len() - self.rx_pos;
            self.rx_buf.copy_within(self.rx_pos.., 0);
            self.rx_buf.truncate(rem);
            self.rx_pos = 0;
        }
        Ok(())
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
            return Err(TgNetError::Protocol(
                "FakeTLS server hello too large".into(),
            ));
        }
        if self.handshake_buf.len() < 16 {
            return Ok(None);
        }
        if &self.handshake_buf[0..3] != b"\x16\x03\x03" {
            return Err(TgNetError::Protocol("FakeTLS hello1 mismatch".into()));
        }
        let len1 = ((self.handshake_buf[3] as usize) << 8) | (self.handshake_buf[4] as usize);
        // The server random occupies bytes 11..43. Also leave room for
        // the CCS/application record headers before subtracting len1 below.
        if !(38..=64 * 1024 - 16).contains(&len1) {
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
        let Ok(expected_hmac): Result<[u8; 32], _> = verify_buf[11..43].try_into() else {
            return Err(TgNetError::Protocol("FakeTLS verify slice mismatch".into()));
        };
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

    pub fn wrap_outgoing(&mut self, payload: &[u8]) -> Vec<u8> {
        let mut out = Vec::with_capacity(payload.len() + 32);
        self.wrap_outgoing_into(payload, &mut out);
        out
    }

    pub fn wrap_outgoing_into(&mut self, mut payload: &[u8], out: &mut Vec<u8>) {
        let record_headers = payload.len().div_ceil(2878) * 5;
        out.reserve(payload.len() + record_headers + if self.first_send_ccs { 6 } else { 0 });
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
    }

    pub fn unwrap_incoming(&mut self, data: &[u8]) -> Result<Vec<u8>, TgNetError> {
        let mut app_data = Vec::new();
        self.unwrap_incoming_into(data, &mut app_data)?;
        Ok(app_data)
    }

    pub fn unwrap_incoming_into(
        &mut self,
        data: &[u8],
        app_data: &mut Vec<u8>,
    ) -> Result<(), TgNetError> {
        app_data.clear();
        if !data.is_empty() {
            self.rx_record_buf.extend_from_slice(data);
        }
        let mut pos = 0usize;
        while self.rx_record_buf.len().saturating_sub(pos) >= 5 {
            if &self.rx_record_buf[pos..pos + 3] != b"\x17\x03\x03" {
                return Err(TgNetError::Protocol(
                    "FakeTLS record header mismatch".into(),
                ));
            }
            let len = ((self.rx_record_buf[pos + 3] as usize) << 8)
                | (self.rx_record_buf[pos + 4] as usize);
            if len > 64 * 1024 {
                return Err(TgNetError::Protocol("FakeTLS record length invalid".into()));
            }
            if self.rx_record_buf.len() - pos < 5 + len {
                break;
            }
            app_data.extend_from_slice(&self.rx_record_buf[pos + 5..pos + 5 + len]);
            pos += 5 + len;
        }
        if pos >= self.rx_record_buf.len() {
            self.rx_record_buf.clear();
        } else if pos > 0 {
            let rem = self.rx_record_buf.len() - pos;
            self.rx_record_buf.copy_within(pos.., 0);
            self.rx_record_buf.truncate(rem);
        }
        Ok(())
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
    matches!(
        conn_type,
        ConnectionType::GenericMedia | ConnectionType::Download
    )
}

#[cfg(test)]
mod regression_tests {
    use super::*;

    fn tls_framer() -> FakeTlsFramer {
        let mut secret = vec![0xee; 17];
        secret.extend_from_slice(b"example.org");
        FakeTlsFramer::from_secret(&secret).unwrap().0
    }

    #[test]
    fn malformed_tls_hello_lengths_return_errors_without_panicking() {
        for len in [0u16, 1, 26, 37, 65521, 65530, 65535] {
            let mut hello = vec![0; 32];
            hello[..3].copy_from_slice(b"\x16\x03\x03");
            hello[3..5].copy_from_slice(&len.to_be_bytes());
            assert!(
                tls_framer().feed_server_hello(&hello).is_err(),
                "length {len}"
            );
        }
        // Previously accepted a zero-length hello and sliced 11..43 from 16 bytes.
        let mut hello =
            b"\x16\x03\x03\x00\x00\x14\x03\x03\x00\x01\x01\x17\x03\x03\x00\x00".to_vec();
        assert!(tls_framer().feed_server_hello(&hello).is_err());
        hello.truncate(4);
        assert!(tls_framer().feed_server_hello(&hello).unwrap().is_none());
    }

    #[test]
    fn tls_records_survive_every_fragment_boundary() {
        let payload: Vec<u8> = (0..9000).map(|i| i as u8).collect();
        let mut sender = tls_framer();
        sender.first_send_ccs = false;
        let encoded = sender.wrap_outgoing(&payload);
        for chunk_size in [1, 2, 4, 5, 17, 2877, 2878, 4096, 16384] {
            let mut receiver = tls_framer();
            let mut result = Vec::new();
            for chunk in encoded.chunks(chunk_size) {
                result.extend_from_slice(&receiver.unwrap_incoming(chunk).unwrap());
            }
            assert_eq!(result, payload);
        }
    }

    #[test]
    fn fragmented_transport_packets_and_quick_acks_preserve_order() {
        for protocol in [
            ProtocolType::Ef,
            ProtocolType::Ee,
            ProtocolType::Dd,
            ProtocolType::Tls,
        ] {
            for chunk_size in [1, 3, 4, 17, 4096] {
                let mut receiver = ObfuscatedTransport::new(protocol, None, 2, false, false);
                let mut server_cipher = receiver.decrypt.clone();
                let mut wire = Vec::new();
                for size in [4usize, 508, 65536] {
                    if protocol == ProtocolType::Ef {
                        if size / 4 < 127 {
                            wire.push((size / 4) as u8);
                        } else {
                            wire.extend_from_slice(
                                &(((size / 4) as u32 * 256) | 127).to_le_bytes(),
                            );
                        }
                    } else {
                        wire.extend_from_slice(&(size as u32).to_le_bytes());
                    }
                    wire.extend(std::iter::repeat_n(0x5a, size));
                }
                wire.extend_from_slice(&if protocol == ProtocolType::Ef {
                    0x8000_002au32.to_be_bytes()
                } else {
                    0x8000_002au32.to_le_bytes()
                });
                server_cipher.apply_keystream(&mut wire);
                let mut frames = Vec::new();
                for chunk in wire.chunks(chunk_size) {
                    frames.extend(receiver.feed_received(chunk).unwrap());
                }
                assert_eq!(frames.len(), 4);
                for (frame, size) in frames[..3].iter().zip([4, 508, 65536]) {
                    let DecodedFrame::Packet(buffer) = frame else {
                        panic!("expected packet")
                    };
                    assert_eq!(buffer.as_bytes(), vec![0x5a; size]);
                }
                assert!(matches!(frames[3], DecodedFrame::QuickAck(42)));
            }
        }
    }

    #[test]
    fn zero_and_oversized_transport_lengths_are_rejected() {
        for length in [0u32, 2 * 1024 * 1024 + 4] {
            let mut receiver = ObfuscatedTransport::new(ProtocolType::Ee, None, 2, false, false);
            let mut cipher = receiver.decrypt.clone();
            let mut wire = length.to_le_bytes();
            cipher.apply_keystream(&mut wire);
            assert!(receiver.feed_received(&wire).is_err());
        }
    }

    fn decode_hex<const N: usize>(value: &str) -> [u8; N] {
        assert_eq!(value.len(), N * 2);
        let mut output = [0; N];
        for (index, byte) in output.iter_mut().enumerate() {
            *byte = u8::from_str_radix(&value[index * 2..index * 2 + 2], 16).unwrap();
        }
        output
    }

    #[test]
    fn aes256_ctr_matches_nist_sp800_38a_f55_vector() {
        let key = decode_hex::<32>(concat!(
            "603deb1015ca71be2b73aef0857d7781",
            "1f352c073b6108d72d9810a30914dff4"
        ));
        let iv = decode_hex::<16>("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff");
        let mut data = decode_hex::<64>(concat!(
            "6bc1bee22e409f96e93d7e117393172a",
            "ae2d8a571e03ac9c9eb76fac45af8e51",
            "30c81c46a35ce411e5fbc1191a0a52ef",
            "f69f2445df4f9b17ad2b417be66c3710"
        ));
        Aes256CtrStream::new(&key, &iv).apply_keystream(&mut data);
        assert_eq!(
            data,
            decode_hex::<64>(concat!(
                "601ec313775789a5b7a7f504bbf3d228",
                "f443e3ca4d62b59aca84e990cacaf5c5",
                "2b0930daa23de94ce87017ba2d84988d",
                "dfc9c58db67aada613c2dd08457941a6"
            ))
        );
    }

    #[test]
    fn aes256_ctr_preserves_stream_state_for_fragmented_and_empty_calls() {
        let key = [0x37; 32];
        let iv = [0xa5; 16];
        let input: Vec<u8> = (0..4099).map(|i| (i * 31) as u8).collect();
        let mut expected = input.clone();
        let mut whole = Aes256CtrStream::new(&key, &iv);
        whole.apply_keystream(&mut expected);

        for chunk_size in [1, 7, 15, 16, 17, 127, 128, 129, 1024] {
            let mut actual = input.clone();
            let mut fragmented = Aes256CtrStream::new(&key, &iv);
            let original_iv = fragmented.iv;
            let original_ecount = fragmented.ecount;
            fragmented.apply_keystream(&mut []);
            assert_eq!(fragmented.iv, original_iv);
            assert_eq!(fragmented.ecount, original_ecount);
            assert_eq!(fragmented.num, 0);
            for chunk in actual.chunks_mut(chunk_size) {
                fragmented.apply_keystream(chunk);
                fragmented.apply_keystream(&mut []);
            }
            assert_eq!(actual, expected, "chunk size {chunk_size}");
        }
    }

    #[test]
    fn aes256_ctr_counter_wraps_big_endian_without_reusing_stream_bytes() {
        let key = [0x00; 32];
        let iv = [0xff; 16];
        let mut actual = [0u8; 32];
        Aes256CtrStream::new(&key, &iv).apply_keystream(&mut actual);

        let cipher = Aes256::new((&key).into());
        let mut first = Block::clone_from_slice(&iv);
        let mut second = Block::default();
        second.copy_from_slice(&[0; 16]);
        cipher.encrypt_block(&mut first);
        cipher.encrypt_block(&mut second);
        let mut expected = [0u8; 32];
        expected[..16].copy_from_slice(&first);
        expected[16..].copy_from_slice(&second);
        assert_eq!(actual, expected);
    }

    // This is the exact pre-batching implementation, retained only as an A/B
    // reference so CI can benchmark the real replaced hot path.
    fn apply_keystream_single_block_reference(stream: &mut Aes256CtrStream, data: &mut [u8]) {
        if data.is_empty() {
            return;
        }
        let mut idx = 0usize;
        let mut n = stream.num;
        if n != 0 {
            let take = (16 - n).min(data.len());
            for i in 0..take {
                data[i] ^= stream.ecount[n + i];
            }
            n = (n + take) & 15;
            idx = take;
        }
        while idx + 16 <= data.len() {
            let mut block = Block::clone_from_slice(&stream.iv);
            stream.cipher.encrypt_block(&mut block);
            Aes256CtrStream::increment_be_128(&mut stream.iv);
            for (byte, key_byte) in data[idx..idx + 16].iter_mut().zip(block.iter()) {
                *byte ^= *key_byte;
            }
            idx += 16;
        }
        if idx < data.len() {
            let mut block = Block::clone_from_slice(&stream.iv);
            stream.cipher.encrypt_block(&mut block);
            stream.ecount.copy_from_slice(&block);
            Aes256CtrStream::increment_be_128(&mut stream.iv);
            let rem = data.len() - idx;
            for i in 0..rem {
                data[idx + i] ^= stream.ecount[i];
            }
            n = rem;
        }
        stream.num = n;
    }

    #[test]
    #[ignore = "manual A/B microbenchmark; run in release mode via GitHub Actions"]
    fn benchmark_aes256_ctr_batching_against_previous_hot_path() {
        use std::hint::black_box;
        use std::time::Instant;

        let key = [0x37; 32];
        let iv = [0xa5; 16];
        for size in [4096usize, 65_536, 1_048_576] {
            let input: Vec<u8> = (0..size).map(|i| (i * 31) as u8).collect();
            let iterations = 128usize;
            let mut reference_bytes = input.clone();
            let mut reference_stream = Aes256CtrStream::new(&key, &iv);
            let mut reference_checksum = 0u8;
            let start = Instant::now();
            for _ in 0..iterations {
                apply_keystream_single_block_reference(&mut reference_stream, &mut reference_bytes);
                reference_checksum =
                    reference_checksum.wrapping_add(black_box(reference_bytes[size / 2]));
                black_box(&reference_bytes);
            }
            let reference_elapsed = start.elapsed();

            let mut batched_bytes = input.clone();
            let mut batched_stream = Aes256CtrStream::new(&key, &iv);
            let mut batched_checksum = 0u8;
            let start = Instant::now();
            for _ in 0..iterations {
                batched_stream.apply_keystream(&mut batched_bytes);
                batched_checksum =
                    batched_checksum.wrapping_add(black_box(batched_bytes[size / 2]));
                black_box(&batched_bytes);
            }
            let batched_elapsed = start.elapsed();
            assert_eq!(reference_bytes, batched_bytes, "output for size {size}");
            assert_eq!(reference_checksum, batched_checksum);
            println!(
                "AES-256-CTR size={size} bytes, iterations={iterations}: old-single={reference_elapsed:?}, batched={batched_elapsed:?}, speedup={:.3}x",
                reference_elapsed.as_secs_f64() / batched_elapsed.as_secs_f64()
            );
        }
    }
}
