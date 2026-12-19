use crate::error::{RustGramError, RustResult};
use crate::runtime::{emit_notification, tokio_runtime, TaskPriority};
use aes::cipher::{generic_array::GenericArray, BlockDecrypt, BlockEncrypt, KeyInit};
use aes::Aes256;
use dashmap::DashMap;
use num_bigint::BigUint;
use rand::RngCore;
use sha1::Sha1;
use sha2::{Digest, Sha256, Sha512};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicI32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::{oneshot, watch, Notify};

#[derive(Clone, Debug, uniffi::Record)]
pub struct DcEndpoint {
    pub dc_id: i32,
    pub host: String,
    pub port: u16,
    pub is_media_only: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum ConnectionStatus {
    Connecting = 1,
    WaitingForNetwork = 2,
    Connected = 3,
}

#[derive(Clone, Debug)]
struct QueuedRequest {
    request_id: i64,
    dc_id: i32,
    priority: TaskPriority,
    payload: Vec<u8>,
    reply_tx: Arc<Mutex<Option<oneshot::Sender<RustResult<Vec<u8>>>>>>,
    lifetime: Arc<RequestLifetime>,
}

#[derive(Debug)]
struct RequestLifetime {
    deadline: tokio::time::Instant,
    canceled: watch::Sender<bool>,
}

impl RequestLifetime {
    fn new() -> Self {
        Self { deadline: tokio::time::Instant::now() + Duration::from_secs(15),
            canceled: watch::channel(false).0 }
    }

    async fn run<F>(&self, request: F) -> RustResult<Vec<u8>>
    where F: std::future::Future<Output = RustResult<Vec<u8>>> {
        let mut canceled = self.canceled.subscribe();
        if *canceled.borrow() {
            return Err(RustGramError::Network { reason: "Request canceled".into() });
        }
        if tokio::time::Instant::now() >= self.deadline {
            return Err(RustGramError::Network { reason: "MTProto request timed out".into() });
        }
        tokio::select! {
            biased;
            _ = canceled.changed() => Err(RustGramError::Network { reason: "Request canceled".into() }),
            result = tokio::time::timeout_at(self.deadline, request) => result.map_err(|_|
                RustGramError::Network { reason: "MTProto request timed out".into() })?,
        }
    }

    fn cancel(&self) { self.canceled.send_replace(true); }
}

struct ReplayGuard {
    last_msg_id: u64,
    seen_ids: VecDeque<u64>,
}

impl ReplayGuard {
    fn new() -> Self {
        Self {
            last_msg_id: 0,
            seen_ids: VecDeque::with_capacity(512),
        }
    }

    fn verify_and_record(&mut self, msg_id: u64) -> RustResult<()> {
        if msg_id == 0 || (msg_id & 1) == 0 {
            return Err(RustGramError::Crypto {
                reason: "Invalid incoming server msg_id parity".to_string(),
            });
        }
        if self.seen_ids.contains(&msg_id) {
            return Err(RustGramError::Crypto {
                reason: "Replay msg_id detected".to_string(),
            });
        }
        if self.seen_ids.len() >= 512 {
            self.seen_ids.pop_front();
        }
        self.seen_ids.push_back(msg_id);
        if msg_id > self.last_msg_id {
            self.last_msg_id = msg_id;
        }
        Ok(())
    }
}

pub struct MtprotoCrypto;

impl MtprotoCrypto {
    pub fn compute_auth_key_id(auth_key: &[u8]) -> RustResult<i64> {
        if auth_key.len() != 256 {
            return Err(RustGramError::Crypto {
                reason: "auth_key must be 256 bytes".to_string(),
            });
        }
        let hash = Sha1::digest(auth_key);
        let tail = &hash[12..20];
        Ok(i64::from_le_bytes([
            tail[0], tail[1], tail[2], tail[3], tail[4], tail[5], tail[6], tail[7],
        ]))
    }

    pub fn aes_ige_encrypt(data: &[u8], key: &[u8], iv: &[u8]) -> RustResult<Vec<u8>> {
        if key.len() != 32 || iv.len() != 32 || data.len() % 16 != 0 {
            return Err(RustGramError::Crypto {
                reason: "Invalid AES-256-IGE input dimensions".to_string(),
            });
        }
        let cipher = Aes256::new_from_slice(key).map_err(|_| RustGramError::Crypto {
            reason: "Failed to initialize AES-256 cipher".to_string(),
        })?;
        let mut out = vec![0u8; data.len()];
        let mut iv1 = [0u8; 16];
        let mut iv2 = [0u8; 16];
        iv1.copy_from_slice(&iv[0..16]);
        iv2.copy_from_slice(&iv[16..32]);

        for (in_chunk, out_chunk) in data.chunks_exact(16).zip(out.chunks_exact_mut(16)) {
            let mut block_bytes = [0u8; 16];
            for i in 0..16 {
                block_bytes[i] = in_chunk[i] ^ iv1[i];
            }
            let block = GenericArray::from_mut_slice(&mut block_bytes);
            cipher.encrypt_block(block);
            for i in 0..16 {
                out_chunk[i] = block_bytes[i] ^ iv2[i];
                iv1[i] = out_chunk[i];
                iv2[i] = in_chunk[i];
            }
        }
        Ok(out)
    }

