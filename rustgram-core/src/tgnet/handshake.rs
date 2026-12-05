//! Complete MTProto 2.0 auth-key handshake + RSA/DH prime verification + CDN PEM parser
//! mirrored from `TMessagesProj/jni/tgnet/Handshake.cpp`.

use std::collections::BTreeMap;

use num_bigint::BigUint;
use rand::{Rng, RngCore};
use sha1::{Digest as Sha1Digest, Sha1};
use sha2::Sha256;

use crate::jni_utilities::aes_ige_in_place;

use super::api_scheme::{TlBool, TlCdnConfig};
use super::buffers::{BuffersStorage, NativeByteBuffer, PooledBuffer, TlObject};
use super::config::Config;
use super::defines::{HandshakeType, TEMP_AUTH_KEY_EXPIRE_TIME};
use super::mtproto_scheme::{
    ServerDhParams, SetClientDhParamsAnswer, TlAuthBindTempAuthKey, TlBindAuthKeyInner,
    TlClientDhInnerData, TlFutureSalt, TlMsgsAck, TlPQInnerDataDc, TlPQInnerDataTempDc, TlReqDhParams,
    TlReqPqMulti, TlResPq, TlServerDhInnerData, TlSetClientDhParams,
};
use super::TgNetError;

pub const PROD_RSA_PUBLIC_KEY_PEM: &str = "\
-----BEGIN RSA PUBLIC KEY-----\n\
MIIBCgKCAQEA6LszBcC1LGzyr992NzE0ieY+BSaOW622Aa9Bd4ZHLl+TuFQ4lo4g\n\
5nKaMBwK/BIb9xUfg0Q29/2mgIR6Zr9krM7HjuIcCzFvDtr+L0GQjae9H0pRB2OO\n\
62cECs5HKhT5DZ98K33vmWiLowc621dQuwKWSQKjWf50XYFw42h21P2KXUGyp2y/\n\
+aEyZ+uVgLLQbRA1dEjSDZ2iGRy12Mk5gpYc397aYp438fsJoHIgJ2lgMv5h7WY9\n\
t6N/byY9Nw9p21Og3AoXSL2q/2IJ1WRUhebgAdGVMlV1fkuOQoEzR7EdpqtQD9Cs\n\
5+bfo3Nhmcyvk5ftB0WkJ9z6bNZ7yxrP8wIDAQAB\n\
-----END RSA PUBLIC KEY-----";

pub const PROD_RSA_FINGERPRINT: i64 = 0xd09d_1d85_de64_fd85u64 as i64;

pub const TEST_RSA_PUBLIC_KEY_PEM: &str = "\
-----BEGIN RSA PUBLIC KEY-----\n\
MIIBCgKCAQEAyMEdY1aR+sCR3ZSJrtztKTKqigvO/vBfqACJLZtS7QMgCGXJ6XIR\n\
yy7mx66W0/sOFa7/1mAZtEoIokDP3ShoqF4fVNb6XeqgQfaUHd8wJpDWHcR2OFwv\n\
plUUI1PLTktZ9uW2WE23b+ixNwJjJGwBDJPQEQFBE+vfmH0JP503wr5INS1poWg/\n\
j25sIWeYPHYeOrFp/eXaqhISP6G+q2IeTaWTXpwZj4LzXq5YOpk4bYEQ6mvRq7D1\n\
aHWfYmlEGepfaYR8Q0YqvvhYtMte3ITnuSJs171+GDqpdKcSwHnd6FudwGO4pcCO\n\
j4WcDuXc2CTHgH8gFTNhp/Y8/SpDOhvn9QIDAQAB\n\
-----END RSA PUBLIC KEY-----";

pub const TEST_RSA_FINGERPRINT: i64 = 0xb258_98df_208d_2603u64 as i64;

const KNOWN_GOOD_PRIME_HEX: &str = "c71caeb9c6b1c9048e6c522f70f13f73980d40238e3e21c14934d037563d930f48198a0aa7c14058229493d22530f4dbfa336f6e0ac925139543aed44cce7c3720fd51f69458705ac68cd4fe6b6b13abdc9746512969328454f18faf8c595f642477fe96bb2a941d5bcd1d4ac8cc49880708fa9b378e3c4f3a9060bee67cf9a4a4a695811051907e162753b56b0f6b410dba74d8a84b2a14b3144e0ef1284754fd17ed950d5965b4b9dd46582db1178d169c6bc465b0d6ff9ca3928fef5b9ae4e418fc15e83ebea0f87fa9ff5eed70050ded2849f47bf959d956850ce929851f0d8115f635b105ee2e4e15d04b2454bf6f4fadf034b10403119cd8e3b92fcc5b";

