use crate::error::{RustGramError, RustResult};
use crate::mtproto::MtprotoEngine;
use crate::net_core::CancelToken;
use crate::runtime::{emit_event, throttle_for_priority, tokio_runtime, RustCoreEvent, TaskPriority};
use crate::tl::{build_upload_get_file, TlReader};
use dashmap::DashMap;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap};
use std::fs::{File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock, Weak};
use tokio::sync::Semaphore;
use tokio::task::JoinSet;

const SMALL_CHUNK_SIZE: u64 = 128 * 1024;
const LARGE_CHUNK_SIZE: u64 = 512 * 1024;
const MAX_IN_FLIGHT_CHUNKS: usize = 12;
const METADATA_HEADER_LEN: u64 = 64;

#[derive(Clone, Debug, PartialEq, Eq)]
struct TransferIdentity {
    file_id: i64,
    // The direct chunk API has no remote location. It must not lend its cached
    // chunks to a DC download whose source it cannot verify.
    remote: Option<[u8; 32]>,
}

impl TransferIdentity {
    fn direct(file_id: i64) -> Self { Self { file_id, remote: None } }

    fn remote(file_id: i64, dc_id: i32, location_tl: &[u8]) -> Self {
        let mut hash = Sha256::new();
        hash.update(b"RustGram file source v1");
        hash.update(dc_id.to_le_bytes());
        hash.update(location_tl);
        Self { file_id, remote: Some(hash.finalize().into()) }
    }
}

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
    identity: TransferIdentity,
    total_bytes: u64,
    downloaded_bytes: AtomicU64,
    canceled: AtomicBool,
    network_cancel: Mutex<CancelToken>,
    completed: AtomicBool,
    running: AtomicBool,
    finalized: AtomicBool,
    part_path: String,
    meta_path: String,
    // Serialize data/metadata commits and finalization, including retry writes.
    chunks: Mutex<CompletedChunks>,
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
            .or_insert_with(|| Arc::new(Semaphore::new(MAX_IN_FLIGHT_CHUNKS)))
            .clone()
    }

    fn transfer_for(&self, part_path: &str, total_bytes: u64, identity: TransferIdentity)
        -> RustResult<Arc<ActiveTransfer>>
    {
        let path = partial_path(part_path, true)?;
        let part_path = path.to_str().ok_or_else(|| RustGramError::InvalidArgument {
            reason: "Partial file path is not UTF-8".into(),
        })?.to_owned();
        let entry = self.transfers.entry(identity.file_id);
        match entry {
            dashmap::mapref::entry::Entry::Occupied(entry) => {
                let transfer = entry.get();
                if transfer.part_path != part_path || transfer.total_bytes != total_bytes || transfer.identity != identity {
                    return Err(RustGramError::InvalidArgument {
                        reason: "File ID already belongs to a different transfer or source".into(),
                    });
                }
                Ok(Arc::clone(transfer))
            }
            dashmap::mapref::entry::Entry::Vacant(entry) => {
                // Serialize registration across loaders/accounts too. Weak refs
                // keep ownership while in-flight workers can still write, but
                // release it when the last transfer reference is dropped.
                static PATH_OWNERS: OnceLock<Mutex<HashMap<PathBuf, Weak<ActiveTransfer>>>> = OnceLock::new();
                let mut owners = PATH_OWNERS.get_or_init(|| Mutex::new(HashMap::new())).lock()
                    .map_err(|_| RustGramError::Io { reason: "Partial path ownership lock poisoned".into() })?;
                owners.retain(|_, owner| owner.strong_count() > 0);
                if owners.contains_key(&path) {
                    return Err(RustGramError::InvalidArgument { reason: "Partial path already owned by an active transfer".into() });
                }
                let meta_path = format!("{part_path}.rmeta");
                let chunks = load_chunks(&meta_path, &part_path, self.account, total_bytes, &identity)?;
                let downloaded = chunks.values().map(|(_, len)| len).sum::<u64>();
                let transfer = Arc::new(ActiveTransfer {
                    identity,
                    total_bytes,
                    downloaded_bytes: AtomicU64::new(downloaded),
                    canceled: AtomicBool::new(false),
                    network_cancel: Mutex::new(CancelToken::new()),
                    completed: AtomicBool::new(downloaded == total_bytes),
                    running: AtomicBool::new(false),
                    finalized: AtomicBool::new(false),
                    part_path,
                    meta_path,
                    chunks: Mutex::new(chunks),
                });
                owners.insert(path, Arc::downgrade(&transfer));
                entry.insert(Arc::clone(&transfer));
                Ok(transfer)
            }
        }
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
        let connections = if is_premium { 8 } else { 4 };
        let byte_budget = if is_premium { 16 * 1024 * 1024 } else { 8 * 1024 * 1024 };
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
        // Telegram supports files up to 4 GiB. Bound allocations for untrusted
        // JNI sizes (a negative Java long otherwise becomes an enormous u64).
        if total_bytes > 4 * 1024 * 1024 * 1024 {
            return Vec::new();
        }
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
        validate_chunk(total_bytes, offset, data.len() as u64)?;
        let transfer = self.transfer_for(part_path, total_bytes, TransferIdentity::direct(file_id))?;
        write_transfer_chunk(self.account, file_id, &transfer, chunk_index, offset, data, false)
    }

    pub fn is_chunk_downloaded(&self, part_path: &str, chunk_index: u32) -> bool {
        let Ok(path) = partial_path(part_path, false) else { return false; };
        let meta_path = format!("{}.rmeta", part_path);
        for transfer in &self.transfers {
            if Path::new(&transfer.part_path) == path.as_path() {
                return transfer.chunks.lock().map(|mut chunks|
                    validate_backing(&transfer, &mut chunks).is_ok() && chunks.contains_key(&chunk_index)).unwrap_or(false);
            }
        }
        read_metadata(&meta_path, part_path, self.account, None, None)
            .map(|(_, chunks)| chunks.contains_key(&chunk_index))
            .unwrap_or(false)
    }

    pub fn finalize_download(&self, file_id: i64, final_path: &str) -> RustResult<()> {
        let entry = match self.transfers.entry(file_id) {
            dashmap::mapref::entry::Entry::Occupied(entry) => entry,
            dashmap::mapref::entry::Entry::Vacant(_) => return Err(RustGramError::Io {
                reason: format!("Transfer {} not found", file_id),
            }),
        };
        let transfer = entry.get();
        let mut _chunks = transfer.chunks.lock().map_err(|_| RustGramError::Io {
            reason: "Transfer lock poisoned".into(),
        })?;
        validate_backing(transfer, &mut _chunks)?;
        if transfer.canceled.load(Ordering::SeqCst) || !transfer.completed.load(Ordering::SeqCst) {
            return Err(RustGramError::Io {
                reason: "Cannot finalize an incomplete or canceled transfer".into(),
            });
        }
        // Keep the transfer registered on failure so finalization can be retried.
        std::fs::rename(&transfer.part_path, final_path)?;
        transfer.finalized.store(true, Ordering::SeqCst);
        // Late in-flight commits must not recreate the partial file after rename.
        transfer.canceled.store(true, Ordering::SeqCst);
        if Path::new(&transfer.meta_path).exists() {
            let _ = std::fs::remove_file(&transfer.meta_path);
        }
        // Expose a usable file only after rename succeeds. Queue this notification
        // before releasing the id to a possible new transfer.
        emit_event(RustCoreEvent {
            account: self.account, notification_id: 1008, arg0: file_id,
            arg1: transfer.total_bytes as i64, payload: final_path.as_bytes().to_vec(),
            tag: "file_finalized".into(),
        });
        drop(_chunks);
        entry.remove();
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
        let mut chunks = self.plan_chunks(total_bytes, is_stream);
        if chunks.is_empty() {
            return Err(RustGramError::InvalidArgument {
                reason: "Download size must be between 1 byte and 4 GiB".into(),
            });
        }
        if engine.account() != self.account {
            return Err(RustGramError::InvalidArgument { reason: "Download account mismatch".into() });
        }
        let sem = self.semaphore_for_dc(dc_id);
        let rt = tokio_runtime()?;
        let transfer = self.transfer_for(&part_path, total_bytes, TransferIdentity::remote(file_id, dc_id, &location_tl))?;
        let loc_arc = Arc::new(location_tl);
        let mut committed = transfer.chunks.lock().map_err(|_| RustGramError::Io { reason: "Transfer lock poisoned".into() })?;
        prepare_download_plan(&transfer, &mut committed, &mut chunks)?;
        if transfer.finalized.load(Ordering::SeqCst) {
            return Err(RustGramError::InvalidArgument { reason: "Download already finalized".into() });
        }
        if transfer.running.swap(true, Ordering::SeqCst) {
            return Err(RustGramError::InvalidArgument { reason: "Download already running".into() });
        }
        transfer.canceled.store(false, Ordering::SeqCst);
        // A resumed transfer gets a fresh token. Earlier tasks keep the old one.
        let cancel = CancelToken::new();
        *transfer.network_cancel.lock().unwrap_or_else(|e| e.into_inner()) = cancel.clone();
        if transfer.completed.load(Ordering::SeqCst) {
            transfer.running.store(false, Ordering::SeqCst);
            emit_event(transfer_event(self.account, file_id, total_bytes, total_bytes));
            drop(committed);
            return Ok(());
        }
        drop(committed);

        let account = self.account;
        rt.spawn(async move {
            let _running = RunningDownload(Arc::clone(&transfer));
            let mut handles = JoinSet::new();
            let mut first_error = None;
            for chunk in chunks {
                if transfer.canceled.load(Ordering::Relaxed) {
                    break;
                }
                // Backpressure before spawning, instead of allocating one task
                // and one retained response per chunk of a multi-gigabyte file.
                record_chunk_result(wait_for_chunk_slot(&mut handles).await, &mut first_error);
                if first_error.is_some() { break; }
                let sem_c = Arc::clone(&sem);
                let eng_c = Arc::clone(&engine);
                let loc_c = Arc::clone(&loc_arc);
                let tr_c = Arc::clone(&transfer);
                let prio = if chunk.is_head_prefetch {
                    TaskPriority::Critical
                } else if is_stream {
                    TaskPriority::High
                } else {
                    TaskPriority::Background
                };
                let token = cancel.clone();
                handles.spawn(async move {
                    let _permit = tokio::select! {
                        biased;
                        _ = token.cancelled() => return Ok(()),
                        result = async {
                            throttle_for_priority(prio).await;
                            sem_c.acquire().await
                        } => result.map_err(|_| RustGramError::Network {
                            reason: "Download semaphore closed".into(),
                        })?,
                    };
                    // getFile limits must be aligned; the last response may be
                    // shorter. CDN redirects require their own verified path.
                    let limit = if total_bytes <= 10 * 1024 * 1024 || is_stream { SMALL_CHUNK_SIZE } else { LARGE_CHUNK_SIZE };
                    let req_tl = build_upload_get_file(&loc_c, chunk.offset as i64, limit as i32, false);
                    // The async socket is owned by this task. Only file I/O and
                    // decoding need the blocking pool, even on a slow network.
                    let resp = eng_c.send_encrypted_request_async(dc_id, prio, req_tl, &token).await?;
                    if token.is_cancelled() { return Ok(()); }
                    tokio::task::spawn_blocking(move || -> RustResult<()> {
                        let data = decode_file_response(&resp, chunk.size as usize)?;
                        write_transfer_chunk(account, file_id, &tr_c, chunk.index, chunk.offset, &data, true)?;
                        Ok(())
                    }).await.map_err(|error| RustGramError::Io { reason: format!("Chunk worker failed: {error}") })?
                });
            }
            while !handles.is_empty() {
                if first_error.is_some() { cancel.cancel(); }
                record_chunk_result(handles.join_next().await, &mut first_error);
            }
            if let Some(error) = first_error {
                if !transfer.canceled.load(Ordering::SeqCst) {
                    transfer.completed.store(false, Ordering::SeqCst);
                    emit_event(RustCoreEvent {
                        account, notification_id: 1007, arg0: file_id,
                        arg1: transfer.downloaded_bytes.load(Ordering::SeqCst) as i64,
                        payload: error.to_string().into_bytes(), tag: "file_failed".into(),
                    });
                }
            }
            // Only successful non-overlapping chunk commits can mark completion.
        });
        Ok(())
    }

    pub fn cancel_transfer(&self, file_id: i64) {
        if let Some(tr) = self.transfers.get(&file_id) {
            if let Ok(_chunks) = tr.chunks.lock() {
                tr.canceled.store(true, Ordering::SeqCst);
                tr.network_cancel.lock().unwrap_or_else(|e| e.into_inner()).cancel();
            }
        }
    }

    pub fn get_progress(&self, file_id: i64) -> Option<FileTransferProgress> {
        self.transfers.get(&file_id).map(|tr| {
            if let Ok(mut chunks) = tr.chunks.lock() { let _ = validate_backing(&tr, &mut chunks); }
            progress(file_id, &tr)
        })
    }
}