    pub fn aes_ige_decrypt(data: &[u8], key: &[u8], iv: &[u8]) -> RustResult<Vec<u8>> {
        if key.len() != 32 || iv.len() != 32 || data.len() % 16 != 0 {
            return Err(RustGramError::Crypto {
                reason: "Invalid AES-256-IGE input dimensions".to_string(),
            });
        }
        let cipher = Aes256::new_from_slice(key).map_err(|_| RustGramError::Crypto {
            reason: "Failed to initialize AES-256 cipher".to_string(),
        })?;
        let mut out = vec![0u8; data.len()];
        let mut iv1 = [0u8; 16];
        let mut iv2 = [0u8; 16];
        iv1.copy_from_slice(&iv[0..16]);
        iv2.copy_from_slice(&iv[16..32]);

        for (in_chunk, out_chunk) in data.chunks_exact(16).zip(out.chunks_exact_mut(16)) {
            let mut block_bytes = [0u8; 16];
            for i in 0..16 {
                block_bytes[i] = in_chunk[i] ^ iv2[i];
            }
            let block = GenericArray::from_mut_slice(&mut block_bytes);
            cipher.decrypt_block(block);
            for i in 0..16 {
                out_chunk[i] = block_bytes[i] ^ iv1[i];
                iv1[i] = in_chunk[i];
                iv2[i] = out_chunk[i];
            }
        }
        Ok(out)
    }

    pub fn aes_cbc_crypt(
        data: &[u8],
        key: &[u8],
        iv: &[u8],
        encrypt: bool,
    ) -> RustResult<(Vec<u8>, Vec<u8>)> {
        if key.len() != 32 || iv.len() != 16 || data.len() % 16 != 0 {
            return Err(RustGramError::Crypto {
                reason: "Invalid AES-256-CBC input dimensions".to_string(),
            });
        }
        let cipher = Aes256::new_from_slice(key).map_err(|_| RustGramError::Crypto {
            reason: "Failed to initialize AES-256 cipher".to_string(),
        })?;
        let mut out = vec![0u8; data.len()];
        let mut state_iv = [0u8; 16];
        state_iv.copy_from_slice(iv);

        for (in_chunk, out_chunk) in data.chunks_exact(16).zip(out.chunks_exact_mut(16)) {
            if encrypt {
                let mut block_bytes = [0u8; 16];
                for i in 0..16 {
                    block_bytes[i] = in_chunk[i] ^ state_iv[i];
                }
                let block = GenericArray::from_mut_slice(&mut block_bytes);
                cipher.encrypt_block(block);
                out_chunk.copy_from_slice(&block_bytes);
                state_iv.copy_from_slice(&block_bytes);
            } else {
                let mut block_bytes = [0u8; 16];
                block_bytes.copy_from_slice(in_chunk);
                let block = GenericArray::from_mut_slice(&mut block_bytes);
                cipher.decrypt_block(block);
                for i in 0..16 {
                    out_chunk[i] = block_bytes[i] ^ state_iv[i];
                }
                state_iv.copy_from_slice(in_chunk);
            }
        }
        Ok((out, state_iv.to_vec()))
    }

    pub fn aes_ctr_crypt(data: &[u8], key: &[u8], iv: &[u8]) -> RustResult<(Vec<u8>, Vec<u8>)> {
        if key.len() != 32 || iv.len() != 16 {
            return Err(RustGramError::Crypto {
                reason: "Invalid AES-256-CTR input dimensions".to_string(),
            });
        }
        let cipher = Aes256::new_from_slice(key).map_err(|_| RustGramError::Crypto {
            reason: "Failed to initialize AES-256 cipher".to_string(),
        })?;
        let mut counter = [0u8; 16];
        counter.copy_from_slice(iv);
        let mut out = Vec::with_capacity(data.len());

        for chunk in data.chunks(16) {
            let mut keystream = counter;
            let block = GenericArray::from_mut_slice(&mut keystream);
            cipher.encrypt_block(block);
            for (idx, b) in chunk.iter().enumerate() {
                out.push(b ^ keystream[idx]);
            }
            for byte in counter.iter_mut().rev() {
                let (next, carry) = byte.overflowing_add(1);
                *byte = next;
                if !carry {
                    break;
                }
            }
        }
        Ok((out, counter.to_vec()))
    }

    pub fn compute_sha256(data: &[u8]) -> Vec<u8> {
        Sha256::digest(data).to_vec()
    }

    pub fn compute_sha512(data: &[u8]) -> Vec<u8> {
        Sha512::digest(data).to_vec()
    }

