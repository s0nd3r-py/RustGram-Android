use crate::error::{RustGramError, RustResult};
use crate::net_core::{
    BackoffPolicy, CancelToken, ConnEvent, ConnectionStateFsm, PrioritizedItem,
    PriorityRequestQueue, ThrottledLogger, TimeoutConfig,
};
use crate::runtime::{emit_notification, tokio_runtime, TaskPriority};
use aes::cipher::{generic_array::GenericArray, BlockDecrypt, BlockEncrypt, KeyInit};
use aes::Aes256;
use dashmap::DashMap;
use num_bigint::BigUint;
use rand::RngCore;
use sha1::Sha1;
use sha2::{Digest, Sha256, Sha512};
use std::collections::{HashSet, VecDeque};
use std::sync::atomic::{AtomicI32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::oneshot;

const MAX_PENDING_PER_LANE: usize = 128;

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

const MAX_IN_FLIGHT: usize = 8;

// Queue only admission tickets. The caller owns the payload and the socket
// future, so cancelling a call cannot leave a detached RPC running.
struct RpcDispatcher {
    active: Mutex<usize>,
    pending: PriorityRequestQueue<oneshot::Sender<RpcPermit>>,
}

struct RpcPermit(Option<Arc<RpcDispatcher>>);

struct PendingTicket<'a> {
    dispatcher: &'a RpcDispatcher,
    id: u64,
}

impl Drop for PendingTicket<'_> {
    fn drop(&mut self) {
        self.dispatcher.pending.remove(self.id);
    }
}

impl RpcDispatcher {
    fn new() -> Self {
        Self {
            active: Mutex::new(0),
            pending: PriorityRequestQueue::new(MAX_PENDING_PER_LANE),
        }
    }

    async fn acquire(
        self: &Arc<Self>,
        id: u64,
        priority: TaskPriority,
        deadline: Instant,
        token: &CancelToken,
    ) -> RustResult<RpcPermit> {
        let rx = {
            // Serialize enqueue with the last release to avoid lost wakeups.
            let mut active = self.active.lock().map_err(|_| RustGramError::Network {
                reason: "RPC dispatcher lock poisoned".into(),
            })?;
            if *active < MAX_IN_FLIGHT {
                *active += 1;
                return Ok(RpcPermit(Some(Arc::clone(self))));
            }
            let (tx, rx) = oneshot::channel();
            self.pending.push(PrioritizedItem {
                id,
                priority,
                deadline,
                token: token.clone(),
                payload: tx,
            })?;
            rx
        };
        let _ticket = PendingTicket { dispatcher: self, id };
        rx.await.map_err(|_| RustGramError::Network {
            reason: "Queued RPC expired or canceled".into(),
        })
    }
}

impl Drop for RpcPermit {
    fn drop(&mut self) {
        let Some(dispatcher) = self.0.take() else { return };
        let mut active = dispatcher.active.lock().unwrap_or_else(|e| e.into_inner());
        while let Some(ticket) = dispatcher.pending.pop() {
            drop(active);
            let next = RpcPermit(Some(Arc::clone(&dispatcher)));
            match ticket.payload.send(next) {
                Ok(()) => return, // Transfer this slot without changing the count.
                Err(mut unused) => {
                    // Receiver disappeared between dequeue and send. Disarm
                    // the returned permit rather than locking recursively.
                    unused.0.take();
                    active = dispatcher.active.lock().unwrap_or_else(|e| e.into_inner());
                }
            }
        }
        *active -= 1;
    }
}

struct NetworkState {
    fsm: ConnectionStateFsm,
    cancel: CancelToken,
    available: Option<bool>,
    transport: Option<i32>,
    backoff: BackoffPolicy,
    retry_at: Option<Instant>,
    active: usize,
    saw_success: bool,
}

