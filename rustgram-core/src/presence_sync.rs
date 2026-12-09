//! Rust-side Cloudflare Worker client, connection-pooled HTTP with transient retries,
//! bounded Moka TTL caches, payload deduplicator, and normalized WebSocket coordinator.

use moka::sync::Cache;
use std::io::Read;
use std::sync::atomic::{AtomicI64, AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const DEFAULT_WORKER_URL: &str = "https://rustgram-sync.sonderdaniil824-878.workers.dev";
const GRAB_THROTTLE_MS: u64 = 33; // ~30 Hz low-latency cap
const PRESENCE_RESEND_SEC: u64 = 45; // Coalesce identical presence payloads for 45s
const MAX_JSON_BODY_BYTES: usize = 512 * 1024;
const MAX_BANNER_IMAGE_BYTES: usize = 3 * 1024 * 1024;
static BINARY_SEQ: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(1);

pub const PET_OP_GRAB: u8 = 1;
pub const PET_OP_THROW: u8 = 2;
pub const PET_OP_TAP_PEER: u8 = 3;
pub const PET_OP_RELEASE: u8 = 4;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct DecodedPetFrame {
    pub op: u8,
    pub target_primary: bool,
    pub nx: f32,
    pub ny: f32,
    pub nvx: f32,
    pub nvy: f32,
    pub seq: u32,
}

#[derive(Clone, Debug)]
struct SentPresenceRecord {
    hash: String,
    sent_at_sec: u64,
}

static PROFILE_CACHE: OnceLock<Cache<i64, String>> = OnceLock::new();
static SENT_PRESENCE: OnceLock<Cache<i64, SentPresenceRecord>> = OnceLock::new();
static SENT_BANNER_HASH: OnceLock<Cache<i64, String>> = OnceLock::new();
static LAST_GRAB_SEND_MS: AtomicU64 = AtomicU64::new(0);
static TOKEN_BY_USER: OnceLock<Cache<i64, String>> = OnceLock::new();
static HTTP_AGENT: OnceLock<ureq::Agent> = OnceLock::new();
static PING_CACHE_MS: AtomicI64 = AtomicI64::new(-1);

fn profile_cache() -> &'static Cache<i64, String> {
    PROFILE_CACHE.get_or_init(|| {
        Cache::builder()
            .max_capacity(1024)
            .time_to_live(Duration::from_secs(45))
            .build()
    })
}

fn sent_presence() -> &'static Cache<i64, SentPresenceRecord> {
    SENT_PRESENCE.get_or_init(|| {
        Cache::builder()
            .max_capacity(64)
            .time_to_live(Duration::from_secs(120))
            .build()
    })
}

fn sent_banner_hash() -> &'static Cache<i64, String> {
    SENT_BANNER_HASH.get_or_init(|| {
        Cache::builder()
            .max_capacity(64)
            .time_to_live(Duration::from_secs(300))
            .build()
    })
}

fn token_map() -> &'static Cache<i64, String> {
    TOKEN_BY_USER.get_or_init(|| {
        Cache::builder()
            .max_capacity(32)
            .time_to_live(Duration::from_secs(12 * 3600))
            .build()
    })
}

pub(crate) fn http_agent() -> &'static ureq::Agent {
    HTTP_AGENT.get_or_init(|| {
        ureq::AgentBuilder::new()
            .user_agent("RustGram-Android/13.2.2")
            .timeout_connect(Duration::from_secs(6))
            .timeout_read(Duration::from_secs(25))
            .timeout_write(Duration::from_secs(25))
            .build()
    })
}

fn is_retryable_ureq(err: &ureq::Error) -> bool {
    match err {
        ureq::Error::Transport(_) => true,
        ureq::Error::Status(code, _) => *code == 429 || *code >= 500,
    }
}

fn call_with_retry<F>(mut op: F) -> Result<ureq::Response, ureq::Error>
where
    F: FnMut() -> Result<ureq::Response, ureq::Error>,
{
    match op() {
        Ok(r) => Ok(r),
        Err(e) if is_retryable_ureq(&e) => {
            std::thread::sleep(Duration::from_millis(120));
            op()
        }
        Err(e) => Err(e),
    }
}