struct RunningDownload(Arc<ActiveTransfer>);

impl Drop for RunningDownload {
    fn drop(&mut self) { self.0.running.store(false, Ordering::SeqCst); }
}

async fn wait_for_chunk_slot<T: 'static>(handles: &mut JoinSet<T>) -> Option<Result<T, tokio::task::JoinError>> {
    if handles.len() >= MAX_IN_FLIGHT_CHUNKS {
        handles.join_next().await
    } else {
        None
    }
}

fn record_chunk_result(result: Option<Result<RustResult<()>, tokio::task::JoinError>>,
    first_error: &mut Option<RustGramError>) {
    let error = match result {
        Some(Ok(Ok(()))) | None => return,
        Some(Ok(Err(error))) => error,
        Some(Err(error)) => RustGramError::Io { reason: format!("Chunk task failed: {error}") },
    };
    if first_error.is_none() { *first_error = Some(error); }
}

fn validate_resume_plan(committed: &CompletedChunks, plan: &[ChunkPlanItem]) -> RustResult<()> {
    if committed.iter().any(|(&index, &(offset, len))| {
        plan.get(index as usize).map_or(true, |chunk|
            chunk.index != index || chunk.offset != offset || u64::from(chunk.size) != len)
    }) {
        return Err(RustGramError::InvalidArgument {
            reason: "Resume chunk ranges do not match the requested download plan".into(),
        });
    }
    Ok(())
}