impl NetworkState {
    fn new() -> Self {
        Self {
            fsm: ConnectionStateFsm::new(),
            cancel: CancelToken::new(),
            available: None,
            transport: None,
            backoff: BackoffPolicy::new(
                Duration::from_millis(250), Duration::from_secs(5), 2.0, 0.25,
            ),
            retry_at: None,
            active: 0,
            saw_success: false,
        }
    }

    fn update(&mut self, available: bool, transport: Option<i32>) -> bool {
        let switched = available && matches!((self.transport, transport), (Some(a), Some(b)) if a != b);
        self.transport = transport.or(self.transport);
        if self.available == Some(available) && !switched {
            return false;
        }
        let initial = self.available.replace(available).is_none();
        // The first Android snapshot can arrive after the first RPC started.
        if initial && available && self.fsm.state() != crate::net_core::ConnState::Disconnected {
            return false;
        }
        self.cancel.cancel();
        self.cancel = CancelToken::new();
        self.backoff.reset();
        self.retry_at = None;
        self.active = 0;
        self.saw_success = false;
        let event = if available { ConnEvent::NetworkAvailable } else { ConnEvent::NetworkDown };
        self.fsm.apply(self.fsm.generation(), event);
        true
    }
}

// Keep the original generation even if cancellation races with a completed read.
struct RpcAttempt<'a> {
    state: &'a Mutex<NetworkState>,
    generation: u64,
    success: Option<bool>,
}

impl Drop for RpcAttempt<'_> {
    fn drop(&mut self) {
        let Ok(mut network) = self.state.lock() else { return };
        if network.fsm.generation() != self.generation {
            return;
        }
        network.active -= 1;
        if self.success == Some(true) {
            network.saw_success = true;
            network.fsm.apply(self.generation, ConnEvent::TcpConnected);
            network.fsm.apply(self.generation, ConnEvent::HandshakeCompleted);
            network.backoff.reset();
            network.retry_at = None;
        } else if self.success == Some(false) && network.active == 0 && !network.saw_success {
            // A single failing download must not invalidate healthy concurrent sockets.
            network.fsm.apply(self.generation, ConnEvent::ConnectionLost);
            network.retry_at = Some(Instant::now() + network.backoff.next_delay());
        }
    }
}

struct ReplayGuard {
    last_msg_id: u64,
    seen_ids: VecDeque<u64>,
    seen_set: HashSet<u64>,
}

impl ReplayGuard {
    fn new() -> Self {
        Self {
            last_msg_id: 0,
            seen_ids: VecDeque::with_capacity(512),
            seen_set: HashSet::with_capacity(512),
        }
    }