#[derive(Clone, Debug)]
pub struct RsaPublicKey {
    pub n: BigUint,
    pub e: BigUint,
}

fn decode_base64(input: &str) -> Option<Vec<u8>> {
    let mut vals = Vec::with_capacity(input.len());
    for b in input.bytes() {
        match b {
            b'A'..=b'Z' => vals.push(b - b'A'),
            b'a'..=b'z' => vals.push(b - b'a' + 26),
            b'0'..=b'9' => vals.push(b - b'0' + 52),
            b'+' => vals.push(62),
            b'/' => vals.push(63),
            b'=' => vals.push(255),
            b'\r' | b'\n' | b' ' | b'\t' => {}
            _ => return None,
        }
    }
    let mut out = Vec::with_capacity((vals.len() * 3) / 4);
    for chunk in vals.chunks_exact(4) {
        let (a, b, c, d) = (chunk[0], chunk[1], chunk[2], chunk[3]);
        if a > 63 || b > 63 {
            return None;
        }
        out.push((a << 2) | (b >> 4));
        if c != 255 {
            out.push((b << 4) | (c >> 2));
            if d != 255 {
                out.push((c << 6) | d);
            }
        }
    }
    Some(out)
}

fn read_der_tlv<'a>(data: &'a [u8], expected_tag: u8) -> Option<(&'a [u8], &'a [u8])> {
    if data.len() < 2 || data[0] != expected_tag {
        return None;
    }
    let len_byte = data[1];
    let (len, hdr_len) = if (len_byte & 0x80) == 0 {
        (usize::from(len_byte), 2usize)
    } else {
        let count = usize::from(len_byte & 0x7f);
        if count == 0 || count > 4 || data.len() < 2 + count {
            return None;
        }
        let mut len = 0usize;
        for i in 0..count {
            len = (len << 8) | usize::from(data[2 + i]);
        }
        (len, 2 + count)
    };
    if data.len() < hdr_len + len {
        return None;
    }
    Some((&data[hdr_len..hdr_len + len], &data[hdr_len + len..]))
}

pub fn parse_rsa_public_key_pem(pem: &str) -> Option<RsaPublicKey> {
    let mut body = String::new();
    let mut in_body = false;
    for line in pem.lines() {
        let t = line.trim();
        if t.starts_with("-----BEGIN ") {
            in_body = true;
            continue;
        }
        if t.starts_with("-----END ") {
            break;
        }
        if in_body {
            body.push_str(t);
        }
    }
    let der = decode_base64(&body)?;
    let (seq, _) = read_der_tlv(&der, 0x30)?;
    if let Some((n_bytes, rest)) = read_der_tlv(seq, 0x02) {
        let (e_bytes, _) = read_der_tlv(rest, 0x02)?;
        return Some(RsaPublicKey {
            n: BigUint::from_bytes_be(n_bytes),
            e: BigUint::from_bytes_be(e_bytes),
        });
    }
    // SPKI fallback (`SEQUENCE { algId, BIT STRING { SEQUENCE { n, e } } }`)
    let (_, after_alg) = read_der_tlv(seq, 0x30)?;
    let (bit_str, _) = read_der_tlv(after_alg, 0x03)?;
    if bit_str.is_empty() {
        return None;
    }
    let (inner_seq, _) = read_der_tlv(&bit_str[1..], 0x30)?;
    let (n_bytes, rest) = read_der_tlv(inner_seq, 0x02)?;
    let (e_bytes, _) = read_der_tlv(rest, 0x02)?;
    Some(RsaPublicKey {
        n: BigUint::from_bytes_be(n_bytes),
        e: BigUint::from_bytes_be(e_bytes),
    })
}

pub fn compute_rsa_fingerprint(key: &RsaPublicKey) -> i64 {
    let n_bytes = key.n.to_bytes_be();
    let e_bytes = key.e.to_bytes_be();
    let mut buf = BuffersStorage::global().get_free_buffer(n_bytes.len() + e_bytes.len() + 32);
    let _ = buf.write_byte_array(&n_bytes);
    let _ = buf.write_byte_array(&e_bytes);
    let mut hasher = Sha1::new();
    hasher.update(buf.as_written_slice());
    let sha1 = hasher.finalize();
    i64::from_le_bytes(sha1[12..20].try_into().unwrap())
}

#[derive(Default, Clone)]
pub struct CdnKeyStore {
    pub public_keys: BTreeMap<i32, String>,
    pub fingerprints: BTreeMap<i32, i64>,
}