#[derive(Default)]
struct CompletedChunks {
    entries: BTreeMap<u32, (u64, u64)>,
    ranges: BTreeMap<u64, u64>,
    backing_invalid: bool,
}

impl std::ops::Deref for CompletedChunks {
    type Target = BTreeMap<u32, (u64, u64)>;
    fn deref(&self) -> &Self::Target { &self.entries }
}

impl CompletedChunks {
    fn new() -> Self { Self::default() }
    fn overlaps(&self, offset: u64, len: u64) -> bool {
        self.ranges.range(..offset + len).next_back().is_some_and(|(_, &end)| end > offset)
    }
    fn insert(&mut self, index: u32, range: (u64, u64)) -> Option<(u64, u64)> {
        let previous = self.entries.insert(index, range);
        self.ranges.insert(range.0, range.0 + range.1);
        previous
    }
    fn remove(&mut self, index: &u32) {
        if let Some((offset, _)) = self.entries.remove(index) { self.ranges.remove(&offset); }
    }
}

fn partial_path(part_path: &str, create_parent: bool) -> RustResult<PathBuf> {
    let path = Path::new(part_path);
    let file_name = path.file_name().ok_or_else(|| RustGramError::InvalidArgument {
        reason: "Partial path must have a filename".into(),
    })?;
    let parent = path.parent().filter(|parent| !parent.as_os_str().is_empty()).unwrap_or(Path::new("."));
    if create_parent { std::fs::create_dir_all(parent)?; }
    let path = std::fs::canonicalize(parent)?.join(file_name);
    // Reject symlink aliases so two IDs cannot acquire the same backing file
    // under two different names. Parent aliases have already been resolved.
    match std::fs::symlink_metadata(&path) {
        Ok(metadata) if !metadata.file_type().is_file() => return Err(RustGramError::InvalidArgument {
            reason: "Partial path must refer to a regular file".into(),
        }),
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => return Err(error.into()),
        _ => {},
    }
    Ok(path)
}

fn validate_backing(transfer: &ActiveTransfer, chunks: &mut CompletedChunks) -> RustResult<()> {
    if transfer.finalized.load(Ordering::SeqCst) {
        return Err(RustGramError::Io { reason: "Partial file already finalized".into() });
    }
    if !chunks.backing_invalid && !chunks.is_empty() {
        chunks.backing_invalid = std::fs::symlink_metadata(&transfer.part_path)
            .map_or(true, |metadata| !metadata.file_type().is_file() || metadata.len() != transfer.total_bytes);
    }
    if chunks.backing_invalid {
        // Once bytes have been lost, extending/recreating the file cannot make
        // this cached map valid again. Reject without modifying either file.
        transfer.completed.store(false, Ordering::SeqCst);
        transfer.downloaded_bytes.store(0, Ordering::SeqCst);
        return Err(RustGramError::Io { reason: "Committed partial file is missing or has changed length".into() });
    }
    Ok(())
}

fn prepare_download_plan(
    transfer: &ActiveTransfer,
    committed: &mut CompletedChunks,
    plan: &mut Vec<ChunkPlanItem>,
) -> RustResult<()> {
    validate_backing(transfer, committed)?;
    validate_resume_plan(committed, plan)?;
    // The scheduler owns this plan until RunningDownload drops. A single
    // snapshot avoids a metadata syscall and blocking file lock per chunk on
    // Tokio workers. Every write still revalidates the backing file.
    plan.retain(|chunk| !committed.contains_key(&chunk.index));
    Ok(())
}

fn validate_chunk(total: u64, offset: u64, len: u64) -> RustResult<()> {
    if total == 0 || total > 4 * 1024 * 1024 * 1024 || len == 0
        || offset.checked_add(len).map_or(true, |end| end > total)
    {
        return Err(RustGramError::InvalidArgument { reason: "Chunk outside declared file bounds".into() });
    }
    Ok(())
}