    fn verify_and_record(&mut self, msg_id: u64) -> RustResult<()> {
        if msg_id == 0 || (msg_id & 1) == 0 {
            return Err(RustGramError::Crypto {
                reason: "Invalid incoming server msg_id parity".to_string(),
            });
        }
        if self.seen_set.contains(&msg_id) {
            return Err(RustGramError::Crypto {
                reason: "Replay msg_id detected".to_string(),
            });
        }
        if self.seen_ids.len() >= 512 {
            if let Some(evicted) = self.seen_ids.pop_front() {
                self.seen_set.remove(&evicted);
            }
        }
        self.seen_ids.push_back(msg_id);
        self.seen_set.insert(msg_id);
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
    // Session state is preserved across reconnects and network switches.
    auth_keys: DashMap<i32, Vec<u8>>,
    salts: DashMap<i32, i64>,
    session_ids: DashMap<i32, i64>,
    seq_nos: DashMap<i32, AtomicI32>,
    replay_guards: DashMap<i32, Arc<Mutex<ReplayGuard>>>,
    dispatcher: Arc<RpcDispatcher>,
    network: Mutex<NetworkState>,
    timeouts: TimeoutConfig,
    logger: Arc<ThrottledLogger>,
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
            dispatcher: Arc::new(RpcDispatcher::new()),
            network: Mutex::new(NetworkState::new()),
            timeouts: TimeoutConfig::default(),
            logger: Arc::new(ThrottledLogger::new(Duration::from_secs(10))),
            next_request_id: AtomicU64::new(1),
            last_msg_id: AtomicU64::new(0),
        }
    }

    pub fn connection_status(&self) -> ConnectionStatus {
        match self.network.lock().map(|n| n.fsm.as_status_code()).unwrap_or(1) {
            3 => ConnectionStatus::Connected,
            2 => ConnectionStatus::WaitingForNetwork,
            _ => ConnectionStatus::Connecting,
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
        self.set_network(has_network, None)
    }

    pub(crate) fn set_network(&self, online: bool, transport: Option<i32>) -> RustResult<()> {
        let changed = self.network.lock().map_err(|_| RustGramError::Network {
            reason: "Network state lock poisoned".into(),
        })?.update(online, transport);
        // Android already receives the authoritative state from the tgnet actor.
        if changed && transport.is_none() {
            let (status, tag) = if online {
                (ConnectionStatus::Connecting, "net_reconnect")
            } else {
                (ConnectionStatus::WaitingForNetwork, "net_down")
            };
            emit_notification(self.account, 1002, status as i64, 0, tag);
        }
        Ok(())
    }

    pub fn send_encrypted_request(
        &self,
        dc_id: i32,
        priority: TaskPriority,
        payload: Vec<u8>,
    ) -> RustResult<Vec<u8>> {
        tokio_runtime()?.block_on(self.send_encrypted_request_async(
            dc_id, priority, payload, &CancelToken::new(),
        ))
    }

    pub(crate) async fn send_encrypted_request_async(
        &self,
        dc_id: i32,
        priority: TaskPriority,
        payload: Vec<u8>,
        request: &CancelToken,
    ) -> RustResult<Vec<u8>> {
        if !self.endpoints.contains_key(&dc_id) {
            return Err(RustGramError::Network { reason: format!("Unknown DC endpoint {dc_id}") });
        }
        if !self.auth_keys.contains_key(&dc_id) {
            return Err(RustGramError::Crypto { reason: format!("Missing auth_key for DC {dc_id}") });
        }
        let id = self.next_request_id.fetch_add(1, Ordering::Relaxed);
        let deadline = Instant::now() + self.timeouts.rpc;
        let network_token = self.network_token()?;
        // Queueing, backoff and socket I/O share one deadline. A network switch
        // cancels the owner. Never blindly resend an already written RPC under
        // a new message ID: its server-side outcome may be unknown.
        let (_permit, mut attempt) = request
            .run_with_timeout(self.timeouts.rpc, "RPC admission", async {
                tokio::select! {
                    biased;
                    _ = network_token.cancelled() => Err(RustGramError::Network {
                        reason: "Network changed while waiting for RPC".into(),
                    }),
                    result = async {
                        let permit = self.dispatcher.acquire(id, priority, deadline, request).await?;
                        let attempt = self.begin_rpc(&network_token).await?;
                        Ok((permit, attempt))
                    } => result,
                }
            })
            .await?;
        let remaining = deadline.saturating_duration_since(Instant::now());
        if remaining.is_zero() || network_token.is_cancelled() {
            return Err(RustGramError::Network { reason: "RPC expired before dispatch".into() });
        }
        let endpoint = self.endpoint(dc_id)?;
        let auth_key = self.auth_keys.get(&dc_id).ok_or_else(|| RustGramError::Crypto {
            reason: format!("Missing auth_key for DC {dc_id}"),
        })?.clone();
        let salt = self.salts.get(&dc_id).map(|s| *s).unwrap_or(0);
        let session_id = self.session_ids.get(&dc_id).map(|s| *s).unwrap_or(1);
        let msg_id = self.next_msg_id();
        let seq_no = self.seq_nos.get(&dc_id)
            .map(|s| s.fetch_add(2, Ordering::SeqCst).wrapping_add(1))
            .unwrap_or(1);
        let replay_guard = self.replay_guards.get(&dc_id).map(|g| Arc::clone(&g));
        let result = request.run_with_timeout(
            remaining,
            "MTProto request",
            execute_mtproto_tcp(
                &endpoint.host, endpoint.port, &auth_key, salt, session_id,
                msg_id, seq_no, &payload, self.timeouts, network_token.clone(), replay_guard,
            ),
        ).await;
        if network_token.is_cancelled() || request.is_cancelled() {
            return Err(RustGramError::Network { reason: "RPC canceled".into() });
        }
        attempt.success = Some(result.is_ok());
        if let Err(error) = &result {
            self.logger.warn("rpc_err", &error.to_string());
        }
        result
    }

    async fn begin_rpc(&self, token: &CancelToken) -> RustResult<RpcAttempt<'_>> {
        loop {
            let retry_at = {
                let mut network = self.network.lock().map_err(|_| RustGramError::Network {
                    reason: "Network state lock poisoned".into(),
                })?;
                if token.is_cancelled() {
                    return Err(RustGramError::Network { reason: "Network changed before RPC".into() });
                }
                if let Some(at) = network.retry_at.filter(|at| *at > Instant::now()) {
                    at
                } else {
                    let generation = network.fsm.generation();
                    network.fsm.apply(generation, ConnEvent::StartConnect);
                    if network.active == 0 {
                        network.saw_success = false;
                    }
                    network.active += 1;
                    return Ok(RpcAttempt {
                        state: &self.network,
                        generation: network.fsm.generation(),
                        success: None,
                    });
                }
            };
            tokio::time::sleep_until(retry_at.into()).await;
        }
    }

    fn network_token(&self) -> RustResult<CancelToken> {
        let network = self.network.lock().map_err(|_| RustGramError::Network {
            reason: "Network state lock poisoned".into(),
        })?;
        if network.available == Some(false) {
            return Err(RustGramError::Network { reason: "Network unavailable".into() });
        }
        Ok(network.cancel.clone())
    }

    fn endpoint(&self, dc_id: i32) -> RustResult<DcEndpoint> {
        self.endpoints.get(&dc_id).map(|entry| entry.value().clone()).ok_or_else(|| {
            RustGramError::Network { reason: format!("Unknown DC endpoint {dc_id}") }
        })
    }

    pub fn probe_dc_latency_ms(&self, dc_id: i32) -> RustResult<i64> {
        let endpoint = self.endpoint(dc_id)?;
        let connect_timeout = self.timeouts.connect.min(Duration::from_secs(3));
        let token = self.network_token()?;
        tokio_runtime()?.block_on(token.run_with_timeout(connect_timeout, "DC probe", async {
            let start = tokio::time::Instant::now();
            let _stream = TcpStream::connect((endpoint.host.as_str(), endpoint.port)).await?;
            Ok(start.elapsed().as_millis() as i64)
        }))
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
    timeouts: TimeoutConfig,
    cancel_token: CancelToken,
    replay_guard: Option<Arc<Mutex<ReplayGuard>>>,
) -> RustResult<Vec<u8>> {
    let encrypted = MtprotoCrypto::encrypt_packet(auth_key, salt, session_id, msg_id, seq_no, payload)?;

    // 1. Connect with strict timeout + cancellation.
    let mut stream = cancel_token
        .run_with_timeout(timeouts.connect, "TCP connect", async {
            TcpStream::connect((host, port)).await.map_err(Into::into)
        })
        .await?;
    let _ = stream.set_nodelay(true);

    // 2. Encode abridged frame and write with strict timeout.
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

    cancel_token
        .run_with_timeout(timeouts.write, "TCP write", async {
            stream.write_all(&framed).await?;
            stream.flush().await?;
            Ok(())
        })
        .await?;

    // 3. Read abridged frame header and body with strict timeout.
    let mut hdr = [0u8; 1];
    cancel_token
        .run_with_timeout(timeouts.read, "TCP header read", async {
            stream.read_exact(&mut hdr).await.map_err(Into::into)
        })
        .await?;

    let resp_words = if hdr[0] < 0x7F {
        usize::from(hdr[0])
    } else if hdr[0] == 0x7F {
        let mut ext = [0u8; 3];
        cancel_token
            .run_with_timeout(timeouts.read, "TCP length read", async {
                stream.read_exact(&mut ext).await.map_err(Into::into)
            })
            .await?;
        usize::from(ext[0]) | (usize::from(ext[1]) << 8) | (usize::from(ext[2]) << 16)
    } else {
        return Err(RustGramError::Protocol {
            reason: "Invalid abridged frame header".into(),
        });
    };

    let byte_len = resp_words.saturating_mul(4);
    if byte_len == 0 || byte_len > 16 * 1024 * 1024 {
        return Err(RustGramError::Protocol {
            reason: "Invalid MTProto abridged frame length".to_string(),
        });
    }

    let mut resp_buf = vec![0u8; byte_len];
    cancel_token
        .run_with_timeout(timeouts.read, "TCP body read", async {
            stream.read_exact(&mut resp_buf).await.map_err(Into::into)
        })
        .await?;

    if cancel_token.is_cancelled() {
        return Err(RustGramError::Network {
            reason: "Socket canceled after read".into(),
        });
    }

    // 4. Decrypt and verify session + replay protection.
    let (_, response_session, resp_msg_id, _, inner) =
        MtprotoCrypto::decrypt_packet(auth_key, &resp_buf)?;
    if response_session != session_id {
        return Err(RustGramError::Crypto {
            reason: "MTProto session_id mismatch".into(),
        });
    }
    if let Some(guard) = replay_guard {
        let mut g = guard.lock().map_err(|_| RustGramError::Crypto {
            reason: "Replay guard lock poisoned".into(),
        })?;
        g.verify_and_record(resp_msg_id as u64)?;
    }
    Ok(inner)
}