    fn hmac_sha512(key: &[u8], data: &[u8]) -> [u8; 64] {
        let mut k_block = [0u8; 128];
        if key.len() > 128 {
            let hashed = Sha512::digest(key);
            k_block[..64].copy_from_slice(&hashed);
        } else {
            k_block[..key.len()].copy_from_slice(key);
        }
        let mut ipad = [0x36u8; 128];
        let mut opad = [0x5cu8; 128];
        for i in 0..128 {
            ipad[i] ^= k_block[i];
            opad[i] ^= k_block[i];
        }
        let mut inner = Sha512::new();
        inner.update(&ipad);
        inner.update(data);
        let inner_hash = inner.finalize();

        let mut outer = Sha512::new();
        outer.update(&opad);
        outer.update(&inner_hash);
        let outer_hash = outer.finalize();
        let mut out = [0u8; 64];
        out.copy_from_slice(&outer_hash);
        out
    }

    pub fn pbkdf2_hmac_sha512(password: &[u8], salt: &[u8], iterations: u32) -> Vec<u8> {
        let iters = iterations.max(1);
        let mut salt_block = Vec::with_capacity(salt.len() + 4);
        salt_block.extend_from_slice(salt);
        salt_block.extend_from_slice(&1u32.to_be_bytes());
        let mut u = Self::hmac_sha512(password, &salt_block);
        let mut t = u;
        for _ in 1..iters {
            u = Self::hmac_sha512(password, &u);
            for i in 0..64 {
                t[i] ^= u[i];
            }
        }
        t.to_vec()
    }

    pub fn modpow_big_endian(base: &[u8], exp: &[u8], modulus: &[u8]) -> RustResult<Vec<u8>> {
        if modulus.is_empty() || modulus.iter().all(|&b| b == 0) {
            return Err(RustGramError::Crypto {
                reason: "Modulus must be non-zero".to_string(),
            });
        }
        let b = BigUint::from_bytes_be(base);
        let e = BigUint::from_bytes_be(exp);
        let m = BigUint::from_bytes_be(modulus);
        Ok(b.modpow(&e, &m).to_bytes_be())
    }

    fn kdf_v2(auth_key: &[u8], msg_key: &[u8], is_outgoing: bool) -> RustResult<([u8; 32], [u8; 32])> {
        if auth_key.len() != 256 || msg_key.len() != 16 {
            return Err(RustGramError::Crypto {
                reason: "Invalid MTProto 2.0 KDF inputs".to_string(),
            });
        }
        let x = if is_outgoing { 0usize } else { 8usize };
        let mut sha_a = Sha256::new();
        sha_a.update(msg_key);
        sha_a.update(&auth_key[x..x + 36]);
        let digest_a = sha_a.finalize();

        let mut sha_b = Sha256::new();
        sha_b.update(&auth_key[40 + x..76 + x]);
        sha_b.update(msg_key);
        let digest_b = sha_b.finalize();

        let mut aes_key = [0u8; 32];
        aes_key[0..8].copy_from_slice(&digest_a[0..8]);
        aes_key[8..24].copy_from_slice(&digest_b[8..24]);
        aes_key[24..32].copy_from_slice(&digest_a[24..32]);

        let mut aes_iv = [0u8; 32];
        aes_iv[0..8].copy_from_slice(&digest_b[0..8]);
        aes_iv[8..24].copy_from_slice(&digest_a[8..24]);
        aes_iv[24..32].copy_from_slice(&digest_b[24..32]);

        Ok((aes_key, aes_iv))
    }

    pub fn encrypt_packet(
        auth_key: &[u8],
        salt: i64,
        session_id: i64,
        msg_id: i64,
        seq_no: i32,
        payload: &[u8],
    ) -> RustResult<Vec<u8>> {
        let key_id = Self::compute_auth_key_id(auth_key)?;
        let header_and_body_len = 32 + payload.len();
        let rem = header_and_body_len % 16;
        let base_pad = if rem == 0 { 16 } else { 16 - rem };
        let pad_len = if base_pad < 12 { base_pad + 16 } else { base_pad };

        let mut plaintext = Vec::with_capacity(header_and_body_len + pad_len);
        plaintext.extend_from_slice(&salt.to_le_bytes());
        plaintext.extend_from_slice(&session_id.to_le_bytes());
        plaintext.extend_from_slice(&msg_id.to_le_bytes());
        plaintext.extend_from_slice(&seq_no.to_le_bytes());
        plaintext.extend_from_slice(&(payload.len() as i32).to_le_bytes());
        plaintext.extend_from_slice(payload);
        let pad_start = plaintext.len();
        plaintext.resize(pad_start + pad_len, 0);
        rand::thread_rng().fill_bytes(&mut plaintext[pad_start..]);

        let mut sha = Sha256::new();
        sha.update(&auth_key[88..120]);
        sha.update(&plaintext);
        let full_hash = sha.finalize();
        let msg_key = &full_hash[8..24];

        let (aes_key, aes_iv) = Self::kdf_v2(auth_key, msg_key, true)?;
        let encrypted = Self::aes_ige_encrypt(&plaintext, &aes_key, &aes_iv)?;

        let mut packet = Vec::with_capacity(8 + 16 + encrypted.len());
        packet.extend_from_slice(&key_id.to_le_bytes());
        packet.extend_from_slice(msg_key);
        packet.extend_from_slice(&encrypted);
        Ok(packet)
    }

