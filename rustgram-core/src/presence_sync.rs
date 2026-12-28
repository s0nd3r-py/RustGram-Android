//! Rust-side Cloudflare Worker client, connection-pooled HTTP with transient retries,
//! bounded Moka TTL caches, payload deduplicator, and normalized WebSocket coordinator.

use moka::sync::Cache;
use std::io::Read;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const GRAB_THROTTLE_MS: u64 = 33; // ~30 Hz low-latency cap
const PRESENCE_RESEND_SEC: u64 = 45; // Coalesce identical presence payloads for 45s
const MAX_JSON_BODY_BYTES: usize = 512 * 1024;
pub(crate) const MAX_BANNER_IMAGE_BYTES: usize = 3 * 1024 * 1024;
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

#[derive(Clone, Debug, Eq, Hash, PartialEq)]
struct WorkerKey {
    origin: String,
    user_id: i64,
}

impl WorkerKey {
    fn new(base_url: &str, user_id: i64) -> Option<Self> {
        if user_id <= 0 {
            return None;
        }
        Some(Self { origin: normalize_worker_base(base_url)?, user_id })
    }
}

static LAST_GRAB_SEND_MS: AtomicU64 = AtomicU64::new(0);

type WorkerCache = Cache<WorkerKey, String>;

fn worker_cache(capacity: u64, seconds: u64) -> WorkerCache {
    Cache::builder()
        .max_capacity(capacity)
        .time_to_live(Duration::from_secs(seconds))
        .build()
}

fn profile_cache() -> &'static WorkerCache {
    static CACHE: OnceLock<WorkerCache> = OnceLock::new();
    CACHE.get_or_init(|| {
        Cache::builder()
            .weigher(|_k: &WorkerKey, value: &String| value.len().max(8192) as u32)
            .max_capacity(8 * 1024 * 1024)
            .time_to_live(Duration::from_secs(45))
            .build()
    })
}

fn sent_presence() -> &'static WorkerCache {
    static CACHE: OnceLock<WorkerCache> = OnceLock::new();
    CACHE.get_or_init(|| worker_cache(64, PRESENCE_RESEND_SEC))
}

fn sent_banner_hash() -> &'static WorkerCache {
    static CACHE: OnceLock<WorkerCache> = OnceLock::new();
    CACHE.get_or_init(|| worker_cache(64, 300))
}

fn token_map() -> &'static WorkerCache {
    static CACHE: OnceLock<WorkerCache> = OnceLock::new();
    CACHE.get_or_init(|| worker_cache(32, 12 * 3600))
}

fn agent_builder() -> ureq::AgentBuilder {
    ureq::AgentBuilder::new()
        .user_agent("RustGram-Android/13.2.2")
        .timeout_connect(Duration::from_secs(6))
        .timeout_read(Duration::from_secs(25))
        .timeout_write(Duration::from_secs(25))
}

// Ordinary downloads can still follow CDN redirects. Keep Worker credentials,
// profile updates and image bodies on their configured origin only.
pub(crate) fn http_agent(https_only: bool) -> &'static ureq::Agent {
    static HTTP: OnceLock<ureq::Agent> = OnceLock::new();
    static HTTPS: OnceLock<ureq::Agent> = OnceLock::new();
    let agent = if https_only { &HTTPS } else { &HTTP };
    agent.get_or_init(|| agent_builder().https_only(https_only).build())
}

fn worker_agent() -> &'static ureq::Agent {
    static AGENT: OnceLock<ureq::Agent> = OnceLock::new();
    AGENT.get_or_init(|| agent_builder().redirects(0).timeout(Duration::from_secs(32)).build())
}

fn call_with_retry<F>(mut op: F) -> Result<ureq::Response, ureq::Error>
where
    F: FnMut() -> Result<ureq::Response, ureq::Error>,
{
    let response = match op() {
        Err(ureq::Error::Transport(_) | ureq::Error::Status(500..=599, _)) => {
            std::thread::sleep(Duration::from_millis(120));
            op()?
        }
        result => result?,
    };
    // With redirects disabled ureq returns 3xx responses as Ok.
    if !(200..300).contains(&response.status()) {
        return Err(ureq::Error::Status(response.status(), response));
    }
    Ok(response)
}