fn read_bytes_capped(resp: ureq::Response, max_bytes: usize) -> Option<Vec<u8>> {
    let mut reader = resp.into_reader().take((max_bytes + 1) as u64);
    let mut buf = Vec::with_capacity(max_bytes.min(32 * 1024));
    if reader.read_to_end(&mut buf).is_err() || buf.len() > max_bytes {
        return None;
    }
    Some(buf)
}

fn read_string_capped(resp: ureq::Response, max_bytes: usize) -> Option<String> {
    let bytes = read_bytes_capped(resp, max_bytes)?;
    String::from_utf8(bytes).ok()
}

fn now_epoch_sec() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn now_epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

pub fn normalize_worker_base(raw: &str) -> String {
    let trimmed = raw.trim().trim_end_matches('/');
    if trimmed.starts_with("https://") || trimmed.starts_with("http://") {
        trimmed.to_string()
    } else if trimmed.is_empty() {
        DEFAULT_WORKER_URL.to_string()
    } else {
        format!("https://{trimmed}")
    }
}

pub fn build_pet_room_ws_url(base_url: &str, uid_a: i64, uid_b: i64, token: &str) -> String {
    let base = normalize_worker_base(base_url);
    let ws_base = if let Some(rest) = base.strip_prefix("https://") {
        format!("wss://{rest}")
    } else if let Some(rest) = base.strip_prefix("http://") {
        format!("ws://{rest}")
    } else {
        format!("wss://{base}")
    };
    let lo = uid_a.min(uid_b);
    let hi = uid_a.max(uid_b);
    format!("{ws_base}/v1/pet-room/{lo}_{hi}?token={token}")
}

pub fn fnv1a_hex(input: &str) -> String {
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    for b in input.as_bytes() {
        hash ^= *b as u64;
        hash = hash.wrapping_mul(0x0100_0000_01b3);
    }
    format!("{hash:016x}")
}

pub fn extract_json_string_field(json: &str, key: &str) -> Option<String> {
    let pattern = format!("\"{key}\"");
    let pos = json.find(&pattern)?;
    let rest = &json[pos + pattern.len()..];
    let colon = rest.find(':')?;
    let after_colon = rest[colon + 1..].trim_start();
    if !after_colon.starts_with('"') {
        return None;
    }
    let bytes = after_colon.as_bytes();
    let mut i = 1usize;
    let mut out = String::new();
    while i < bytes.len() {
        let ch = bytes[i];
        if ch == b'\\' && i + 1 < bytes.len() {
            let esc = bytes[i + 1];
            match esc {
                b'"' => out.push('"'),
                b'\\' => out.push('\\'),
                b'/' => out.push('/'),
                b'n' => out.push('\n'),
                b'r' => out.push('\r'),
                b't' => out.push('\t'),
                b'u' if i + 6 <= bytes.len() => {
                    if let Ok(hex) = std::str::from_utf8(&bytes[i + 2..i + 6]) {
                        if let Ok(code) = u32::from_str_radix(hex, 16) {
                            if let Some(c) = char::from_u32(code) {
                                out.push(c);
                            }
                        }
                    }
                    i += 6;
                    continue;
                }
                _ => out.push(esc as char),
            }
            i += 2;
            continue;
        }
        if ch == b'"' {
            return Some(out);
        }
        let s = &after_colon[i..];
        let mut chars = s.chars();
        if let Some(c) = chars.next() {
            out.push(c);
            i += c.len_utf8();
        } else {
            break;
        }
    }
    None
}

pub fn extract_json_number_field(json: &str, key: &str) -> Option<f64> {
    let pattern = format!("\"{key}\"");
    let pos = json.find(&pattern)?;
    let rest = &json[pos + pattern.len()..];
    let colon = rest.find(':')?;
    let after_colon = rest[colon + 1..].trim_start();
    let end = after_colon
        .find(|c: char| !matches!(c, '0'..='9' | '-' | '+' | '.' | 'e' | 'E'))
        .unwrap_or(after_colon.len());
    after_colon[..end].parse::<f64>().ok()
}

