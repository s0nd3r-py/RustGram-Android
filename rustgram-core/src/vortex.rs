#![forbid(unsafe_code)]

//! RustGram Compact Storage Engine (formerly Vortex; on-disk paths and VTX1 container preserved).
//!
//! Content-addressed, block-framed lossless storage vault (`VTX1`) using
//! pure-Rust `zlib-rs` (via `flate2`), SHA-256 content verification, and
//! a crash-safe SQLite WAL index.

use std::collections::HashMap;
use std::fs::{self, File, OpenOptions};
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

use flate2::read::DeflateDecoder;
use flate2::write::DeflateEncoder;
use flate2::Compression;
use rusqlite::{params, Connection, OptionalExtension};
use sha2::{Digest, Sha256};

pub const VTX_MAGIC: &[u8; 4] = b"VTX1";
pub const VTX_VERSION: u16 = 1;
pub const CODEC_RAW: u16 = 0;
pub const CODEC_DEFLATE: u16 = 1;

pub const HEADER_SIZE: usize = 56;
pub const BLOCK_ENTRY_SIZE: usize = 16;
pub const DEFAULT_BLOCK_SIZE: u32 = 256 * 1024;
pub const MAX_BLOCK_SIZE: u32 = 4 * 1024 * 1024;
pub const MIN_FILE_SIZE: u64 = 4 * 1024;
pub const MAX_FILE_SIZE: u64 = 256 * 1024 * 1024;
pub const SAMPLE_SIZE: usize = 16 * 1024;
pub const MIN_SAVING_BYTES: u64 = 1024;
pub const MAX_SAVED_RATIO_NUM: u64 = 9;
pub const MAX_SAVED_RATIO_DEN: u64 = 10;

pub const MODE_STANDARD: i32 = 0;
pub const MODE_OPTIMIZED: i32 = 1;

pub const STATE_SKIPPED: i32 = 0;
pub const STATE_OPTIMIZED: i32 = 1;
pub const STATE_RESTORED: i32 = 2;
pub const STATE_ERROR: i32 = 3;

pub const CATEGORY_COUNT: usize = 9;
#[allow(dead_code)]
pub const CAT_PHOTO: i32 = 0;
#[allow(dead_code)]
pub const CAT_VIDEO: i32 = 1;
pub const CAT_DOCUMENT: i32 = 2;
#[allow(dead_code)]
pub const CAT_MUSIC: i32 = 3;
#[allow(dead_code)]
pub const CAT_AUDIO: i32 = 4;
#[allow(dead_code)]
pub const CAT_STORIES: i32 = 5;
#[allow(dead_code)]
pub const CAT_STICKERS: i32 = 6;
#[allow(dead_code)]
pub const CAT_PROFILE_CACHE: i32 = 7;
pub const CAT_OTHER: i32 = 8;

static TMP_SEQ: AtomicU64 = AtomicU64::new(1);
static GLOBAL_ENGINE: OnceLock<Mutex<Option<VortexEngine>>> = OnceLock::new();

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OptimizeOutcome {
    Optimized {
        hash: String,
        orig_size: u64,
        stored_size: u64,
        deduped: bool,
    },
    Skipped {
        reason: &'static str,
    },
}

#[derive(Debug, Clone, Default)]
pub struct VortexStats {
    pub mode: i32,
    pub actual_vault_bytes: u64,
    pub logical_optimized_bytes: u64,
    pub saved_bytes: u64,
    pub optimized_count: u64,
    pub distinct_blob_count: u64,
    pub dedup_count: u64,
    pub skipped_count: u64,
    pub error_count: u64,
    pub per_category_stored_bytes: [u64; CATEGORY_COUNT],
    pub per_category_saved_bytes: [u64; CATEGORY_COUNT],
}

#[derive(Debug, Clone)]
pub struct VtxHeader {
    pub version: u16,
    pub codec: u16,
    pub orig_size: u64,
    pub block_size: u32,
    pub block_count: u32,
    pub sha256: [u8; 32],
}

#[derive(Debug, Clone, Copy)]
struct BlockEntry {
    offset: u64,
    stored_len: u32,
    raw_len: u32,
}

#[derive(Debug, Clone)]
pub enum VortexError {
    Io(String),
    Db(String),
    Corrupt(String),
    InvalidArg(String),
    NotFound(String),
}

impl std::fmt::Display for VortexError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Io(s) => write!(f, "vortex io: {s}"),
            Self::Db(s) => write!(f, "vortex db: {s}"),
            Self::Corrupt(s) => write!(f, "vortex corrupt: {s}"),
            Self::InvalidArg(s) => write!(f, "vortex invalid: {s}"),
            Self::NotFound(s) => write!(f, "vortex not found: {s}"),
        }
    }
}

impl std::error::Error for VortexError {}

impl From<io::Error> for VortexError {
    fn from(e: io::Error) -> Self {
        Self::Io(e.to_string())
    }
}

impl From<rusqlite::Error> for VortexError {
    fn from(e: rusqlite::Error) -> Self {
        Self::Db(e.to_string())
    }
}

pub type VortexResult<T> = Result<T, VortexError>;

pub struct VortexEngine {
    root: PathBuf,
    blobs_dir: PathBuf,
    tmp_dir: PathBuf,
    db: Mutex<Connection>,
}

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn file_mtime_ms(meta: &fs::Metadata) -> i64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

fn hex_encode(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

fn is_valid_hash(hash: &str) -> bool {
    hash.len() == 64 && hash.bytes().all(|b| b.is_ascii_hexdigit())
}

fn clamp_category(cat: i32) -> i32 {
    if (0..CATEGORY_COUNT as i32).contains(&cat) {
        cat
    } else {
        CAT_OTHER
    }
}

fn has_skipped_extension(path: &Path) -> bool {
    let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
        return true;
    };
    if name.starts_with('.') {
        return true;
    }
    let Some(ext) = path.extension().and_then(|e| e.to_str()) else {
        return false;
    };
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "jpg"
            | "jpeg"
            | "png"
            | "webp"
            | "heic"
            | "heif"
            | "avif"
            | "gif"
            | "mp4"
            | "m4v"
            | "mov"
            | "mkv"
            | "webm"
            | "avi"
            | "3gp"
            | "mp3"
            | "m4a"
            | "aac"
            | "ogg"
            | "opus"
            | "flac"
            | "wma"
            | "zip"
            | "rar"
            | "7z"
            | "tar"
            | "gz"
            | "gzip"
            | "bz2"
            | "xz"
            | "zst"
            | "lz4"
            | "apk"
            | "jar"
            | "tgs"
            | "docx"
            | "xlsx"
            | "pptx"
            | "odt"
            | "ods"
            | "epub"
            | "woff2"
            | "db"
            | "sqlite"
            | "sqlite3"
            | "wal"
            | "shm"
            | "journal"
            | "nomedia"
            | "part"
            | "temp"
            | "tmp"
            | "preload"
            | "vtx"
            | "lock"
    )
}