    pub fn decrypt_packet(
        auth_key: &[u8],
        packet: &[u8],
    ) -> RustResult<(i64, i64, i64, i32, Vec<u8>)> {
        if packet.len() < 24 + 32 || (packet.len() - 24) % 16 != 0 {
            return Err(RustGramError::Crypto {
                reason: "Invalid MTProto packet length".to_string(),
            });
        }
        let expected_key_id = Self::compute_auth_key_id(auth_key)?;
        let actual_key_id = i64::from_le_bytes([
            packet[0], packet[1], packet[2], packet[3], packet[4], packet[5], packet[6], packet[7],
        ]);
        if actual_key_id != expected_key_id {
            return Err(RustGramError::Crypto {
                reason: "auth_key_id mismatch".to_string(),
            });
        }
        let msg_key = &packet[8..24];
        let (aes_key, aes_iv) = Self::kdf_v2(auth_key, msg_key, false)?;
        let plaintext = Self::aes_ige_decrypt(&packet[24..], &aes_key, &aes_iv)?;

        let mut sha = Sha256::new();
        sha.update(&auth_key[96..128]);
        sha.update(&plaintext);
        let expected_hash = sha.finalize();
        let expected_msg_key = &expected_hash[8..24];
        let mut diff = 0u8;
        for i in 0..16 {
            diff |= msg_key[i] ^ expected_msg_key[i];
        }
        if diff != 0 {
            return Err(RustGramError::Crypto {
                reason: "MTProto 2.0 msg_key verification failed".to_string(),
            });
        }

        let salt = i64::from_le_bytes([
            plaintext[0], plaintext[1], plaintext[2], plaintext[3], plaintext[4], plaintext[5], plaintext[6], plaintext[7],
        ]);
        let session_id = i64::from_le_bytes([
            plaintext[8], plaintext[9], plaintext[10], plaintext[11], plaintext[12], plaintext[13], plaintext[14], plaintext[15],
        ]);
        let msg_id = i64::from_le_bytes([
            plaintext[16], plaintext[17], plaintext[18], plaintext[19], plaintext[20], plaintext[21], plaintext[22], plaintext[23],
        ]);
        let seq_no = i32::from_le_bytes([plaintext[24], plaintext[25], plaintext[26], plaintext[27]]);
        let msg_len = i32::from_le_bytes([plaintext[28], plaintext[29], plaintext[30], plaintext[31]]);
        if msg_len < 0 || 32 + (msg_len as usize) > plaintext.len() {
            return Err(RustGramError::Crypto {
                reason: "Invalid inner message length".to_string(),
            });
        }
        let pad_len = plaintext.len() - (32 + msg_len as usize);
        if !(12..=1024).contains(&pad_len) {
            return Err(RustGramError::Crypto {
                reason: "MTProto 2.0 padding outside 12..=1024 range".to_string(),
            });
        }
        Ok((salt, session_id, msg_id, seq_no, plaintext[32..32 + msg_len as usize].to_vec()))
    }

    pub fn factorize_pq(pq: u64) -> (u64, u64) {
        if pq % 2 == 0 {
            return (2, pq / 2);
        }
        let mut g = 1u64;
        let mut x = 2u128;
        let mut y = 2u128;
        let n = u128::from(pq);
        let mut c = 1u128;
        while g == 1 {
            x = (x * x + c) % n;
            y = (y * y + c) % n;
            y = (y * y + c) % n;
            let diff = x.abs_diff(y);
            g = gcd_u64(diff as u64, pq);
            if g == pq {
                c += 1;
                x = 2;
                y = 2;
                g = 1;
            }
        }
        let other = pq / g;
        if g < other {
            (g, other)
        } else {
            (other, g)
        }
    }