pub fn register_session_token(base_url: &str, user_id: i64, cached_token: &str) -> Option<String> {
    if user_id <= 0 {
        return None;
    }
    if !cached_token.is_empty() {
        token_map().insert(user_id, cached_token.to_string());
        return Some(cached_token.to_string());
    }
    if let Some(existing) = token_map().get(&user_id) {
        if !existing.is_empty() {
            return Some(existing);
        }
    }
    let url = format!("{}/v1/auth/register", normalize_worker_base(base_url));
    let body = format!("{{\"user_id\":{user_id}}}");
    let resp = match call_with_retry(|| {
        http_agent()
            .post(&url)
            .set("Content-Type", "application/json")
            .send_string(&body)
    }) {
        Ok(r) => r,
        Err(e) => {
            log::warn!("rustgram_sync auth/register failed: {e}");
            return None;
        }
    };
    let txt = read_string_capped(resp, MAX_JSON_BODY_BYTES)?;
    let tok = extract_json_string_field(&txt, "session_token")?;
    token_map().insert(user_id, tok.clone());
    Some(tok)
}

pub fn check_worker_health(base_url: &str) -> i64 {
    let start = now_epoch_ms();
    let url = format!("{}/v1/health", normalize_worker_base(base_url));
    let ok = match call_with_retry(|| http_agent().get(&url).call()) {
        Ok(r) => r.status() == 200,
        Err(e) => {
            log::warn!("rustgram_sync health check failed: {e}");
            false
        }
    };
    if ok {
        let rtt = (now_epoch_ms().saturating_sub(start)).max(1) as i64;
        PING_CACHE_MS.store(rtt, Ordering::Relaxed);
        rtt
    } else {
        -1
    }
}

fn detect_banner_content_type(image_bytes: &[u8]) -> &'static str {
    if image_bytes.starts_with(b"GIF87a") || image_bytes.starts_with(b"GIF89a") {
        "image/gif"
    } else if image_bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        "image/png"
    } else if image_bytes.len() >= 12 && &image_bytes[0..4] == b"RIFF" && &image_bytes[8..12] == b"WEBP" {
        "image/webp"
    } else if image_bytes.len() >= 12 && &image_bytes[4..8] == b"ftyp" {
        "video/mp4"
    } else if image_bytes.starts_with(&[0x1A, 0x45, 0xDF, 0xA3]) {
        "video/webm"
    } else {
        "image/jpeg"
    }
}

pub fn sync_banner_if_changed(base_url: &str, user_id: i64, token: &str, banner_json: &str) -> bool {
    if user_id <= 0 || token.is_empty() {
        return false;
    }
    let hash = fnv1a_hex(banner_json);
    if let Some(prev) = sent_banner_hash().get(&user_id) {
        if prev == hash {
            return true;
        }
    }
    let url = format!("{}/v1/banner/update", normalize_worker_base(base_url));
    let post_with_tok = |tok: &str| {
        call_with_retry(|| {
            http_agent()
                .post(&url)
                .set("Authorization", &format!("Bearer {tok}"))
                .set("Content-Type", "application/json")
                .send_string(banner_json)
        })
    };
    let ok = match post_with_tok(token) {
        Ok(r) => r.status() >= 200 && r.status() < 300,
        Err(ureq::Error::Status(401, _)) => {
            token_map().invalidate(&user_id);
            if let Some(fresh) = register_session_token(base_url, user_id, "") {
                matches!(post_with_tok(&fresh), Ok(r) if r.status() >= 200 && r.status() < 300)
            } else {
                false
            }
        }
        Err(e) => {
            log::warn!("rustgram_sync banner/update failed: {e}");
            false
        }
    };
    if ok {
        sent_banner_hash().insert(user_id, hash);
        profile_cache().invalidate(&user_id);
    }
    ok
}

