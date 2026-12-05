//! FakeTLS ClientHello builder (X25519 + ML-KEM-768 GREASE/extension permutation)
//! mirrored byte-for-byte from `TMessagesProj/jni/tgnet/TLSHello.cpp`.

use num_bigint::BigUint;
use rand::RngCore;
use sha2::{Digest, Sha256};

const MAX_GREASE: usize = 8;

/// Curve25519 prime `p = 2^255 - 19`.
const CURVE25519_P_HEX: &str = "7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffed";
/// `(p - 1) / 2` for Euler quadratic residue check.
const CURVE25519_POW_HEX: &str = "3ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff6";
/// `p - 2` for Fermat modular inversion.
const CURVE25519_INV_HEX: &str = "7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffeb";

pub fn hmac_sha256(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut k_pad = [0u8; 64];
    if key.len() > 64 {
        let digest = Sha256::digest(key);
        k_pad[..32].copy_from_slice(&digest);
    } else {
        k_pad[..key.len()].copy_from_slice(key);
    }

    let mut i_key_pad = [0x36u8; 64];
    let mut o_key_pad = [0x5cu8; 64];
    for i in 0..64 {
        i_key_pad[i] ^= k_pad[i];
        o_key_pad[i] ^= k_pad[i];
    }

    let mut inner = Sha256::new();
    inner.update(i_key_pad);
    inner.update(data);
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(o_key_pad);
    outer.update(inner_hash);
    let mut out = [0u8; 32];
    out.copy_from_slice(&outer.finalize());
    out
}

fn get_y2(x: &BigUint, modulus: &BigUint) -> BigUint {
    let coef = BigUint::from(486662u32);
    let one = BigUint::from(1u32);
    let mut y = (x + &coef) % modulus;
    y = (&y * x) % modulus;
    y = (&y + &one) % modulus;
    (&y * x) % modulus
}

fn get_double_x(x: &BigUint, modulus: &BigUint, inv_exp: &BigUint) -> BigUint {
    let four = BigUint::from(4u32);
    let one = BigUint::from(1u32);
    let denominator = (get_y2(x, modulus) * &four) % modulus;
    let x2 = (x * x) % modulus;
    let diff = if x2 >= one {
        &x2 - &one
    } else {
        (&x2 + modulus) - &one
    };
    let numerator = (&diff * &diff) % modulus;
    let inv = denominator.modpow(inv_exp, modulus);
    (&numerator * &inv) % modulus
}

fn generate_key_ml_kem_768(out: &mut [u8]) {
    const Q: u32 = 3329;
    const N: usize = 384;
    let mut rng = rand::thread_rng();
    let mut raw = vec![0u8; N * 2 * 4];
    rng.fill_bytes(&mut raw);
    for i in 0..N {
        let a = u32::from_le_bytes(raw[i * 8..i * 8 + 4].try_into().unwrap()) % Q;
        let b = u32::from_le_bytes(raw[i * 8 + 4..i * 8 + 8].try_into().unwrap()) % Q;
        out[i * 3] = (a & 0xff) as u8;
        out[i * 3 + 1] = ((a >> 8) | ((b & 0x0f) << 4)) as u8;
        out[i * 3 + 2] = (b >> 4) as u8;
    }
    rng.fill_bytes(&mut out[1152..1184]);
}

fn generate_public_key(out: &mut [u8]) {
    let modulus = BigUint::parse_bytes(CURVE25519_P_HEX.as_bytes(), 16).unwrap();
    let pow = BigUint::parse_bytes(CURVE25519_POW_HEX.as_bytes(), 16).unwrap();
    let inv_exp = BigUint::parse_bytes(CURVE25519_INV_HEX.as_bytes(), 16).unwrap();
    let one = BigUint::from(1u32);
    let mut rng = rand::thread_rng();

    let mut key = [0u8; 32];
    let mut x;
    loop {
        rng.fill_bytes(&mut key);
        key[31] &= 127;
        x = BigUint::from_bytes_be(&key);
        x = (&x * &x) % &modulus;
        let y = get_y2(&x, &modulus);
        let r = y.modpow(&pow, &modulus);
        if r == one {
            break;
        }
    }

    for _ in 0..3 {
        x = get_double_x(&x, &modulus, &inv_exp);
    }

    let be = x.to_bytes_be();
    let mut buf = [0u8; 32];
    let pad = 32usize.saturating_sub(be.len());
    let copy_len = be.len().min(32);
    buf[pad..pad + copy_len].copy_from_slice(&be[..copy_len]);
    for i in 0..16 {
        buf.swap(i, 31 - i);
    }
    out[..32].copy_from_slice(&buf);
}