    pub fn dh_shared_secret(g_a: &[u8], b_secret: &[u8], dh_prime: &[u8]) -> Vec<u8> {
        let ga_big = BigUint::from_bytes_be(g_a);
        let b_big = BigUint::from_bytes_be(b_secret);
        let p_big = BigUint::from_bytes_be(dh_prime);
        let shared = ga_big.modpow(&b_big, &p_big);
        let mut out = shared.to_bytes_be();
        if out.len() < 256 {
            let mut padded = vec![0u8; 256 - out.len()];
            padded.extend_from_slice(&out);
            out = padded;
        }
        out
    }
}

fn gcd_u64(mut a: u64, mut b: u64) -> u64 {
    while b != 0 {
        let t = a % b;
        a = b;
        b = t;
    }
    a
}

pub struct MtprotoEngine {
    account: i32,
    endpoints: DashMap<i32, DcEndpoint>,
    auth_keys: DashMap<i32, Vec<u8>>,
    salts: DashMap<i32, i64>,
    session_ids: DashMap<i32, i64>,
    seq_nos: DashMap<i32, AtomicI32>,
    replay_guards: DashMap<i32, Arc<Mutex<ReplayGuard>>>,
    pending_queue: Arc<Mutex<Vec<QueuedRequest>>>,
    generation: Arc<AtomicU64>,
    reconnect_notify: Arc<Notify>,
    connection_state: AtomicI32,
    next_request_id: AtomicU64,
    last_msg_id: AtomicU64,
}

impl MtprotoEngine {
    pub(crate) fn account(&self) -> i32 {
        self.account
    }

    pub fn new(account: i32) -> Self {
        let endpoints = DashMap::new();
        let defaults = [
            (1, "149.154.175.53", 443),
            (2, "149.154.167.51", 443),
            (3, "149.154.175.100", 443),
            (4, "149.154.167.91", 443),
            (5, "91.108.56.130", 443),
        ];
        for (dc_id, host, port) in defaults {
            endpoints.insert(
                dc_id,
                DcEndpoint {
                    dc_id,
                    host: host.to_string(),
                    port,
                    is_media_only: false,
                },
            );
        }
        Self {
            account,
            endpoints,
            auth_keys: DashMap::new(),
            salts: DashMap::new(),
            session_ids: DashMap::new(),
            seq_nos: DashMap::new(),
            replay_guards: DashMap::new(),
            pending_queue: Arc::new(Mutex::new(Vec::new())),
            generation: Arc::new(AtomicU64::new(1)),
            reconnect_notify: Arc::new(Notify::new()),
            connection_state: AtomicI32::new(ConnectionStatus::Connecting as i32),
            next_request_id: AtomicU64::new(1),
            last_msg_id: AtomicU64::new(0),
        }
    }

    pub fn set_dc_endpoint(&self, endpoint: DcEndpoint) {
        self.endpoints.insert(endpoint.dc_id, endpoint);
    }

    pub fn set_dc_auth_key(&self, dc_id: i32, auth_key: Vec<u8>, salt: i64) -> RustResult<()> {
        if auth_key.len() != 256 {
            return Err(RustGramError::Crypto {
                reason: "auth_key must be 256 bytes".to_string(),
            });
        }
        self.auth_keys.insert(dc_id, auth_key);
        self.salts.insert(dc_id, salt);
        let mut rng_bytes = [0u8; 8];
        rand::thread_rng().fill_bytes(&mut rng_bytes);
        self.session_ids
            .entry(dc_id)
            .or_insert_with(|| i64::from_le_bytes(rng_bytes));
        self.seq_nos.entry(dc_id).or_insert_with(|| AtomicI32::new(0));
        self.replay_guards
            .entry(dc_id)
            .or_insert_with(|| Arc::new(Mutex::new(ReplayGuard::new())));
        Ok(())
    }

    pub fn next_msg_id(&self) -> i64 {
        let now_nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let secs = now_nanos / 1_000_000_000;
        let frac = ((now_nanos % 1_000_000_000) << 32) / 1_000_000_000;
        let candidate = (((secs << 32) | frac) & !3) as u64;
        loop {
            let prev = self.last_msg_id.load(Ordering::Relaxed);
            let next = if candidate > prev { candidate } else { prev + 4 };
            if self
                .last_msg_id
                .compare_exchange(prev, next, Ordering::SeqCst, Ordering::Relaxed)
                .is_ok()
            {
                return next as i64;
            }
        }
    }

