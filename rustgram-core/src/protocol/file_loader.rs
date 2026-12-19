use crate::error::{RustGramError, RustResult};
use crate::mtproto::MtprotoEngine;
use crate::runtime::{emit_notification, throttle_for_priority, tokio_runtime, TaskPriority};
use crate::tl::build_upload_get_file;
use dashmap::DashMap;
use std::fs::OpenOptions;
use std::io::{Seek, SeekFrom, Write};
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use tokio::sync::Semaphore;

const SMALL_CHUNK_SIZE: u64 = 128 * 1024;
const LARGE_CHUNK_SIZE: u64 = 512 * 1024;
const MAX_DOWNLOAD_WORKERS: usize = 6;
const MAX_TRACKED_TRANSFERS: usize = 256;
const META_FLUSH_CHUNK_INTERVAL: u32 = 8;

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

struct DownloadMetaState {
    completed_bytes: u64,
    bitset: Vec<u8>,
    dirty_chunks: u32,
}

impl DownloadMetaState {
    fn load(meta_path: &str) -> Self {
        let Ok(raw) = std::fs::read(meta_path) else {
            return Self {
                completed_bytes: 0,
                bitset: Vec::new(),
                dirty_chunks: 0,
            };
        };
        if raw.len() < 8 {
            return Self {
                completed_bytes: 0,
                bitset: Vec::new(),
                dirty_chunks: 0,
            };
        }
        let completed_bytes = u64::from_le_bytes([
            raw[0], raw[1], raw[2], raw[3], raw[4], raw[5], raw[6], raw[7],
        ]);
        Self {
            completed_bytes,
            bitset: raw[8..].to_vec(),
            dirty_chunks: 0,
        }
    }

    fn record_chunk(&mut self, chunk_index: u32, bytes_written: u64) {
        let byte_idx = (chunk_index as usize) / 8;
        if self.bitset.len() <= byte_idx {
            self.bitset.resize(byte_idx + 1, 0);
        }
        let mask = 1u8 << (chunk_index % 8);
        if (self.bitset[byte_idx] & mask) == 0 {
            self.bitset[byte_idx] |= mask;
            self.completed_bytes = self.completed_bytes.saturating_add(bytes_written);
            self.dirty_chunks = self.dirty_chunks.saturating_add(1);
        }
    }

    fn flush_to_disk(&mut self, meta_path: &str) -> RustResult<()> {
        let mut out = Vec::with_capacity(8 + self.bitset.len());
        out.extend_from_slice(&self.completed_bytes.to_le_bytes());
        out.extend_from_slice(&self.bitset);
        let tmp_path = format!("{meta_path}.tmp");
        std::fs::write(&tmp_path, &out)?;
        std::fs::rename(&tmp_path, meta_path)?;
        self.dirty_chunks = 0;
        Ok(())
    }
}

struct ActiveTransfer {
    total_bytes: u64,
    downloaded_bytes: AtomicU64,
    canceled: AtomicBool,
    completed: AtomicBool,
    part_path: String,
    meta_path: String,
    meta: StdMutex<DownloadMetaState>,
    write_lock: StdMutex<()>,
}

impl ActiveTransfer {
    fn record_chunk_and_flush(
        &self,
        chunk_index: u32,
        bytes_written: u64,
        force_flush: bool,
    ) -> RustResult<u64> {
        let mut meta = self.meta.lock().unwrap_or_else(|e| e.into_inner());
        meta.record_chunk(chunk_index, bytes_written);
        if force_flush || meta.dirty_chunks >= META_FLUSH_CHUNK_INTERVAL {
            meta.flush_to_disk(&self.meta_path)?;
        }
        let total = meta.completed_bytes;
        self.downloaded_bytes.store(total, Ordering::SeqCst);
        Ok(total)
    }
}

pub struct ParallelFileLoader {
    account: i32,
    transfers: DashMap<i64, Arc<ActiveTransfer>>,
    dc_semaphores: DashMap<i32, Arc<Semaphore>>,
}

impl ParallelFileLoader {
    fn get_or_create_transfer(
        &self,
        file_id: i64,
        part_path: &str,
        total_bytes: u64,
        meta_path: &str,
    ) -> Arc<ActiveTransfer> {
        if self.transfers.len() >= MAX_TRACKED_TRANSFERS && !self.transfers.contains_key(&file_id) {
            self.transfers.retain(|_, tr| {
                !tr.completed.load(Ordering::Relaxed) && !tr.canceled.load(Ordering::Relaxed)
            });
        }
        self.transfers
            .entry(file_id)
            .or_insert_with(|| {
                let meta_state = DownloadMetaState::load(meta_path);
                let initial_bytes = meta_state.completed_bytes;
                Arc::new(ActiveTransfer {
                    total_bytes,
                    downloaded_bytes: AtomicU64::new(initial_bytes),
                    canceled: AtomicBool::new(false),
                    completed: AtomicBool::new(false),
                    part_path: part_path.to_string(),
                    meta_path: meta_path.to_string(),
                    meta: StdMutex::new(meta_state),
                    write_lock: StdMutex::new(()),
                })
            })
            .clone()
    }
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
        let transfer = self.get_or_create_transfer(file_id, part_path, total_bytes, &meta_path);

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
        {
            let _guard = transfer.write_lock.lock().unwrap_or_else(|e| e.into_inner());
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
        }