#[derive(Clone)]
pub enum HelloOp {
    Bytes(&'static [u8]),
    Random(usize),
    K,
    M,
    E,
    P,
    Zero(usize),
    Domain,
    Grease(usize),
    BeginScope,
    EndScope,
    Permutation(Vec<Vec<HelloOp>>),
}

pub struct TlsHello {
    ops: Vec<HelloOp>,
    grease: [u8; MAX_GREASE],
    domain: String,
}

impl TlsHello {
    pub fn new_default(domain: impl Into<String>) -> Self {
        let mut rng = rand::thread_rng();
        let mut grease = [0u8; MAX_GREASE];
        rng.fill_bytes(&mut grease);
        for b in &mut grease {
            *b = (*b & 0xf0) + 0x0a;
        }
        let mut i = 1;
        while i < MAX_GREASE {
            if grease[i] == grease[i - 1] {
                grease[i] ^= 0x10;
            }
            i += 2;
        }

        let ops = vec![
            HelloOp::Bytes(b"\x16\x03\x01"),
            HelloOp::BeginScope,
            HelloOp::Bytes(b"\x01\x00"),
            HelloOp::BeginScope,
            HelloOp::Bytes(b"\x03\x03"),
            HelloOp::Zero(32),
            HelloOp::Bytes(b"\x20"),
            HelloOp::Random(32),
            HelloOp::Bytes(b"\x00\x20"),
            HelloOp::Grease(0),
            HelloOp::Bytes(b"\x13\x01\x13\x02\x13\x03\xc0\x2b\xc0\x2f\xc0\x2c\xc0\x30\xcc\xa9\xcc\xa8\xc0\x13\xc0\x14\x00\x9c\x00\x9d\x00\x2f\x00\x35\x01\x00"),
            HelloOp::BeginScope,
            HelloOp::Grease(2),
            HelloOp::Bytes(b"\x00\x00"),
            HelloOp::Permutation(vec![
                vec![
                    HelloOp::Bytes(b"\x00\x00"),
                    HelloOp::BeginScope,
                    HelloOp::BeginScope,
                    HelloOp::Bytes(b"\x00"),
                    HelloOp::BeginScope,
                    HelloOp::Domain,
                    HelloOp::EndScope,
                    HelloOp::EndScope,
                    HelloOp::EndScope,
                ],
                vec![HelloOp::Bytes(b"\x00\x05\x00\x05\x01\x00\x00\x00\x00")],
                vec![
                    HelloOp::Bytes(b"\x00\x0a\x00\x0c\x00\x0a"),
                    HelloOp::Grease(4),
                    HelloOp::Bytes(b"\x11\xec\x00\x1d\x00\x17\x00\x18"),
                ],
                vec![HelloOp::Bytes(b"\x00\x0b\x00\x02\x01\x00")],
                vec![HelloOp::Bytes(b"\x00\x0d\x00\x18\x00\x16\x09\x04\x09\x05\x09\x06\x04\x03\x08\x04\x04\x01\x05\x03\x08\x05\x05\x01\x08\x06\x06\x01")],
                vec![HelloOp::Bytes(b"\x00\x10\x00\x0e\x00\x0c\x02\x68\x32\x08\x68\x74\x74\x70\x2f\x31\x2e\x31")],
                vec![HelloOp::Bytes(b"\x00\x12\x00\x00")],
                vec![HelloOp::Bytes(b"\x00\x17\x00\x00")],
                vec![HelloOp::Bytes(b"\x00\x1b\x00\x03\x02\x00\x02")],
                vec![HelloOp::Bytes(b"\x00\x23\x00\x00")],
                vec![
                    HelloOp::Bytes(b"\x00\x2b\x00\x07\x06"),
                    HelloOp::Grease(6),
                    HelloOp::Bytes(b"\x03\x04\x03\x03"),
                ],
                vec![HelloOp::Bytes(b"\x00\x2d\x00\x02\x01\x01")],
                vec![
                    HelloOp::Bytes(b"\x00\x33\x04\xef\x04\xed"),
                    HelloOp::Grease(4),
                    HelloOp::Bytes(b"\x00\x01\x00\x11\xec\x04\xc0"),
                    HelloOp::M,
                    HelloOp::K,
                    HelloOp::Bytes(b"\x00\x1d\x00\x20"),
                    HelloOp::K,
                ],
                vec![HelloOp::Bytes(b"\x44\xcd\x00\x05\x00\x03\x02\x68\x32")],
                vec![
                    HelloOp::Bytes(b"\xfe\x0d"),
                    HelloOp::BeginScope,
                    HelloOp::Bytes(b"\x00\x00\x01\x00\x01"),
                    HelloOp::Random(1),
                    HelloOp::Bytes(b"\x00\x20"),
                    HelloOp::K,
                    HelloOp::BeginScope,
                    HelloOp::E,
                    HelloOp::EndScope,
                    HelloOp::EndScope,
                ],
                vec![HelloOp::Bytes(b"\xff\x01\x00\x01\x00")],
            ]),
            HelloOp::Grease(3),
            HelloOp::Bytes(b"\x00\x01\x00"),
            HelloOp::P,
            HelloOp::EndScope,
            HelloOp::EndScope,
            HelloOp::EndScope,
        ];

        Self {
            ops,
            grease,
            domain: domain.into(),
        }
    }