    pub fn on_network_changed(&self, has_network: bool) -> RustResult<()> {
        self.generation.fetch_add(1, Ordering::SeqCst);
        self.reconnect_notify.notify_waiters();
        if !has_network {
            self.connection_state
                .store(ConnectionStatus::WaitingForNetwork as i32, Ordering::SeqCst);
            emit_notification(self.account, 1002, ConnectionStatus::WaitingForNetwork as i64, 0, "net_down");
            return Ok(());
        }
        self.connection_state
            .store(ConnectionStatus::Connecting as i32, Ordering::SeqCst);
        emit_notification(self.account, 1002, ConnectionStatus::Connecting as i64, 0, "net_reconnect");

        let pending_to_replay: Vec<QueuedRequest> = {
            let guard = self.pending_queue.lock().map_err(|_| RustGramError::Network {
                reason: "Pending queue lock failed".to_string(),
            })?;
            guard
                .iter()
                .filter(|r| (r.priority == TaskPriority::Critical || r.priority == TaskPriority::High)
                    && !*r.lifetime.canceled.borrow() && tokio::time::Instant::now() < r.lifetime.deadline)
                .cloned()
                .collect()
        };

        let rt = tokio_runtime()?;
        for req in pending_to_replay {
            if let Some(ep) = self.endpoints.get(&req.dc_id) {
                let host = ep.host.clone();
                let port = ep.port;
                let auth_key = self.auth_keys.get(&req.dc_id).map(|k| k.clone());
                let salt = self.salts.get(&req.dc_id).map(|s| *s).unwrap_or(0);
                let session_id = self.session_ids.get(&req.dc_id).map(|s| *s).unwrap_or(1);
                let msg_id = self.next_msg_id();
                let seq_no = self
                    .seq_nos
                    .get(&req.dc_id)
                    .map(|s| s.fetch_add(2, Ordering::SeqCst) + 1)
                    .unwrap_or(1);
                let gen_ref = Arc::clone(&self.generation);
                let my_gen = gen_ref.load(Ordering::Relaxed);
                let notify_ref = Arc::clone(&self.reconnect_notify);
                let pending_ref = Arc::clone(&self.pending_queue);
                let account = self.account;
                let replay_guard = self
                    .replay_guards
                    .get(&req.dc_id)
                    .map(|g| Arc::clone(&g));

                rt.spawn(async move {
                    if let Some(key) = auth_key {
                        let res = req.lifetime.run(execute_mtproto_tcp(
                            &host,
                            port,
                            &key,
                            salt,
                            session_id,
                            msg_id,
                            seq_no,
                            &req.payload,
                            gen_ref,
                            my_gen,
                            notify_ref,
                            replay_guard,
                        ))
                        .await;
                        if let Ok(mut queue) = pending_ref.lock() {
                            queue.retain(|item| item.request_id != req.request_id);
                        }
                        if res.is_ok() {
                            emit_notification(account, 1002, ConnectionStatus::Connected as i64, 0, "net_connected");
                        }
                        if let Ok(mut tx_opt) = req.reply_tx.lock() {
                            if let Some(tx) = tx_opt.take() {
                                let _ = tx.send(res);
                            }
                        }
                    }
                });
            }
        }
        Ok(())
    }

    pub fn send_encrypted_request(
        &self,
        dc_id: i32,
        priority: TaskPriority,
        payload: Vec<u8>,
    ) -> RustResult<Vec<u8>> {
        let rt = tokio_runtime()?;
        let ep = self.endpoints.get(&dc_id).ok_or_else(|| RustGramError::Network {
            reason: format!("Unknown DC endpoint {}", dc_id),
        })?;
        let auth_key = self
            .auth_keys
            .get(&dc_id)
            .ok_or_else(|| RustGramError::Crypto {
                reason: format!("Missing auth_key for DC {}", dc_id),
            })?
            .clone();
        let salt = self.salts.get(&dc_id).map(|s| *s).unwrap_or(0);
        let session_id = self.session_ids.get(&dc_id).map(|s| *s).unwrap_or(1);
        let msg_id = self.next_msg_id();
        let seq_no = self
            .seq_nos
            .get(&dc_id)
            .map(|s| s.fetch_add(2, Ordering::SeqCst) + 1)
            .unwrap_or(1);
        let replay_guard = self
            .replay_guards
            .get(&dc_id)
            .map(|g| Arc::clone(&g));

        let request_id = self.next_request_id.fetch_add(1, Ordering::Relaxed) as i64;
        let (tx, rx) = oneshot::channel();
        let reply_tx = Arc::new(Mutex::new(Some(tx)));
        let lifetime = Arc::new(RequestLifetime::new());

        {
            let mut queue = self.pending_queue.lock().map_err(|_| RustGramError::Network {
                reason: "Pending queue lock failed".to_string(),
            })?;
            queue.push(QueuedRequest {
                request_id,
                dc_id,
                priority,
                payload: payload.clone(),
                reply_tx: Arc::clone(&reply_tx),
                lifetime: Arc::clone(&lifetime),
            });
        }

        let host = ep.host.clone();
        let port = ep.port;
        drop(ep);
        let gen_ref = Arc::clone(&self.generation);
        let my_gen = gen_ref.load(Ordering::Relaxed);
        let notify_ref = Arc::clone(&self.reconnect_notify);
        let pending_ref = Arc::clone(&self.pending_queue);

        let task_lifetime = Arc::clone(&lifetime);
        let task = rt.spawn(async move {
            let res = task_lifetime.run(execute_mtproto_tcp(
                &host,
                port,
                &auth_key,
                salt,
                session_id,
                msg_id,
                seq_no,
                &payload,
                gen_ref,
                my_gen,
                notify_ref,
                replay_guard,
            ))
            .await;
            if res.is_ok() {
                if let Ok(mut queue) = pending_ref.lock() {
                    queue.retain(|item| item.request_id != request_id);
                }
                if let Ok(mut tx_opt) = reply_tx.lock() {
                    if let Some(sender) = tx_opt.take() {
                        let _ = sender.send(res);
                    }
                }
            } else if priority == TaskPriority::Background {
                if let Ok(mut queue) = pending_ref.lock() {
                    queue.retain(|item| item.request_id != request_id);
                }
                if let Ok(mut tx_opt) = reply_tx.lock() {
                    if let Some(sender) = tx_opt.take() {
                        let _ = sender.send(res);
                    }
                }
            }
        });

        let result = rt.block_on(async {
            match tokio::time::timeout_at(lifetime.deadline, rx).await {
                Ok(Ok(inner)) => inner,
                Ok(Err(_)) => Err(RustGramError::Network {
                    reason: "Request channel closed".to_string(),
                }),
                Err(_) => Err(RustGramError::Network {
                    reason: "MTProto request timed out".to_string(),
                }),
            }
        });
        // Timed-out callers must not leave requests queued for a later network
        // change, nor leave a socket task hanging on an incomplete frame.
        lifetime.cancel();
        task.abort();
        if let Ok(mut queue) = self.pending_queue.lock() {
            queue.retain(|item| item.request_id != request_id);
        }
        result
    }