impl CdnKeyStore {
    pub fn apply_cdn_config(&mut self, cfg: &TlCdnConfig) {
        for item in &cfg.public_keys {
            if let Some(rsa) = parse_rsa_public_key_pem(&item.public_key) {
                let fp = compute_rsa_fingerprint(&rsa);
                self.public_keys.insert(item.dc_id, item.public_key.clone());
                self.fingerprints.insert(item.dc_id, fp);
            }
        }
    }

    pub fn save(&self, base_dir: &str) {
        let cfg = Config::new(base_dir, "cdnkeys.dat");
        let mut calc = NativeByteBuffer::new_size_calculator();
        let _ = self.serialize_into(&mut calc);
        let mut buf = BuffersStorage::global().get_free_buffer(calc.capacity());
        if self.serialize_into(&mut buf).is_ok() {
            cfg.write_buffer(&buf);
        }
    }

    fn serialize_into(&self, buf: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        buf.write_int32(1)?;
        buf.write_int32(self.public_keys.len() as i32)?;
        for (dc_id, key_pem) in &self.public_keys {
            buf.write_int32(*dc_id)?;
            buf.write_string(key_pem)?;
            let fp = *self.fingerprints.get(dc_id).unwrap_or(&0);
            buf.write_int64(fp)?;
        }
        Ok(())
    }
}

fn gcd_u64(mut a: u64, mut b: u64) -> u64 {
    while a != 0 && b != 0 {
        while (b & 1) == 0 {
            b >>= 1;
        }
        while (a & 1) == 0 {
            a >>= 1;
        }
        if a > b {
            a -= b;
        } else {
            b -= a;
        }
    }
    if b == 0 { a } else { b }
}

/// Pollard-rho 64-bit `pq` factorization matching `Handshake.cpp:145-198`.
pub fn factorize_pq(what: u64) -> Option<(u32, u32)> {
    if what < 4 {
        return None;
    }
    let mut rng = rand::thread_rng();
    let mut it = 0i32;
    let mut g = 0u64;
    for i in 0..3 {
        if it >= 1000 && i >= 3 {
            break;
        }
        let t = ((rng.gen::<u64>() & 15) + 17) % what;
        let mut x = (rng.gen::<u64>() % (what - 1)) + 1;
        let mut y = x;
        let lim = 1i32 << (i + 18);
        for j in 1..lim {
            it += 1;
            let c = ((u128::from(x) * u128::from(x)) + u128::from(t)) % u128::from(what);
            x = c as u64;
            let z = if x < y { what + x - y } else { x - y };
            g = gcd_u64(z, what);
            if g != 1 {
                break;
            }
            if (j & (j - 1)) == 0 {
                y = x;
            }
        }
        if g > 1 && g < what {
            break;
        }
    }
    if g > 1 && g < what {
        let mut p = g as u32;
        let mut q = (what / g) as u32;
        if p > q {
            std::mem::swap(&mut p, &mut q);
        }
        Some((p, q))
    } else {
        None
    }
}

fn check_prime_miller_rabin(n: &BigUint, rounds: usize) -> bool {
    let two = BigUint::from(2u32);
    let three = BigUint::from(3u32);
    if *n < two {
        return false;
    }
    if *n == two || *n == three {
        return true;
    }
    if (n % &two) == BigUint::from(0u32) {
        return false;
    }

    const SMALL_PRIMES: [u32; 16] = [3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37, 41, 43, 47, 53, 59];
    for &sp in &SMALL_PRIMES {
        let sp_big = BigUint::from(sp);
        if *n == sp_big {
            return true;
        }
        if (n % &sp_big) == BigUint::from(0u32) {
            return false;
        }
    }

    let one = BigUint::from(1u32);
    let n_minus_1 = n - &one;
    let mut d = n_minus_1.clone();
    let mut s = 0u32;
    while (&d & &one) == BigUint::from(0u32) {
        d >>= 1;
        s += 1;
    }

    let mut rng = rand::thread_rng();
    let byte_len = n.to_bytes_be().len();
    for _ in 0..rounds {
        let mut a_bytes = vec![0u8; byte_len];
        let a = loop {
            rng.fill_bytes(&mut a_bytes);
            let candidate = BigUint::from_bytes_be(&a_bytes) % &n_minus_1;
            if candidate >= two {
                break candidate;
            }
        };
        let mut x = a.modpow(&d, n);
        if x == one || x == n_minus_1 {
            continue;
        }
        let mut composite = true;
        for _ in 1..s {
            x = (&x * &x) % n;
            if x == n_minus_1 {
                composite = false;
                break;
            }
        }
        if composite {
            return false;
        }
    }
    true
}