fn progress(file_id: i64, transfer: &ActiveTransfer) -> FileTransferProgress {
    FileTransferProgress {
        file_id,
        downloaded_bytes: transfer.downloaded_bytes.load(Ordering::SeqCst),
        total_bytes: transfer.total_bytes,
        completed: transfer.completed.load(Ordering::SeqCst),
        canceled: transfer.canceled.load(Ordering::SeqCst),
    }
}

// 1005 means all chunks have been committed, including a complete resume.
// The caller can now finalize. Only 1008 carries the published file path.
fn transfer_event(account: i32, file_id: i64, done: u64, total: u64) -> RustCoreEvent {
    let complete = done == total;
    RustCoreEvent {
        account, notification_id: if complete { 1005 } else { 1006 },
        arg0: file_id, arg1: done as i64,
        payload: if complete { Vec::new() } else { total.to_le_bytes().to_vec() },
        tag: if complete { "file_completed" } else { "file_progress" }.into(),
    }
}

fn write_transfer_chunk(account: i32, file_id: i64, transfer: &ActiveTransfer,
    index: u32, offset: u64, data: &[u8], from_scheduler: bool) -> RustResult<FileTransferProgress>
{
    let len = data.len() as u64;
    validate_chunk(transfer.total_bytes, offset, len)?;
    let mut chunks = transfer.chunks.lock().map_err(|_| RustGramError::Io { reason: "Transfer lock poisoned".into() })?;
    if !from_scheduler && transfer.running.load(Ordering::SeqCst) {
        return Err(RustGramError::InvalidArgument {
            reason: "Direct chunk writes cannot modify a running download plan".into(),
        });
    }
    validate_backing(transfer, &mut chunks)?;
    if transfer.identity.file_id != file_id {
        return Err(RustGramError::InvalidArgument { reason: "Chunk transfer identity mismatch".into() });
    }
    if transfer.canceled.load(Ordering::SeqCst) {
        return Ok(progress(file_id, transfer));
    }
    if let Some(&(old_offset, old_len)) = chunks.get(&index) {
        if (old_offset, old_len) != (offset, len) {
            return Err(RustGramError::InvalidArgument { reason: "Chunk index reused for a different range".into() });
        }
        // Network retries are idempotent and cannot overwrite committed bytes.
        transfer.completed.store(transfer.downloaded_bytes.load(Ordering::SeqCst) == transfer.total_bytes, Ordering::SeqCst);
        return Ok(progress(file_id, transfer));
    }
    if chunks.overlaps(offset, len) || chunks.len() >= 32768 {
        return Err(RustGramError::InvalidArgument { reason: "Overlapping file chunks".into() });
    }
    if let Some(parent) = Path::new(&transfer.part_path).parent() {
        if !parent.as_os_str().is_empty() { std::fs::create_dir_all(parent)?; }
    }
    // Do not silently recreate a partial file with committed ranges. The open
    // and handle-length check also cover removal/truncation after path validation.
    let mut file = OpenOptions::new().create(chunks.is_empty()).read(true).write(true).open(&transfer.part_path)?;
    if !chunks.is_empty() && file.metadata()?.len() != transfer.total_bytes {
        chunks.backing_invalid = true;
        validate_backing(transfer, &mut chunks)?;
    }
    // Truncate stale tails as well as extending short files.
    if file.metadata()?.len() != transfer.total_bytes { file.set_len(transfer.total_bytes)?; }
    file.seek(SeekFrom::Start(offset))?;
    file.write_all(data)?;
    file.flush()?;
    chunks.insert(index, (offset, len));
    if let Err(error) = save_chunk(&transfer.meta_path, account, transfer.total_bytes, &transfer.identity, chunks.len(), index, offset, len) {
        chunks.remove(&index);
        return Err(error);
    }
    let done = transfer.downloaded_bytes.fetch_add(len, Ordering::SeqCst) + len;
    let complete = done == transfer.total_bytes;
    transfer.completed.store(complete, Ordering::SeqCst);
    emit_event(transfer_event(account, file_id, done, transfer.total_bytes));
    Ok(progress(file_id, transfer))
}

// Journals predating RGM3 cannot establish transfer identity. Reject those
// records rather than attributing their bytes to a new file/source.
fn read_metadata(meta_path: &str, part_path: &str, account: i32, expected_total: Option<u64>, expected_identity: Option<&TransferIdentity>)
    -> Option<(u64, CompletedChunks)>
{
    let mut data = Vec::new();
    File::open(meta_path).ok()?.take(1024 * 1024 + 1).read_to_end(&mut data).ok()?;
    if data.len() < METADATA_HEADER_LEN as usize || data.len() > 1024 * 1024 || &data[..4] != b"RGM3" { return None; }
    let mut reader = TlReader::new(&data[4..]);
    if reader.read_i32().ok()? != account { return None; }
    let total = reader.read_i64().ok()? as u64;
    let file_id = reader.read_i64().ok()?;
    let remote_kind = reader.read_u32().ok()?;
    let remote_hash: [u8; 32] = reader.read_raw(32).ok()?.try_into().ok()?;
    let remote = match remote_kind {
        0 if remote_hash == [0; 32] => None,
        1 => Some(remote_hash),
        _ => return None,
    };
    let identity = TransferIdentity { file_id, remote };
    if expected_identity.is_some_and(|expected| expected != &identity) { return None; }
    if expected_total.is_some_and(|expected| expected != total)
        || total == 0 || total > 4 * 1024 * 1024 * 1024
        || std::fs::metadata(part_path).ok()?.len() != total { return None; }
    let count = reader.read_u32().ok()? as usize;
    if count == 0 || count > 32768 || count.checked_mul(20)? != reader.remaining() { return None; }
    let mut chunks = CompletedChunks::new();
    for _ in 0..count {
        let index = reader.read_u32().ok()?;
        let offset = reader.read_i64().ok()? as u64;
        let len = reader.read_i64().ok()? as u64;
        validate_chunk(total, offset, len).ok()?;
        if chunks.contains_key(&index) || chunks.overlaps(offset, len) { return None; }
        chunks.insert(index, (offset, len));
    }
    Some((total, chunks))
}

