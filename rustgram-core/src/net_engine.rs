use crate::error::{RustGramError, RustResult};
use crate::runtime;
use sha2::{Digest, Sha256};
use std::fs::{File, OpenOptions};
use std::io::{BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};
use tokio::net::TcpStream;
use tokio::time::timeout;

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustDcLatency {
    pub endpoint: String,
    pub latency_ms: i32,
    pub reachable: bool,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustDownloadResult {
    pub dest_path: String,
    pub bytes_written: u64,
    pub sha256_hex: String,
    pub elapsed_ms: u64,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustUrlAudit {
    pub original_url: String,
    pub clean_url: String,
    pub stripped_params: u32,
    pub suspicious: bool,
    pub reason: String,
}

pub fn probe_dc_latencies(endpoints: Vec<String>, timeout_ms: u64) -> Vec<RustDcLatency> {
    let clamped_timeout = Duration::from_millis(timeout_ms.clamp(200, 10_000));
    let bounded: Vec<String> = endpoints
        .into_iter()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .take(32)
        .collect();
    if bounded.is_empty() {
        return Vec::new();
    }
    let probe_fut = async move {
        let mut handles = Vec::with_capacity(bounded.len());
        for ep in bounded {
            handles.push(tokio::spawn(async move {
                let start = Instant::now();
                let res = timeout(clamped_timeout, TcpStream::connect(&ep)).await;
                match res {
                    Ok(Ok(_stream)) => RustDcLatency {
                        endpoint: ep,
                        latency_ms: start.elapsed().as_millis().min(i32::MAX as u128) as i32,
                        reachable: true,
                    },
                    _ => RustDcLatency {
                        endpoint: ep,
                        latency_ms: -1,
                        reachable: false,
                    },
                }
            }));
        }
        let mut out = Vec::with_capacity(handles.len());
        for h in handles {
            if let Ok(item) = h.await {
                out.push(item);
            }
        }
        out
    };
    runtime::block_on_network(probe_fut).unwrap_or_default()
}

fn hex_encode(bytes: &[u8]) -> String {
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        let hi = (b >> 4) & 0x0F;
        let lo = b & 0x0F;
        s.push(char::from(if hi < 10 {
            b'0' + hi
        } else {
            b'a' + (hi - 10)
        }));
        s.push(char::from(if lo < 10 {
            b'0' + lo
        } else {
            b'a' + (lo - 10)
        }));
    }
    s
}

/// Each download owns a unique sibling file. In particular, foo.apk and
/// foo.rgm must not both write foo.part, nor may a destination ending in .part
/// be used as its own staging file. Drop also cleans up interrupted downloads.
struct DownloadStaging {
    path: PathBuf,
}

impl DownloadStaging {
    fn create(dest: &Path) -> std::io::Result<(Self, File)> {
        static NEXT_STAGING_ID: AtomicU64 = AtomicU64::new(0);
        let file_name = dest.file_name().ok_or_else(|| {
            std::io::Error::new(
                std::io::ErrorKind::InvalidInput,
                "missing destination filename",
            )
        })?;
        loop {
            let id = NEXT_STAGING_ID.fetch_add(1, Ordering::Relaxed);
            let mut name = file_name.to_os_string();
            name.push(format!(".{}.{id}.part", std::process::id()));
            let path = dest.with_file_name(name);
            match OpenOptions::new().write(true).create_new(true).open(&path) {
                Ok(file) => return Ok((Self { path }, file)),
                Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(error) => return Err(error),
            }
        }
    }
}

impl Drop for DownloadStaging {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.path);
    }
}