    pub fn probe_dc_latency_ms(&self, dc_id: i32) -> RustResult<i64> {
        let ep = self.endpoints.get(&dc_id).ok_or_else(|| RustGramError::Network {
            reason: format!("Unknown DC {}", dc_id),
        })?;
        let addr = format!("{}:{}", ep.host, ep.port);
        let rt = tokio_runtime()?;
        rt.block_on(async move {
            let start = tokio::time::Instant::now();
            let stream = tokio::time::timeout(Duration::from_secs(3), TcpStream::connect(&addr))
                .await
                .map_err(|_| RustGramError::Network {
                    reason: "DC probe timed out".to_string(),
                })??;
            let _ = stream.set_nodelay(true);
            Ok(start.elapsed().as_millis() as i64)
        })
    }
}

async fn execute_mtproto_tcp(
    host: &str,
    port: u16,
    auth_key: &[u8],
    salt: i64,
    session_id: i64,
    msg_id: i64,
    seq_no: i32,
    payload: &[u8],
    generation: Arc<AtomicU64>,
    expected_gen: u64,
    reconnect_notify: Arc<Notify>,
    replay_guard: Option<Arc<Mutex<ReplayGuard>>>,
) -> RustResult<Vec<u8>> {
    // Bound the complete socket lifecycle, including writes and fragmented
    // response bodies, by the existing request deadline.
    let operation = async {
    let encrypted = MtprotoCrypto::encrypt_packet(auth_key, salt, session_id, msg_id, seq_no, payload)?;
    let addr = format!("{}:{}", host, port);
    let mut stream = tokio::select! {
        res = TcpStream::connect(&addr) => res?,
        _ = reconnect_notify.notified() => {
            return Err(RustGramError::Network {
                reason: "Aborted connect due to network switch".to_string(),
            });
        }
    };
    let _ = stream.set_nodelay(true);

    let mut framed = Vec::with_capacity(4 + encrypted.len());
    framed.push(0xEF);
    let words = encrypted.len() / 4;
    if words < 0x7F {
        framed.push(words as u8);
    } else {
        framed.push(0x7F);
        framed.push((words & 0xFF) as u8);
        framed.push(((words >> 8) & 0xFF) as u8);
        framed.push(((words >> 16) & 0xFF) as u8);
    }
    framed.extend_from_slice(&encrypted);

    stream.write_all(&framed).await?;
    stream.flush().await?;

    let mut hdr = [0u8; 1];
    tokio::select! {
        res = stream.read_exact(&mut hdr) => {
            res?;
        }
        _ = reconnect_notify.notified() => {
            return Err(RustGramError::Network {
                reason: "Socket dropped for aggressive reconnect".to_string(),
            });
        }
    }
    if generation.load(Ordering::Relaxed) != expected_gen {
        return Err(RustGramError::Network {
            reason: "Stale socket generation".to_string(),
        });
    }
    let resp_words = if hdr[0] < 0x7F {
        usize::from(hdr[0])
    } else if hdr[0] == 0x7F {
        let mut ext = [0u8; 3];
        stream.read_exact(&mut ext).await?;
        usize::from(ext[0]) | (usize::from(ext[1]) << 8) | (usize::from(ext[2]) << 16)
    } else {
        return Err(RustGramError::Protocol { reason: "Invalid abridged frame header".into() });
    };
    let byte_len = resp_words.saturating_mul(4);
    if byte_len == 0 || byte_len > 16 * 1024 * 1024 {
        return Err(RustGramError::Protocol {
            reason: "Invalid MTProto abridged frame length".to_string(),
        });
    }
    let mut resp_buf = vec![0u8; byte_len];
    stream.read_exact(&mut resp_buf).await?;

    if generation.load(Ordering::SeqCst) != expected_gen {
        return Err(RustGramError::Network { reason: "Stale socket generation".into() });
    }
    let (_, response_session, resp_msg_id, _, inner) = MtprotoCrypto::decrypt_packet(auth_key, &resp_buf)?;
    if response_session != session_id {
        return Err(RustGramError::Crypto { reason: "MTProto session_id mismatch".into() });
    }
    if let Some(guard) = replay_guard {
        let mut g = guard.lock().map_err(|_| RustGramError::Crypto { reason: "Replay guard lock poisoned".into() })?;
        g.verify_and_record(resp_msg_id as u64)?;
    }
    Ok(inner)
    };
    tokio::time::timeout(Duration::from_secs(15), operation).await.map_err(|_| RustGramError::Network {
        reason: "MTProto request timed out".into(),
    })?
}

#[cfg(test)]
mod network_regression_tests {
    use super::*;
    use tokio::net::TcpListener;