pub fn is_good_prime(p: &BigUint, g: u32) -> bool {
    if !(2..=7).contains(&g) || p.bits() != 2048 {
        return false;
    }
    let mod_val = p % BigUint::from(4 * g);
    let x: u64 = mod_val.try_into().unwrap_or(u64::MAX);
    if x >= u64::from(4 * g) {
        return false;
    }
    let residue_ok = match g {
        2 => x == 7,
        3 => x % 3 == 2,
        5 => x % 5 == 1 || x % 5 == 4,
        6 => x == 19 || x == 23,
        7 => x % 7 == 3 || x % 7 == 5 || x % 7 == 6,
        _ => true,
    };
    if !residue_ok {
        return false;
    }
    let known = BigUint::parse_bytes(KNOWN_GOOD_PRIME_HEX.as_bytes(), 16).unwrap();
    if *p == known {
        return true;
    }
    if !check_prime_miller_rabin(p, 64) {
        return false;
    }
    let half = p >> 1;
    check_prime_miller_rabin(&half, 64)
}

pub fn is_good_prime_bytes(bytes: &[u8], g: u32) -> bool {
    let p = BigUint::from_bytes_be(bytes);
    is_good_prime(&p, g)
}

pub fn is_good_ga_and_gb(g_a: &BigUint, p: &BigUint) -> bool {
    let bytes = g_a.to_bytes_be();
    if bytes.len() > 256 || g_a.bits() < 2048 - 64 || p <= g_a {
        return false;
    }
    let diff = p - g_a;
    diff.bits() >= 2048 - 64
}