fn is_already_compressed_magic(head: &[u8]) -> bool {
    if head.len() < 4 {
        return false;
    }
    // JPEG
    if head.starts_with(&[0xff, 0xd8, 0xff]) {
        return true;
    }
    // PNG (internally DEFLATE-compressed)
    if head.starts_with(&[0x89, b'P', b'N', b'G', 0x0d, 0x0a, 0x1a, 0x0a]) {
        return true;
    }
    // GIF
    if head.starts_with(b"GIF87a") || head.starts_with(b"GIF89a") {
        return true;
    }
    // WebP (RIFF....WEBP)
    if head.len() >= 12 && head.starts_with(b"RIFF") && &head[8..12] == b"WEBP" {
        return true;
    }
    // MP4 / MOV / HEIC / AVIF ISO BMFF (`ftyp` at offset 4)
    if head.len() >= 8 && &head[4..8] == b"ftyp" {
        return true;
    }
    // Matroska / WebM EBML
    if head.starts_with(&[0x1a, 0x45, 0xdf, 0xa3]) {
        return true;
    }
    // OGG / Opus
    if head.starts_with(b"OggS") {
        return true;
    }
    // FLAC
    if head.starts_with(b"fLaC") {
        return true;
    }
    // MP3 / ID3 or MPEG sync frame
    if head.starts_with(b"ID3") || (head[0] == 0xff && (head[1] & 0xe0) == 0xe0) {
        return true;
    }
    // ZIP / APK / DOCX / EPUB
    if head.starts_with(&[0x50, 0x4b, 0x03, 0x04]) || head.starts_with(&[0x50, 0x4b, 0x05, 0x06]) {
        return true;
    }
    // GZIP / TGS
    if head.starts_with(&[0x1f, 0x8b]) {
        return true;
    }
    // RAR / 7Z / XZ / BZ2 / ZSTD / LZ4
    if head.starts_with(b"Rar!")
        || head.starts_with(&[0x37, 0x7a, 0xbc, 0xaf, 0x27, 0x1c])
        || head.starts_with(&[0xfd, b'7', b'z', b'X', b'Z', 0x00])
        || head.starts_with(b"BZh")
        || head.starts_with(&[0x28, 0xb5, 0x2f, 0xfd])
        || head.starts_with(&[0x04, 0x22, 0x4d, 0x18])
    {
        return true;
    }
    // SQLite database header
    if head.starts_with(b"SQLite format 3\0") {
        return true;
    }
    // Already a Vortex container
    if head.starts_with(VTX_MAGIC) {
        return true;
    }
    false
}

fn sample_is_compressible(sample: &[u8]) -> bool {
    if sample.is_empty() {
        return false;
    }
    let mut enc = DeflateEncoder::new(Vec::with_capacity(sample.len() / 2), Compression::fast());
    if enc.write_all(sample).is_err() {
        return false;
    }
    let Ok(out) = enc.finish() else {
        return false;
    };
    (out.len() as u64) * MAX_SAVED_RATIO_DEN <= (sample.len() as u64) * MAX_SAVED_RATIO_NUM
}

fn encode_header(h: &VtxHeader) -> [u8; HEADER_SIZE] {
    let mut buf = [0u8; HEADER_SIZE];
    buf[0..4].copy_from_slice(VTX_MAGIC);
    buf[4..6].copy_from_slice(&h.version.to_le_bytes());
    buf[6..8].copy_from_slice(&h.codec.to_le_bytes());
    buf[8..16].copy_from_slice(&h.orig_size.to_le_bytes());
    buf[16..20].copy_from_slice(&h.block_size.to_le_bytes());
    buf[20..24].copy_from_slice(&h.block_count.to_le_bytes());
    buf[24..56].copy_from_slice(&h.sha256);
    buf
}

fn decode_header(buf: &[u8; HEADER_SIZE]) -> VortexResult<VtxHeader> {
    if &buf[0..4] != VTX_MAGIC {
        return Err(VortexError::Corrupt("bad magic".into()));
    }
    let version = u16::from_le_bytes([buf[4], buf[5]]);
    if version != VTX_VERSION {
        return Err(VortexError::Corrupt(format!("unsupported version {version}")));
    }
    let codec = u16::from_le_bytes([buf[6], buf[7]]);
    if codec != CODEC_RAW && codec != CODEC_DEFLATE {
        return Err(VortexError::Corrupt(format!("unsupported codec {codec}")));
    }
    let orig_size = u64::from_le_bytes(buf[8..16].try_into().unwrap());
    if orig_size > MAX_FILE_SIZE {
        return Err(VortexError::Corrupt("orig_size exceeds limit".into()));
    }
    let block_size = u32::from_le_bytes(buf[16..20].try_into().unwrap());
    if block_size == 0 || block_size > MAX_BLOCK_SIZE {
        return Err(VortexError::Corrupt("invalid block_size".into()));
    }
    let block_count = u32::from_le_bytes(buf[20..24].try_into().unwrap());
    let expected_blocks = if orig_size == 0 {
        0u64
    } else {
        orig_size.div_ceil(block_size as u64)
    };
    if block_count as u64 != expected_blocks {
        return Err(VortexError::Corrupt("block_count mismatch".into()));
    }
    let mut sha256 = [0u8; 32];
    sha256.copy_from_slice(&buf[24..56]);
    Ok(VtxHeader {
        version,
        codec,
        orig_size,
        block_size,
        block_count,
        sha256,
    })
}

fn read_table(reader: &mut (impl Read + Seek), header: &VtxHeader, file_len: u64) -> VortexResult<Vec<BlockEntry>> {
    let table_len = (header.block_count as u64)
        .checked_mul(BLOCK_ENTRY_SIZE as u64)
        .ok_or_else(|| VortexError::Corrupt("table overflow".into()))?;
    let data_start = (HEADER_SIZE as u64)
        .checked_add(table_len)
        .ok_or_else(|| VortexError::Corrupt("data start overflow".into()))?;
    if data_start > file_len {
        return Err(VortexError::Corrupt("truncated block table".into()));
    }
    reader.seek(SeekFrom::Start(HEADER_SIZE as u64))?;
    let mut entries = Vec::with_capacity(header.block_count as usize);
    let mut raw_sum = 0u64;
    let mut expected_off = data_start;
    let mut row = [0u8; BLOCK_ENTRY_SIZE];
    for _ in 0..header.block_count {
        reader.read_exact(&mut row)?;
        let offset = u64::from_le_bytes(row[0..8].try_into().unwrap());
        let stored_len = u32::from_le_bytes(row[8..12].try_into().unwrap());
        let raw_len = u32::from_le_bytes(row[12..16].try_into().unwrap());
        if offset != expected_off || raw_len == 0 || raw_len > header.block_size {
            return Err(VortexError::Corrupt("invalid block offset or raw_len".into()));
        }
        if stored_len == 0 || stored_len > raw_len {
            return Err(VortexError::Corrupt("invalid block stored_len".into()));
        }
        let end = offset
            .checked_add(stored_len as u64)
            .ok_or_else(|| VortexError::Corrupt("block end overflow".into()))?;
        if end > file_len {
            return Err(VortexError::Corrupt("truncated block payload".into()));
        }
        raw_sum = raw_sum
            .checked_add(raw_len as u64)
            .ok_or_else(|| VortexError::Corrupt("raw sum overflow".into()))?;
        expected_off = end;
        entries.push(BlockEntry {
            offset,
            stored_len,
            raw_len,
        });
    }
    if raw_sum != header.orig_size || expected_off != file_len {
        return Err(VortexError::Corrupt("container size mismatch".into()));
    }
    Ok(entries)
}

fn decode_block_into(
    reader: &mut (impl Read + Seek),
    header: &VtxHeader,
    entry: BlockEntry,
    scratch: &mut Vec<u8>,
    out: &mut impl Write,
) -> VortexResult<()> {
    reader.seek(SeekFrom::Start(entry.offset))?;
    scratch.clear();
    scratch.resize(entry.stored_len as usize, 0);
    reader.read_exact(scratch)?;

    if header.codec == CODEC_RAW || entry.stored_len == entry.raw_len {
        if scratch.len() != entry.raw_len as usize {
            return Err(VortexError::Corrupt("raw block len mismatch".into()));
        }
        out.write_all(scratch)?;
        return Ok(());
    }

    let decoder = DeflateDecoder::new(&scratch[..]);
    let mut limited = decoder.take(entry.raw_len as u64 + 1);
    let mut decoded = Vec::with_capacity(entry.raw_len as usize);
    limited.read_to_end(&mut decoded)?;
    if decoded.len() != entry.raw_len as usize {
        return Err(VortexError::Corrupt(format!(
            "deflate block len mismatch: expected {}, got {}",
            entry.raw_len,
            decoded.len()
        )));
    }
    out.write_all(&decoded)?;
    Ok(())
}