pub fn download_file_verified(
    url: &str,
    dest_path: &str,
    expected_sha256_hex: &str,
) -> RustResult<RustDownloadResult> {
    if !url.starts_with("https://") && !url.starts_with("http://") {
        return Err(RustGramError::InvalidArgument {
            reason: "URL must use http or https".to_string(),
        });
    }
    let started = Instant::now();
    let expected = expected_sha256_hex.trim().to_ascii_lowercase();
    if !expected.is_empty()
        && (expected.len() != 64 || !expected.bytes().all(|byte| byte.is_ascii_hexdigit()))
    {
        return Err(RustGramError::InvalidArgument {
            reason: "Expected SHA-256 must contain 64 hexadecimal characters".into(),
        });
    }
    let dest = Path::new(dest_path);
    if let Some(parent) = dest.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)?;
        }
    }

    // Reuse the shared connection-pooled ureq::Agent directly without spawning an extra Tokio blocking hop.
    let agent = crate::presence_sync::http_agent(url.starts_with("https://"));
    let request = || agent.get(url).set("Accept-Encoding", "identity").call();
    let resp = match request() {
        Err(ureq::Error::Transport(_)) => request(),
        result => result,
    }
    .map_err(|err| RustGramError::Network {
        // Transport errors can contain the original URL and its signed query.
        reason: match err {
            ureq::Error::Status(code, _) => format!("HTTP status {code}"),
            ureq::Error::Transport(error) => format!("Download failed ({:?})", error.kind()),
        },
    })?;
    // We never send Range. A successful fragment must not replace a complete
    // destination, even on downloads that have no externally supplied digest.
    if resp.status() != 200 || resp.header("Content-Range").is_some() {
        return Err(RustGramError::Network {
            reason: format!("Expected a complete HTTP response (status {})", resp.status()),
        });
    }
    if resp.header("Content-Encoding").is_some_and(|v| !v.eq_ignore_ascii_case("identity")) {
        return Err(RustGramError::Network {
            reason: "Unsupported download encoding".into(),
        });
    }
    let length = resp.header("Content-Length")
        .map(str::parse::<u64>)
        .transpose()
        .map_err(|_| RustGramError::Network {
            reason: "Invalid download length".into(),
        })?;
    let mut reader = resp.into_reader();
    let (staging, file) = DownloadStaging::create(dest)?;
    let mut writer = BufWriter::with_capacity(32 * 1024, file);
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 32 * 1024];
    let mut total = 0u64;

    loop {
        let n = reader.read(&mut buf).map_err(|e| RustGramError::Network {
            reason: format!("Reading download failed ({:?})", e.kind()),
        })?;
        if n == 0 {
            break;
        }
        writer.write_all(&buf[..n])?;
        hasher.update(&buf[..n]);
        total += n as u64;
    }
    writer.flush()?;
    drop(writer);

    if total == 0 {
        return Err(RustGramError::Network {
            reason: "Downloaded file was empty".to_string(),
        });
    }

    if length.is_some_and(|expected| total != expected) {
        return Err(RustGramError::Network {
            reason: "Incomplete download".into(),
        });
    }

    let digest_hex = hex_encode(&hasher.finalize());
    if !expected.is_empty() && digest_hex != expected {
        return Err(RustGramError::Crypto {
            reason: format!(
                "SHA-256 mismatch: expected {}, got {}",
                expected, digest_hex
            ),
        });
    }

    // A sibling rename replaces the old file atomically. Do not delete a valid
    // destination first: a failed commit must leave the previous file intact.
    std::fs::rename(&staging.path, dest)?;

    Ok(RustDownloadResult {
        dest_path: dest_path.to_string(),
        bytes_written: total,
        sha256_hex: digest_hex,
        elapsed_ms: started.elapsed().as_millis().min(u64::MAX as u128) as u64,
    })
}

pub fn sanitize_and_inspect_url(url: &str) -> RustUrlAudit {
    let trimmed = url.trim();
    let mut suspicious = false;
    let mut reason = String::new();

    let after_scheme = if let Some(rest) = trimmed.strip_prefix("https://") {
        rest
    } else if let Some(rest) = trimmed.strip_prefix("http://") {
        suspicious = true;
        reason = "unencrypted_http".to_string();
        rest
    } else {
        return RustUrlAudit {
            original_url: url.to_string(),
            clean_url: trimmed.to_string(),
            stripped_params: 0,
            suspicious: false,
            reason: String::new(),
        };
    };

    let host_part = after_scheme.split('/').next().unwrap_or("");
    let host_only = host_part.split('@').last().unwrap_or("");
    let lower_host = host_only.to_ascii_lowercase();
    if lower_host.contains("xn--") {
        suspicious = true;
        reason = "punycode_idn".to_string();
    } else if lower_host
        .split(':')
        .next()
        .unwrap_or("")
        .split('.')
        .all(|seg| !seg.is_empty() && seg.bytes().all(|b| b.is_ascii_digit()))
    {
        suspicious = true;
        reason = "raw_ip_host".to_string();
    } else if host_part.contains('@') {
        suspicious = true;
        reason = "embedded_userinfo".to_string();
    }

    let (base_and_query, fragment) = match trimmed.split_once('#') {
        Some((l, r)) => (l, Some(r)),
        None => (trimmed, None),
    };
    let (base, query) = match base_and_query.split_once('?') {
        Some((l, r)) => (l, Some(r)),
        None => (base_and_query, None),
    };

    let mut stripped = 0u32;
    let mut kept: Vec<&str> = Vec::new();
    if let Some(q) = query {
        for pair in q.split('&') {
            if pair.is_empty() {
                continue;
            }
            let key = pair.split('=').next().unwrap_or("").to_ascii_lowercase();
            let is_tracker = key.starts_with("utm_")
                || matches!(
                    key.as_str(),
                    "fbclid"
                        | "gclid"
                        | "yclid"
                        | "mc_cid"
                        | "mc_eid"
                        | "igshid"
                        | "igsh"
                        | "si"
                        | "ref_src"
                        | "ref_url"
                        | "_hsenc"
                        | "_hsmi"
                );
            if is_tracker {
                stripped += 1;
            } else {
                kept.push(pair);
            }
        }
    }

    let mut clean_url = String::from(base);
    if !kept.is_empty() {
        clean_url.push('?');
        clean_url.push_str(&kept.join("&"));
    }
    if let Some(frag) = fragment {
        clean_url.push('#');
        clean_url.push_str(frag);
    }

    RustUrlAudit {
        original_url: url.to_string(),
        clean_url,
        stripped_params: stripped,
        suspicious,
        reason,
    }
}