pub fn encode_unencrypted_handshake_packet(
    object: &impl TlObject,
    message_id: i64,
) -> Result<PooledBuffer, TgNetError> {
    let obj_len = object.get_object_size()?;
    let mut buf = BuffersStorage::global().get_free_buffer(20 + obj_len);
    buf.write_int64(0)?;
    buf.write_int64(message_id)?;
    buf.write_int32(obj_len as i32)?;
    object.serialize_to_stream(&mut buf)?;
    buf.flip();
    Ok(buf)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HandshakeStage {
    Idle,
    SentReqPq,
    SentReqDhParams,
    SentSetClientDhParams,
    BindingTempKey,
}

#[derive(Debug)]
pub struct HandshakeCompleted {
    pub handshake_type: HandshakeType,
    pub key_id: i64,
    pub auth_key: [u8; 256],
    pub time_difference: i32,
    pub initial_salt: TlFutureSalt,
}

pub enum HandshakeStepAction {
    None,
    Restart,
    NeedCdnConfig,
    SendUnencrypted {
        ack_msg_id: Option<i64>,
        packet: PooledBuffer,
    },
    StartBindTempKey {
        ack_msg_id: i64,
        completed: HandshakeCompleted,
        bind_request: TlAuthBindTempAuthKey,
        bind_msg_id: i64,
    },
    Completed {
        ack_msg_id: i64,
        completed: HandshakeCompleted,
    },
}

pub struct HandshakeStateMachine {
    pub dc_id: u32,
    pub handshake_type: HandshakeType,
    pub test_backend: bool,
    pub is_cdn: bool,
    pub stage: HandshakeStage,
    pub auth_nonce: [u8; 16],
    pub auth_server_nonce: [u8; 16],
    pub auth_new_nonce: [u8; 32],
    pub tmp_aes_key: [u8; 32],
    pub tmp_aes_iv: [u8; 32],
    pub auth_key: [u8; 256],
    pub time_difference: i32,
    pub initial_salt: Option<TlFutureSalt>,
    pub temp_pending_key: Option<[u8; 256]>,
    pub temp_pending_key_id: i64,
    pub pending_bind_msg_id: i64,
    pub need_resend_on_connect: bool,
}

impl HandshakeStateMachine {
    pub fn new(dc_id: u32, handshake_type: HandshakeType, test_backend: bool, is_cdn: bool) -> Self {
        Self {
            dc_id,
            handshake_type,
            test_backend,
            is_cdn,
            stage: HandshakeStage::Idle,
            auth_nonce: [0u8; 16],
            auth_server_nonce: [0u8; 16],
            auth_new_nonce: [0u8; 32],
            tmp_aes_key: [0u8; 32],
            tmp_aes_iv: [0u8; 32],
            auth_key: [0u8; 256],
            time_difference: 0,
            initial_salt: None,
            temp_pending_key: None,
            temp_pending_key_id: 0,
            pending_bind_msg_id: 0,
            need_resend_on_connect: false,
        }
    }

    pub fn begin(&mut self, msg_id: i64) -> Result<PooledBuffer, TgNetError> {
        self.stage = HandshakeStage::SentReqPq;
        self.temp_pending_key = None;
        self.temp_pending_key_id = 0;
        self.pending_bind_msg_id = 0;
        self.need_resend_on_connect = false;
        rand::thread_rng().fill_bytes(&mut self.auth_nonce);
        let req = TlReqPqMulti {
            nonce: self.auth_nonce,
        };
        encode_unencrypted_handshake_packet(&req, msg_id)
    }

    pub fn on_res_pq(
        &mut self,
        res_pq: &TlResPq,
        message_id: i64,
        next_msg_id: i64,
        cdn_keys: &CdnKeyStore,
    ) -> Result<HandshakeStepAction, TgNetError> {
        if self.stage != HandshakeStage::SentReqPq {
            let ack = TlMsgsAck {
                msg_ids: vec![message_id],
            };
            return Ok(HandshakeStepAction::SendUnencrypted {
                ack_msg_id: None,
                packet: encode_unencrypted_handshake_packet(&ack, next_msg_id)?,
            });
        }
        self.stage = HandshakeStage::SentReqDhParams;
        if self.auth_nonce != res_pq.nonce {
            return Ok(HandshakeStepAction::Restart);
        }

        let (key_fp, key_pem) = self.select_rsa_key(&res_pq.server_public_key_fingerprints, cdn_keys);
        let Some((key_fingerprint, pem)) = (match (key_fp, key_pem) {
            (Some(fp), Some(pem)) => Some((fp, pem)),
            _ => None,
        }) else {
            return Ok(if self.is_cdn {
                HandshakeStepAction::NeedCdnConfig
            } else {
                HandshakeStepAction::Restart
            });
        };
        let Some(rsa) = parse_rsa_public_key_pem(&pem) else {
            return Ok(HandshakeStepAction::Restart);
        };

        self.auth_server_nonce = res_pq.server_nonce;
        if res_pq.pq.len() != 8 {
            return Ok(HandshakeStepAction::Restart);
        }
        let pq = u64::from_be_bytes(res_pq.pq.as_slice().try_into().unwrap());
        let Some((p_u32, q_u32)) = factorize_pq(pq) else {
            return Ok(HandshakeStepAction::Restart);
        };
        let p_bytes = p_u32.to_be_bytes().to_vec();
        let q_bytes = q_u32.to_be_bytes().to_vec();

        rand::thread_rng().fill_bytes(&mut self.auth_new_nonce);
        let dc_val = if self.handshake_type == HandshakeType::MediaTemp {
            if self.test_backend {
                -((10000 + self.dc_id) as i32)
            } else {
                -(self.dc_id as i32)
            }
        } else if self.test_backend {
            (10000 + self.dc_id) as i32
        } else {
            self.dc_id as i32
        };

        let mut inner_buf = BuffersStorage::global().get_free_buffer(192);
        if self.handshake_type == HandshakeType::Perm {
            let inner = TlPQInnerDataDc {
                pq: res_pq.pq.clone(),
                p: p_bytes.clone(),
                q: q_bytes.clone(),
                nonce: self.auth_nonce,
                server_nonce: self.auth_server_nonce,
                new_nonce: self.auth_new_nonce,
                dc: dc_val,
            };
            if inner.get_object_size()? > 144 {
                return Ok(HandshakeStepAction::Restart);
            }
            inner.serialize_to_stream(&mut inner_buf)?;
        } else {
            let inner = TlPQInnerDataTempDc {
                pq: res_pq.pq.clone(),
                p: p_bytes.clone(),
                q: q_bytes.clone(),
                nonce: self.auth_nonce,
                server_nonce: self.auth_server_nonce,
                new_nonce: self.auth_new_nonce,
                dc: dc_val,
                expires_in: TEMP_AUTH_KEY_EXPIRE_TIME,
            };
            if inner.get_object_size()? > 144 {
                return Ok(HandshakeStepAction::Restart);
            }
            inner.serialize_to_stream(&mut inner_buf)?;
        }

        let inner_len = inner_buf.position();
        let mut data_with_pad = [0u8; 192];
        data_with_pad[..inner_len].copy_from_slice(&inner_buf.as_written_slice()[..inner_len]);

        let rsa_encrypted_data = encrypt_pq_inner_rsa_2048(&mut data_with_pad, inner_len, &rsa);
        let req = TlReqDhParams {
            nonce: self.auth_nonce,
            server_nonce: self.auth_server_nonce,
            p: p_bytes,
            q: q_bytes,
            public_key_fingerprint: key_fingerprint,
            encrypted_data: rsa_encrypted_data,
        };
        Ok(HandshakeStepAction::SendUnencrypted {
            ack_msg_id: Some(message_id),
            packet: encode_unencrypted_handshake_packet(&req, next_msg_id)?,
        })
    }

    pub fn on_server_dh_params(
        &mut self,
        params: &ServerDhParams,
        message_id: i64,
        next_msg_id: i64,
        now_millis: i64,
    ) -> Result<HandshakeStepAction, TgNetError> {
        let ServerDhParams::Ok {
            encrypted_answer, ..
        } = params
        else {
            return Ok(HandshakeStepAction::Restart);
        };
        if self.stage != HandshakeStage::SentReqDhParams {
            let ack = TlMsgsAck {
                msg_ids: vec![message_id],
            };
            return Ok(HandshakeStepAction::SendUnencrypted {
                ack_msg_id: None,
                packet: encode_unencrypted_handshake_packet(&ack, next_msg_id)?,
            });
        }
        self.stage = HandshakeStage::SentSetClientDhParams;

        if encrypted_answer.len() < 20 || encrypted_answer.len() % 16 != 0 {
            return Ok(HandshakeStepAction::Restart);
        }

        let mut tmp_key_iv = [0u8; 64];
        {
            let mut h1 = Sha1::new();
            h1.update(self.auth_new_nonce);
            h1.update(self.auth_server_nonce);
            tmp_key_iv[0..20].copy_from_slice(&h1.finalize());

            let mut h2 = Sha1::new();
            h2.update(self.auth_server_nonce);
            h2.update(self.auth_new_nonce);
            tmp_key_iv[20..40].copy_from_slice(&h2.finalize());

            let mut h3 = Sha1::new();
            h3.update(self.auth_new_nonce);
            h3.update(self.auth_new_nonce);
            tmp_key_iv[40..60].copy_from_slice(&h3.finalize());

            tmp_key_iv[60..64].copy_from_slice(&self.auth_new_nonce[0..4]);
        }
        self.tmp_aes_key.copy_from_slice(&tmp_key_iv[0..32]);
        self.tmp_aes_iv.copy_from_slice(&tmp_key_iv[32..64]);

        let mut decrypted = encrypted_answer.clone();
        let mut iv_work = self.tmp_aes_iv;
        if !aes_ige_in_place(&mut decrypted, &self.tmp_aes_key, &mut iv_work, false) {
            return Ok(HandshakeStepAction::Restart);
        }

        let mut verified = false;
        for pad in 0..16 {
            if 20 + pad > decrypted.len() {
                break;
            }
            let digest = Sha1::digest(&decrypted[20..decrypted.len() - pad]);
            if digest.as_slice() == &decrypted[0..20] {
                verified = true;
                break;
            }
        }
        if !verified {
            return Ok(HandshakeStepAction::Restart);
        }

        let mut answer_stream = NativeByteBuffer::from_slice(&decrypted[20..]);
        let ctor = answer_stream.read_uint32()?;
        let Ok(dh_inner) = TlServerDhInnerData::deserialize(&mut answer_stream, ctor) else {
            return Ok(HandshakeStepAction::Restart);
        };
        if dh_inner.nonce != self.auth_nonce || dh_inner.server_nonce != self.auth_server_nonce {
            return Ok(HandshakeStepAction::Restart);
        }

        let p = BigUint::from_bytes_be(&dh_inner.dh_prime);
        if !is_good_prime(&p, dh_inner.g) {
            return Ok(HandshakeStepAction::Restart);
        }
        let g_a = BigUint::from_bytes_be(&dh_inner.g_a);
        if !is_good_ga_and_gb(&g_a, &p) {
            return Ok(HandshakeStepAction::Restart);
        }

        let g = BigUint::from(dh_inner.g);
        let mut b_bytes = [0u8; 256];
        rand::thread_rng().fill_bytes(&mut b_bytes);
        let b = BigUint::from_bytes_be(&b_bytes);
        let g_b = g.modpow(&b, &p);
        let auth_key_num = g_a.modpow(&b, &p);

        let ak_be = auth_key_num.to_bytes_be();
        self.auth_key.fill(0);
        let ak_len = ak_be.len().min(256);
        self.auth_key[256 - ak_len..].copy_from_slice(&ak_be[ak_be.len() - ak_len..]);

        let client_inner = TlClientDhInnerData {
            nonce: self.auth_nonce,
            server_nonce: self.auth_server_nonce,
            retry_id: 0,
            g_b: g_b.to_bytes_be(),
        };
        let inner_size = client_inner.get_object_size()?;
        let rem = (inner_size + 20) % 16;
        let add_size = if rem != 0 { 16 - rem } else { 0 };
        let total = 20 + inner_size + add_size;
        let mut client_buf = BuffersStorage::global().get_free_buffer(total);
        client_buf.set_position(20);
        client_inner.serialize_to_stream(&mut client_buf)?;
        let sha1 = Sha1::digest(&client_buf.as_full_bytes()[20..20 + inner_size]);
        client_buf.as_full_bytes_mut()[0..20].copy_from_slice(&sha1);
        if add_size > 0 {
            rand::thread_rng().fill_bytes(&mut client_buf.as_full_bytes_mut()[20 + inner_size..total]);
        }
        let mut iv_enc = self.tmp_aes_iv;
        aes_ige_in_place(
            &mut client_buf.as_full_bytes_mut()[..total],
            &self.tmp_aes_key,
            &mut iv_enc,
            true,
        );

        let set_params = TlSetClientDhParams {
            nonce: self.auth_nonce,
            server_nonce: self.auth_server_nonce,
            encrypted_data: client_buf.as_full_bytes()[..total].to_vec(),
        };

        let cur_time = (now_millis / 1000) as i32;
        self.time_difference = dh_inner.server_time - cur_time;
        let valid_since = cur_time + self.time_difference - 5;
        let valid_until = valid_since + 30 * 60;
        let mut salt: i64 = 0;
        for a in (0..8).rev() {
            salt = (salt << 8) | i64::from(self.auth_new_nonce[a] ^ self.auth_server_nonce[a]);
        }
        self.initial_salt = Some(TlFutureSalt {
            valid_since,
            valid_until,
            salt,
        });

        Ok(HandshakeStepAction::SendUnencrypted {
            ack_msg_id: Some(message_id),
            packet: encode_unencrypted_handshake_packet(&set_params, next_msg_id)?,
        })
    }

    pub fn on_server_dh_answer(
        &mut self,
        answer: &SetClientDhParamsAnswer,
        message_id: i64,
        next_msg_id: i64,
        perm_auth_key_id: i64,
        temp_session_id: i64,
        now_sec: i32,
        encrypt_bind_inner: impl FnOnce(&TlBindAuthKeyInner, &[u8; 256], i64) -> Result<Vec<u8>, TgNetError>,
    ) -> Result<HandshakeStepAction, TgNetError> {
        if self.stage != HandshakeStage::SentSetClientDhParams {
            let ack = TlMsgsAck {
                msg_ids: vec![message_id],
            };
            return Ok(HandshakeStepAction::SendUnencrypted {
                ack_msg_id: None,
                packet: encode_unencrypted_handshake_packet(&ack, next_msg_id)?,
            });
        }

        let (nonce, server_nonce, expected_hash, hash_tag): (&[u8; 16], &[u8; 16], &[u8; 16], u8) =
            match answer {
                SetClientDhParamsAnswer::Ok {
                    nonce,
                    server_nonce,
                    new_nonce_hash1,
                } => (nonce, server_nonce, new_nonce_hash1, 1),
                SetClientDhParamsAnswer::Retry {
                    nonce,
                    server_nonce,
                    new_nonce_hash2,
                } => (nonce, server_nonce, new_nonce_hash2, 2),
                SetClientDhParamsAnswer::Fail {
                    nonce,
                    server_nonce,
                    new_nonce_hash3,
                } => (nonce, server_nonce, new_nonce_hash3, 3),
            };
        if nonce != &self.auth_nonce || server_nonce != &self.auth_server_nonce {
            return Ok(HandshakeStepAction::Restart);
        }

        let auth_key_sha1 = Sha1::digest(self.auth_key);
        let mut check_input = [0u8; 41];
        check_input[0..32].copy_from_slice(&self.auth_new_nonce);
        check_input[32] = hash_tag;
        check_input[33..41].copy_from_slice(&auth_key_sha1[0..8]);
        let computed_nonce_hash = Sha1::digest(check_input);
        if &computed_nonce_hash[4..20] != expected_hash {
            return Ok(HandshakeStepAction::Restart);
        }
        if hash_tag != 1 {
            return Ok(HandshakeStepAction::Restart);
        }

        let key_id = i64::from_le_bytes(auth_key_sha1[12..20].try_into().unwrap());
        let initial_salt = self.initial_salt.unwrap_or(TlFutureSalt {
            valid_since: now_sec + self.time_difference - 5,
            valid_until: now_sec + self.time_difference + 1800,
            salt: 0,
        });
        let completed = HandshakeCompleted {
            handshake_type: self.handshake_type,
            key_id,
            auth_key: self.auth_key,
            time_difference: self.time_difference,
            initial_salt,
        };

        if self.handshake_type == HandshakeType::Perm {
            self.stage = HandshakeStage::Idle;
            Ok(HandshakeStepAction::Completed {
                ack_msg_id: message_id,
                completed,
            })
        } else {
            self.stage = HandshakeStage::BindingTempKey;
            self.temp_pending_key = Some(self.auth_key);
            self.temp_pending_key_id = key_id;
            self.pending_bind_msg_id = next_msg_id;
            let expires_at = now_sec + self.time_difference + TEMP_AUTH_KEY_EXPIRE_TIME;
            let nonce_val = rand::thread_rng().gen::<i64>();
            let inner = TlBindAuthKeyInner {
                nonce: nonce_val,
                temp_auth_key_id: key_id,
                perm_auth_key_id,
                temp_session_id,
                expires_at,
            };
            let encrypted_message = encrypt_bind_inner(&inner, &self.auth_key, key_id)?;
            Ok(HandshakeStepAction::StartBindTempKey {
                ack_msg_id: message_id,
                completed,
                bind_request: TlAuthBindTempAuthKey {
                    perm_auth_key_id,
                    nonce: nonce_val,
                    expires_at,
                    encrypted_message,
                },
                bind_msg_id: next_msg_id,
            })
        }
    }

    pub fn on_bind_temp_key_result(&mut self, ok: Option<&TlBool>) -> bool {
        if self.stage != HandshakeStage::BindingTempKey {
            return false;
        }
        matches!(ok, Some(TlBool::True))
    }

    fn select_rsa_key(
        &self,
        fingerprints: &[i64],
        cdn_keys: &CdnKeyStore,
    ) -> (Option<i64>, Option<String>) {
        if self.is_cdn {
            if let Some(&cdn_fp) = cdn_keys.fingerprints.get(&(self.dc_id as i32)) {
                for &fp in fingerprints {
                    if fp == cdn_fp {
                        if let Some(pem) = cdn_keys.public_keys.get(&(self.dc_id as i32)) {
                            return (Some(fp), Some(pem.clone()));
                        }
                    }
                }
            }
            return (None, None);
        }

        let (known_fp, known_pem) = if self.test_backend {
            (TEST_RSA_FINGERPRINT, TEST_RSA_PUBLIC_KEY_PEM)
        } else {
            (PROD_RSA_FINGERPRINT, PROD_RSA_PUBLIC_KEY_PEM)
        };
        for &fp in fingerprints {
            if fp == known_fp {
                return (Some(fp), Some(known_pem.to_string()));
            }
        }
        (None, None)
    }
}

/// Encrypts `p_q_inner_data` using MTProto 2.0 `rsa_pad` (temp_key + AES-IGE + RSA-2048).
fn encrypt_pq_inner_rsa_2048(data_with_pad: &mut [u8; 192], inner_len: usize, rsa: &RsaPublicKey) -> Vec<u8> {
    let mut rng = rand::thread_rng();
    let mut block256 = [0u8; 256];
    loop {
        if inner_len < 192 {
            rng.fill_bytes(&mut data_with_pad[inner_len..192]);
        }
        for i in 0..192 {
            block256[32 + i] = data_with_pad[191 - i];
        }
        rng.fill_bytes(&mut block256[0..32]);

        let mut h = Sha256::new();
        h.update(&block256[0..32]);
        h.update(&data_with_pad[..]);
        block256[224..256].copy_from_slice(&h.finalize());

        let mut key = [0u8; 32];
        key.copy_from_slice(&block256[0..32]);
        let mut iv = [0u8; 32];
        aes_ige_in_place(&mut block256[32..256], &key, &mut iv, true);

        let sha_encrypted = Sha256::digest(&block256[32..256]);
        for i in 0..32 {
            block256[i] ^= sha_encrypted[i];
        }

        let a = BigUint::from_bytes_be(&block256);
        if a < rsa.n {
            let r = a.modpow(&rsa.e, &rsa.n);
            let r_bytes = r.to_bytes_be();
            let mut out = vec![0u8; r_bytes.len().max(256)];
            let pad = out.len().saturating_sub(r_bytes.len());
            out[pad..].copy_from_slice(&r_bytes);
            return out;
        }
    }
}