fn load_chunks(meta_path: &str, part_path: &str, account: i32, total: u64, identity: &TransferIdentity) -> RustResult<CompletedChunks> {
    match std::fs::symlink_metadata(meta_path) {
        Ok(metadata) if metadata.file_type().is_file() => {
            read_metadata(meta_path, part_path, account, Some(total), Some(identity))
                .map(|(_, chunks)| chunks).ok_or_else(|| RustGramError::Io {
                    reason: "Resume journal does not match the transfer identity or backing file".into(),
                })
        },
        Ok(_) => Err(RustGramError::Io { reason: "Resume journal is not a regular file".into() }),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
            if std::fs::metadata(part_path).map_or(false, |metadata| metadata.len() > 0) {
                return Err(RustGramError::Io { reason: "Existing partial file has no verifiable resume journal".into() });
            }
            Ok(CompletedChunks::default())
        },
        Err(error) => Err(error.into()),
    }
}

fn save_chunk(meta_path: &str, account: i32, total: u64, identity: &TransferIdentity, count: usize,
    index: u32, offset: u64, len: u64) -> RustResult<()> {
    // Fixed-size append journal: O(log n) range checks and O(1) metadata I/O
    // per chunk, capped at 32768 records (the 4 GiB streaming plan).
    // A torn record/count causes resume rejection. flush() is not
    // fsync: power-loss durability is deliberately not claimed by this API.
    let mut file = OpenOptions::new().create(true).write(true).open(meta_path)?;
    let previous_len = METADATA_HEADER_LEN + (count - 1) as u64 * 20;
    if count == 1 {
        file.set_len(0)?;
        file.write_all(b"RGM3")?;
        file.write_all(&account.to_le_bytes())?;
        file.write_all(&total.to_le_bytes())?;
        file.write_all(&identity.file_id.to_le_bytes())?;
        file.write_all(&u32::from(identity.remote.is_some()).to_le_bytes())?;
        file.write_all(&identity.remote.unwrap_or([0; 32]))?;
        file.write_all(&0u32.to_le_bytes())?;
    }
    file.set_len(previous_len)?;
    file.seek(SeekFrom::Start(previous_len))?;
    file.write_all(&index.to_le_bytes())?;
    file.write_all(&offset.to_le_bytes())?;
    file.write_all(&len.to_le_bytes())?;
    file.seek(SeekFrom::Start(METADATA_HEADER_LEN - 4))?;
    file.write_all(&(count as u32).to_le_bytes())?;
    file.flush()?;
    Ok(())
}

fn decode_file_response(response: &[u8], expected_len: usize) -> RustResult<Vec<u8>> {
    let mut reader = TlReader::new(response);
    let mut constructor = reader.read_u32()?;
    if constructor == 0xf35c6d01 { // rpc_result
        reader.read_i64()?;
        constructor = reader.read_u32()?;
    }
    if constructor != 0x096a18d5 { // upload.file
        return Err(RustGramError::Protocol { reason: "Expected upload.file response".into() });
    }
    // storage.FileType is a constructor-only union; reject unknown variants.
    if !matches!(reader.read_u32()?, 0xaa963b05 | 0x40bc6f52 | 0x007efe0e | 0xcae1aadf
        | 0x0a4f63c0 | 0xae1e508d | 0x528a0677 | 0x4b09ebbc | 0xb3cea0e4 | 0x1081464c) {
        return Err(RustGramError::Protocol { reason: "Unknown storage.FileType".into() });
    }
    reader.read_i32()?; // mtime
    let bytes = reader.read_bytes()?;
    if bytes.len() != expected_len || reader.remaining() != 0 {
        return Err(RustGramError::Protocol { reason: "Unexpected file chunk length".into() });
    }
    Ok(bytes)
}

#[cfg(test)]
mod regression_tests {
    use super::*;
    use crate::tl::TlWriter;
    use std::path::PathBuf;
    #[test]
    fn progress_preserves_full_file_size_and_chunk_completion_is_not_publication() {
        let total = 4 * 1024 * 1024 * 1024_u64;
        let partial = transfer_event(1, 42, total - 1, total);
        assert_eq!((partial.account, partial.notification_id, partial.arg0), (1, 1006, 42));
        assert_eq!(partial.arg1, total as i64 - 1);
        assert_eq!(partial.payload, total.to_le_bytes());
        let complete = transfer_event(1, 42, total, total);
        assert_eq!(complete.notification_id, 1005);
        assert_eq!(complete.arg1, total as i64);
        assert!(complete.payload.is_empty());
    }