#[cfg(test)]
mod download_regression_tests {
    use super::*;
    use std::net::TcpListener;

    struct TestDir(PathBuf);

    impl TestDir {
        fn new() -> Self {
            static NEXT: AtomicU64 = AtomicU64::new(0);
            let path = std::env::temp_dir().join(format!(
                "rustgram_download_{}_{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }
    }

    impl Drop for TestDir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    fn serve(body: &[u8], declared_length: usize) -> (String, std::thread::JoinHandle<()>) {
        serve_status("200 OK", body, declared_length)
    }

    fn serve_status(
        status: &'static str,
        body: &[u8],
        declared_length: usize,
    ) -> (String, std::thread::JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/payload", listener.local_addr().unwrap());
        let body = body.to_vec();
        let thread = std::thread::spawn(move || {
            let (mut socket, _) = listener.accept().unwrap();
            socket
                .set_read_timeout(Some(Duration::from_secs(5)))
                .unwrap();
            let mut request = Vec::new();
            let mut byte = [0];
            while !request.ends_with(b"\r\n\r\n") {
                socket.read_exact(&mut byte).unwrap();
                request.push(byte[0]);
            }
            let mut response = format!(
                "HTTP/1.1 {status}\r\nContent-Length: {declared_length}\r\nConnection: close\r\n\r\n"
            )
            .into_bytes();
            response.extend_from_slice(&body);
            socket.write_all(&response).unwrap();
        });
        (url, thread)
    }

    #[test]
    fn incomplete_or_unsupported_http_responses_do_not_replace_a_file_or_log_the_url() {
        let dir = TestDir::new();
        let dest = dir.0.join("runtime.apk");
        std::fs::write(&dest, b"previous").unwrap();
        for status in [
            "206 Partial Content",
            "200 OK\r\nContent-Range: bytes 0-2/9",
            "200 OK\r\nContent-Encoding: unknown",
            "302 Found",
            "404 Not Found",
        ] {
            let (url, server) = serve_status(status, b"abc", 3);
            let url = format!("{url}?token=test-redaction");
            let error = download_file_verified(&url, dest.to_str().unwrap(), "").unwrap_err();
            server.join().unwrap();
            assert!(!error.to_string().contains("test-redaction"));
            assert_eq!(std::fs::read(&dest).unwrap(), b"previous");
            assert_eq!(std::fs::read_dir(&dir.0).unwrap().count(), 1);
        }
    }

    #[test]
    fn https_download_pool_rejects_cleartext() {
        let error = crate::presence_sync::http_agent(true)
            .get("http://127.0.0.1:1/")
            .call()
            .unwrap_err();
        assert_eq!(error.kind(), ureq::ErrorKind::InsecureRequestHttpsOnly);
    }

    #[test]
    fn verified_download_can_replace_a_destination_ending_in_part() {
        let dir = TestDir::new();
        let dest = dir.0.join("runtime.part");
        std::fs::write(&dest, b"previous valid runtime").unwrap();
        let body = b"new runtime";
        let digest = hex_encode(&Sha256::digest(body));
        let (url, server) = serve(body, body.len());
        let result = download_file_verified(&url, dest.to_str().unwrap(), &digest).unwrap();
        server.join().unwrap();
        assert_eq!(result.bytes_written, body.len() as u64);
        assert_eq!(std::fs::read(&dest).unwrap(), body);
        assert_eq!(std::fs::read_dir(&dir.0).unwrap().count(), 1);
    }

    #[test]
    fn failed_http_body_or_digest_preserves_destination_and_cleans_staging() {
        let dir = TestDir::new();
        let dest = dir.0.join("runtime.apk");
        for (length, hash) in [(200usize, String::new()), (3, "0".repeat(64))] {
            std::fs::write(&dest, b"known good").unwrap();
            let (url, server) = serve(b"bad", length);
            assert!(download_file_verified(&url, dest.to_str().unwrap(), &hash).is_err());
            server.join().unwrap();
            assert_eq!(std::fs::read(&dest).unwrap(), b"known good");
            assert_eq!(std::fs::read_dir(&dir.0).unwrap().count(), 1);
        }
    }

    #[test]
    fn parallel_download_staging_files_never_alias_each_other() {
        let dir = TestDir::new();
        let apk = dir.0.join("runtime.apk");
        let module = dir.0.join("runtime.rgm");
        let (first, first_file) = DownloadStaging::create(&apk).unwrap();
        let (second, second_file) = DownloadStaging::create(&module).unwrap();
        let (third, third_file) = DownloadStaging::create(&apk).unwrap();
        assert_ne!(first.path, second.path);
        assert_ne!(first.path, third.path);
        assert_ne!(first.path, apk);
        drop((first_file, second_file, third_file));
        drop((first, second, third));
        assert_eq!(std::fs::read_dir(&dir.0).unwrap().count(), 0);
    }
}