    pub fn write_to_vec(&self) -> Vec<u8> {
        let mut out = vec![0u8; 4096];
        let mut offset = 0usize;
        let mut scope_stack = Vec::new();
        for op in &self.ops {
            self.write_op(op, &mut out, &mut offset, &mut scope_stack);
        }
        out.truncate(offset);
        out
    }

    /// Builds a signed FakeTLS ClientHello matching `ConnectionSocket.cpp:516-526`.
    pub fn build_signed_client_hello(domain: &str, secret: &[u8], current_time: i32) -> (Vec<u8>, [u8; 32]) {
        let hello = Self::new_default(domain);
        let mut buf = hello.write_to_vec();
        let mut hash = hmac_sha256(secret, &buf);
        let mut client_random_digest = hash;
        let xor_bytes = current_time.to_le_bytes();
        for i in 0..4 {
            client_random_digest[28 + i] ^= xor_bytes[i];
        }
        if buf.len() >= 43 {
            buf[11..43].copy_from_slice(&client_random_digest);
        }
        // Save client random for server-hello HMAC verification in `ConnectionSocket`.
        hash.copy_from_slice(&buf[11..43]);
        (buf, hash)
    }

    fn write_op(
        &self,
        op: &HelloOp,
        out: &mut [u8],
        offset: &mut usize,
        scope_stack: &mut Vec<usize>,
    ) {
        let mut rng = rand::thread_rng();
        match op {
            HelloOp::Bytes(b) => {
                out[*offset..*offset + b.len()].copy_from_slice(b);
                *offset += b.len();
            }
            HelloOp::Random(len) => {
                rng.fill_bytes(&mut out[*offset..*offset + *len]);
                *offset += *len;
            }
            HelloOp::K => {
                generate_public_key(&mut out[*offset..*offset + 32]);
                *offset += 32;
            }
            HelloOp::M => {
                generate_key_ml_kem_768(&mut out[*offset..*offset + 1184]);
                *offset += 1184;
            }
            HelloOp::Zero(len) => {
                out[*offset..*offset + *len].fill(0);
                *offset += *len;
            }
            HelloOp::Domain => {
                let bytes = self.domain.as_bytes();
                let len = bytes.len().min(253);
                out[*offset..*offset + len].copy_from_slice(&bytes[..len]);
                *offset += len;
            }
            HelloOp::Grease(seed) => {
                let b = self.grease[*seed % MAX_GREASE];
                out[*offset] = b;
                out[*offset + 1] = b;
                *offset += 2;
            }
            HelloOp::BeginScope => {
                scope_stack.push(*offset);
                *offset += 2;
            }
            HelloOp::EndScope => {
                let begin = scope_stack.pop().unwrap_or(0);
                let size = offset.saturating_sub(begin + 2);
                out[begin] = ((size >> 8) & 0xff) as u8;
                out[begin + 1] = (size & 0xff) as u8;
            }
            HelloOp::E => {
                let r = (rng.next_u32() % 4) as usize;
                let len = match r {
                    0 => 144,
                    1 => 176,
                    2 => 208,
                    _ => 240,
                };
                rng.fill_bytes(&mut out[*offset..*offset + len]);
                *offset += len;
            }
            HelloOp::P => {
                let current_len = *offset;
                if current_len <= 513 {
                    self.write_op(&HelloOp::Bytes(b"\x00\x15"), out, offset, scope_stack);
                    self.write_op(&HelloOp::BeginScope, out, offset, scope_stack);
                    self.write_op(&HelloOp::Zero(513 - current_len), out, offset, scope_stack);
                    self.write_op(&HelloOp::EndScope, out, offset, scope_stack);
                }
            }
            HelloOp::Permutation(parts) => {
                let mut indices: Vec<usize> = (0..parts.len()).collect();
                let size = indices.len();
                for i in 0..size.saturating_sub(1) {
                    let j = i + (rng.next_u32() as usize % (size - i));
                    indices.swap(i, j);
                }
                for idx in indices {
                    for sub_op in &parts[idx] {
                        self.write_op(sub_op, out, offset, scope_stack);
                    }
                }
            }
        }
    }
}
