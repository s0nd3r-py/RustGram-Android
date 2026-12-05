//! JNI replacement for `TMessagesProj/jni/jni.c` crypto and filesystem routines.
//!
//! Exports `aesIgeEncryption*`, `aesCbcEncryption*`, `aesCtrDecryption*`, `pbkdf2`,
//! `getDirSize`, `getLastUsageFileTime`, and `clearDir` directly from
//! `librustgram_core.so`, reusing AES-256 and SHA-512 primitives and safe
//! parallel directory traversal.

use aes::cipher::{BlockDecrypt, BlockEncrypt, KeyInit};
use aes::{Aes256, Block};
use rayon::prelude::*;
use sha2::{Digest, Sha512};
use std::fs;
use std::path::Path;
#[cfg(not(unix))]
use std::time::UNIX_EPOCH;

#[cfg(target_os = "android")]
use jni::objects::{JByteArray, JByteBuffer, JClass, JShortArray, JString};
#[cfg(target_os = "android")]
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring, JNI_FALSE};
#[cfg(target_os = "android")]
use jni::JNIEnv;

/// 32-byte key + 32-byte IGE IV (updated in place after operation).
pub(crate) fn aes_ige_in_place(
    data: &mut [u8],
    key: &[u8; 32],
    iv: &mut [u8; 32],
    encrypt: bool,
) -> bool {
    if data.len() % 16 != 0 {
        return false;
    }
    let cipher = Aes256::new_from_slice(key).expect("32-byte key");
    let mut x_prev = [0u8; 16];
    let mut y_prev = [0u8; 16];

    if encrypt {
        x_prev.copy_from_slice(&iv[16..32]);
        y_prev.copy_from_slice(&iv[0..16]);
        for chunk in data.chunks_exact_mut(16) {
            let mut plain = [0u8; 16];
            plain.copy_from_slice(chunk);

            let mut block_in = [0u8; 16];
            for i in 0..16 {
                block_in[i] = plain[i] ^ y_prev[i];
            }
            let mut block = Block::clone_from_slice(&block_in);
            cipher.encrypt_block(&mut block);

            let mut cipher_block = [0u8; 16];
            for i in 0..16 {
                cipher_block[i] = block[i] ^ x_prev[i];
            }
            chunk.copy_from_slice(&cipher_block);
            x_prev = plain;
            y_prev = cipher_block;
        }
        iv[0..16].copy_from_slice(&y_prev);
        iv[16..32].copy_from_slice(&x_prev);
    } else {
        x_prev.copy_from_slice(&iv[0..16]);
        y_prev.copy_from_slice(&iv[16..32]);
        for chunk in data.chunks_exact_mut(16) {
            let mut cipher_block = [0u8; 16];
            cipher_block.copy_from_slice(chunk);

            let mut block_in = [0u8; 16];
            for i in 0..16 {
                block_in[i] = cipher_block[i] ^ y_prev[i];
            }
            let mut block = Block::clone_from_slice(&block_in);
            cipher.decrypt_block(&mut block);

            let mut plain = [0u8; 16];
            for i in 0..16 {
                plain[i] = block[i] ^ x_prev[i];
            }
            chunk.copy_from_slice(&plain);
            x_prev = cipher_block;
            y_prev = plain;
        }
        iv[0..16].copy_from_slice(&x_prev);
        iv[16..32].copy_from_slice(&y_prev);
    }
    true
}

/// 32-byte key + 16-byte CBC IV (does not modify `iv` caller buffer).
pub(crate) fn aes_cbc_in_place(
    data: &mut [u8],
    key: &[u8; 32],
    iv: &[u8; 16],
    encrypt: bool,
    file_offset: i32,
) -> bool {
    if data.len() % 16 != 0 {
        return false;
    }
    let mut work_iv = *iv;
    if !encrypt && file_offset != 0 {
        let o = file_offset.saturating_add(15) / 16;
        work_iv[15] = (o & 0xff) as u8;
        work_iv[14] = ((o >> 8) & 0xff) as u8;
        work_iv[13] = ((o >> 16) & 0xff) as u8;
        work_iv[12] = ((o >> 24) & 0xff) as u8;
    }

    let cipher = Aes256::new_from_slice(key).expect("32-byte key");
    if encrypt {
        for chunk in data.chunks_exact_mut(16) {
            for i in 0..16 {
                chunk[i] ^= work_iv[i];
            }
            let mut block = Block::clone_from_slice(chunk);
            cipher.encrypt_block(&mut block);
            chunk.copy_from_slice(&block);
            work_iv.copy_from_slice(chunk);
        }
    } else {
        for chunk in data.chunks_exact_mut(16) {
            let mut c = [0u8; 16];
            c.copy_from_slice(chunk);
            let mut block = Block::clone_from_slice(&c);
            cipher.decrypt_block(&mut block);
            for i in 0..16 {
                chunk[i] = block[i] ^ work_iv[i];
            }
            work_iv = c;
        }
    }
    true
}

