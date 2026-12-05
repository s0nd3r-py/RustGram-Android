use crate::error::{RustGramError, RustResult};
use crate::mtproto::MtprotoEngine;
use crate::runtime::{emit_notification, throttle_for_priority, tokio_runtime, TaskPriority};
use crate::tl::build_upload_get_file;
use dashmap::DashMap;
use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use tokio::sync::Semaphore;

const SMALL_CHUNK_SIZE: u64 = 128 * 1024;
const LARGE_CHUNK_SIZE: u64 = 512 * 1024;

#[derive(Clone, Debug, uniffi::Record)]
pub struct ChunkPlanItem {
    pub index: u32,
    pub offset: u64,
    pub size: u32,
    pub is_head_prefetch: bool,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct FileTransferProgress {
    pub file_id: i64,
    pub downloaded_bytes: u64,
    pub total_bytes: u64,
    pub completed: bool,
    pub canceled: bool,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct FileChunkPolicy {
    pub chunk_size: i32,
    pub max_requests: i32,
    pub download_connections: i32,
}

struct ActiveTransfer {
    total_bytes: u64,
    downloaded_bytes: AtomicU64,
    canceled: AtomicBool,
    completed: AtomicBool,
    part_path: String,
    meta_path: String,
}

pub struct ParallelFileLoader {
    account: i32,
    transfers: DashMap<i64, Arc<ActiveTransfer>>,
    dc_semaphores: DashMap<i32, Arc<Semaphore>>,
}

impl ParallelFileLoader {
    pub fn new(account: i32) -> Self {
        Self {
            account,
            transfers: DashMap::new(),
            dc_semaphores: DashMap::new(),
        }
    }

    fn semaphore_for_dc(&self, dc_id: i32) -> Arc<Semaphore> {
        self.dc_semaphores
            .entry(dc_id)
            .or_insert_with(|| Arc::new(Semaphore::new(6)))
            .clone()
    }

    pub fn recommend_policy(&self, total_bytes: u64, is_stream: bool, is_premium: bool, force_small: bool) -> FileChunkPolicy {
        if force_small {
            return FileChunkPolicy {
                chunk_size: 32 * 1024,
                max_requests: 4,
                download_connections: 2,
            };
        }
        let chunk_size = if is_stream {
            128 * 1024
        } else if total_bytes >= 10 * 1024 * 1024 {
            512 * 1024
        } else {
            128 * 1024
        };
        let connections = if is_premium { 4 } else { 2 };
        let byte_budget = if is_premium { 16 * 1024 * 1024 } else { 2 * 1024 * 1024 };
        let max_requests = if is_stream {
            4
        } else if total_bytes > 0 {
            (byte_budget / chunk_size).max(4)
        } else {
            4
        };
        FileChunkPolicy {
            chunk_size,
            max_requests,
            download_connections: connections,
        }
    }

    pub fn plan_chunks(&self, total_bytes: u64, is_stream: bool) -> Vec<ChunkPlanItem> {
        if total_bytes == 0 {
            return Vec::new();
        }
        let chunk_size = if total_bytes <= 10 * 1024 * 1024 || is_stream {
            SMALL_CHUNK_SIZE
        } else {
            LARGE_CHUNK_SIZE
        };
        let count = total_bytes.div_ceil(chunk_size);
        let mut plan = Vec::with_capacity(count as usize);
        for idx in 0..count {
            let offset = idx * chunk_size;
            let len = (total_bytes - offset).min(chunk_size) as u32;
            plan.push(ChunkPlanItem {
                index: idx as u32,
                offset,
                size: len,
                is_head_prefetch: is_stream && idx < 4,
            });
        }
        plan
    }

    pub fn write_chunk_with_resume(
        &self,
        file_id: i64,
        part_path: &str,
        total_bytes: u64,
        chunk_index: u32,
        offset: u64,
        data: &[u8],
    ) -> RustResult<FileTransferProgress> {
        let meta_path = format!("{}.rmeta", part_path);
        let transfer = self.transfers.entry(file_id).or_insert_with(|| {
            Arc::new(ActiveTransfer {
                total_bytes,
                downloaded_bytes: AtomicU64::new(load_completed_bytes(&meta_path)),
                canceled: AtomicBool::new(false),
                completed: AtomicBool::new(false),
                part_path: part_path.to_string(),
                meta_path: meta_path.clone(),
            })
        }).clone();

        if transfer.canceled.load(Ordering::Relaxed) {
            return Ok(FileTransferProgress {
                file_id,
                downloaded_bytes: transfer.downloaded_bytes.load(Ordering::Relaxed),
                total_bytes,
                completed: false,
                canceled: true,
            });
        }

        if let Some(parent) = Path::new(part_path).parent() {
            if !parent.as_os_str().is_empty() {
                std::fs::create_dir_all(parent)?;
            }
        }
        let mut f = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .open(part_path)?;
        if total_bytes > 0 {
            let current_len = f.metadata()?.len();
            if current_len < total_bytes {
                f.set_len(total_bytes)?;
            }
        }
        f.seek(SeekFrom::Start(offset))?;
        f.write_all(data)?;
        f.flush()?;

        mark_chunk_done(&transfer.meta_path, chunk_index, data.len() as u64)?;
        let done_bytes = transfer
            .downloaded_bytes
            .fetch_add(data.len() as u64, Ordering::SeqCst)
            + data.len() as u64;
        let clamped = if total_bytes > 0 {
            done_bytes.min(total_bytes)
        } else {
            done_bytes
        };
        let is_complete = total_bytes > 0 && clamped >= total_bytes;
        if is_complete {
            transfer.completed.store(true, Ordering::SeqCst);
            emit_notification(self.account, 1005, file_id, clamped as i64, "file_completed");
        } else {
            emit_notification(self.account, 1006, file_id, clamped as i64, "file_progress");
        }

        Ok(FileTransferProgress {
            file_id,
            downloaded_bytes: clamped,
            total_bytes,
            completed: is_complete,
            canceled: false,
        })
    }

    pub fn is_chunk_downloaded(&self, part_path: &str, chunk_index: u32) -> bool {
        let meta_path = format!("{}.rmeta", part_path);
        read_chunk_bitset(&meta_path)
            .get(chunk_index as usize / 8)
            .map(|b| (b & (1 << (chunk_index % 8))) != 0)
            .unwrap_or(false)
    }

    pub fn finalize_download(&self, file_id: i64, final_path: &str) -> RustResult<()> {
        let Some((_, transfer)) = self.transfers.remove(&file_id) else {
            return Err(RustGramError::Io {
                reason: format!("Transfer {} not found", file_id),
            });
        };
        if Path::new(&transfer.part_path).exists() {
            std::fs::rename(&transfer.part_path, final_path)?;
        }
        if Path::new(&transfer.meta_path).exists() {
            let _ = std::fs::remove_file(&transfer.meta_path);
        }
        Ok(())
    }

    pub fn start_parallel_dc_download(
        &self,
        engine: Arc<MtprotoEngine>,
        file_id: i64,
        dc_id: i32,
        location_tl: Vec<u8>,
        part_path: String,
        total_bytes: u64,
        is_stream: bool,
    ) -> RustResult<()> {
        let chunks = self.plan_chunks(total_bytes, is_stream);
        let sem = self.semaphore_for_dc(dc_id);
        let rt = tokio_runtime()?;
        let part_arc = Arc::new(part_path);
        let loc_arc = Arc::new(location_tl);
        let meta_path = format!("{}.rmeta", part_arc);
        let transfer = self.transfers.entry(file_id).or_insert_with(|| {
            Arc::new(ActiveTransfer {
                total_bytes,
                downloaded_bytes: AtomicU64::new(load_completed_bytes(&meta_path)),
                canceled: AtomicBool::new(false),
                completed: AtomicBool::new(false),
                part_path: part_arc.as_ref().clone(),
                meta_path,
            })
        }).clone();

        let account = self.account;
        rt.spawn(async move {
            let mut handles = Vec::with_capacity(chunks.len());
            for chunk in chunks {
                if transfer.canceled.load(Ordering::Relaxed) {
                    break;
                }
                let sem_c = Arc::clone(&sem);
                let eng_c = Arc::clone(&engine);
                let loc_c = Arc::clone(&loc_arc);
                let part_c = Arc::clone(&part_arc);
                let tr_c = Arc::clone(&transfer);
                let prio = if chunk.is_head_prefetch {
                    TaskPriority::Critical
                } else if is_stream {
                    TaskPriority::High
                } else {
                    TaskPriority::Background
                };

                let handle = tokio::spawn(async move {
                    throttle_for_priority(prio).await;
                    let Ok(_permit) = sem_c.acquire().await else {
                        return;
                    };
                    if tr_c.canceled.load(Ordering::Relaxed) {
                        return;
                    }
                    let req_tl = build_upload_get_file(&loc_c, chunk.offset as i64, chunk.size as i32, true);
                    if let Ok(resp) = eng_c.send_encrypted_request(dc_id, prio, req_tl) {
                        if let Ok(mut f) = OpenOptions::new().create(true).write(true).open(part_c.as_ref()) {
                            if f.seek(SeekFrom::Start(chunk.offset)).is_ok() {
                                let _ = f.write_all(&resp);
                                let _ = mark_chunk_done(&tr_c.meta_path, chunk.index, resp.len() as u64);
                                let done = tr_c.downloaded_bytes.fetch_add(resp.len() as u64, Ordering::SeqCst) + resp.len() as u64;
                                emit_notification(account, 1006, file_id, done as i64, "file_progress");
                            }
                        }
                    }
                });
                handles.push(handle);
            }
            for h in handles {
                let _ = h.await;
            }
            if !transfer.canceled.load(Ordering::Relaxed) {
                transfer.completed.store(true, Ordering::SeqCst);
                emit_notification(account, 1005, file_id, total_bytes as i64, "file_completed");
            }
        });
        Ok(())
    }

    pub fn cancel_transfer(&self, file_id: i64) {
        if let Some(tr) = self.transfers.get(&file_id) {
            tr.canceled.store(true, Ordering::SeqCst);
        }
    }

    pub fn get_progress(&self, file_id: i64) -> Option<FileTransferProgress> {
        self.transfers.get(&file_id).map(|tr| FileTransferProgress {
            file_id,
            downloaded_bytes: tr.downloaded_bytes.load(Ordering::Relaxed),
            total_bytes: tr.total_bytes,
            completed: tr.completed.load(Ordering::Relaxed),
            canceled: tr.canceled.load(Ordering::Relaxed),
        })
    }
}

fn read_chunk_bitset(meta_path: &str) -> Vec<u8> {
    let Ok(mut f) = File::open(meta_path) else {
        return Vec::new();
    };
    let mut buf = Vec::new();
    if f.read_to_end(&mut buf).is_err() || buf.len() <= 8 {
        return Vec::new();
    }
    buf[8..].to_vec()
}

fn load_completed_bytes(meta_path: &str) -> u64 {
    let Ok(mut f) = File::open(meta_path) else {
        return 0;
    };
    let mut hdr = [0u8; 8];
    if f.read_exact(&mut hdr).is_err() {
        return 0;
    }
    u64::from_le_bytes(hdr)
}

fn mark_chunk_done(meta_path: &str, chunk_index: u32, bytes_written: u64) -> RustResult<()> {
    let mut data = if Path::new(meta_path).exists() {
        std::fs::read(meta_path)?
    } else {
        vec![0u8; 8]
    };
    if data.len() < 8 {
        data.resize(8, 0);
    }
    let prev = u64::from_le_bytes([
        data[0], data[1], data[2], data[3], data[4], data[5], data[6], data[7],
    ]);
    let next = prev.saturating_add(bytes_written);
    data[0..8].copy_from_slice(&next.to_le_bytes());
    let byte_idx = 8 + (chunk_index as usize / 8);
    if data.len() <= byte_idx {
        data.resize(byte_idx + 1, 0);
    }
    data[byte_idx] |= 1u8 << (chunk_index % 8);
    std::fs::write(meta_path, &data)?;
    Ok(())
}