#[cfg(test)]
mod network_regression_tests {
    use super::*;
    use tokio::net::TcpListener;

    #[tokio::test]
    async fn stale_socket_outcome_and_duplicate_online_events_leave_current_generation_intact() {
        let engine = MtprotoEngine::new(0);
        engine.set_network(true, Some(1)).unwrap();
        let old_token = engine.network_token().unwrap();
        let mut stale = engine.begin_rpc(&old_token).await.unwrap();
        engine.set_network(true, Some(1)).unwrap();
        assert!(!old_token.is_cancelled());
        engine.set_network(true, Some(2)).unwrap();
        assert!(old_token.is_cancelled());
        let token = engine.network_token().unwrap();
        let mut fresh = engine.begin_rpc(&token).await.unwrap();
        assert_ne!(fresh.generation, stale.generation);
        stale.success = Some(true);
        drop(stale);
        assert_eq!(engine.connection_status(), ConnectionStatus::Connecting);
        assert_eq!(engine.network.lock().unwrap().active, 1);
        fresh.success = Some(true);
        drop(fresh);
        assert_eq!(engine.connection_status(), ConnectionStatus::Connected);
        engine.set_network(false, Some(2)).unwrap();
        assert!(token.is_cancelled());
        assert!(engine.network_token().is_err());
        engine.set_network(true, Some(2)).unwrap();
        assert_eq!(engine.network.lock().unwrap().backoff.attempt(), 0);
    }