#[inline(always)]
fn increment_ctr_128(counter: &mut [u8; 16]) {
    for b in counter.iter_mut().rev() {
        let (next, overflow) = b.overflowing_add(1);
        *b = next;
        if !overflow {
            break;
        }
    }
}

/// Exact OpenSSL `AES_ctr128_encrypt` parity including arbitrary `fileOffset` pre-seeding.
pub(crate) fn aes_ctr_in_place(
    data: &mut [u8],
    key: &[u8; 32],
    iv: &[u8; 16],
    file_offset: i32,
) {
    let cipher = Aes256::new_from_slice(key).expect("32-byte key");
    let mut work_iv = *iv;
    let mut count_block = Block::default();
    let mut num: usize = 0;

    if file_offset > 0 {
        num = (file_offset as usize) % 16;
        let o1 = file_offset / 16;
        work_iv[15] = (o1 & 0xff) as u8;
        work_iv[14] = ((o1 >> 8) & 0xff) as u8;
        work_iv[13] = ((o1 >> 16) & 0xff) as u8;
        work_iv[12] = ((o1 >> 24) & 0xff) as u8;
        count_block.copy_from_slice(&work_iv);
        cipher.encrypt_block(&mut count_block);

        let o2 = (file_offset + 15) / 16;
        work_iv[15] = (o2 & 0xff) as u8;
        work_iv[14] = ((o2 >> 8) & 0xff) as u8;
        work_iv[13] = ((o2 >> 16) & 0xff) as u8;
        work_iv[12] = ((o2 >> 24) & 0xff) as u8;
    }

    for byte in data.iter_mut() {
        if num == 0 {
            count_block.copy_from_slice(&work_iv);
            cipher.encrypt_block(&mut count_block);
            increment_ctr_128(&mut work_iv);
        }
        *byte ^= count_block[num];
        num = (num + 1) & 15;
    }
}

#[inline(always)]
fn hmac_sha512(key: &[u8], data1: &[u8], data2: &[u8]) -> [u8; 64] {
    let mut k_block = [0u8; 128];
    if key.len() > 128 {
        let digest = Sha512::digest(key);
        k_block[..64].copy_from_slice(&digest);
    } else {
        k_block[..key.len()].copy_from_slice(key);
    }

    let mut i_pad = [0x36u8; 128];
    let mut o_pad = [0x5Cu8; 128];
    for i in 0..128 {
        i_pad[i] ^= k_block[i];
        o_pad[i] ^= k_block[i];
    }

    let mut inner = Sha512::new();
    inner.update(i_pad);
    inner.update(data1);
    inner.update(data2);
    let inner_hash = inner.finalize();

    let mut outer = Sha512::new();
    outer.update(o_pad);
    outer.update(inner_hash);
    outer.finalize().into()
}

/// Arbitrary-length PBKDF2-HMAC-SHA512 matching OpenSSL `PKCS5_PBKDF2_HMAC(..., EVP_sha512(), ...)`.
pub(crate) fn pbkdf2_hmac_sha512_fill(
    password: &[u8],
    salt: &[u8],
    iterations: u32,
    dst: &mut [u8],
) -> bool {
    if iterations == 0 {
        return false;
    }
    let mut offset = 0usize;
    let mut block_index = 1u32;
    while offset < dst.len() {
        let mut u = hmac_sha512(password, salt, &block_index.to_be_bytes());
        let mut t = u;
        for _ in 1..iterations {
            u = hmac_sha512(password, &u, &[]);
            for i in 0..64 {
                t[i] ^= u[i];
            }
        }
        let take = (dst.len() - offset).min(64);
        dst[offset..offset + take].copy_from_slice(&t[..take]);
        offset += take;
        block_index += 1;
    }
    true
}