pub fn verify_vtx_file(vtx_path: &Path) -> VortexResult<VtxHeader> {
    let file = File::open(vtx_path)?;
    let file_len = file.metadata()?.len();
    if file_len < HEADER_SIZE as u64 {
        return Err(VortexError::Corrupt("file shorter than header".into()));
    }
    let mut reader = BufReader::with_capacity(64 * 1024, file);
    let mut header_buf = [0u8; HEADER_SIZE];
    reader.read_exact(&mut header_buf)?;
    let header = decode_header(&header_buf)?;
    let entries = read_table(&mut reader, &header, file_len)?;

    let mut hasher = Sha256::new();
    let mut scratch = Vec::new();
    struct HashWriter<'a>(&'a mut Sha256);
    impl Write for HashWriter<'_> {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.0.update(buf);
            Ok(buf.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }
    let mut hw = HashWriter(&mut hasher);
    for entry in entries {
        decode_block_into(&mut reader, &header, entry, &mut scratch, &mut hw)?;
    }
    let actual: [u8; 32] = hasher.finalize().into();
    if actual != header.sha256 {
        return Err(VortexError::Corrupt("sha256 mismatch".into()));
    }
    Ok(header)
}

fn sha256_file(path: &Path) -> VortexResult<[u8; 32]> {
    let mut reader = BufReader::with_capacity(64 * 1024, File::open(path)?);
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = reader.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hasher.finalize().into())
}