pub fn upload_banner_image(
    base_url: &str,
    user_id: i64,
    token: &str,
    grad1: &str,
    grad2: &str,
    image_bytes: &[u8],
) -> Option<String> {
    if user_id <= 0 || token.is_empty() || image_bytes.is_empty() || image_bytes.len() > MAX_BANNER_IMAGE_BYTES {
        log::warn!(
            "rustgram_sync banner/image invalid args uid={} tok_empty={} bytes={}",
            user_id,
            token.is_empty(),
            image_bytes.len()
        );
        return None;
    }
    let content_type = detect_banner_content_type(image_bytes);
    let url = format!("{}/v1/banner/image", normalize_worker_base(base_url));
    let post_with_tok = |tok: &str| {
        call_with_retry(|| {
            http_agent()
                .post(&url)
                .set("Authorization", &format!("Bearer {tok}"))
                .set("Content-Type", content_type)
                .set("X-Gradient-1", grad1)
                .set("X-Gradient-2", grad2)
                .send_bytes(image_bytes)
        })
    };
    let resp = match post_with_tok(token) {
        Ok(r) => r,
        Err(ureq::Error::Status(401, _)) => {
            log::warn!("rustgram_sync banner/image HTTP 401 -> refreshing session token");
            token_map().invalidate(&user_id);
            let fresh = register_session_token(base_url, user_id, "")?;
            match post_with_tok(&fresh) {
                Ok(r) => r,
                Err(e) => {
                    log::warn!("rustgram_sync banner/image retry upload failed: {e}");
                    return None;
                }
            }
        }
        Err(e) => {
            log::warn!("rustgram_sync banner/image upload failed: {e}");
            return None;
        }
    };
    let txt = read_string_capped(resp, MAX_JSON_BODY_BYTES)?;
    profile_cache().invalidate(&user_id);
    sent_banner_hash().invalidate(&user_id);
    extract_json_string_field(&txt, "image_version")
}

pub fn download_banner_image(base_url: &str, user_id: i64, version: &str) -> Option<Vec<u8>> {
    if user_id <= 0 {
        return None;
    }
    let base = normalize_worker_base(base_url);
    let url = if version.trim().is_empty() {
        format!("{base}/v1/banner/image/{user_id}")
    } else {
        format!("{base}/v1/banner/image/{user_id}?v={}", version.trim())
    };
    let resp = match call_with_retry(|| http_agent().get(&url).call()) {
        Ok(r) => r,
        Err(e) => {
            log::warn!("rustgram_sync banner/image/{user_id} failed: {e}");
            return None;
        }
    };
    read_bytes_capped(resp, MAX_BANNER_IMAGE_BYTES)
}

pub fn sync_presence_dedup(base_url: &str, user_id: i64, token: &str, dedup_key: &str, presence_json: &str) -> bool {
    if user_id <= 0 || token.is_empty() {
        return false;
    }
    let hash = fnv1a_hex(dedup_key);
    let now = now_epoch_sec();
    if let Some(prev) = sent_presence().get(&user_id) {
        if prev.hash == hash && now.saturating_sub(prev.sent_at_sec) < PRESENCE_RESEND_SEC {
            return true;
        }
    }
    let url = format!("{}/v1/presence/update", normalize_worker_base(base_url));
    let ok = match call_with_retry(|| {
        http_agent()
            .post(&url)
            .set("Authorization", &format!("Bearer {token}"))
            .set("Content-Type", "application/json")
            .send_string(presence_json)
    }) {
        Ok(r) => r.status() >= 200 && r.status() < 300,
        Err(e) => {
            log::warn!("rustgram_sync presence/update failed: {e}");
            false
        }
    };
    if ok {
        sent_presence().insert(user_id, SentPresenceRecord { hash, sent_at_sec: now });
        profile_cache().invalidate(&user_id);
    }
    ok
}

pub fn get_cached_profile_only(user_id: i64) -> Option<String> {
    profile_cache().get(&user_id)
}

pub fn fetch_profile_cached(base_url: &str, user_id: i64, force_refresh: bool) -> Option<String> {
    if user_id <= 0 {
        return None;
    }
    if !force_refresh {
        if let Some(hit) = profile_cache().get(&user_id) {
            return Some(hit);
        }
    }
    let url = format!("{}/v1/profile/{user_id}", normalize_worker_base(base_url));
    let resp = match call_with_retry(|| http_agent().get(&url).call()) {
        Ok(r) => r,
        Err(e) => {
            log::warn!("rustgram_sync profile/{user_id} failed: {e}");
            return None;
        }
    };
    let body = read_string_capped(resp, MAX_JSON_BODY_BYTES)?;
    profile_cache().insert(user_id, body.clone());
    Some(body)
}

pub fn fetch_presence_batch(base_url: &str, user_ids_json: &str) -> Option<String> {
    let url = format!("{}/v1/presence/batch", normalize_worker_base(base_url));
    let resp = call_with_retry(|| {
        http_agent()
            .post(&url)
            .set("Content-Type", "application/json")
            .send_string(user_ids_json)
    })
    .ok()?;
    read_string_capped(resp, MAX_JSON_BODY_BYTES)
}