        let done_bytes = transfer.record_chunk_and_flush(chunk_index, data.len() as u64, true)?;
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
        let transfer = self.get_or_create_transfer(file_id, part_arc.as_ref(), total_bytes, &meta_path);

        let account = self.account;
        rt.spawn(async move {
            let chunks = Arc::new(chunks);
            let next_idx = Arc::new(AtomicUsize::new(0));
            let worker_count = chunks.len().min(MAX_DOWNLOAD_WORKERS).max(1);
            let mut handles = Vec::with_capacity(worker_count);
            for _ in 0..worker_count {
                let sem_c = Arc::clone(&sem);
                let eng_c = Arc::clone(&engine);
                let loc_c = Arc::clone(&loc_arc);
                let part_c = Arc::clone(&part_arc);
                let tr_c = Arc::clone(&transfer);
                let chunks_c = Arc::clone(&chunks);
                let cursor = Arc::clone(&next_idx);
                let handle = tokio::spawn(async move {
                    loop {
                        if tr_c.canceled.load(Ordering::Relaxed) {
                            break;
                        }
                        let idx = cursor.fetch_add(1, Ordering::Relaxed);
                        let Some(chunk) = chunks_c.get(idx) else {
                            break;
                        };
                        let prio = if chunk.is_head_prefetch {
                            TaskPriority::Critical
                        } else if is_stream {
                            TaskPriority::High
                        } else {
                            TaskPriority::Background
                        };
                        throttle_for_priority(prio).await;
                        let Ok(_permit) = sem_c.acquire().await else {
                            break;
                        };
                        if tr_c.canceled.load(Ordering::Relaxed) {
                            break;
                        }
                        let req_tl = build_upload_get_file(&loc_c, chunk.offset as i64, chunk.size as i32, true);
                        if let Ok(resp) = eng_c.send_encrypted_request(dc_id, prio, req_tl) {
                            let write_ok = {
                                let _guard = tr_c.write_lock.lock().unwrap_or_else(|e| e.into_inner());
                                OpenOptions::new()
                                    .create(true)
                                    .write(true)
                                    .open(part_c.as_ref())
                                    .and_then(|mut f| {
                                        f.seek(SeekFrom::Start(chunk.offset))?;
                                        f.write_all(&resp)
                                    })
                                    .is_ok()
                            };
                            if write_ok {
                                if let Ok(done) = tr_c.record_chunk_and_flush(
                                    chunk.index,
                                    resp.len() as u64,
                                    false,
                                ) {
                                    emit_notification(
                                        account,
                                        1006,
                                        file_id,
                                        done as i64,
                                        "file_progress",
                                    );
                                }
                            }
                        }
                    }
                });
                handles.push(handle);
            }
            for h in handles {
                let _ = h.await;
            }
            {
                let mut meta = transfer.meta.lock().unwrap_or_else(|e| e.into_inner());
                if meta.dirty_chunks > 0 {
                    let _ = meta.flush_to_disk(&transfer.meta_path);
                }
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
    DownloadMetaState::load(meta_path).bitset
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn meta_state_tracks_unique_chunks_and_flushes_atomically() {
        let dir = std::env::temp_dir().join(format!(
            "rustgram-file-loader-test-{}",
            std::process::id()
        ));
        let _ = std::fs::create_dir_all(&dir);
        let meta_path = dir.join("test.part.rmeta");
        let meta_str = meta_path.to_string_lossy().into_owned();
        let _ = std::fs::remove_file(&meta_path);

        let mut state = DownloadMetaState::load(&meta_str);
        for idx in 0..16u32 {
            state.record_chunk(idx, 1024);
            // Duplicate chunk completion must not double-count bytes.
            state.record_chunk(idx, 1024);
        }
        state.flush_to_disk(&meta_str).expect("flush meta");

        let reloaded = DownloadMetaState::load(&meta_str);
        assert_eq!(reloaded.completed_bytes, 16 * 1024);
        assert_eq!(reloaded.bitset, vec![0xFF, 0xFF]);

        let _ = std::fs::remove_file(&meta_path);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