fn init_schema(conn: &Connection) -> VortexResult<()> {
    conn.execute_batch(
        "
        PRAGMA journal_mode = WAL;
        PRAGMA synchronous = NORMAL;
        PRAGMA temp_store = MEMORY;
        PRAGMA cache_size = -8192;
        PRAGMA foreign_keys = ON;
        PRAGMA busy_timeout = 5000;

        CREATE TABLE IF NOT EXISTS meta (
            key TEXT PRIMARY KEY,
            value TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS blobs (
            hash TEXT PRIMARY KEY,
            orig_size INTEGER NOT NULL,
            stored_size INTEGER NOT NULL,
            codec INTEGER NOT NULL,
            ref_count INTEGER NOT NULL,
            created_at INTEGER NOT NULL,
            verified_at INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS entries (
            path TEXT PRIMARY KEY,
            hash TEXT,
            orig_size INTEGER NOT NULL,
            stored_size INTEGER NOT NULL,
            category INTEGER NOT NULL,
            mtime_ms INTEGER NOT NULL,
            state INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            last_access_ms INTEGER NOT NULL
        );

        CREATE INDEX IF NOT EXISTS idx_entries_hash ON entries(hash);
        CREATE INDEX IF NOT EXISTS idx_entries_state ON entries(state);
        ",
    )?;
    conn.execute(
        "INSERT OR IGNORE INTO meta(key, value) VALUES ('schema_version', '1')",
        [],
    )?;
    conn.execute(
        "INSERT OR IGNORE INTO meta(key, value) VALUES ('mode', '0')",
        [],
    )?;
    Ok(())
}

impl VortexEngine {
    pub fn open(vault_root: impl AsRef<Path>) -> VortexResult<Self> {
        let root = vault_root.as_ref().to_path_buf();
        let blobs_dir = root.join("blobs");
        let tmp_dir = root.join("tmp");
        fs::create_dir_all(&blobs_dir)?;
        fs::create_dir_all(&tmp_dir)?;

        let db_path = root.join("vortex_index.db");
        let conn = Connection::open(&db_path)?;
        init_schema(&conn)?;

        let engine = Self {
            root,
            blobs_dir,
            tmp_dir,
            db: Mutex::new(conn),
        };
        engine.recover_on_open();
        Ok(engine)
    }

    fn blob_path(&self, hash: &str) -> VortexResult<PathBuf> {
        if !is_valid_hash(hash) {
            return Err(VortexError::InvalidArg("invalid sha256 hash".into()));
        }
        Ok(self.blobs_dir.join(&hash[..2]).join(format!("{hash}.vtx")))
    }

    fn new_tmp_path(&self, suffix: &str) -> PathBuf {
        let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
        self.tmp_dir
            .join(format!("vtx_{}_{}_{}.{}", std::process::id(), now_ms(), seq, suffix))
    }

    fn recover_on_open(&self) {
        // 1. Remove abandoned staging temp files.
        if let Ok(rd) = fs::read_dir(&self.tmp_dir) {
            for item in rd.flatten() {
                let p = item.path();
                if p.is_file() {
                    let _ = fs::remove_file(p);
                }
            }
        }

        // 2. Finish interrupted optimizes where original remained after DB commit,
        //    and revert entries whose blobs are unexpectedly missing.
        let optimized: Vec<(String, String, i64)> = {
            let Ok(conn) = self.db.lock() else {
                return;
            };
            let Ok(mut stmt) = conn.prepare(
                "SELECT path, hash, orig_size FROM entries WHERE state = ?1 AND hash IS NOT NULL",
            ) else {
                return;
            };
            let rows = stmt
                .query_map(params![STATE_OPTIMIZED], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, i64>(2)?,
                    ))
                })
                .ok();
            match rows {
                Some(iter) => iter.filter_map(Result::ok).collect(),
                None => Vec::new(),
            }
        };

        for (path_str, hash, orig_size) in optimized {
            let Ok(bpath) = self.blob_path(&hash) else {
                continue;
            };
            let orig = Path::new(&path_str);
            if !bpath.is_file() {
                // Blob missing: preserve original if it exists, otherwise flag error.
                let new_state = if orig.is_file() {
                    STATE_SKIPPED
                } else {
                    STATE_ERROR
                };
                if let Ok(conn) = self.db.lock() {
                    let _ = conn.execute(
                        "UPDATE entries SET state = ?1, hash = NULL, stored_size = orig_size, updated_at = ?2 WHERE path = ?3",
                        params![new_state, now_ms(), path_str],
                    );
                }
                continue;
            }
            if orig.is_file() {
                // Crash between DB commit and unlink(original): verify both before deleting original.
                let orig_ok = orig
                    .metadata()
                    .map(|m| m.len() == orig_size as u64)
                    .unwrap_or(false)
                    && sha256_file(orig)
                        .map(|h| hex_encode(&h) == hash)
                        .unwrap_or(false);
                if orig_ok && verify_vtx_file(&bpath).is_ok() {
                    let _ = fs::remove_file(orig);
                } else if let Ok(conn) = self.db.lock() {
                    // Original diverged; keep the newer original untouched.
                    let _ = conn.execute(
                        "UPDATE entries SET state = ?1, hash = NULL, stored_size = orig_size, updated_at = ?2 WHERE path = ?3",
                        params![STATE_SKIPPED, now_ms(), path_str],
                    );
                }
            }
        }

        // 3. Reconcile blob ref_counts and delete orphaned zero-ref blobs.
        let orphan_hashes: Vec<String> = {
            let Ok(conn) = self.db.lock() else {
                return;
            };
            let _ = conn.execute(
                "UPDATE blobs SET ref_count = (
                    SELECT COUNT(*) FROM entries e WHERE e.state = ?1 AND e.hash = blobs.hash
                )",
                params![STATE_OPTIMIZED],
            );
            let list: Vec<String> = conn
                .prepare("SELECT hash FROM blobs WHERE ref_count <= 0")
                .and_then(|mut s| {
                    s.query_map([], |r| r.get::<_, String>(0))
                        .map(|it| it.filter_map(Result::ok).collect())
                })
                .unwrap_or_default();
            let _ = conn.execute("DELETE FROM blobs WHERE ref_count <= 0", []);
            list
        };
        for h in orphan_hashes {
            if let Ok(bp) = self.blob_path(&h) {
                let _ = fs::remove_file(bp);
            }
        }
    }

    pub fn get_mode(&self) -> i32 {
        let Ok(conn) = self.db.lock() else {
            return MODE_STANDARD;
        };
        conn.query_row("SELECT value FROM meta WHERE key = 'mode'", [], |r| {
            r.get::<_, String>(0)
        })
        .ok()
        .and_then(|s| s.parse::<i32>().ok())
        .map(|m| if m == MODE_OPTIMIZED { MODE_OPTIMIZED } else { MODE_STANDARD })
        .unwrap_or(MODE_STANDARD)
    }

    pub fn set_mode(&self, mode: i32) -> VortexResult<()> {
        let clamped = if mode == MODE_OPTIMIZED {
            MODE_OPTIMIZED
        } else {
            MODE_STANDARD
        };
        let conn = self.db.lock().map_err(|_| VortexError::Db("mutex poisoned".into()))?;
        conn.execute(
            "INSERT INTO meta(key, value) VALUES ('mode', ?1)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![clamped.to_string()],
        )?;
        Ok(())
    }

    pub fn is_optimized_path(&self, path: &Path) -> bool {
        let path_str = path.to_string_lossy();
        let Ok(conn) = self.db.lock() else {
            return false;
        };
        conn.query_row(
            "SELECT 1 FROM entries WHERE path = ?1 AND state = ?2",
            params![path_str.as_ref(), STATE_OPTIMIZED],
            |_| Ok(()),
        )
        .optional()
        .ok()
        .flatten()
        .is_some()
    }

    pub fn list_optimized_paths(&self, limit: usize) -> Vec<String> {
        let Ok(conn) = self.db.lock() else {
            return Vec::new();
        };
        let cap = limit.clamp(1, 10_000) as i64;
        let Ok(mut stmt) = conn.prepare(
            "SELECT path FROM entries WHERE state = ?1 ORDER BY last_access_ms ASC LIMIT ?2",
        ) else {
            return Vec::new();
        };
        stmt.query_map(params![STATE_OPTIMIZED, cap], |r| r.get::<_, String>(0))
            .map(|it| it.filter_map(Result::ok).collect())
            .unwrap_or_default()
    }

    pub fn optimize_file(&self, path: &Path, category: i32) -> VortexResult<OptimizeOutcome> {
        let cat = clamp_category(category);
        if !path.is_absolute() {
            return Err(VortexError::InvalidArg("path must be absolute".into()));
        }
        let path_str = path.to_string_lossy().into_owned();
        if path.starts_with(&self.root) {
            return Ok(OptimizeOutcome::Skipped { reason: "vault_internal" });
        }

        let sym_meta = fs::symlink_metadata(path)?;
        if sym_meta.file_type().is_symlink() || !sym_meta.is_file() {
            return Ok(OptimizeOutcome::Skipped { reason: "not_regular_file" });
        }
        let orig_size = sym_meta.len();
        let mtime = file_mtime_ms(&sym_meta);

        if orig_size < MIN_FILE_SIZE {
            self.record_skipped(&path_str, orig_size, cat, mtime);
            return Ok(OptimizeOutcome::Skipped { reason: "too_small" });
        }
        if orig_size > MAX_FILE_SIZE {
            self.record_skipped(&path_str, orig_size, cat, mtime);
            return Ok(OptimizeOutcome::Skipped { reason: "too_large" });
        }

        // Skip re-scanning files already analyzed at identical (size, mtime).
        if let Some((prev_state, prev_size, prev_mtime)) = self.lookup_entry_meta(&path_str) {
            if prev_size == orig_size && prev_mtime == mtime {
                match prev_state {
                    STATE_OPTIMIZED => return Ok(OptimizeOutcome::Skipped { reason: "already_optimized" }),
                    STATE_SKIPPED => return Ok(OptimizeOutcome::Skipped { reason: "cached_skip" }),
                    _ => {}
                }
            }
        }

        if has_skipped_extension(path) {
            self.record_skipped(&path_str, orig_size, cat, mtime);
            return Ok(OptimizeOutcome::Skipped { reason: "extension" });
        }

        // Sniff header and pre-screen compressibility on the first 16 KiB.
        let mut src = BufReader::with_capacity(64 * 1024, File::open(path)?);
        let mut sample = vec![0u8; (orig_size as usize).min(SAMPLE_SIZE)];
        let sample_read = read_full_or_eof(&mut src, &mut sample)?;
        sample.truncate(sample_read);

        if is_already_compressed_magic(&sample) {
            self.record_skipped(&path_str, orig_size, cat, mtime);
            return Ok(OptimizeOutcome::Skipped { reason: "magic" });
        }
        if !sample_is_compressible(&sample) {
            self.record_skipped(&path_str, orig_size, cat, mtime);
            return Ok(OptimizeOutcome::Skipped { reason: "low_sample_ratio" });
        }

        // Rewind and build block-framed VTX1 staging file.
        src.seek(SeekFrom::Start(0))?;
        let block_size = DEFAULT_BLOCK_SIZE;
        let block_count = orig_size.div_ceil(block_size as u64) as u32;
        let tmp_path = self.new_tmp_path("vtx.tmp");

        let build_result = self.write_vtx_staging(&mut src, &tmp_path, orig_size, block_size, block_count);
        let (hash_bytes, stored_size) = match build_result {
            Ok(v) => v,
            Err(e) => {
                let _ = fs::remove_file(&tmp_path);
                return Err(e);
            }
        };
        drop(src);

        let hash_hex = hex_encode(&hash_bytes);
        let target_blob = self.blob_path(&hash_hex)?;

        // Check savings threshold unless we can deduplicate against an existing vault blob.
        let dedup_exists = target_blob.is_file() && self.blob_exists_in_db(&hash_hex);
        let saves_enough = stored_size + MIN_SAVING_BYTES <= orig_size
            && stored_size * MAX_SAVED_RATIO_DEN <= orig_size * MAX_SAVED_RATIO_NUM;

        if !dedup_exists && !saves_enough {
            let _ = fs::remove_file(&tmp_path);
            self.record_skipped(&path_str, orig_size, cat, mtime);
            return Ok(OptimizeOutcome::Skipped { reason: "insufficient_savings" });
        }

        let mut deduped = false;
        let final_stored_size: u64;
        if dedup_exists {
            let _ = fs::remove_file(&tmp_path);
            if let Ok(hdr) = verify_vtx_file(&target_blob) {
                if hdr.sha256 == hash_bytes && hdr.orig_size == orig_size {
                    final_stored_size = fs::metadata(&target_blob)?.len();
                    deduped = true;
                } else {
                    self.record_error(&path_str, orig_size, cat, mtime);
                    return Err(VortexError::Corrupt("existing vault blob mismatch".into()));
                }
            } else {
                self.record_error(&path_str, orig_size, cat, mtime);
                return Err(VortexError::Corrupt("existing vault blob verification failed".into()));
            }
        } else {
            // Verify the newly created VTX1 file by decoding back into SHA-256 before moving!
            match verify_vtx_file(&tmp_path) {
                Ok(hdr) if hdr.sha256 == hash_bytes && hdr.orig_size == orig_size => {}
                Ok(_) => {
                    let _ = fs::remove_file(&tmp_path);
                    self.record_error(&path_str, orig_size, cat, mtime);
                    return Err(VortexError::Corrupt("post-write verify hash mismatch".into()));
                }
                Err(e) => {
                    let _ = fs::remove_file(&tmp_path);
                    self.record_error(&path_str, orig_size, cat, mtime);
                    return Err(e);
                }
            }
            if let Some(parent) = target_blob.parent() {
                fs::create_dir_all(parent)?;
            }
            if target_blob.is_file() {
                let _ = fs::remove_file(&tmp_path);
                deduped = true;
            } else {
                fs::rename(&tmp_path, &target_blob)?;
            }
            final_stored_size = fs::metadata(&target_blob)?.len();
        }

        // Re-check original file hasn't changed while compressing.
        let latest = fs::symlink_metadata(path)?;
        if latest.len() != orig_size || file_mtime_ms(&latest) != mtime {
            if !deduped && !self.blob_exists_in_db(&hash_hex) {
                let _ = fs::remove_file(&target_blob);
            }
            return Ok(OptimizeOutcome::Skipped { reason: "modified_during_compress" });
        }

        let ts = now_ms();
        {
            let mut conn = self.db.lock().map_err(|_| VortexError::Db("mutex poisoned".into()))?;
            let tx = conn.transaction()?;
            tx.execute(
                "INSERT INTO blobs(hash, orig_size, stored_size, codec, ref_count, created_at, verified_at)
                 VALUES (?1, ?2, ?3, ?4, 1, ?5, ?5)
                 ON CONFLICT(hash) DO UPDATE SET ref_count = ref_count + 1, verified_at = ?5",
                params![
                    hash_hex,
                    orig_size as i64,
                    final_stored_size as i64,
                    CODEC_DEFLATE as i64,
                    ts
                ],
            )?;
            tx.execute(
                "INSERT INTO entries(path, hash, orig_size, stored_size, category, mtime_ms, state, updated_at, last_access_ms)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?8)
                 ON CONFLICT(path) DO UPDATE SET
                    hash = excluded.hash,
                    orig_size = excluded.orig_size,
                    stored_size = excluded.stored_size,
                    category = excluded.category,
                    mtime_ms = excluded.mtime_ms,
                    state = excluded.state,
                    updated_at = excluded.updated_at",
                params![
                    path_str,
                    hash_hex,
                    orig_size as i64,
                    final_stored_size as i64,
                    cat,
                    mtime,
                    STATE_OPTIMIZED,
                    ts
                ],
            )?;
            tx.commit()?;
        }

        // Remove original only AFTER verified blob & SQLite commit.
        if let Err(e) = fs::remove_file(path) {
            self.rollback_entry_after_unlink_failure(&path_str, &hash_hex, orig_size, cat, mtime);
            return Err(VortexError::Io(format!("failed to remove original after commit: {e}")));
        }

        Ok(OptimizeOutcome::Optimized {
            hash: hash_hex,
            orig_size,
            stored_size: final_stored_size,
            deduped,
        })
    }

    fn write_vtx_staging(
        &self,
        src: &mut impl Read,
        tmp_path: &Path,
        orig_size: u64,
        block_size: u32,
        block_count: u32,
    ) -> VortexResult<([u8; 32], u64)> {
        let mut out_file = BufWriter::with_capacity(64 * 1024, OpenOptions::new().write(true).create_new(true).open(tmp_path)?);
        let data_start = HEADER_SIZE as u64 + (block_count as u64) * (BLOCK_ENTRY_SIZE as u64);
        // Reserve header + block table space.
        out_file.write_all(&vec![0u8; data_start as usize])?;

        let mut hasher = Sha256::new();
        let mut table = Vec::with_capacity(block_count as usize);
        let mut raw_buf = vec![0u8; block_size as usize];
        let mut offset = data_start;
        let mut total_read = 0u64;

        loop {
            let n = read_full_or_eof(src, &mut raw_buf)?;
            if n == 0 {
                break;
            }
            let chunk = &raw_buf[..n];
            hasher.update(chunk);
            total_read += n as u64;

            let mut enc = DeflateEncoder::new(Vec::with_capacity(n / 2), Compression::default());
            enc.write_all(chunk)?;
            let compressed = enc.finish()?;

            let payload: &[u8] = if compressed.len() < chunk.len() {
                &compressed
            } else {
                chunk
            };
            out_file.write_all(payload)?;
            table.push(BlockEntry {
                offset,
                stored_len: payload.len() as u32,
                raw_len: n as u32,
            });
            offset += payload.len() as u64;
        }

        if total_read != orig_size || table.len() != block_count as usize {
            return Err(VortexError::Io("source size changed while reading".into()));
        }

        let sha256: [u8; 32] = hasher.finalize().into();
        let header = VtxHeader {
            version: VTX_VERSION,
            codec: CODEC_DEFLATE,
            orig_size,
            block_size,
            block_count,
            sha256,
        };

        out_file.flush()?;
        let mut file = out_file.into_inner().map_err(|e| VortexError::Io(e.to_string()))?;
        file.seek(SeekFrom::Start(0))?;
        file.write_all(&encode_header(&header))?;
        let mut row = [0u8; BLOCK_ENTRY_SIZE];
        for e in table {
            row[0..8].copy_from_slice(&e.offset.to_le_bytes());
            row[8..12].copy_from_slice(&e.stored_len.to_le_bytes());
            row[12..16].copy_from_slice(&e.raw_len.to_le_bytes());
            file.write_all(&row)?;
        }
        file.sync_all()?;
        Ok((sha256, offset))
    }

    /// Materializes an optimized file to `dest` without removing it from the vault.
    pub fn materialize_to(&self, logical_path: &Path, dest: &Path) -> VortexResult<u64> {
        let path_str = logical_path.to_string_lossy();
        let (hash, orig_size): (String, i64) = {
            let conn = self.db.lock().map_err(|_| VortexError::Db("mutex poisoned".into()))?;
            conn.query_row(
                "SELECT hash, orig_size FROM entries WHERE path = ?1 AND state = ?2 AND hash IS NOT NULL",
                params![path_str.as_ref(), STATE_OPTIMIZED],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?
            .ok_or_else(|| VortexError::NotFound(path_str.clone().into_owned()))?
        };

        let blob = self.blob_path(&hash)?;
        if !blob.is_file() {
            return Err(VortexError::NotFound(format!("blob missing for {hash}")));
        }

        if let Some(parent) = dest.parent() {
            fs::create_dir_all(parent)?;
        }
        let tmp_same_dir = dest.with_file_name(format!(
            ".rg-vtx-{}-{}.tmp",
            std::process::id(),
            TMP_SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        let res = decode_vtx_to_file(&blob, &tmp_same_dir, Some(orig_size as u64), Some(&hash));
        if let Err(e) = res {
            let _ = fs::remove_file(&tmp_same_dir);
            return Err(e);
        }
        fs::rename(&tmp_same_dir, dest)?;

        if let Ok(conn) = self.db.lock() {
            let _ = conn.execute(
                "UPDATE entries SET last_access_ms = ?1 WHERE path = ?2",
                params![now_ms(), path_str.as_ref()],
            );
        }
        Ok(orig_size as u64)
    }

    /// Reads an arbitrary byte range `[offset, offset + len)` from an optimized file
    /// decompressing ONLY the intersecting 256 KiB blocks.
    pub fn read_range(&self, logical_path: &Path, offset: u64, len: usize) -> VortexResult<Vec<u8>> {
        let path_str = logical_path.to_string_lossy();
        let hash: String = {
            let conn = self.db.lock().map_err(|_| VortexError::Db("mutex poisoned".into()))?;
            conn.query_row(
                "SELECT hash FROM entries WHERE path = ?1 AND state = ?2 AND hash IS NOT NULL",
                params![path_str.as_ref(), STATE_OPTIMIZED],
                |r| r.get(0),
            )
            .optional()?
            .ok_or_else(|| VortexError::NotFound(path_str.into_owned()))?
        };
        let blob = self.blob_path(&hash)?;
        let file = File::open(&blob)?;
        let file_len = file.metadata()?.len();
        let mut reader = BufReader::with_capacity(64 * 1024, file);
        let mut header_buf = [0u8; HEADER_SIZE];
        reader.read_exact(&mut header_buf)?;
        let header = decode_header(&header_buf)?;
        if offset >= header.orig_size || len == 0 {
            return Ok(Vec::new());
        }
        let entries = read_table(&mut reader, &header, file_len)?;
        let end = offset.saturating_add(len as u64).min(header.orig_size);
        let block_size = header.block_size as u64;
        let first_block = (offset / block_size) as usize;
        let last_block = ((end - 1) / block_size) as usize;

        let mut out = Vec::with_capacity((end - offset) as usize);
        let mut scratch = Vec::new();
        for idx in first_block..=last_block {
            let entry = entries[idx];
            let block_start = (idx as u64) * block_size;
            let mut decoded = Vec::with_capacity(entry.raw_len as usize);
            decode_block_into(&mut reader, &header, entry, &mut scratch, &mut decoded)?;
            let slice_start = offset.saturating_sub(block_start) as usize;
            let slice_end = (end - block_start).min(entry.raw_len as u64) as usize;
            out.extend_from_slice(&decoded[slice_start..slice_end]);
        }
        Ok(out)
    }

    /// Restores an optimized file back to its original path and decrements blob ref_count.
    pub fn restore_file(&self, logical_path: &Path) -> VortexResult<u64> {
        let path_str = logical_path.to_string_lossy().into_owned();
        let (hash, orig_size): (String, i64) = {
            let conn = self.db.lock().map_err(|_| VortexError::Db("mutex poisoned".into()))?;
            conn.query_row(
                "SELECT hash, orig_size FROM entries WHERE path = ?1 AND state = ?2 AND hash IS NOT NULL",
                params![path_str, STATE_OPTIMIZED],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?
            .ok_or_else(|| VortexError::NotFound(path_str.clone()))?
        };
        let blob = self.blob_path(&hash)?;
        if let Some(parent) = logical_path.parent() {
            fs::create_dir_all(parent)?;
        }
        let tmp_same_dir = logical_path.with_file_name(format!(
            ".rg-vtx-restore-{}-{}.tmp",
            std::process::id(),
            TMP_SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        if let Err(e) = decode_vtx_to_file(&blob, &tmp_same_dir, Some(orig_size as u64), Some(&hash)) {
            let _ = fs::remove_file(&tmp_same_dir);
            return Err(e);
        }
        fs::rename(&tmp_same_dir, logical_path)?;
        let mtime = fs::metadata(logical_path).map(|m| file_mtime_ms(&m)).unwrap_or(0);

        let remove_blob = {
            let mut conn = self.db.lock().map_err(|_| VortexError::Db("mutex poisoned".into()))?;
            let tx = conn.transaction()?;
            tx.execute(
                "UPDATE entries SET state = ?1, hash = NULL, stored_size = orig_size, mtime_ms = ?2, updated_at = ?3
                 WHERE path = ?4",
                params![STATE_RESTORED, mtime, now_ms(), path_str],
            )?;
            tx.execute(
                "UPDATE blobs SET ref_count = MAX(0, ref_count - 1) WHERE hash = ?1",
                params![hash],
            )?;
            let remaining: i64 = tx
                .query_row("SELECT ref_count FROM blobs WHERE hash = ?1", params![hash], |r| r.get(0))
                .optional()?
                .unwrap_or(0);
            if remaining <= 0 {
                tx.execute("DELETE FROM blobs WHERE hash = ?1", params![hash])?;
            }
            tx.commit()?;
            remaining <= 0
        };

        if remove_blob {
            let _ = fs::remove_file(&blob);
        }
        Ok(orig_size as u64)
    }

    /// Removes indexed entries matching a directory prefix (used by Cache Clear)
    /// and deletes blobs whose ref_count drops to zero.
    pub fn purge_prefix(&self, dir_prefix: &Path) -> VortexResult<u64> {
        let mut prefix = dir_prefix.to_string_lossy().into_owned();
        if !prefix.ends_with('/') {
            prefix.push('/');
        }
        let like_pattern = format!("{}%", prefix.replace('\\', "\\\\").replace('%', "\\%").replace('_', "\\_"));
        let exact = dir_prefix.to_string_lossy().into_owned();

        let (removed_count, removed_hashes): (u64, Vec<String>) = {
            let mut conn = self.db.lock().map_err(|_| VortexError::Db("mutex poisoned".into()))?;
            let tx = conn.transaction()?;
            let affected_hashes: Vec<(String, i64)> = {
                let mut stmt = tx.prepare(
                    "SELECT hash, COUNT(*) FROM entries
                     WHERE state = ?1 AND hash IS NOT NULL
                       AND (path = ?2 OR path LIKE ?3 ESCAPE '\\')
                     GROUP BY hash",
                )?;
                let collected: Vec<(String, i64)> = stmt
                    .query_map(params![STATE_OPTIMIZED, exact, like_pattern], |r| {
                        Ok((r.get(0)?, r.get(1)?))
                    })?
                    .filter_map(Result::ok)
                    .collect();
                collected
            };
            let count = tx.execute(
                "DELETE FROM entries WHERE path = ?1 OR path LIKE ?2 ESCAPE '\\'",
                params![exact, like_pattern],
            )? as u64;

            let mut zeroed = Vec::new();
            for (h, dec) in affected_hashes {
                tx.execute(
                    "UPDATE blobs SET ref_count = MAX(0, ref_count - ?1) WHERE hash = ?2",
                    params![dec, h],
                )?;
                let rem: i64 = tx
                    .query_row("SELECT ref_count FROM blobs WHERE hash = ?1", params![h], |r| r.get(0))
                    .optional()?
                    .unwrap_or(0);
                if rem <= 0 {
                    tx.execute("DELETE FROM blobs WHERE hash = ?1", params![h])?;
                    zeroed.push(h);
                }
            }
            tx.commit()?;
            (count, zeroed)
        };

        for h in removed_hashes {
            if let Ok(bp) = self.blob_path(&h) {
                let _ = fs::remove_file(bp);
            }
        }
        Ok(removed_count)
    }

    pub fn stats(&self) -> VortexStats {
        let mut st = VortexStats::default();
        let Ok(conn) = self.db.lock() else {
            return st;
        };
        st.mode = conn
            .query_row("SELECT value FROM meta WHERE key = 'mode'", [], |r| {
                r.get::<_, String>(0)
            })
            .ok()
            .and_then(|s| s.parse::<i32>().ok())
            .map(|m| if m == MODE_OPTIMIZED { MODE_OPTIMIZED } else { MODE_STANDARD })
            .unwrap_or(MODE_STANDARD);

        if let Ok(mut stmt) = conn.prepare("SELECT state, COUNT(*) FROM entries GROUP BY state") {
            if let Ok(rows) = stmt.query_map([], |r| Ok((r.get::<_, i32>(0)?, r.get::<_, i64>(1)?))) {
                for row in rows.flatten() {
                    match row.0 {
                        STATE_OPTIMIZED => st.optimized_count = row.1.max(0) as u64,
                        STATE_SKIPPED => st.skipped_count = row.1.max(0) as u64,
                        STATE_ERROR => st.error_count = row.1.max(0) as u64,
                        _ => {}
                    }
                }
            }
        }

        // Compute distinct blob storage once and split shared blobs evenly by ref_count
        // so category sums match actual disk usage with zero double-counting.
        let mut blob_sizes: HashMap<String, (u64, u64, u64)> = HashMap::new(); // hash -> (stored_size, ref_count, seen_count)
        if let Ok(mut stmt) = conn.prepare_cached("SELECT hash, stored_size, ref_count FROM blobs WHERE ref_count > 0") {
            if let Ok(rows) = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, i64>(1)?.max(0) as u64,
                    r.get::<_, i64>(2)?.max(1) as u64,
                ))
            }) {
                for (h, sz, rc) in rows.flatten() {
                    st.actual_vault_bytes = st.actual_vault_bytes.saturating_add(sz);
                    st.distinct_blob_count = st.distinct_blob_count.saturating_add(1);
                    blob_sizes.insert(h, (sz, rc, 0));
                }
            }
        }
        st.dedup_count = st.optimized_count.saturating_sub(st.distinct_blob_count);

        if let Ok(mut stmt) = conn.prepare_cached(
            "SELECT hash, orig_size, category FROM entries WHERE state = ?1 AND hash IS NOT NULL",
        ) {
            if let Ok(rows) = stmt.query_map(params![STATE_OPTIMIZED], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, i64>(1)?.max(0) as u64,
                    clamp_category(r.get::<_, i32>(2)?) as usize,
                ))
            }) {
                for (h, orig, cat) in rows.flatten() {
                    st.logical_optimized_bytes = st.logical_optimized_bytes.saturating_add(orig);
                    let share = if let Some(&mut (sz, rc, ref mut seen)) = blob_sizes.get_mut(&h) {
                        *seen += 1;
                        let base = sz / rc;
                        let rem = sz % rc;
                        if *seen <= rem { base + 1 } else { base }
                    } else {
                        0
                    };
                    st.per_category_stored_bytes[cat] =
                        st.per_category_stored_bytes[cat].saturating_add(share);
                    st.per_category_saved_bytes[cat] = st.per_category_saved_bytes[cat]
                        .saturating_add(orig.saturating_sub(share));
                }
            }
        }

        st.saved_bytes = st
            .logical_optimized_bytes
            .saturating_sub(st.actual_vault_bytes);
        st
    }

    fn lookup_entry_meta(&self, path_str: &str) -> Option<(i32, u64, i64)> {
        let conn = self.db.lock().ok()?;
        conn.query_row(
            "SELECT state, orig_size, mtime_ms FROM entries WHERE path = ?1",
            params![path_str],
            |r| {
                Ok((
                    r.get::<_, i32>(0)?,
                    r.get::<_, i64>(1)?.max(0) as u64,
                    r.get::<_, i64>(2)?,
                ))
            },
        )
        .optional()
        .ok()
        .flatten()
    }

    fn blob_exists_in_db(&self, hash: &str) -> bool {
        let Ok(conn) = self.db.lock() else {
            return false;
        };
        conn.query_row("SELECT 1 FROM blobs WHERE hash = ?1", params![hash], |_| Ok(()))
            .optional()
            .ok()
            .flatten()
            .is_some()
    }

    fn record_skipped(&self, path_str: &str, orig_size: u64, cat: i32, mtime: i64) {
        if let Ok(conn) = self.db.lock() {
            let _ = conn.execute(
                "INSERT INTO entries(path, hash, orig_size, stored_size, category, mtime_ms, state, updated_at, last_access_ms)
                 VALUES (?1, NULL, ?2, ?2, ?3, ?4, ?5, ?6, ?6)
                 ON CONFLICT(path) DO UPDATE SET
                    hash = NULL,
                    orig_size = excluded.orig_size,
                    stored_size = excluded.stored_size,
                    category = excluded.category,
                    mtime_ms = excluded.mtime_ms,
                    state = excluded.state,
                    updated_at = excluded.updated_at",
                params![path_str, orig_size as i64, cat, mtime, STATE_SKIPPED, now_ms()],
            );
        }
    }

    fn record_error(&self, path_str: &str, orig_size: u64, cat: i32, mtime: i64) {
        if let Ok(conn) = self.db.lock() {
            let _ = conn.execute(
                "INSERT INTO entries(path, hash, orig_size, stored_size, category, mtime_ms, state, updated_at, last_access_ms)
                 VALUES (?1, NULL, ?2, ?2, ?3, ?4, ?5, ?6, ?6)
                 ON CONFLICT(path) DO UPDATE SET
                    state = excluded.state,
                    mtime_ms = excluded.mtime_ms,
                    updated_at = excluded.updated_at",
                params![path_str, orig_size as i64, cat, mtime, STATE_ERROR, now_ms()],
            );
        }
    }

    fn rollback_entry_after_unlink_failure(
        &self,
        path_str: &str,
        hash: &str,
        orig_size: u64,
        cat: i32,
        mtime: i64,
    ) {
        let remove_blob = if let Ok(mut conn) = self.db.lock() {
            if let Ok(tx) = conn.transaction() {
                let _ = tx.execute(
                    "UPDATE entries SET state = ?1, hash = NULL, stored_size = ?2, category = ?3, mtime_ms = ?4, updated_at = ?5
                     WHERE path = ?6",
                    params![STATE_ERROR, orig_size as i64, cat, mtime, now_ms(), path_str],
                );
                let _ = tx.execute(
                    "UPDATE blobs SET ref_count = MAX(0, ref_count - 1) WHERE hash = ?1",
                    params![hash],
                );
                let rem: i64 = tx
                    .query_row("SELECT ref_count FROM blobs WHERE hash = ?1", params![hash], |r| r.get(0))
                    .optional()
                    .ok()
                    .flatten()
                    .unwrap_or(0);
                if rem <= 0 {
                    let _ = tx.execute("DELETE FROM blobs WHERE hash = ?1", params![hash]);
                }
                let _ = tx.commit();
                rem <= 0
            } else {
                false
            }
        } else {
            false
        };
        if remove_blob {
            if let Ok(bp) = self.blob_path(hash) {
                let _ = fs::remove_file(bp);
            }
        }
    }
}