fn invalidate_session(key: &WorkerKey, stale_token: &str) {
    // A delayed 401 from an older request must not revoke the new session.
    use moka::ops::compute::{CompResult, Op};
    let result = token_map().entry_by_ref(key).and_compute_with(|entry| {
        if entry.is_some_and(|cached| cached.value().as_str() != stale_token) {
            Op::Nop
        } else {
            Op::Remove
        }
    });
    if !matches!(result, CompResult::Unchanged(_)) {
        sent_banner_hash().invalidate(key);
        sent_presence().invalidate(key);
        profile_cache().invalidate(key);
    }
}

pub(crate) fn invalidate_session_token(base_url: &str, user_id: i64, stale_token: &str) {
    if let Some(key) = WorkerKey::new(base_url, user_id) {
        invalidate_session(&key, stale_token);
    }
}

fn authorized_call<F>(key: &WorkerKey, token: &str, op: F) -> Option<ureq::Response>
where
    F: FnMut(&str) -> Result<ureq::Response, ureq::Error>,
{
    call_with_refresh(key, token, op, || register_session_token(&key.origin, key.user_id, ""))
}

fn call_with_refresh<F>(
    key: &WorkerKey,
    token: &str,
    mut op: F,
    renew: impl FnOnce() -> Option<String>,
) -> Option<ureq::Response>
where
    F: FnMut(&str) -> Result<ureq::Response, ureq::Error>,
{
    match call_with_retry(|| op(token)) {
        Ok(response) => return Some(response),
        Err(ureq::Error::Status(401, _)) => invalidate_session(key, token),
        Err(_) => return None,
    }
    let fresh = renew()?;
    match call_with_retry(|| op(&fresh)) {
        Ok(response) => Some(response),
        Err(ureq::Error::Status(401, _)) => {
            invalidate_session(key, &fresh);
            None
        }
        Err(_) => None,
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

fn now_epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn normalize_worker_base(raw: &str) -> Option<String> {
    // The Android caller supplies an HTTPS origin. Reject paths before URL
    // normalization so that a path such as /a/.. cannot become a valid origin.
    let raw = raw.trim();
    if !raw.get(..8)?.eq_ignore_ascii_case("https://") {
        return None;
    }
    let authority = raw[8..].strip_suffix('/').unwrap_or(&raw[8..]);
    if authority.is_empty() || authority.ends_with(':') || !authority.bytes().all(|b| {
        b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b':' | b'[' | b']')
    }) {
        return None;
    }
    let parsed = worker_agent().get(raw).request_url().ok()?;
    let url = parsed.as_url();
    if url.host_str().is_none() || url.port() == Some(0) {
        return None;
    }
    Some(url.origin().ascii_serialization())
}

fn valid_token(token: &str) -> bool {
    (1..=4096).contains(&token.len()) && token.bytes().all(|b| b.is_ascii_graphic())
}

pub fn build_pet_room_ws_url(base_url: &str, uid_a: i64, uid_b: i64, token: &str) -> Option<String> {
    if uid_a <= 0 || uid_b <= 0 || !valid_token(token) {
        return None;
    }
    let base = normalize_worker_base(base_url)?;
    let mut url = worker_agent().get(&base).request_url().ok()?.as_url().clone();
    url.set_scheme("wss").ok()?;
    url.set_path(&format!("/v1/pet-room/{}_{}", uid_a.min(uid_b), uid_a.max(uid_b)));
    url.query_pairs_mut().append_pair("token", token);
    Some(url.into())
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
    let key = WorkerKey::new(base_url, user_id)?;
    let url = format!("{}/v1/auth/register", key.origin);
    // Concurrent banner and presence updates must share one registration. The
    // resident session may already have been renewed after Kotlin read prefs.
    token_map().optionally_get_with(key, || {
        if valid_token(cached_token) {
            return Some(cached_token.to_owned());
        }
        let body = format!("{{\"user_id\":{user_id}}}");
        let resp = call_with_retry(|| {
            worker_agent()
                .post(&url)
                .set("Content-Type", "application/json")
                .send_string(&body)
        })
        .ok()?;
        let txt = read_string_capped(resp, MAX_JSON_BODY_BYTES)?;
        let parsed: serde_json::Value = serde_json::from_str(&txt).ok()?;
        let token = parsed.get("session_token")?.as_str()?;
        valid_token(token).then(|| token.to_owned())
    })
}

pub fn check_worker_health(base_url: &str) -> i64 {
    let Some(origin) = normalize_worker_base(base_url) else {
        return -1;
    };
    let start = Instant::now();
    let url = format!("{origin}/v1/health");
    match call_with_retry(|| worker_agent().get(&url).call()) {
        Ok(response) if response.status() == 200 => start.elapsed().as_millis().max(1) as i64,
        _ => -1,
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

fn sync_json_if_changed(
    key: WorkerKey,
    token: &str,
    endpoint: &str,
    cache: &WorkerCache,
    dedup_key: &str,
    payload: &str,
) -> bool {
    if !valid_token(token) || payload.is_empty() || payload.len() > MAX_JSON_BODY_BYTES {
        return false;
    }
    let hash = fnv1a_hex(dedup_key);
    if cache.get(&key).as_ref() == Some(&hash) {
        return true;
    }
    let url = format!("{}{endpoint}", key.origin);
    let response = authorized_call(&key, token, |tok| {
        worker_agent()
            .post(&url)
            .set("Authorization", &format!("Bearer {tok}"))
            .set("Content-Type", "application/json")
            .send_string(payload)
    });
    if response.is_none() {
        return false;
    }
    profile_cache().invalidate(&key);
    cache.insert(key, hash);
    true
}

pub fn sync_banner_if_changed(base_url: &str, user_id: i64, token: &str, banner_json: &str) -> bool {
    let Some(key) = WorkerKey::new(base_url, user_id) else {
        return false;
    };
    sync_json_if_changed(key, token, "/v1/banner/update", sent_banner_hash(), banner_json, banner_json)
}

pub fn upload_banner_image(
    base_url: &str,
    user_id: i64,
    token: &str,
    grad1: &str,
    grad2: &str,
    image_bytes: &[u8],
) -> Option<String> {
    let key = WorkerKey::new(base_url, user_id)?;
    if !valid_token(token) || image_bytes.is_empty() || image_bytes.len() > MAX_BANNER_IMAGE_BYTES {
        return None;
    }
    let content_type = detect_banner_content_type(image_bytes);
    let url = format!("{}/v1/banner/image", key.origin);
    let resp = authorized_call(&key, token, |tok| {
        worker_agent()
            .post(&url)
            .set("Authorization", &format!("Bearer {tok}"))
            .set("Content-Type", content_type)
            .set("X-Gradient-1", grad1)
            .set("X-Gradient-2", grad2)
            .send_bytes(image_bytes)
    })?;
    profile_cache().invalidate(&key);
    sent_banner_hash().invalidate(&key);
    let txt = read_string_capped(resp, MAX_JSON_BODY_BYTES)?;
    let parsed: serde_json::Value = serde_json::from_str(&txt).ok()?;
    let version = parsed.get("image_version")?.as_str()?;
    (!version.is_empty()).then(|| version.to_owned())
}

pub fn download_banner_image(base_url: &str, user_id: i64, version: &str) -> Option<Vec<u8>> {
    let key = WorkerKey::new(base_url, user_id)?;
    let url = format!("{}/v1/banner/image/{user_id}", key.origin);
    let mut request = worker_agent().get(&url);
    if !version.trim().is_empty() {
        request = request.query("v", version.trim());
    }
    let resp = call_with_retry(|| request.clone().call()).ok()?;
    read_bytes_capped(resp, MAX_BANNER_IMAGE_BYTES).filter(|bytes| !bytes.is_empty())
}

pub fn sync_presence_dedup(
    base_url: &str,
    user_id: i64,
    token: &str,
    dedup_key: &str,
    presence_json: &str,
) -> bool {
    let Some(key) = WorkerKey::new(base_url, user_id) else {
        return false;
    };
    sync_json_if_changed(key, token, "/v1/presence/update", sent_presence(), dedup_key, presence_json)
}

pub fn fetch_profile_cached(base_url: &str, user_id: i64, force_refresh: bool) -> Option<String> {
    let key = WorkerKey::new(base_url, user_id)?;
    if !force_refresh {
        if let Some(hit) = profile_cache().get(&key) {
            return Some(hit);
        }
    }
    let url = format!("{}/v1/profile/{user_id}", key.origin);
    let resp = call_with_retry(|| worker_agent().get(&url).call()).ok()?;
    let body = read_string_capped(resp, MAX_JSON_BODY_BYTES)?;
    if !serde_json::from_str::<serde_json::Value>(&body).ok()?.is_object() {
        return None;
    }
    profile_cache().insert(key, body.clone());
    Some(body)
}

pub fn fetch_presence_batch(base_url: &str, user_ids_json: &str) -> Option<String> {
    if user_ids_json.is_empty() || user_ids_json.len() > MAX_JSON_BODY_BYTES {
        return None;
    }
    let url = format!("{}/v1/presence/batch", normalize_worker_base(base_url)?);
    let resp = call_with_retry(|| {
        worker_agent()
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
    fn worker_origin_is_strict_and_canonical() {
        assert_eq!(normalize_worker_base(" HTTPS://EXAMPLE.ORG:443/ ").as_deref(), Some("https://example.org"));
        assert_eq!(normalize_worker_base("https://a.example:8080/").as_deref(), Some("https://a.example:8080"));
        for url in [
            "", "domain", "http://example.org", "https://name@example.org", "https://example.org:0",
            "https://example.org/a/..", "https://example.org//", "https://example.org/?x=1",
            "https://example.org#fragment", "https://example.org\\other", "https://example.org:65536",
        ] {
            assert_eq!(normalize_worker_base(url), None, "{url}");
        }
    }

    #[test]
    fn builds_clean_ws_room_url() {
        let u1 = build_pet_room_ws_url("https://example.org/", 900, 123, "tok&v=1+").unwrap();
        let u2 = build_pet_room_ws_url("https://example.org", 123, 900, "tok&v=1+").unwrap();
        assert_eq!(u1, u2);
        assert_eq!(u1, "wss://example.org/v1/pet-room/123_900?token=tok%26v%3D1%2B");
        assert!(build_pet_room_ws_url("http://example.org", 123, 900, "tok").is_none());
        assert!(build_pet_room_ws_url("https://example.org", 123, 900, "tok\n").is_none());
    }

    #[test]
    fn session_and_dedup_caches_are_scoped_to_user_and_origin() {
        let a = WorkerKey::new("https://example.org", 11).unwrap();
        let b = WorkerKey::new("https://other.example.org", 11).unwrap();
        let c = WorkerKey::new("https://example.org", 12).unwrap();
        for (key, token) in [(&a, "a"), (&b, "b"), (&c, "c")] {
            let result = register_session_token(&key.origin, key.user_id, token);
            assert_eq!(result.as_deref(), Some(token));
            for cache in [profile_cache(), sent_presence(), sent_banner_hash()] {
                cache.insert(key.clone(), token.to_owned());
            }
        }
        invalidate_session_token("https://EXAMPLE.ORG:443/", 11, "older");
        assert_eq!(register_session_token(&a.origin, 11, "older").as_deref(), Some("a"));
        for cache in [token_map(), profile_cache(), sent_presence(), sent_banner_hash()] {
            assert_eq!(cache.get(&a).as_deref(), Some("a"));
        }
        invalidate_session_token("https://EXAMPLE.ORG:443/", 11, "a");
        for cache in [token_map(), profile_cache(), sent_presence(), sent_banner_hash()] {
            assert_eq!(cache.get(&a), None);
            assert_eq!(cache.get(&b).as_deref(), Some("b"));
            assert_eq!(cache.get(&c).as_deref(), Some("c"));
        }
    }

    #[test]
    fn only_unauthorized_refreshes_and_only_once() {
        let key = WorkerKey::new("https://example.org", 13).unwrap();
        for status in [302, 403, 429] {
            let response = call_with_refresh(
                &key,
                "session",
                |_| Ok(ureq::Response::new(status, "Refused", "").unwrap()),
                || panic!("unexpected token refresh after {status}"),
            );
            assert!(response.is_none());
        }
        let mut seen = Vec::new();
        let result = call_with_refresh(
            &key,
            "old",
            |token| {
                seen.push(token.to_owned());
                let response = ureq::Response::new(401, "Unauthorized", "").unwrap();
                Err(ureq::Error::Status(401, response))
            },
            || register_session_token(&key.origin, key.user_id, "new"),
        );
        assert!(result.is_none());
        assert_eq!(seen, ["old", "new"]);
        assert!(token_map().get(&key).is_none());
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