pub fn try_build_grab_packet(
    target_peer: bool,
    px: f32,
    py: f32,
    vw: f32,
    top_inset: f32,
    floor_y: f32,
) -> Option<String> {
    let now_ms = now_epoch_ms();
    let prev = LAST_GRAB_SEND_MS.load(Ordering::Relaxed);
    if now_ms.saturating_sub(prev) < GRAB_THROTTLE_MS {
        return None;
    }
    LAST_GRAB_SEND_MS.store(now_ms, Ordering::Relaxed);
    let work_h = (floor_y - top_inset).max(48.0);
    let nx = (px / vw.max(64.0)).clamp(0.0, 1.0);
    let ny = ((py - top_inset) / work_h).clamp(0.0, 1.0);
    let target = if target_peer { "peer" } else { "self" };
    Some(format!(
        "{{\"type\":\"grab\",\"target\":\"{target}\",\"nx\":{nx:.4},\"ny\":{ny:.4}}}"
    ))
}

pub fn build_throw_packet(
    target_peer: bool,
    px: f32,
    py: f32,
    vx: f32,
    vy: f32,
    vw: f32,
    top_inset: f32,
    floor_y: f32,
) -> String {
    let work_h = (floor_y - top_inset).max(48.0);
    let w = vw.max(64.0);
    let nx = (px / w).clamp(0.0, 1.0);
    let ny = ((py - top_inset) / work_h).clamp(0.0, 1.0);
    let nvx = (vx / w).clamp(-4.0, 4.0);
    let nvy = (vy / work_h).clamp(-4.0, 4.0);
    let target = if target_peer { "peer" } else { "self" };
    format!(
        "{{\"type\":\"throw\",\"target\":\"{target}\",\"nx\":{nx:.4},\"ny\":{ny:.4},\"nvx\":{nvx:.4},\"nvy\":{nvy:.4}}}"
    )
}

#[allow(dead_code)]
pub fn build_tap_peer_packet() -> &'static str {
    "{\"type\":\"tap_peer\"}"
}

pub fn encode_pet_binary_frame(
    op: u8,
    target_peer: bool,
    px: f32,
    py: f32,
    vx: f32,
    vy: f32,
    vw: f32,
    top_inset: f32,
    floor_y: f32,
) -> [u8; 16] {
    let work_h = (floor_y - top_inset).max(48.0);
    let w = vw.max(64.0);
    let nx = (px / w).clamp(0.0, 1.0);
    let ny = ((py - top_inset) / work_h).clamp(0.0, 1.0);
    let nvx = (vx / w).clamp(-4.0, 4.0);
    let nvy = (vy / work_h).clamp(-4.0, 4.0);

    let nx_u16 = (nx * 65535.0).round() as u16;
    let ny_u16 = (ny * 65535.0).round() as u16;
    let vx_i16 = (nvx * 4096.0).round().clamp(i16::MIN as f32, i16::MAX as f32) as i16;
    let vy_i16 = (nvy * 4096.0).round().clamp(i16::MIN as f32, i16::MAX as f32) as i16;
    let seq = BINARY_SEQ.fetch_add(1, Ordering::Relaxed);

    let mut buf = [0u8; 16];
    buf[0] = op;
    buf[1] = if target_peer { 1 } else { 0 };
    buf[2..4].copy_from_slice(&0u16.to_le_bytes());
    buf[4..6].copy_from_slice(&nx_u16.to_le_bytes());
    buf[6..8].copy_from_slice(&ny_u16.to_le_bytes());
    buf[8..10].copy_from_slice(&vx_i16.to_le_bytes());
    buf[10..12].copy_from_slice(&vy_i16.to_le_bytes());
    buf[12..16].copy_from_slice(&seq.to_le_bytes());
    buf
}

pub fn try_build_grab_binary(
    target_peer: bool,
    px: f32,
    py: f32,
    vw: f32,
    top_inset: f32,
    floor_y: f32,
) -> Option<[u8; 16]> {
    let now_ms = now_epoch_ms();
    let prev = LAST_GRAB_SEND_MS.load(Ordering::Relaxed);
    if now_ms.saturating_sub(prev) < GRAB_THROTTLE_MS {
        return None;
    }
    LAST_GRAB_SEND_MS.store(now_ms, Ordering::Relaxed);
    Some(encode_pet_binary_frame(
        PET_OP_GRAB,
        target_peer,
        px,
        py,
        0.0,
        0.0,
        vw,
        top_inset,
        floor_y,
    ))
}