fn decode_vtx_to_file(
    vtx_path: &Path,
    dest_path: &Path,
    expected_size: Option<u64>,
    expected_hash: Option<&str>,
) -> VortexResult<()> {
    let file = File::open(vtx_path)?;
    let file_len = file.metadata()?.len();
    if file_len < HEADER_SIZE as u64 {
        return Err(VortexError::Corrupt("truncated header".into()));
    }
    let mut reader = BufReader::with_capacity(64 * 1024, file);
    let mut header_buf = [0u8; HEADER_SIZE];
    reader.read_exact(&mut header_buf)?;
    let header = decode_header(&header_buf)?;
    if let Some(sz) = expected_size {
        if header.orig_size != sz {
            return Err(VortexError::Corrupt("header orig_size mismatch".into()));
        }
    }
    if let Some(exp) = expected_hash {
        if hex_encode(&header.sha256) != exp {
            return Err(VortexError::Corrupt("header sha256 mismatch".into()));
        }
    }
    let entries = read_table(&mut reader, &header, file_len)?;

    let out_file = OpenOptions::new().write(true).create_new(true).open(dest_path)?;
    let mut writer = BufWriter::with_capacity(64 * 1024, out_file);
    let mut hasher = Sha256::new();
    let mut scratch = Vec::new();

    struct TeeWriter<'a, W: Write> {
        inner: &'a mut W,
        hasher: &'a mut Sha256,
    }
    impl<W: Write> Write for TeeWriter<'_, W> {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.inner.write_all(buf)?;
            self.hasher.update(buf);
            Ok(buf.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            self.inner.flush()
        }
    }
    let mut tee = TeeWriter {
        inner: &mut writer,
        hasher: &mut hasher,
    };
    for entry in entries {
        decode_block_into(&mut reader, &header, entry, &mut scratch, &mut tee)?;
    }
    writer.flush()?;
    let inner = writer.into_inner().map_err(|e| VortexError::Io(e.to_string()))?;
    inner.sync_all()?;

    let actual: [u8; 32] = hasher.finalize().into();
    if actual != header.sha256 {
        return Err(VortexError::Corrupt("decoded sha256 mismatch".into()));
    }
    Ok(())
}