    #[tokio::test]
    async fn dispatcher_transfers_slots_by_priority_and_recovers_abandoned_waits() {
        let dispatcher = Arc::new(RpcDispatcher::new());
        let token = CancelToken::new();
        let deadline = Instant::now() + Duration::from_secs(10);
        let mut held = Vec::new();
        for id in 0..MAX_IN_FLIGHT as u64 {
            held.push(dispatcher.acquire(id, TaskPriority::High, deadline, &token).await.unwrap());
        }
        let mut bg = Box::pin(dispatcher.acquire(91, TaskPriority::Background, deadline, &token));
        let mut crit = Box::pin(dispatcher.acquire(92, TaskPriority::Critical, deadline, &token));
        let mut abandoned = Box::pin(dispatcher.acquire(93, TaskPriority::High, deadline, &token));
        tokio::select! {
            biased;
            _ = &mut bg => panic!("background exceeded the connection cap"),
            _ = &mut crit => panic!("critical exceeded the connection cap"),
            _ = &mut abandoned => panic!("high exceeded the connection cap"),
            _ = std::future::ready(()) => {},
        }
        assert_eq!(dispatcher.pending.len(), 3);
        drop(abandoned);
        assert_eq!(dispatcher.pending.len(), 2);
        drop(held.pop());
        let permit = tokio::time::timeout(Duration::from_secs(2), crit).await.unwrap().unwrap();
        assert_eq!(dispatcher.pending.len(), 1);
        drop(permit);
        // Dropping a future after admission also returns its slot.
        drop(bg);
        drop(held);
        assert!(dispatcher.pending.is_empty());
        assert_eq!(*dispatcher.active.lock().unwrap(), 0);
    }