    struct TestDir(PathBuf);
    impl TestDir {
        fn new() -> Self {
            static NEXT: AtomicU64 = AtomicU64::new(0);
            let path = std::env::temp_dir().join(format!("rustgram_chunks_{}_{}",
                std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }
        fn part(&self) -> String { self.0.join("file.part").to_str().unwrap().to_owned() }
    }
    impl Drop for TestDir {
        fn drop(&mut self) { let _ = std::fs::remove_dir_all(&self.0); }
    }

    fn seed_remote(loader: &ParallelFileLoader, file_id: i64, part: &str, total: u64,
        index: u32, offset: u64, data: &[u8]) {
        let transfer = loader.transfer_for(part, total, TransferIdentity::remote(file_id, 2, b"location-a")).unwrap();
        write_transfer_chunk(loader.account, file_id, &transfer, index, offset, data, true).unwrap();
    }

    #[test]
    fn file_response_extracts_only_bytes_and_rejects_bad_envelopes() {
        for wrapped in [false, true] {
            let mut writer = TlWriter::with_capacity(32);
            if wrapped { writer.write_u32(0xf35c6d01); writer.write_i64(4); }
            writer.write_u32(0x096a18d5);
            writer.write_u32(0xaa963b05);
            writer.write_i32(123);
            writer.write_bytes(b"data");
            let response = writer.finish();
            assert_eq!(decode_file_response(&response, 4).unwrap(), b"data");
            assert!(decode_file_response(&response, 3).is_err());
            for end in 0..response.len() { assert!(decode_file_response(&response[..end], 4).is_err()); }
            let mut trailing = response;
            trailing.push(0);
            assert!(decode_file_response(&trailing, 4).is_err());
        }
        assert!(decode_file_response(&0xf18cda44u32.to_le_bytes(), 4).is_err());
        assert!(decode_file_response(&0x2144ca19u32.to_le_bytes(), 4).is_err());
    }

    #[test]
    fn duplicate_chunks_are_idempotent_and_overlaps_cannot_complete() {
        let dir = TestDir::new();
        let part = dir.part();
        let loader = ParallelFileLoader::new(1);
        assert_eq!(loader.write_chunk_with_resume(7, &part, 8, 0, 0, b"abcd").unwrap().downloaded_bytes, 4);
        let duplicate = loader.write_chunk_with_resume(7, &part, 8, 0, 0, b"xxxx").unwrap();
        assert_eq!(duplicate.downloaded_bytes, 4);
        assert!(!duplicate.completed);
        assert!(loader.write_chunk_with_resume(7, &part, 8, 1, 2, b"efgh").is_err());
        assert!(loader.write_chunk_with_resume(7, &part, 8, 0, 4, b"efgh").is_err());
        assert!(loader.write_chunk_with_resume(7, &part, 8, 1, u64::MAX, b"x").is_err());
        assert!(loader.finalize_download(7, dir.0.join("final").to_str().unwrap()).is_err());
        let done = loader.write_chunk_with_resume(7, &part, 8, 1, 4, b"efgh").unwrap();
        assert!(done.completed);
        assert_eq!(std::fs::read(&part).unwrap(), b"abcdefgh");
    }

    #[test]
    fn resume_rejects_other_accounts_legacy_metadata_and_missing_partial_files() {
        let dir = TestDir::new();
        let part = dir.part();
        let loader = ParallelFileLoader::new(1);
        loader.write_chunk_with_resume(7, &part, 8, 0, 0, b"abcd").unwrap();
        assert!(ParallelFileLoader::new(1).is_chunk_downloaded(&part, 0));
        assert!(!ParallelFileLoader::new(2).is_chunk_downloaded(&part, 0));
        drop(loader);
        let resumed = ParallelFileLoader::new(1);
        assert!(resumed.write_chunk_with_resume(7, &part, 8, 1, 4, b"efgh").unwrap().completed);
        drop(resumed);
        std::fs::remove_file(&part).unwrap();
        assert!(!ParallelFileLoader::new(1).is_chunk_downloaded(&part, 0));
        assert!(ParallelFileLoader::new(1).write_chunk_with_resume(7, &part, 8, 0, 0, b"xxxx").is_err());
        assert!(!Path::new(&part).exists());
        std::fs::write(&part, b"abcdefgh").unwrap();
        let legacy = [8, 0, 0, 0, 0, 0, 0, 0, 3];
        std::fs::write(format!("{part}.rmeta"), legacy).unwrap();
        assert!(!ParallelFileLoader::new(1).is_chunk_downloaded(&part, 0));
        assert!(ParallelFileLoader::new(1).write_chunk_with_resume(7, &part, 8, 0, 0, b"xxxx").is_err());
        assert_eq!(std::fs::read(&part).unwrap(), b"abcdefgh");
        assert_eq!(std::fs::read(format!("{part}.rmeta")).unwrap(), legacy);
    }

    #[test]
    fn full_resume_can_finalize_and_failed_rename_retains_state() {
        let dir = TestDir::new();
        let part = dir.part();
        seed_remote(&ParallelFileLoader::new(1), 7, &part, 4, 0, 0, b"abcd");
        let loader = ParallelFileLoader::new(1);
        // Starting a fully resumed transfer must initialize completed=true even
        // when the scheduler skips every chunk and performs no socket request.
        loader.start_parallel_dc_download(Arc::new(MtprotoEngine::new(1)), 7, 2,
            b"location-a".to_vec(), part.clone(), 4, false).unwrap();
        assert!(loader.get_progress(7).unwrap().completed);
        assert!(loader.finalize_download(7, dir.0.join("missing/final").to_str().unwrap()).is_err());
        assert!(loader.get_progress(7).unwrap().completed);
        let final_path = dir.0.join("final");
        loader.finalize_download(7, final_path.to_str().unwrap()).unwrap();
        assert_eq!(std::fs::read(final_path).unwrap(), b"abcd");
        assert!(!Path::new(&part).exists());
        assert!(loader.get_progress(7).is_none());
    }

    #[test]
    fn canceled_and_mismatched_transfers_cannot_commit_or_finalize() {
        let dir = TestDir::new();
        let part = dir.part();
        let loader = ParallelFileLoader::new(1);
        loader.write_chunk_with_resume(7, &part, 8, 0, 0, b"abcd").unwrap();
        loader.cancel_transfer(7);
        let result = loader.write_chunk_with_resume(7, &part, 8, 1, 4, b"efgh").unwrap();
        assert!(result.canceled);
        assert_eq!(result.downloaded_bytes, 4);
        assert!(loader.finalize_download(7, &part).is_err());
        assert!(loader.write_chunk_with_resume(7, &format!("{part}2"), 8, 1, 4, b"efgh").is_err());
        assert!(loader.start_parallel_dc_download(Arc::new(MtprotoEngine::new(2)), 8, 2,
            Vec::new(), part, 8, false).is_err());
        assert!(loader.plan_chunks(u64::MAX, false).is_empty());
        assert_eq!(loader.plan_chunks(4 * 1024 * 1024 * 1024, true).len(), 32768);
    }

    #[test]
    fn resumed_chunks_must_match_exact_plan_ranges() {
        let loader = ParallelFileLoader::new(1);
        let total = 11 * 1024 * 1024;
        let stream = loader.plan_chunks(total, true);
        let regular = loader.plan_chunks(total, false);
        let mut committed = CompletedChunks::new();
        committed.insert(0, (0, SMALL_CHUNK_SIZE));
        assert!(validate_resume_plan(&committed, &stream).is_ok());
        assert!(validate_resume_plan(&committed, &regular).is_err());
        let mut custom = CompletedChunks::new();
        custom.insert(0, (4, SMALL_CHUNK_SIZE));
        assert!(validate_resume_plan(&custom, &stream).is_err());
        let dir = TestDir::new();
        let part = dir.part();
        seed_remote(&loader, 7, &part, total, 0, 0, &vec![0; SMALL_CHUNK_SIZE as usize]);
        assert!(loader.start_parallel_dc_download(Arc::new(MtprotoEngine::new(1)), 7, 2,
            b"location-a".to_vec(), part, total, false).is_err());
        assert!(!loader.transfers.get(&7).unwrap().running.load(Ordering::SeqCst));
    }

    #[test]
    fn concurrent_chunks_preserve_all_resume_records() {
        let dir = TestDir::new();
        let part = dir.part();
        let loader = Arc::new(ParallelFileLoader::new(1));
        std::thread::scope(|scope| {
            for index in 0..16u32 {
                let loader = Arc::clone(&loader);
                let part = &part;
                scope.spawn(move || {
                    loader.write_chunk_with_resume(7, part, 64, index, index as u64 * 4, &[index as u8; 4]).unwrap();
                });
            }
        });
        assert_eq!(loader.get_progress(7).unwrap().downloaded_bytes, 64);
        let resumed = ParallelFileLoader::new(1);
        for index in 0..16 { assert!(resumed.is_chunk_downloaded(&part, index)); }
    }

    #[tokio::test]
    async fn chunk_scheduler_waits_before_exceeding_task_bound() {
        let permits = Arc::new(Semaphore::new(0));
        let mut tasks = JoinSet::new();
        for _ in 0..MAX_IN_FLIGHT_CHUNKS {
            let permits = Arc::clone(&permits);
            tasks.spawn(async move { let _ = permits.acquire().await; });
        }
        assert!(tokio::time::timeout(std::time::Duration::from_millis(10), wait_for_chunk_slot(&mut tasks)).await.is_err());
        permits.add_permits(1);
        let _ = wait_for_chunk_slot(&mut tasks).await;
        assert!(tasks.len() < MAX_IN_FLIGHT_CHUNKS);
        tasks.abort_all();
        while tasks.join_next().await.is_some() {}
    }

    #[tokio::test]
    async fn chunk_failures_and_panics_retain_first_error() {
        let mut tasks = JoinSet::new();
        tasks.spawn(async { Err(RustGramError::Network { reason: "first".into() }) });
        let mut first = None;
        record_chunk_result(tasks.join_next().await, &mut first);
        tasks.spawn(async { panic!("worker panic"); #[allow(unreachable_code)] Ok(()) });
        record_chunk_result(tasks.join_next().await, &mut first);
        assert!(matches!(first, Some(RustGramError::Network { reason }) if reason == "first"));
    }

    #[tokio::test]
    async fn cancel_closes_download_socket_and_releases_dc_slot_before_read_deadline() {
        use crate::mtproto::DcEndpoint;
        use std::time::Duration;
        use tokio::io::AsyncReadExt;

        let dir = TestDir::new();
        let loader = ParallelFileLoader::new(1);
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let engine = Arc::new(MtprotoEngine::new(1));
        engine.set_dc_endpoint(DcEndpoint {
            dc_id: 2,
            host: "127.0.0.1".into(),
            port: listener.local_addr().unwrap().port(),
            is_media_only: false,
        });
        engine.set_dc_auth_key(2, vec![0x42; 256], 0).unwrap();
        loader.start_parallel_dc_download(
            engine, 7, 2, vec![1, 2, 3, 4], dir.part(), SMALL_CHUNK_SIZE, false,
        ).unwrap();
        tokio::time::timeout(Duration::from_secs(5), async {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut header = [0_u8; 2];
            socket.read_exact(&mut header).await.unwrap();
            let mut request = vec![0; header[1] as usize * 4];
            socket.read_exact(&mut request).await.unwrap();
            loader.cancel_transfer(7);
            assert_eq!(socket.read(&mut header).await.unwrap(), 0);
            while loader.transfers.get(&7).unwrap().running.load(Ordering::SeqCst) {
                tokio::task::yield_now().await;
            }
        }).await.unwrap();
        let progress = loader.get_progress(7).unwrap();
        assert!(progress.canceled && !progress.completed);
        assert_eq!(progress.downloaded_bytes, 0);
        assert_eq!(loader.semaphore_for_dc(2).available_permits(), MAX_IN_FLIGHT_CHUNKS);
    }

    #[tokio::test]
    async fn failed_download_keeps_committed_chunks_without_completing_or_canceling() {
        let dir = TestDir::new();
        let part = dir.part();
        let total = 2 * SMALL_CHUNK_SIZE;
        let loader = ParallelFileLoader::new(1);
        seed_remote(&loader, 7, &part, total, 0, 0, &vec![0x42; SMALL_CHUNK_SIZE as usize]);
        // No auth key: the remaining chunk fails before touching the network.
        loader.start_parallel_dc_download(Arc::new(MtprotoEngine::new(1)), 7, 2,
            b"location-a".to_vec(), part.clone(), total, true).unwrap();
        tokio::time::timeout(std::time::Duration::from_secs(2), async {
            while loader.transfers.get(&7).unwrap().running.load(Ordering::SeqCst) {
                tokio::task::yield_now().await;
            }
        }).await.unwrap();
        let progress = loader.get_progress(7).unwrap();
        assert_eq!(progress.downloaded_bytes, SMALL_CHUNK_SIZE);
        assert!(!progress.completed && !progress.canceled);
        assert!(loader.is_chunk_downloaded(&part, 0));
        assert!(!loader.is_chunk_downloaded(&part, 1));
    }

    #[test]
    fn live_cached_chunks_reject_deleted_or_truncated_partial_files() {
        for (removed, duplicate) in [(true, false), (true, true), (false, false), (false, true)] {
            let dir = TestDir::new();
            let part = dir.part();
            let loader = ParallelFileLoader::new(1);
            loader.write_chunk_with_resume(7, &part, 8, 0, 0, b"abcd").unwrap();
            if removed { std::fs::remove_file(&part).unwrap(); }
            else { OpenOptions::new().write(true).open(&part).unwrap().set_len(2).unwrap(); }
            let journal = std::fs::read(format!("{part}.rmeta")).unwrap();
            if duplicate {
                assert!(loader.write_chunk_with_resume(7, &part, 8, 0, 0, b"abcd").is_err());
            } else {
                // The reviewer's concrete sequence: write abcd, lose the file,
                // then try to complete it with efgh using the same loader.
                assert!(loader.write_chunk_with_resume(7, &part, 8, 1, 4, b"efgh").is_err());
            }
            assert!(loader.write_chunk_with_resume(7, &part, 8, 0, 0, b"abcd").is_err());
            assert!(loader.write_chunk_with_resume(7, &part, 8, 1, 4, b"efgh").is_err());
            assert!(!loader.is_chunk_downloaded(&part, 0));
            let result = loader.get_progress(7).unwrap();
            assert_eq!(result.downloaded_bytes, 0);
            assert!(!result.completed && !result.canceled);
            assert!(loader.finalize_download(7, dir.0.join("final").to_str().unwrap()).is_err());
            assert_eq!(std::fs::read(format!("{part}.rmeta")).unwrap(), journal);
            if removed { assert!(!Path::new(&part).exists()); }
            else { assert_eq!(std::fs::read(&part).unwrap(), b"ab"); }
        }
    }

    #[test]
    fn scheduler_does_not_skip_cached_ranges_after_backing_file_loss() {
        let dir = TestDir::new();
        let part = dir.part();
        let loader = ParallelFileLoader::new(1);
        seed_remote(&loader, 7, &part, 4, 0, 0, b"abcd");
        let transfer = loader.transfers.get(&7).unwrap().clone();
        let mut plan = loader.plan_chunks(4, false);
        prepare_download_plan(&transfer, &mut transfer.chunks.lock().unwrap(), &mut plan).unwrap();
        assert!(plan.is_empty());
        std::fs::remove_file(&part).unwrap();
        let mut plan = loader.plan_chunks(4, false);
        assert!(prepare_download_plan(&transfer, &mut transfer.chunks.lock().unwrap(), &mut plan).is_err());
        assert!(loader.start_parallel_dc_download(Arc::new(MtprotoEngine::new(1)), 7, 2,
            b"location-a".to_vec(), part.clone(), 4, false).is_err());
        assert!(!loader.get_progress(7).unwrap().completed);
        assert!(!Path::new(&part).exists());
    }

    #[test]
    fn journals_are_bound_to_file_id_and_remote_source() {
        let dir = TestDir::new();
        let part = dir.part();
        let loader = ParallelFileLoader::new(1);
        loader.write_chunk_with_resume(7, &part, 4, 0, 0, b"AAAA").unwrap();
        // A second ID must not acquire the active path, even after completion.
        assert!(loader.write_chunk_with_resume(8, &part, 4, 0, 0, b"BBBB").is_err());
        assert!(loader.start_parallel_dc_download(Arc::new(MtprotoEngine::new(1)), 8, 2,
            b"location-a".to_vec(), part.clone(), 4, false).is_err());
        let other_loader = ParallelFileLoader::new(2);
        assert!(other_loader.write_chunk_with_resume(7, &part, 4, 0, 0, b"BBBB").is_err());
        drop(loader);
        // After ownership is released, the on-disk journal must still reject ID8.
        let next_loader = ParallelFileLoader::new(1);
        assert!(other_loader.write_chunk_with_resume(7, &part, 4, 0, 0, b"BBBB").is_err());
        assert!(next_loader.write_chunk_with_resume(8, &part, 4, 0, 0, b"BBBB").is_err());
        assert_eq!(std::fs::read(&part).unwrap(), b"AAAA");
        assert!(next_loader.write_chunk_with_resume(7, &part, 4, 0, 0, b"AAAA").unwrap().completed);
        // Direct chunks do not establish a remote source for the scheduler.
        assert!(next_loader.start_parallel_dc_download(Arc::new(MtprotoEngine::new(1)), 7, 2,
            b"location-a".to_vec(), part, 4, false).is_err());

        let remote_dir = TestDir::new();
        let remote_part = remote_dir.part();
        seed_remote(&ParallelFileLoader::new(1), 7, &remote_part, 4, 0, 0, b"AAAA");
        let journal = std::fs::read(format!("{remote_part}.rmeta")).unwrap();
        for (id, dc, location) in [(8, 2, b"location-a".as_slice()), (7, 3, b"location-a".as_slice()), (7, 2, b"location-b".as_slice())] {
            assert!(ParallelFileLoader::new(1).start_parallel_dc_download(Arc::new(MtprotoEngine::new(1)), id, dc,
                location.to_vec(), remote_part.clone(), 4, false).is_err());
            assert_eq!(std::fs::read(&remote_part).unwrap(), b"AAAA");
            assert_eq!(std::fs::read(format!("{remote_part}.rmeta")).unwrap(), journal);
        }
    }

    #[test]
    fn partial_path_ownership_rejects_aliases_and_simultaneous_creators() {
        let dir = TestDir::new();
        let part = dir.part();
        let loader = Arc::new(ParallelFileLoader::new(1));
        let gate = Arc::new(std::sync::Barrier::new(2));
        let results = std::thread::scope(|scope| {
            let tasks: Vec<_> = (7..9).map(|id| {
                let loader = Arc::clone(&loader);
                let gate = Arc::clone(&gate);
                let part = &part;
                scope.spawn(move || { gate.wait(); loader.write_chunk_with_resume(id, part, 4, 0, 0, b"AAAA").is_ok() })
            }).collect();
            tasks.into_iter().map(|task| task.join().unwrap()).collect::<Vec<_>>()
        });
        assert_eq!(results.iter().filter(|&&ok| ok).count(), 1);
        let alias = dir.0.join(".").join("file.part");
        assert!(loader.write_chunk_with_resume(9, alias.to_str().unwrap(), 4, 0, 0, b"BBBB").is_err());
        assert_eq!(std::fs::read(&part).unwrap(), b"AAAA");
    }
}