pub fn build_throw_binary(
    target_peer: bool,
    px: f32,
    py: f32,
    vx: f32,
    vy: f32,
    vw: f32,
    top_inset: f32,
    floor_y: f32,
) -> [u8; 16] {
    encode_pet_binary_frame(
        PET_OP_THROW,
        target_peer,
        px,
        py,
        vx,
        vy,
        vw,
        top_inset,
        floor_y,
    )
}

pub fn build_tap_peer_binary() -> [u8; 16] {
    encode_pet_binary_frame(PET_OP_TAP_PEER, true, 0.0, 0.0, 0.0, 0.0, 100.0, 0.0, 100.0)
}

pub fn decode_pet_binary_frame(buf: &[u8]) -> Option<DecodedPetFrame> {
    if buf.len() != 16 {
        return None;
    }
    let op = buf[0];
    let target_primary = buf[1] == 1;
    let nx_u16 = u16::from_le_bytes([buf[4], buf[5]]);
    let ny_u16 = u16::from_le_bytes([buf[6], buf[7]]);
    let vx_i16 = i16::from_le_bytes([buf[8], buf[9]]);
    let vy_i16 = i16::from_le_bytes([buf[10], buf[11]]);
    let seq = u32::from_le_bytes([buf[12], buf[13], buf[14], buf[15]]);

    Some(DecodedPetFrame {
        op,
        target_primary,
        nx: (nx_u16 as f32) / 65535.0,
        ny: (ny_u16 as f32) / 65535.0,
        nvx: (vx_i16 as f32) / 4096.0,
        nvy: (vy_i16 as f32) / 4096.0,
        seq,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_clean_ws_room_url() {
        let u1 = build_pet_room_ws_url("https://rustgram-sync.sonderdaniil824-878.workers.dev/", 900, 123, "tok");
        let u2 = build_pet_room_ws_url("https://rustgram-sync.sonderdaniil824-878.workers.dev", 123, 900, "tok");
        assert_eq!(u1, u2);
        assert_eq!(
            u1,
            "wss://rustgram-sync.sonderdaniil824-878.workers.dev/v1/pet-room/123_900?token=tok"
        );
    }

    #[test]
    fn grab_throttle_caps_rate_and_throw_normalizes() {
        LAST_GRAB_SEND_MS.store(0, Ordering::Relaxed);
        let first = try_build_grab_packet(true, 180.0, 320.0, 360.0, 40.0, 600.0);
        assert!(first.is_some());
        let second = try_build_grab_packet(true, 182.0, 322.0, 360.0, 40.0, 600.0);
        assert!(second.is_none());

        let throw_json = build_throw_packet(false, 180.0, 320.0, 360.0, -560.0, 360.0, 40.0, 600.0);
        assert_eq!(
            extract_json_string_field(&throw_json, "type").as_deref(),
            Some("throw")
        );
        assert_eq!(
            extract_json_string_field(&throw_json, "target").as_deref(),
            Some("self")
        );
        let nx = extract_json_number_field(&throw_json, "nx").unwrap();
        assert!((nx - 0.5).abs() < 0.01);
    }

    #[test]
    fn dedup_hash_matches_identically() {
        assert_eq!(fnv1a_hex("voice|Chat|Live"), fnv1a_hex("voice|Chat|Live"));
        assert_ne!(fnv1a_hex("voice|Chat|Live"), fnv1a_hex("music|Track|Artist"));
    }

    #[test]
    fn binary_16_byte_frame_roundtrips() {
        let frame = build_throw_binary(true, 180.0, 320.0, 360.0, -560.0, 360.0, 40.0, 600.0);
        assert_eq!(frame.len(), 16);
        let decoded = decode_pet_binary_frame(&frame).expect("valid 16-byte frame");
        assert_eq!(decoded.op, PET_OP_THROW);
        assert!(decoded.target_primary);
        assert!((decoded.nx - 0.5).abs() < 0.001);
        assert!((decoded.ny - 0.5).abs() < 0.001);
        assert!((decoded.nvx - 1.0).abs() < 0.01);
        assert!((decoded.nvy + 1.0).abs() < 0.01);
    }
}