    #[tokio::test]
    async fn network_switch_closes_active_socket_without_resending_written_rpc() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let engine = Arc::new(MtprotoEngine::new(0));
        engine.set_network(true, Some(1)).unwrap();
        engine.set_dc_endpoint(DcEndpoint {
            dc_id: 2,
            host: "127.0.0.1".into(),
            port: listener.local_addr().unwrap().port(),
            is_media_only: false,
        });
        engine.set_dc_auth_key(2, vec![0x42; 256], 0).unwrap();
        let worker = Arc::clone(&engine);
        let call = tokio::spawn(async move {
            worker.send_encrypted_request_async(
                2, TaskPriority::Critical, b"ping".to_vec(), &CancelToken::new(),
            ).await
        });
        tokio::time::timeout(Duration::from_secs(4), async {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut header = [0; 2];
            socket.read_exact(&mut header).await.unwrap();
            let mut body = vec![0; header[1] as usize * 4];
            socket.read_exact(&mut body).await.unwrap();
            engine.set_network(true, Some(2)).unwrap();
            assert!(call.await.unwrap().is_err());
            assert_eq!(socket.read(&mut header).await.unwrap(), 0);
        }).await.unwrap();
        assert_eq!(engine.connection_status(), ConnectionStatus::Connecting);
        assert_eq!(engine.network.lock().unwrap().backoff.attempt(), 0);
        assert_eq!(engine.seq_nos.get(&2).unwrap().load(Ordering::SeqCst), 2);
        assert_eq!(*engine.dispatcher.active.lock().unwrap(), 0);
        assert!(engine.dispatcher.pending.is_empty());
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
        let mut packet = MtprotoCrypto::compute_auth_key_id(key)
            .unwrap()
            .to_le_bytes()
            .to_vec();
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
            let result = execute_mtproto_tcp(
                "127.0.0.1",
                port,
                &key,
                0,
                42,
                4,
                1,
                b"ping",
                TimeoutConfig::default(),
                CancelToken::new(),
                Some(Arc::new(Mutex::new(ReplayGuard::new()))),
            )
            .await;
            if session == 42 {
                assert_eq!(result.unwrap(), b"data");
            } else {
                assert!(
                    matches!(result, Err(RustGramError::Crypto { reason }) if reason.contains("session_id"))
                );
            }
            server.await.unwrap();
        }
    }

    #[test]
    fn failed_requests_return_immediately_for_all_priorities_and_preserve_session() {
        let engine = MtprotoEngine::new(1);
        let key = vec![0x42u8; 256];
        engine.set_dc_auth_key(2, key.clone(), 0x1234).unwrap();
        let initial_session = *engine.session_ids.get(&2).unwrap();

        for priority in [
            TaskPriority::Critical,
            TaskPriority::High,
            TaskPriority::Background,
        ] {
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
                // Reply with invalid zero-length abridged frame.
                socket.write_all(&[0]).unwrap();
            });
            engine.set_dc_endpoint(DcEndpoint {
                dc_id: 2,
                host: "127.0.0.1".into(),
                port,
                is_media_only: false,
            });
            let started = Instant::now();
            let res = engine.send_encrypted_request(2, priority, b"ping".to_vec());
            assert!(res.is_err(), "expected error for {:?}", priority);
            assert!(
                started.elapsed() < Duration::from_secs(3),
                "{:?} must fail immediately instead of hanging until rpc timeout",
                priority
            );
            assert!(engine.dispatcher.pending.is_empty());
            server.join().unwrap();
        }

        // Network transitions must never wipe auth_key, session_id, or salt.
        engine.on_network_changed(false).unwrap();
        assert_eq!(engine.connection_status(), ConnectionStatus::WaitingForNetwork);
        engine.on_network_changed(true).unwrap();
        assert_eq!(engine.connection_status(), ConnectionStatus::Connecting);
        assert_eq!(engine.auth_keys.get(&2).unwrap().as_slice(), key.as_slice());
        assert_eq!(*engine.session_ids.get(&2).unwrap(), initial_session);
        assert_eq!(*engine.salts.get(&2).unwrap(), 0x1234);
    }

    #[test]
    fn concurrent_requests_succeed_without_deadlock() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let key = vec![0x42u8; 256];
        let engine = Arc::new(MtprotoEngine::new(2));
        engine.set_dc_endpoint(DcEndpoint {
            dc_id: 2,
            host: "127.0.0.1".into(),
            port,
            is_media_only: false,
        });
        engine.set_dc_auth_key(2, key.clone(), 0).unwrap();
        let session = *engine.session_ids.get(&2).unwrap();

        let server = std::thread::spawn(move || {
            use std::io::{Read, Write};
            for i in 0..4u8 {
                let (mut socket, _) = listener.accept().unwrap();
                socket.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
                let mut header = [0u8; 2];
                socket.read_exact(&mut header).unwrap();
                let mut req = vec![0; header[1] as usize * 4];
                socket.read_exact(&mut req).unwrap();

                let mut plain = Vec::new();
                plain.extend_from_slice(&0i64.to_le_bytes());
                plain.extend_from_slice(&session.to_le_bytes());
                plain.extend_from_slice(&((i as i64) * 2 + 11).to_le_bytes());
                plain.extend_from_slice(&1i32.to_le_bytes());
                plain.extend_from_slice(&4i32.to_le_bytes());
                plain.extend_from_slice(b"data");
                plain.resize(48, 0x55);
                let mut hash = Sha256::new();
                hash.update(&key[96..128]);
                hash.update(&plain);
                let digest = hash.finalize();
                let msg_key = &digest[8..24];
                let (aes_key, iv) = MtprotoCrypto::kdf_v2(&key, msg_key, false).unwrap();
                let mut pkt = MtprotoCrypto::compute_auth_key_id(&key)
                    .unwrap()
                    .to_le_bytes()
                    .to_vec();
                pkt.extend_from_slice(msg_key);
                pkt.extend_from_slice(&MtprotoCrypto::aes_ige_encrypt(&plain, &aes_key, &iv).unwrap());
                socket.write_all(&[(pkt.len() / 4) as u8]).unwrap();
                socket.write_all(&pkt).unwrap();
            }
        });

        let handles: Vec<_> = (0..4)
            .map(|i| {
                let e = Arc::clone(&engine);
                let prio = if i == 0 {
                    TaskPriority::Critical
                } else {
                    TaskPriority::High
                };
                std::thread::spawn(move || e.send_encrypted_request(2, prio, b"ping".to_vec()))
            })
            .collect();

        for h in handles {
            assert_eq!(h.join().unwrap().unwrap(), b"data");
        }
        assert_eq!(engine.connection_status(), ConnectionStatus::Connected);
        assert!(engine.dispatcher.pending.is_empty());
        server.join().unwrap();
    }
}
