use crate::error::{RustGramError, RustResult};
use crate::runtime;
use sha2::{Digest, Sha256};
use std::fs::File;
use std::io::{BufWriter, Read, Write};
use std::path::Path;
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
    let Ok(rt) = runtime::tokio_runtime() else {
        return Vec::new();
    };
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
    if tokio::runtime::Handle::try_current().is_ok() {
        tokio::task::block_in_place(|| rt.block_on(probe_fut))
    } else {
        rt.block_on(probe_fut)
    }
}

fn hex_encode(bytes: &[u8]) -> String {
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        let hi = (b >> 4) & 0x0F;
        let lo = b & 0x0F;
        s.push(char::from(if hi < 10 { b'0' + hi } else { b'a' + (hi - 10) }));
        s.push(char::from(if lo < 10 { b'0' + lo } else { b'a' + (lo - 10) }));
    }
    s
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
    let dest = Path::new(dest_path);
    if let Some(parent) = dest.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)?;
        }
    }
    let part_path = dest.with_extension("part");

    // Reuse the shared connection-pooled ureq::Agent directly without spawning an extra Tokio blocking hop.
    let agent = crate::presence_sync::http_agent();
    let resp = match agent.get(url).set("User-Agent", "RustGram-Core/0.3").call() {
        Ok(r) => r,
        Err(ureq::Error::Transport(_)) => agent
            .get(url)
            .set("User-Agent", "RustGram-Core/0.3")
            .call()
            .map_err(|e| RustGramError::Network {
                reason: e.to_string(),
            })?,
        Err(e) => {
            return Err(RustGramError::Network {
                reason: e.to_string(),
            });
        }
    };

    let mut reader = resp.into_reader();
    let file = File::create(&part_path)?;
    let mut writer = BufWriter::with_capacity(32 * 1024, file);
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 32 * 1024];
    let mut total = 0u64;

    loop {
        let n = reader.read(&mut buf).map_err(|e| RustGramError::Network {
            reason: e.to_string(),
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
        let _ = std::fs::remove_file(&part_path);
        return Err(RustGramError::Network {
            reason: "Downloaded file was empty".to_string(),
        });
    }

    let digest_hex = hex_encode(&hasher.finalize());
    if !expected.is_empty() && digest_hex != expected {
        let _ = std::fs::remove_file(&part_path);
        return Err(RustGramError::Crypto {
            reason: format!("SHA-256 mismatch: expected {}, got {}", expected, digest_hex),
        });
    }

    if dest.exists() {
        let _ = std::fs::remove_file(dest);
    }
    std::fs::rename(&part_path, dest)?;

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