    #[tokio::test]
    async fn original_and_replay_observe_shared_cancellation_and_deadline() {
        let lifetime = Arc::new(RequestLifetime::new());
        let mut tasks = tokio::task::JoinSet::new();
        for _ in 0..2 {
            let lifetime = Arc::clone(&lifetime);
            tasks.spawn(async move { lifetime.run(std::future::pending()).await });
        }
        lifetime.cancel();
        while let Some(result) = tasks.join_next().await {
            assert!(matches!(result.unwrap(), Err(RustGramError::Network { reason }) if reason.contains("canceled")));
        }
        let expired = RequestLifetime { deadline: tokio::time::Instant::now(), canceled: watch::channel(false).0 };
        for _ in 0..2 {
            assert!(matches!(expired.run(std::future::pending()).await,
                Err(RustGramError::Network { reason }) if reason.contains("timed out")));
        }
    }

    fn server_packet(key: &[u8], session: i64) -> Vec<u8> {
        let mut plain = Vec::new();
        plain.extend_from_slice(&0i64.to_le_bytes());
        plain.extend_from_slice(&session.to_le_bytes());
        plain.extend_from_slice(&5i64.to_le_bytes());
        plain.extend_from_slice(&1i32.to_le_bytes());
        plain.extend_from_slice(&4i32.to_le_bytes());
        plain.extend_from_slice(b"data");
        plain.resize(48, 0x55);
        let mut hash = Sha256::new();
        hash.update(&key[96..128]);
        hash.update(&plain);
        let hash = hash.finalize();
        let msg_key = &hash[8..24];
        let (aes_key, iv) = MtprotoCrypto::kdf_v2(key, msg_key, false).unwrap();
        let mut packet = MtprotoCrypto::compute_auth_key_id(key).unwrap().to_le_bytes().to_vec();
        packet.extend_from_slice(msg_key);
        packet.extend_from_slice(&MtprotoCrypto::aes_ige_encrypt(&plain, &aes_key, &iv).unwrap());
        packet
    }

    #[tokio::test]
    async fn authenticated_packets_from_wrong_sessions_are_rejected() {
        for session in [42, 43] {
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let port = listener.local_addr().unwrap().port();
            let key = vec![0x42; 256];
            let packet = server_packet(&key, session);
            let server = tokio::spawn(async move {
                let (mut socket, _) = listener.accept().await.unwrap();
                let mut header = [0u8; 2];
                socket.read_exact(&mut header).await.unwrap();
                assert_eq!(header[0], 0xef);
                let mut request = vec![0; header[1] as usize * 4];
                socket.read_exact(&mut request).await.unwrap();
                socket.write_all(&[(packet.len() / 4) as u8]).await.unwrap();
                socket.write_all(&packet).await.unwrap();
            });
            let result = execute_mtproto_tcp("127.0.0.1", port, &key, 0, 42, 4, 1, b"ping",
                Arc::new(AtomicU64::new(1)), 1, Arc::new(Notify::new()),
                Some(Arc::new(Mutex::new(ReplayGuard::new())))).await;
            if session == 42 { assert_eq!(result.unwrap(), b"data"); }
            else { assert!(matches!(result, Err(RustGramError::Crypto { reason }) if reason.contains("session_id"))); }
            server.await.unwrap();
        }
    }

    #[test]
    fn failed_background_requests_do_not_remain_queued() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let server = std::thread::spawn(move || {
            let (mut socket, _) = listener.accept().unwrap();
            use std::io::{Read, Write};
            socket.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
            let mut header = [0u8; 2];
            socket.read_exact(&mut header).unwrap();
            let mut request = vec![0; header[1] as usize * 4];
            socket.read_exact(&mut request).unwrap();
            socket.write_all(&[0]).unwrap(); // invalid zero-length frame
        });
        let engine = MtprotoEngine::new(1);
        engine.set_dc_endpoint(DcEndpoint { dc_id: 2, host: "127.0.0.1".into(), port, is_media_only: false });
        engine.set_dc_auth_key(2, vec![0x42; 256], 0).unwrap();
        assert!(engine.send_encrypted_request(2, TaskPriority::Background, b"ping".to_vec()).is_err());
        assert!(engine.pending_queue.lock().unwrap().is_empty());
        server.join().unwrap();
    }
}