const LISTDIR_DOCTYPE_OTHER_THAN_MUSIC: i32 = 1;
const LISTDIR_DOCTYPE_MUSIC: i32 = 2;
const LISTDIR_DOCTYPE2_EMOJI: i32 = 3;
const LISTDIR_DOCTYPE2_TEMP: i32 = 4;
const LISTDIR_DOCTYPE2_OTHER: i32 = 5;

#[inline]
fn ends_with_ascii_ignore_case(name: &[u8], suffix: &[u8]) -> bool {
    name.len() >= suffix.len() && name[name.len() - suffix.len()..].eq_ignore_ascii_case(suffix)
}

#[inline]
fn should_skip_for_doctype(name: &str, doc_type: i32) -> bool {
    let bytes = name.as_bytes();
    if doc_type > 0 && bytes.len() > 4 {
        let is_music = ends_with_ascii_ignore_case(bytes, b".mp3")
            || ends_with_ascii_ignore_case(bytes, b".m4a");
        let is_emoji = ends_with_ascii_ignore_case(bytes, b".tgs")
            || (bytes.len() > 5 && ends_with_ascii_ignore_case(bytes, b".webm"));
        let is_temp = ends_with_ascii_ignore_case(bytes, b".tmp")
            || (bytes.len() > 5 && ends_with_ascii_ignore_case(bytes, b".temp"))
            || (bytes.len() > 8 && ends_with_ascii_ignore_case(bytes, b".preload"));
        return (is_music && doc_type == LISTDIR_DOCTYPE_OTHER_THAN_MUSIC)
            || (!is_music && doc_type == LISTDIR_DOCTYPE_MUSIC)
            || (is_emoji && doc_type == LISTDIR_DOCTYPE2_OTHER)
            || (!is_emoji && doc_type == LISTDIR_DOCTYPE2_EMOJI)
            || (is_temp && doc_type == LISTDIR_DOCTYPE2_OTHER)
            || (!is_temp && doc_type == LISTDIR_DOCTYPE2_TEMP);
    }
    false
}

#[inline]
fn metadata_times_secs(meta: &fs::Metadata) -> (i64, i64) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        return (meta.atime(), meta.mtime());
    }
    #[cfg(not(unix))]
    {
        let atime = meta
            .accessed()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        let mtime = meta
            .modified()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        (atime, mtime)
    }
}

/// Safe, parallel recursive directory size / cleanup matching `jni.c`'s `listdir`.
pub(crate) fn listdir_impl(
    dir: &Path,
    delete_old: bool,
    doc_type: i32,
    cutoff_time: i64,
    subdirs: bool,
) -> i64 {
    let Ok(read_dir) = fs::read_dir(dir) else {
        return 0;
    };
    let entries: Vec<_> = read_dir.flatten().collect();

    let process_entry = |entry: &fs::DirEntry| -> i64 {
        let name_os = entry.file_name();
        let name = name_os.to_string_lossy();
        if name.starts_with('.') {
            return 0;
        }
        if should_skip_for_doctype(&name, doc_type) {
            return 0;
        }
        let path = entry.path();
        let is_dir = entry
            .file_type()
            .map(|ft| ft.is_dir())
            .unwrap_or_else(|_| path.is_dir());

        if is_dir {
            if subdirs {
                return listdir_impl(&path, delete_old, doc_type, cutoff_time, subdirs);
            }
            return 0;
        }

        let Ok(meta) = fs::symlink_metadata(&path).or_else(|_| entry.metadata()) else {
            return 0;
        };
        if !delete_old {
            meta.len() as i64
        } else {
            let (atime, mtime) = metadata_times_secs(&meta);
            let ts = if atime != 0 { atime } else { mtime };
            if ts < cutoff_time {
                let _ = fs::remove_file(&path);
            }
            0
        }
    };

    if !delete_old && subdirs && entries.len() > 8 {
        if let Ok(pool) = crate::runtime::rayon_pool() {
            return pool.install(|| entries.par_iter().map(process_entry).sum());
        }
    }

    entries.iter().map(process_entry).sum()
}

pub(crate) fn get_last_usage_file_time_impl(path: &Path) -> i64 {
    let Ok(meta) = fs::metadata(path) else {
        return 0;
    };
    let (atime, mtime) = metadata_times_secs(&meta);
    if atime > 316_000_000 {
        atime
    } else {
        mtime
    }
}