fn read_full_or_eof(reader: &mut impl Read, buf: &mut [u8]) -> io::Result<usize> {
    let mut filled = 0;
    while filled < buf.len() {
        let n = reader.read(&mut buf[filled..])?;
        if n == 0 {
            break;
        }
        filled += n;
    }
    Ok(filled)
}

fn global_slot() -> &'static Mutex<Option<VortexEngine>> {
    GLOBAL_ENGINE.get_or_init(|| Mutex::new(None))
}

pub fn init_global(vault_root: &Path) -> VortexResult<()> {
    let engine = VortexEngine::open(vault_root)?;
    let mut guard = global_slot()
        .lock()
        .map_err(|_| VortexError::Db("global lock poisoned".into()))?;
    *guard = Some(engine);
    Ok(())
}

pub fn with_global<R>(f: impl FnOnce(&VortexEngine) -> R) -> Option<R> {
    let guard = global_slot().lock().ok()?;
    guard.as_ref().map(f)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "rustgram_vortex_test_{tag}_{}_{}",
            std::process::id(),
            TMP_SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn compressible_payload(size: usize) -> Vec<u8> {
        let pattern = b"RustGram Vortex Storage lossless block test payload -- JSON {\"ok\":true,\"items\":[1,2,3,4,5]}\n";
        let mut out = Vec::with_capacity(size);
        while out.len() < size {
            let take = (size - out.len()).min(pattern.len());
            out.extend_from_slice(&pattern[..take]);
        }
        out
    }

    fn pseudo_random_bytes(size: usize) -> Vec<u8> {
        let mut x = 0x9e37_79b9_7f4a_7c15u64;
        let mut out = Vec::with_capacity(size);
        for _ in 0..size {
            x ^= x >> 12;
            x ^= x << 25;
            x ^= x >> 27;
            out.push(((x.wrapping_mul(0x2545_f491_4f6c_dd1d)) >> 56) as u8);
        }
        out
    }

    #[test]
    fn round_trip_compress_range_read_and_restore() {
        let root = temp_dir("round_trip");
        let engine = VortexEngine::open(root.join("vault")).unwrap();
        let src = root.join("docs/report.txt");
        fs::create_dir_all(src.parent().unwrap()).unwrap();
        let original = compressible_payload(700_000); // spans 3 blocks (256K each)
        fs::write(&src, &original).unwrap();

        let outcome = engine.optimize_file(&src, CAT_DOCUMENT).unwrap();
        match outcome {
            OptimizeOutcome::Optimized { orig_size, stored_size, deduped, .. } => {
                assert_eq!(orig_size, original.len() as u64);
                assert!(stored_size < orig_size / 5);
                assert!(!deduped);
            }
            other => panic!("expected optimized, got {other:?}"),
        }
        assert!(!src.exists());
        assert!(engine.is_optimized_path(&src));

        // Partial random-access range spanning block boundary (256K)
        let part = engine.read_range(&src, 260_000, 10_000).unwrap();
        assert_eq!(part, &original[260_000..270_000]);

        // Transparent materialize without removing from vault
        let mat = root.join("cache/report.txt");
        engine.materialize_to(&src, &mat).unwrap();
        assert_eq!(fs::read(&mat).unwrap(), original);
        assert!(engine.is_optimized_path(&src));

        // Full restore returns exact original bytes and clears vault blob
        engine.restore_file(&src).unwrap();
        assert_eq!(fs::read(&src).unwrap(), original);
        assert!(!engine.is_optimized_path(&src));
        let st = engine.stats();
        assert_eq!(st.optimized_count, 0);
        assert_eq!(st.actual_vault_bytes, 0);

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn skips_compressed_extensions_magic_and_random_data() {
        let root = temp_dir("skip_formats");
        let engine = VortexEngine::open(root.join("vault")).unwrap();

        // JPEG magic disguised with .bin extension
        let mut fake_jpg = vec![0xff, 0xd8, 0xff, 0xe0];
        fake_jpg.extend_from_slice(&compressible_payload(16_384));
        let jpg_path = root.join("photo.bin");
        fs::write(&jpg_path, &fake_jpg).unwrap();
        assert!(matches!(
            engine.optimize_file(&jpg_path, CAT_PHOTO).unwrap(),
            OptimizeOutcome::Skipped { reason: "magic" }
        ));
        assert!(jpg_path.exists());

        // High-entropy random payload with .txt extension
        let rnd_path = root.join("random.txt");
        fs::write(&rnd_path, pseudo_random_bytes(32_768)).unwrap();
        assert!(matches!(
            engine.optimize_file(&rnd_path, CAT_DOCUMENT).unwrap(),
            OptimizeOutcome::Skipped { reason: "low_sample_ratio" }
        ));
        assert!(rnd_path.exists());

        // Already-compressed extension (.zip)
        let zip_path = root.join("archive.zip");
        fs::write(&zip_path, compressible_payload(32_768)).unwrap();
        assert!(matches!(
            engine.optimize_file(&zip_path, CAT_DOCUMENT).unwrap(),
            OptimizeOutcome::Skipped { reason: "extension" }
        ));

        // Too small file (< 4 KiB)
        let small_path = root.join("tiny.txt");
        fs::write(&small_path, compressible_payload(512)).unwrap();
        assert!(matches!(
            engine.optimize_file(&small_path, CAT_DOCUMENT).unwrap(),
            OptimizeOutcome::Skipped { reason: "too_small" }
        ));

        // Re-scanning skipped file hits cached_skip immediately
        assert!(matches!(
            engine.optimize_file(&rnd_path, CAT_DOCUMENT).unwrap(),
            OptimizeOutcome::Skipped { reason: "cached_skip" }
        ));

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn deduplicates_identical_files_and_counts_stats_accurately() {
        let root = temp_dir("dedup");
        let engine = VortexEngine::open(root.join("vault")).unwrap();
        let data = compressible_payload(120_000);
        let p1 = root.join("a/file1.json");
        let p2 = root.join("b/file2.json");
        fs::create_dir_all(p1.parent().unwrap()).unwrap();
        fs::create_dir_all(p2.parent().unwrap()).unwrap();
        fs::write(&p1, &data).unwrap();
        fs::write(&p2, &data).unwrap();

        let o1 = engine.optimize_file(&p1, CAT_DOCUMENT).unwrap();
        let o2 = engine.optimize_file(&p2, CAT_OTHER).unwrap();
        let (h1, stored1) = match o1 {
            OptimizeOutcome::Optimized { hash, stored_size, deduped, .. } => {
                assert!(!deduped);
                (hash, stored_size)
            }
            other => panic!("unexpected {other:?}"),
        };
        match o2 {
            OptimizeOutcome::Optimized { hash, stored_size, deduped, .. } => {
                assert!(deduped);
                assert_eq!(hash, h1);
                assert_eq!(stored_size, stored1);
            }
            other => panic!("unexpected {other:?}"),
        }

        let st = engine.stats();
        assert_eq!(st.optimized_count, 2);
        assert_eq!(st.distinct_blob_count, 1);
        assert_eq!(st.dedup_count, 1);
        assert_eq!(st.actual_vault_bytes, stored1);
        assert_eq!(st.logical_optimized_bytes, (data.len() * 2) as u64);
        let cat_sum: u64 = st.per_category_stored_bytes.iter().sum();
        assert_eq!(cat_sum, st.actual_vault_bytes);

        // Purging dir a keeps blob alive for b!
        engine.purge_prefix(&root.join("a")).unwrap();
        assert!(!engine.is_optimized_path(&p1));
        assert!(engine.is_optimized_path(&p2));
        assert_eq!(engine.stats().distinct_blob_count, 1);
        engine.restore_file(&p2).unwrap();
        assert_eq!(fs::read(&p2).unwrap(), data);
        assert_eq!(engine.stats().actual_vault_bytes, 0);

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn detects_corrupted_blob_and_recovers_interrupted_commit() {
        let root = temp_dir("recover");
        let vault_dir = root.join("vault");
        let src = root.join("logs.txt");
        let data = compressible_payload(65_536);
        fs::write(&src, &data).unwrap();

        let hash = {
            let engine = VortexEngine::open(&vault_dir).unwrap();
            engine.set_mode(MODE_OPTIMIZED).unwrap();
            match engine.optimize_file(&src, CAT_DOCUMENT).unwrap() {
                OptimizeOutcome::Optimized { hash, .. } => hash,
                other => panic!("unexpected {other:?}"),
            }
        };

        // Simulate crash where original was left behind after SQLite commit.
        fs::write(&src, &data).unwrap();
        // Also leave a stale temp file in tmp/.
        let stale = vault_dir.join("tmp/stale.vtx.tmp");
        fs::write(&stale, b"partial").unwrap();

        let engine = VortexEngine::open(&vault_dir).unwrap();
        assert_eq!(engine.get_mode(), MODE_OPTIMIZED);
        assert!(!stale.exists());
        assert!(!src.exists());
        assert!(engine.is_optimized_path(&src));

        // Corrupt a payload byte inside the blob and ensure materialize rejects it!
        let bp = engine.blob_path(&hash).unwrap();
        let mut raw_blob = fs::read(&bp).unwrap();
        let last = raw_blob.len() - 1;
        raw_blob[last] ^= 0xff;
        fs::write(&bp, &raw_blob).unwrap();

        let out = root.join("out.txt");
        assert!(engine.materialize_to(&src, &out).is_err());
        assert!(!out.exists());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn rejects_zip_bomb_and_bad_headers() {
        let root = temp_dir("bad_header");
        let bad = root.join("bomb.vtx");
        let mut hdr = [0u8; HEADER_SIZE];
        hdr[0..4].copy_from_slice(VTX_MAGIC);
        hdr[4..6].copy_from_slice(&VTX_VERSION.to_le_bytes());
        hdr[6..8].copy_from_slice(&CODEC_DEFLATE.to_le_bytes());
        // Claim 10 GiB original size (above MAX_FILE_SIZE)
        hdr[8..16].copy_from_slice(&(10u64 * 1024 * 1024 * 1024).to_le_bytes());
        hdr[16..20].copy_from_slice(&DEFAULT_BLOCK_SIZE.to_le_bytes());
        hdr[20..24].copy_from_slice(&1u32.to_le_bytes());
        fs::write(&bad, hdr).unwrap();
        assert!(verify_vtx_file(&bad).is_err());

        let _ = fs::remove_dir_all(&root);
    }
}