/// Safe replacement for `utilities.cpp` `readlink` / `readlinkFd` (also fixes C++ `path += fd` bug).
pub(crate) fn readlink_impl(path: &Path) -> Option<String> {
    fs::read_link(path)
        .ok()
        .map(|p| p.to_string_lossy().into_owned())
}

#[cfg(target_os = "android")]
pub(crate) fn readlink_fd_impl(fd: i32) -> Option<String> {
    if fd < 0 {
        return None;
    }
    let path = format!("/proc/self/fd/{fd}");
    readlink_impl(Path::new(&path))
}

#[inline(always)]
fn set_waveform_bits(bytes: &mut [u8], bit_offset: usize, value: u8) {
    let byte_idx = bit_offset / 8;
    let shift = bit_offset % 8;
    let bits = (value as u16) << shift;
    bytes[byte_idx] |= bits as u8;
    if byte_idx + 1 < bytes.len() {
        bytes[byte_idx + 1] |= (bits >> 8) as u8;
    }
}

/// Pure-Rust replacement for `MediaController.getWaveform2` (5-bit packed 100-bar waveform).
pub(crate) fn get_waveform2_impl(pcm: &[i16]) -> Vec<u8> {
    const RESULT_SAMPLES: usize = 100;
    let mut samples = [0u16; RESULT_SAMPLES];
    let length = pcm.len();
    let sample_rate = (length / RESULT_SAMPLES).max(1);
    let mut peak_sample = 0u16;
    let mut out_idx = 0usize;

    for (sample_index, &raw) in pcm.iter().enumerate() {
        let sample = raw.unsigned_abs();
        if sample > peak_sample {
            peak_sample = sample;
        }
        if sample_index % sample_rate == 0 {
            if out_idx < RESULT_SAMPLES {
                samples[out_idx] = peak_sample;
                out_idx += 1;
            }
            peak_sample = 0;
        }
    }

    let sum_samples: u64 = samples.iter().map(|&s| s as u64).sum();
    let mut peak = ((sum_samples as f32) * 1.8 / RESULT_SAMPLES as f32) as u16;
    if peak < 2500 {
        peak = 2500;
    }

    for s in samples.iter_mut() {
        if *s > peak {
            *s = peak;
        }
    }

    let bitstream_len = RESULT_SAMPLES * 5 / 8 + 1;
    let mut bytes = vec![0u8; bitstream_len];
    for (i, &s) in samples.iter().enumerate() {
        let value = (((s as u32) * 31) / (peak as u32)).min(31) as u8;
        set_waveform_bits(&mut bytes, i * 5, value & 31);
    }
    bytes
}

// ---------------------------------------------------------------------------
// JNI Exports replacing `TMessagesProj/jni/jni.c`
// ---------------------------------------------------------------------------

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_aesIgeEncryption<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    buffer: JByteBuffer<'local>,
    key: JByteArray<'local>,
    iv: JByteArray<'local>,
    encrypt: jboolean,
    offset: jint,
    length: jint,
) {
    if buffer.is_null() || key.is_null() || iv.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
        return;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
        return;
    };
    let start = offset as usize;
    let len = length as usize;
    if ptr.is_null() || start.saturating_add(len) > cap {
        return;
    }

    let mut key_buf = [0i8; 32];
    let mut iv_buf = [0i8; 32];
    if env.get_byte_array_region(&key, 0, &mut key_buf).is_err()
        || env.get_byte_array_region(&iv, 0, &mut iv_buf).is_err()
    {
        return;
    }
    let key_u8: [u8; 32] = std::array::from_fn(|i| key_buf[i] as u8);
    let mut iv_u8: [u8; 32] = std::array::from_fn(|i| iv_buf[i] as u8);

    let data = unsafe { std::slice::from_raw_parts_mut(ptr.add(start), len) };
    if aes_ige_in_place(data, &key_u8, &mut iv_u8, encrypt != JNI_FALSE) {
        let iv_out: [i8; 32] = std::array::from_fn(|i| iv_u8[i] as i8);
        let _ = env.set_byte_array_region(&iv, 0, &iv_out);
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_aesIgeEncryptionByteArray<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    buffer: JByteArray<'local>,
    key: JByteArray<'local>,
    iv: JByteArray<'local>,
    encrypt: jboolean,
    offset: jint,
    length: jint,
) {
    if buffer.is_null() || key.is_null() || iv.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(mut buf_vec) = env.convert_byte_array(&buffer) else {
        return;
    };
    let start = offset as usize;
    let len = length as usize;
    if start.saturating_add(len) > buf_vec.len() {
        return;
    }

    let mut key_buf = [0i8; 32];
    let mut iv_buf = [0i8; 32];
    if env.get_byte_array_region(&key, 0, &mut key_buf).is_err()
        || env.get_byte_array_region(&iv, 0, &mut iv_buf).is_err()
    {
        return;
    }
    let key_u8: [u8; 32] = std::array::from_fn(|i| key_buf[i] as u8);
    let mut iv_u8: [u8; 32] = std::array::from_fn(|i| iv_buf[i] as u8);

    if aes_ige_in_place(&mut buf_vec[start..start + len], &key_u8, &mut iv_u8, encrypt != JNI_FALSE) {
        let iv_out: [i8; 32] = std::array::from_fn(|i| iv_u8[i] as i8);
        let _ = env.set_byte_array_region(&iv, 0, &iv_out);
        let out_i8: Vec<i8> = buf_vec[start..start + len].iter().map(|&b| b as i8).collect();
        let _ = env.set_byte_array_region(&buffer, start as jint, &out_i8);
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_pbkdf2<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    password: JByteArray<'local>,
    salt: JByteArray<'local>,
    dst: JByteArray<'local>,
    iterations: jint,
) -> jint {
    if password.is_null() || salt.is_null() || dst.is_null() || iterations <= 0 {
        return 0;
    }
    let Ok(pw) = env.convert_byte_array(&password) else {
        return 0;
    };
    let Ok(salt_bytes) = env.convert_byte_array(&salt) else {
        return 0;
    };
    let Ok(dst_len) = env.get_array_length(&dst) else {
        return 0;
    };
    if dst_len < 0 {
        return 0;
    }
    let mut out = vec![0u8; dst_len as usize];
    if !pbkdf2_hmac_sha512_fill(&pw, &salt_bytes, iterations as u32, &mut out) {
        return 0;
    }
    let out_i8: Vec<i8> = out.into_iter().map(|b| b as i8).collect();
    if env.set_byte_array_region(&dst, 0, &out_i8).is_err() {
        return 0;
    }
    1
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_aesCtrDecryption<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    buffer: JByteBuffer<'local>,
    key: JByteArray<'local>,
    iv: JByteArray<'local>,
    offset: jint,
    length: jint,
) {
    if buffer.is_null() || key.is_null() || iv.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
        return;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
        return;
    };
    let start = offset as usize;
    let len = length as usize;
    if ptr.is_null() || start.saturating_add(len) > cap {
        return;
    }

    let mut key_buf = [0i8; 32];
    let mut iv_buf = [0i8; 16];
    if env.get_byte_array_region(&key, 0, &mut key_buf).is_err()
        || env.get_byte_array_region(&iv, 0, &mut iv_buf).is_err()
    {
        return;
    }
    let key_u8: [u8; 32] = std::array::from_fn(|i| key_buf[i] as u8);
    let iv_u8: [u8; 16] = std::array::from_fn(|i| iv_buf[i] as u8);

    let data = unsafe { std::slice::from_raw_parts_mut(ptr.add(start), len) };
    aes_ctr_in_place(data, &key_u8, &iv_u8, 0);
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_aesCtrDecryptionByteArray<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    buffer: JByteArray<'local>,
    key: JByteArray<'local>,
    iv: JByteArray<'local>,
    offset: jint,
    length: jlong,
    file_offset: jint,
) {
    if buffer.is_null() || key.is_null() || iv.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(mut buf_vec) = env.convert_byte_array(&buffer) else {
        return;
    };
    let start = offset as usize;
    let len = length as usize;
    if start.saturating_add(len) > buf_vec.len() {
        return;
    }

    let mut key_buf = [0i8; 32];
    let mut iv_buf = [0i8; 16];
    if env.get_byte_array_region(&key, 0, &mut key_buf).is_err()
        || env.get_byte_array_region(&iv, 0, &mut iv_buf).is_err()
    {
        return;
    }
    let key_u8: [u8; 32] = std::array::from_fn(|i| key_buf[i] as u8);
    let iv_u8: [u8; 16] = std::array::from_fn(|i| iv_buf[i] as u8);

    aes_ctr_in_place(&mut buf_vec[start..start + len], &key_u8, &iv_u8, file_offset);
    let out_i8: Vec<i8> = buf_vec[start..start + len].iter().map(|&b| b as i8).collect();
    let _ = env.set_byte_array_region(&buffer, start as jint, &out_i8);
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_aesCbcEncryptionByteArray<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    buffer: JByteArray<'local>,
    key: JByteArray<'local>,
    iv: JByteArray<'local>,
    offset: jint,
    length: jint,
    file_offset: jint,
    encrypt: jint,
) {
    if buffer.is_null() || key.is_null() || iv.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(mut buf_vec) = env.convert_byte_array(&buffer) else {
        return;
    };
    let start = offset as usize;
    let len = length as usize;
    if start.saturating_add(len) > buf_vec.len() {
        return;
    }

    let mut key_buf = [0i8; 32];
    let mut iv_buf = [0i8; 16];
    if env.get_byte_array_region(&key, 0, &mut key_buf).is_err()
        || env.get_byte_array_region(&iv, 0, &mut iv_buf).is_err()
    {
        return;
    }
    let key_u8: [u8; 32] = std::array::from_fn(|i| key_buf[i] as u8);
    let iv_u8: [u8; 16] = std::array::from_fn(|i| iv_buf[i] as u8);

    if aes_cbc_in_place(
        &mut buf_vec[start..start + len],
        &key_u8,
        &iv_u8,
        encrypt != 0,
        file_offset,
    ) {
        let out_i8: Vec<i8> = buf_vec[start..start + len].iter().map(|&b| b as i8).collect();
        let _ = env.set_byte_array_region(&buffer, start as jint, &out_i8);
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_aesCbcEncryption<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    buffer: JByteBuffer<'local>,
    key: JByteArray<'local>,
    iv: JByteArray<'local>,
    offset: jint,
    length: jint,
    encrypt: jint,
) {
    if buffer.is_null() || key.is_null() || iv.is_null() || offset < 0 || length <= 0 {
        return;
    }
    let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
        return;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
        return;
    };
    let start = offset as usize;
    let len = length as usize;
    if ptr.is_null() || start.saturating_add(len) > cap {
        return;
    }

    let mut key_buf = [0i8; 32];
    let mut iv_buf = [0i8; 16];
    if env.get_byte_array_region(&key, 0, &mut key_buf).is_err()
        || env.get_byte_array_region(&iv, 0, &mut iv_buf).is_err()
    {
        return;
    }
    let key_u8: [u8; 32] = std::array::from_fn(|i| key_buf[i] as u8);
    let iv_u8: [u8; 16] = std::array::from_fn(|i| iv_buf[i] as u8);

    let data = unsafe { std::slice::from_raw_parts_mut(ptr.add(start), len) };
    let _ = aes_cbc_in_place(data, &key_u8, &iv_u8, encrypt != 0, 0);
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_getDirSize<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    doc_type: jint,
    subdirs: jboolean,
) -> jlong {
    let Ok(path_str) = env.get_string(&path) else {
        return 0;
    };
    listdir_impl(
        Path::new(path_str.to_str().unwrap_or("")),
        false,
        doc_type,
        0,
        subdirs != JNI_FALSE,
    )
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_getLastUsageFileTime<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jlong {
    let Ok(path_str) = env.get_string(&path) else {
        return 0;
    };
    get_last_usage_file_time_impl(Path::new(path_str.to_str().unwrap_or("")))
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_clearDir<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    doc_type: jint,
    time: jlong,
    subdirs: jboolean,
) {
    let Ok(path_str) = env.get_string(&path) else {
        return;
    };
    let _ = listdir_impl(
        Path::new(path_str.to_str().unwrap_or("")),
        true,
        doc_type,
        time,
        subdirs != JNI_FALSE,
    );
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_readlink<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jstring {
    let Ok(path_str) = env.get_string(&path) else {
        return std::ptr::null_mut();
    };
    let Some(target) = readlink_impl(Path::new(path_str.to_str().unwrap_or(""))) else {
        return std::ptr::null_mut();
    };
    env.new_string(target)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_readlinkFd(
    env: JNIEnv,
    _class: JClass,
    fd: jint,
) -> jstring {
    let Some(target) = readlink_fd_impl(fd) else {
        return std::ptr::null_mut();
    };
    env.new_string(target)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_MediaController_getWaveform2<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    array: JShortArray<'local>,
    length: jint,
) -> jbyteArray {
    if array.is_null() || length <= 0 {
        return std::ptr::null_mut();
    }
    let Ok(arr_len) = env.get_array_length(&array) else {
        return std::ptr::null_mut();
    };
    let count = (length.min(arr_len)) as usize;
    let mut pcm = vec![0i16; count];
    if env.get_short_array_region(&array, 0, &mut pcm).is_err() {
        return std::ptr::null_mut();
    }
    let packed = get_waveform2_impl(&pcm);
    let Ok(out) = env.new_byte_array(packed.len() as i32) else {
        return std::ptr::null_mut();
    };
    let out_i8: Vec<i8> = packed.into_iter().map(|b| b as i8).collect();
    if env.set_byte_array_region(&out, 0, &out_i8).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn aes_ige_cbc_ctr_roundtrip_and_file_offset_work() {
        let key = [0x42u8; 32];
        let iv_init = [0x13u8; 32];
        let mut iv_enc = iv_init;
        let mut iv_dec = iv_init;
        let original = vec![0x7Au8; 64];
        let mut buf = original.clone();
        assert!(aes_ige_in_place(&mut buf, &key, &mut iv_enc, true));
        assert_ne!(buf, original);
        assert!(aes_ige_in_place(&mut buf, &key, &mut iv_dec, false));
        assert_eq!(buf, original);
        assert_eq!(iv_enc, iv_dec);

        let cbc_iv = [0x24u8; 16];
        let mut cbc_buf = original.clone();
        assert!(aes_cbc_in_place(&mut cbc_buf, &key, &cbc_iv, true, 0));
        assert!(aes_cbc_in_place(&mut cbc_buf, &key, &cbc_iv, false, 0));
        assert_eq!(cbc_buf, original);

        let mut ctr_iv = [0x24u8; 16];
        ctr_iv[12..16].fill(0);
        let mut ctr_full = vec![0x55u8; 48];
        aes_ctr_in_place(&mut ctr_full, &key, &ctr_iv, 0);
        let mut ctr_tail = vec![0x55u8; 32];
        aes_ctr_in_place(&mut ctr_tail, &key, &ctr_iv, 16);
        assert_eq!(&ctr_full[16..], &ctr_tail[..]);

        let mut ctr_unaligned = vec![0x55u8; 31];
        aes_ctr_in_place(&mut ctr_unaligned, &key, &ctr_iv, 17);
        assert_eq!(&ctr_full[17..], &ctr_unaligned[..]);
    }

    #[test]
    fn pbkdf2_and_dir_ops_work() {
        let mut out1 = [0u8; 64];
        let mut out2 = [0u8; 32];
        assert!(pbkdf2_hmac_sha512_fill(b"password", b"salt", 2, &mut out1));
        assert!(pbkdf2_hmac_sha512_fill(b"password", b"salt", 2, &mut out2));
        assert_eq!(&out1[..32], &out2[..]);

        let tmp = std::env::temp_dir().join("rustgram_jni_utils_test");
        let _ = fs::remove_dir_all(&tmp);
        fs::create_dir_all(&tmp).unwrap();
        fs::write(tmp.join("track.mp3"), vec![1u8; 100]).unwrap();
        fs::write(tmp.join("photo.jpg"), vec![2u8; 250]).unwrap();

        assert_eq!(listdir_impl(&tmp, false, 0, 0, true), 350);
        assert_eq!(listdir_impl(&tmp, false, LISTDIR_DOCTYPE_MUSIC, 0, true), 100);
        assert_eq!(listdir_impl(&tmp, false, LISTDIR_DOCTYPE_OTHER_THAN_MUSIC, 0, true), 250);
        assert!(get_last_usage_file_time_impl(&tmp.join("photo.jpg")) >= 0);

        let future_ts = 4_000_000_000i64;
        listdir_impl(&tmp, true, LISTDIR_DOCTYPE_MUSIC, future_ts, false);
        assert!(!tmp.join("track.mp3").exists());
        assert!(tmp.join("photo.jpg").exists());
        let _ = fs::remove_dir_all(&tmp);

        let pcm = vec![4000i16; 400];
        let wf = get_waveform2_impl(&pcm);
        assert_eq!(wf.len(), 63);
        assert!(wf.iter().any(|&b| b != 0));
        assert!(readlink_impl(Path::new("nonexistent_rustgram_symlink")).is_none());
    }
}
