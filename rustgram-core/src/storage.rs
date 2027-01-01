use crate::error::{RustGramError, RustResult};
use crate::runtime::{emit_notification, is_ui_scrolling};
use dashmap::DashMap;
use moka::sync::Cache;
use rusqlite::{params, Connection, OpenFlags};
use std::collections::{HashMap, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{mpsc, Arc, Mutex, RwLock, RwLockReadGuard};
use std::thread;
use std::time::Duration;

const MAX_MESSAGES_PER_DIALOG: usize = 250;

/// Merge a batch without re-sorting and re-locking the hot history for every
/// message. Old pages must never evict newer messages from the bounded cache.
fn merge_message_batch(ring: &mut VecDeque<CachedMessage>, messages: &[&CachedMessage]) {
    if let [message] = messages {
        let message = *message;
        let index = ring.partition_point(|cached| cached.message_id > message.message_id);
        if let Some(cached) = ring
            .get_mut(index)
            .filter(|cached| cached.message_id == message.message_id)
        {
            cached.clone_from(message);
        } else if index < MAX_MESSAGES_PER_DIALOG {
            if ring.len() == MAX_MESSAGES_PER_DIALOG {
                ring.pop_back();
            }
            ring.insert(index, message.clone());
        }
        return;
    }

    let mut latest = HashMap::with_capacity(messages.len());
    for &message in messages {
        // The last occurrence in a batch contains the newest version.
        latest.insert(message.message_id, message);
    }
    let mut updates: Vec<_> = latest.values().copied().collect();
    if updates.len() > MAX_MESSAGES_PER_DIALOG {
        updates.select_nth_unstable_by(MAX_MESSAGES_PER_DIALOG - 1, |a, b| {
            b.message_id.cmp(&a.message_id)
        });
        updates.truncate(MAX_MESSAGES_PER_DIALOG);
    }
    ring.retain(|message| !latest.contains_key(&message.message_id));
    // At most 250 incoming payloads are cloned, including for a large import.
    ring.extend(updates.into_iter().cloned());
    ring.make_contiguous()
        .sort_unstable_by(|a, b| b.message_id.cmp(&a.message_id));
    ring.truncate(MAX_MESSAGES_PER_DIALOG);
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct CachedDialog {
    pub dialog_id: i64,
    pub date: i32,
    pub unread_count: i32,
    pub top_message: i32,
    pub raw_tl: Vec<u8>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct CachedMessage {
    pub dialog_id: i64,
    pub message_id: i32,
    pub date: i32,
    pub flags: i32,
    pub text: String,
    pub raw_tl: Vec<u8>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct CachedEntity {
    pub id: i64,
    pub raw_tl: Vec<u8>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct FtsSearchHit {
    pub dialog_id: i64,
    pub message_id: i32,
    pub date: i32,
    pub snippet: String,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct StorageStats {
    pub cached_dialogs: u64,
    pub cached_users: u64,
    pub cached_chats: u64,
    pub hot_message_dialogs: u64,
    pub l1_hits: u64,
    pub l2_hits: u64,
}

enum WriteOp {
    UpsertDialog(CachedDialog),
    UpsertDialogs(Vec<CachedDialog>),
    UpsertMessages(Vec<CachedMessage>),
    UpsertUser(CachedEntity),
    UpsertChat(CachedEntity),
    DeleteMessage { dialog_id: i64, message_id: i32 },
    DeleteDialog(i64),
    Flush(mpsc::SyncSender<RustResult<()>>),
    Shutdown,
}

// A stale Arc<AccountStorage> must not keep SQLite connections or its thread alive.
// Each operation pins these handles until it has enqueued its final write or read its data.
struct DbHandles {
    readers: Vec<Mutex<Connection>>,
    writer: Option<thread::JoinHandle<RustResult<()>>>,
}

impl DbHandles {
    fn close(&mut self, tx: &mpsc::SyncSender<WriteOp>) -> RustResult<()> {
        let Some(writer) = self.writer.take() else {
            return Ok(());
        };
        self.readers.clear();
        // The exclusive lifecycle guard excludes new sends. Shutdown is a FIFO barrier
        // even with a full channel. No writer code acquires the lifecycle guard.
        let sent = tx.send(WriteOp::Shutdown);
        writer.join().map_err(|_| RustGramError::Storage {
            reason: "Storage writer terminated unexpectedly".into(),
        })??;
        sent.map_err(|_| RustGramError::Storage {
            reason: "Storage writer channel closed before shutdown".into(),
        })
    }
}

pub struct AccountStorage {
    account: i32,
    active: RwLock<DbHandles>,
    writer_failed: Arc<AtomicBool>,
    dialogs_l1: DashMap<i64, CachedDialog>,
    messages_l1: Cache<i64, Arc<RwLock<VecDeque<CachedMessage>>>>,
    users_l1: Cache<i64, Vec<u8>>,
    user_status_l1: DashMap<i64, i32>,
    chats_l1: Cache<i64, Vec<u8>>,
    reader_rr: AtomicUsize,
    writer_tx: mpsc::SyncSender<WriteOp>,
    l1_hits: Arc<AtomicUsize>,
    l2_hits: Arc<AtomicUsize>,
}

pub(crate) fn identity_db_path(db_path: &str, identity: i64) -> RustResult<PathBuf> {
    if identity <= 0 {
        return Err(RustGramError::Storage {
            reason: "Authenticated storage identity required".into(),
        });
    }
    let base = Path::new(db_path);
    let name = base.file_name().ok_or_else(|| RustGramError::Storage {
        reason: "Invalid storage path".into(),
    })?;
    Ok(base
        .parent()
        .unwrap_or_else(|| Path::new(""))
        .join("identities")
        .join(identity.to_string())
        .join(name))
}

pub(crate) fn open_identity_database(db_path: &str, identity: i64) -> RustResult<Connection> {
    let path = identity_db_path(db_path, identity)?;
    std::fs::create_dir_all(path.parent().ok_or_else(|| RustGramError::Storage {
        reason: "Invalid storage path".into(),
    })?)?;
    let mut conn = Connection::open(path)?;
    conn.busy_timeout(Duration::from_secs(5))?;
    let tx = conn.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    let bound: bool = tx.query_row("SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type='table' AND name='rustgram_identity')", [], |row| row.get(0))?;
    if !bound {
        let populated: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name NOT LIKE 'sqlite_%')",
            [],
            |row| row.get(0),
        )?;
        if populated {
            return Err(RustGramError::Storage {
                reason: "Unbound storage retained without assigning an owner".into(),
            });
        }
        tx.execute_batch("CREATE TABLE rustgram_identity (id INTEGER PRIMARY KEY CHECK(id=1), user_id INTEGER NOT NULL);")?;
        tx.execute(
            "INSERT INTO rustgram_identity(id, user_id) VALUES(1, ?1)",
            params![identity],
        )?;
    }
    let owners: Vec<i64> = {
        let mut stmt = tx.prepare("SELECT user_id FROM rustgram_identity")?;
        let rows = stmt.query_map([], |row| row.get(0))?;
        rows.collect::<Result<_, _>>()?
    };
    if owners != [identity] {
        return Err(RustGramError::Storage {
            reason: "Storage identity does not match authenticated owner".into(),
        });
    }
    tx.commit()?;
    Ok(conn)
}

#[cfg(target_pointer_width = "64")]
const SQLITE_MMAP_BYTES: u64 = 64 * 1024 * 1024;
#[cfg(not(target_pointer_width = "64"))]
const SQLITE_MMAP_BYTES: u64 = 16 * 1024 * 1024;

fn configure_sqlite_pragmas(conn: &Connection) -> RustResult<()> {
    conn.execute_batch(&format!(
        "PRAGMA journal_mode = WAL;
         PRAGMA synchronous = NORMAL;
         PRAGMA wal_autocheckpoint = 1000;
         PRAGMA mmap_size = {SQLITE_MMAP_BYTES};
         PRAGMA cache_size = -16384;
         PRAGMA temp_store = MEMORY;
         PRAGMA busy_timeout = 5000;"
    ))?;
    Ok(())
}

fn init_schema(conn: &Connection) -> RustResult<()> {
    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS dialogs_cache (
            dialog_id INTEGER PRIMARY KEY,
            date INTEGER NOT NULL,
            unread_count INTEGER NOT NULL,
            top_message INTEGER NOT NULL,
            raw BLOB NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_dialogs_date ON dialogs_cache(date DESC);
        CREATE TABLE IF NOT EXISTS messages_cache (
            dialog_id INTEGER NOT NULL,
            message_id INTEGER NOT NULL,
            date INTEGER NOT NULL,
            flags INTEGER NOT NULL,
            raw BLOB NOT NULL,
            PRIMARY KEY(dialog_id, message_id)
        );
        CREATE INDEX IF NOT EXISTS idx_messages_dialog_date ON messages_cache(dialog_id, date DESC, message_id DESC);
        CREATE TABLE IF NOT EXISTS users_cache (
            user_id INTEGER PRIMARY KEY,
            raw BLOB NOT NULL
        );
        CREATE TABLE IF NOT EXISTS chats_cache (
            chat_id INTEGER PRIMARY KEY,
            raw BLOB NOT NULL
        );
        CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts USING fts5(
            text,
            dialog_id UNINDEXED,
            message_id UNINDEXED,
            tokenize='trigram'
        );",
    )?;
    Ok(())
}

fn apply_write_op(conn: &mut Connection, op: WriteOp) -> RustResult<()> {
    match op {
        WriteOp::UpsertDialog(d) => {
            conn.execute(
                "INSERT INTO dialogs_cache (dialog_id, date, unread_count, top_message, raw)
                 VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(dialog_id) DO UPDATE SET
                 date=excluded.date, unread_count=excluded.unread_count,
                 top_message=excluded.top_message, raw=excluded.raw",
                params![d.dialog_id, d.date, d.unread_count, d.top_message, d.raw_tl],
            )?;
            Ok(())
        }
        WriteOp::UpsertDialogs(batch) => {
            let tx = conn.transaction()?;
            for d in batch {
                tx.execute(
                    "INSERT INTO dialogs_cache (dialog_id, date, unread_count, top_message, raw)
                         VALUES (?1, ?2, ?3, ?4, ?5)
                         ON CONFLICT(dialog_id) DO UPDATE SET
                         date=excluded.date, unread_count=excluded.unread_count,
                         top_message=excluded.top_message, raw=excluded.raw",
                    params![d.dialog_id, d.date, d.unread_count, d.top_message, d.raw_tl],
                )?;
            }
            tx.commit()?;
            Ok(())
        }
        WriteOp::UpsertMessages(batch) => {
            let tx = conn.transaction()?;
            for m in batch {
                tx.execute(
                    "INSERT INTO messages_cache (dialog_id, message_id, date, flags, raw)
                         VALUES (?1, ?2, ?3, ?4, ?5)
                         ON CONFLICT(dialog_id, message_id) DO UPDATE SET
                         date=excluded.date, flags=excluded.flags, raw=excluded.raw",
                    params![m.dialog_id, m.message_id, m.date, m.flags, m.raw_tl],
                )?;
                tx.execute(
                    "DELETE FROM messages_fts WHERE dialog_id = ?1 AND message_id = ?2",
                    params![m.dialog_id, m.message_id],
                )?;
                if !m.text.is_empty() {
                    tx.execute(
                            "INSERT INTO messages_fts (text, dialog_id, message_id) VALUES (?1, ?2, ?3)",
                            params![m.text, m.dialog_id, m.message_id],
                        )?;
                }
            }
            tx.commit()?;
            Ok(())
        }
        WriteOp::UpsertUser(u) => {
            conn.execute(
                "INSERT INTO users_cache (user_id, raw) VALUES (?1, ?2)
                 ON CONFLICT(user_id) DO UPDATE SET raw=excluded.raw",
                params![u.id, u.raw_tl],
            )?;
            Ok(())
        }
        WriteOp::UpsertChat(c) => {
            conn.execute(
                "INSERT INTO chats_cache (chat_id, raw) VALUES (?1, ?2)
                 ON CONFLICT(chat_id) DO UPDATE SET raw=excluded.raw",
                params![c.id, c.raw_tl],
            )?;
            Ok(())
        }
        WriteOp::DeleteMessage {
            dialog_id,
            message_id,
        } => {
            let tx = conn.transaction()?;
            tx.execute(
                "DELETE FROM messages_cache WHERE dialog_id = ?1 AND message_id = ?2",
                params![dialog_id, message_id],
            )?;
            tx.execute(
                "DELETE FROM messages_fts WHERE dialog_id = ?1 AND message_id = ?2",
                params![dialog_id, message_id],
            )?;
            tx.commit()?;
            Ok(())
        }
        WriteOp::DeleteDialog(dialog_id) => {
            let tx = conn.transaction()?;
            tx.execute(
                "DELETE FROM dialogs_cache WHERE dialog_id = ?1",
                params![dialog_id],
            )?;
            tx.execute(
                "DELETE FROM messages_cache WHERE dialog_id = ?1",
                params![dialog_id],
            )?;
            tx.execute(
                "DELETE FROM messages_fts WHERE dialog_id = ?1",
                params![dialog_id],
            )?;
            tx.commit()?;
            Ok(())
        }
        WriteOp::Flush(_) | WriteOp::Shutdown => Err(RustGramError::Storage {
            reason: "Unexpected writer control operation".into(),
        }),
    }
}

impl AccountStorage {
    pub fn open(account: i32, db_path: &str) -> RustResult<Self> {
        let path = Path::new(db_path);
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                std::fs::create_dir_all(parent)?;
            }
        }

        Self::from_connection(account, path, Connection::open(path)?)
    }

    pub fn open_for_identity(account: i32, db_path: &str, identity: i64) -> RustResult<Self> {
        let conn = open_identity_database(db_path, identity)?;
        Self::from_connection(account, &identity_db_path(db_path, identity)?, conn)
    }

    fn from_connection(account: i32, path: &Path, mut writer_conn: Connection) -> RustResult<Self> {
        configure_sqlite_pragmas(&writer_conn)?;
        init_schema(&writer_conn)?;

        let mut readers = Vec::with_capacity(4);
        let flags = OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX;
        let reader_pragmas = format!(
            "PRAGMA mmap_size = {SQLITE_MMAP_BYTES};
             PRAGMA cache_size = -8192;
             PRAGMA temp_store = MEMORY;
             PRAGMA busy_timeout = 5000;"
        );
        for _ in 0..4 {
            let conn = Connection::open_with_flags(path, flags)?;
            let _ = conn.execute_batch(&reader_pragmas);
            readers.push(Mutex::new(conn));
        }

        let dialogs_l1 = DashMap::with_capacity(512);
        {
            if let Ok(mut stmt) = writer_conn.prepare(
                "SELECT dialog_id, date, unread_count, top_message, raw FROM dialogs_cache ORDER BY date DESC LIMIT 500",
            ) {
                if let Ok(rows) = stmt.query_map([], |row| {
                    Ok(CachedDialog {
                        dialog_id: row.get(0)?,
                        date: row.get(1)?,
                        unread_count: row.get(2)?,
                        top_message: row.get(3)?,
                        raw_tl: row.get(4)?,
                    })
                }) {
                    for d in rows.flatten() {
                        dialogs_l1.insert(d.dialog_id, d);
                    }
                }
            }
        }

        let (writer_tx, writer_rx) = mpsc::sync_channel::<WriteOp>(4096);
        let writer_failed = Arc::new(AtomicBool::new(false));
        let failed = Arc::clone(&writer_failed);
        let thread_name = format!("rustgram-db-writer-{}", account);
        let writer = thread::Builder::new()
            .name(thread_name)
            .spawn(move || {
                let mut first_error: Option<String> = None;
                while let Ok(op) = writer_rx.recv() {
                    match op {
                        WriteOp::Shutdown => break,
                        WriteOp::Flush(ack) => {
                            // Sticky for this handle: a later successful write cannot
                            // certify a previously rejected operation as persisted.
                            let result = first_error.as_ref().map_or(Ok(()), |reason| {
                                Err(RustGramError::Storage {
                                    reason: reason.clone(),
                                })
                            });
                            let _ = ack.send(result);
                            continue;
                        }
                        _ => {}
                    }
                    if is_ui_scrolling() {
                        thread::sleep(Duration::from_millis(2));
                    }
                    if let Err(error) = apply_write_op(&mut writer_conn, op) {
                        failed.store(true, Ordering::Release);
                        first_error.get_or_insert_with(|| error.to_string());
                    }
                }
                first_error.map_or(Ok(()), |reason| Err(RustGramError::Storage { reason }))
            })
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })?;

        Ok(Self {
            account,
            active: RwLock::new(DbHandles { readers, writer: Some(writer) }),
            writer_failed,
            dialogs_l1,
            messages_l1: Cache::builder().max_capacity(256).build(),
            users_l1: Cache::builder().max_capacity(8192).build(),
            user_status_l1: DashMap::with_capacity(2048),
            chats_l1: Cache::builder().max_capacity(4096).build(),
            reader_rr: AtomicUsize::new(0),
            writer_tx,
            l1_hits: Arc::new(AtomicUsize::new(0)),
            l2_hits: Arc::new(AtomicUsize::new(0)),
        })
    }

    fn require_active(&self) -> RustResult<RwLockReadGuard<'_, DbHandles>> {
        let guard = self.active.read().map_err(|_| RustGramError::Storage {
            reason: "Storage lifecycle lock poisoned".into(),
        })?;
        if guard.writer.is_none() {
            return Err(RustGramError::Storage {
                reason: "Storage generation retired".into(),
            });
        }
        Ok(guard)
    }

    fn invalidate_l1(&self) {
        self.dialogs_l1.clear();
        self.messages_l1.invalidate_all();
        self.users_l1.invalidate_all();
        self.user_status_l1.clear();
        self.chats_l1.invalidate_all();
    }

    fn enqueue(&self, op: WriteOp) -> RustResult<()> {
        self.writer_tx.send(op).map_err(|_| {
            self.writer_failed.store(true, Ordering::Release);
            self.invalidate_l1();
            RustGramError::Storage {
                reason: "Storage writer channel closed".into(),
            }
        })
    }

    pub fn retire(&self) -> RustResult<()> {
        let mut guard = self.active.write().map_err(|_| RustGramError::Storage {
            reason: "Storage lifecycle lock poisoned".into(),
        })?;
        let result = guard.close(&self.writer_tx);
        if result.is_err() {
            self.writer_failed.store(true, Ordering::Release);
        }
        self.invalidate_l1();
        result
    }

    fn next_reader<'a>(&self, handles: &'a DbHandles) -> &'a Mutex<Connection> {
        let idx = self.reader_rr.fetch_add(1, Ordering::Relaxed) % handles.readers.len();
        &handles.readers[idx]
    }

    pub fn put_dialog(&self, dialog: CachedDialog) -> RustResult<()> {
        let _active = self.require_active()?;
        self.dialogs_l1.insert(dialog.dialog_id, dialog.clone());
        self.enqueue(WriteOp::UpsertDialog(dialog))
    }

    pub fn put_dialogs(&self, dialogs: Vec<CachedDialog>) -> RustResult<()> {
        let _active = self.require_active()?;
        if dialogs.is_empty() {
            return Ok(());
        }
        for d in &dialogs {
            self.dialogs_l1.insert(d.dialog_id, d.clone());
        }
        self.enqueue(WriteOp::UpsertDialogs(dialogs))
    }

    pub fn get_dialogs(&self, limit: u32, offset: u32) -> RustResult<Vec<CachedDialog>> {
        let _active = self.require_active()?;
        if !self.writer_failed.load(Ordering::Acquire)
            && offset == 0
            && !self.dialogs_l1.is_empty()
            && (limit as usize) <= self.dialogs_l1.len()
        {
            self.l1_hits.fetch_add(1, Ordering::Relaxed);
            let mut items: Vec<CachedDialog> =
                self.dialogs_l1.iter().map(|e| e.value().clone()).collect();
            items.sort_unstable_by(|a, b| {
                b.date.cmp(&a.date).then(b.top_message.cmp(&a.top_message))
            });
            items.truncate(limit as usize);
            return Ok(items);
        }

        let reader = self.next_reader(&_active);
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let mut stmt = conn.prepare_cached(
            "SELECT dialog_id, date, unread_count, top_message, raw FROM dialogs_cache
             ORDER BY date DESC LIMIT ?1 OFFSET ?2",
        )?;
        let rows = stmt.query_map(params![limit, offset], |row| {
            Ok(CachedDialog {
                dialog_id: row.get(0)?,
                date: row.get(1)?,
                unread_count: row.get(2)?,
                top_message: row.get(3)?,
                raw_tl: row.get(4)?,
            })
        })?;
        let mut out = Vec::with_capacity(limit.clamp(0, 256) as usize);
        for item in rows {
            let d = item?;
            self.dialogs_l1.insert(d.dialog_id, d.clone());
            out.push(d);
        }
        self.l2_hits.fetch_add(1, Ordering::Relaxed);
        Ok(out)
    }

    pub fn put_messages(&self, messages: Vec<CachedMessage>) -> RustResult<()> {
        let _active = self.require_active()?;
        if messages.is_empty() {
            return Ok(());
        }
        let mut by_dialog: HashMap<i64, Vec<&CachedMessage>> = HashMap::new();
        for message in &messages {
            by_dialog
                .entry(message.dialog_id)
                .or_default()
                .push(message);
        }
        for (dialog_id, batch) in by_dialog {
            let ring = self.messages_l1.get_with(dialog_id, || {
                Arc::new(RwLock::new(VecDeque::with_capacity(
                    MAX_MESSAGES_PER_DIALOG,
                )))
            });
            if let Ok(mut guard) = ring.write() {
                merge_message_batch(&mut guard, &batch);
            };
        }
        self.enqueue(WriteOp::UpsertMessages(messages))
    }

    pub fn get_messages(
        &self,
        dialog_id: i64,
        limit: u32,
        max_id: i32,
    ) -> RustResult<Vec<CachedMessage>> {
        let _active = self.require_active()?;
        if !self.writer_failed.load(Ordering::Acquire) && (max_id == 0 || max_id == i32::MAX) {
            if let Some(ring) = self.messages_l1.get(&dialog_id) {
                if let Ok(guard) = ring.read() {
                    if !guard.is_empty() && (limit as usize) <= guard.len() {
                        self.l1_hits.fetch_add(1, Ordering::Relaxed);
                        return Ok(guard.iter().take(limit as usize).cloned().collect());
                    }
                }
            }
        }

        let reader = self.next_reader(&_active);
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let effective_max = if max_id <= 0 { i32::MAX } else { max_id };
        let mut stmt = conn.prepare_cached(
            "SELECT m.dialog_id, m.message_id, m.date, m.flags, COALESCE(f.text, ''), m.raw
             FROM messages_cache m
             LEFT JOIN messages_fts f ON f.dialog_id = m.dialog_id AND f.message_id = m.message_id
             WHERE m.dialog_id = ?1 AND m.message_id < ?2
             ORDER BY m.message_id DESC LIMIT ?3",
        )?;
        let rows = stmt.query_map(params![dialog_id, effective_max, limit], |row| {
            Ok(CachedMessage {
                dialog_id: row.get(0)?,
                message_id: row.get(1)?,
                date: row.get(2)?,
                flags: row.get(3)?,
                text: row.get(4)?,
                raw_tl: row.get(5)?,
            })
        })?;
        let mut out = Vec::with_capacity(limit.clamp(0, 256) as usize);
        for row in rows {
            out.push(row?);
        }
        if !out.is_empty() && (max_id == 0 || max_id == i32::MAX) {
            let ring = self.messages_l1.get_with(dialog_id, || {
                Arc::new(RwLock::new(VecDeque::with_capacity(
                    MAX_MESSAGES_PER_DIALOG,
                )))
            });
            if let Ok(mut guard) = ring.write() {
                guard.clear();
                for msg in out.iter().take(MAX_MESSAGES_PER_DIALOG) {
                    guard.push_back(msg.clone());
                }
            };
        }
        self.l2_hits.fetch_add(1, Ordering::Relaxed);
        Ok(out)
    }

    pub fn put_user(&self, user: CachedEntity) -> RustResult<()> {
        let _active = self.require_active()?;
        self.users_l1.insert(user.id, user.raw_tl.clone());
        self.enqueue(WriteOp::UpsertUser(user))
    }

    pub fn put_user_with_status(&self, user: CachedEntity, status_expires: i32) -> RustResult<()> {
        let _active = self.require_active()?;
        self.user_status_l1.insert(user.id, status_expires);
        self.users_l1.insert(user.id, user.raw_tl.clone());
        self.enqueue(WriteOp::UpsertUser(user))
    }

    pub fn update_user_status(&self, user_id: i64, status_expires: i32) {
        let Ok(_active) = self.require_active() else {
            return;
        };
        self.user_status_l1.insert(user_id, status_expires);
    }

    pub fn get_user_with_status(&self, user_id: i64) -> Option<(Vec<u8>, i32)> {
        let _active = self.require_active().ok()?;
        if self.writer_failed.load(Ordering::Acquire) {
            return None;
        }
        let raw = self.users_l1.get(&user_id)?;
        let status = self
            .user_status_l1
            .get(&user_id)
            .map(|v| *v.value())
            .unwrap_or(0);
        self.l1_hits.fetch_add(1, Ordering::Relaxed);
        Some((raw, status))
    }

    pub fn get_chat_l1(&self, chat_id: i64) -> Option<Vec<u8>> {
        let _active = self.require_active().ok()?;
        if self.writer_failed.load(Ordering::Acquire) {
            return None;
        }
        let raw = self.chats_l1.get(&chat_id)?;
        self.l1_hits.fetch_add(1, Ordering::Relaxed);
        Some(raw)
    }

    pub fn get_user(&self, user_id: i64) -> RustResult<Option<Vec<u8>>> {
        let _active = self.require_active()?;
        if let Some(raw) = self
            .users_l1
            .get(&user_id)
            .filter(|_| !self.writer_failed.load(Ordering::Acquire))
        {
            self.l1_hits.fetch_add(1, Ordering::Relaxed);
            return Ok(Some(raw));
        }
        let reader = self.next_reader(&_active);
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let mut stmt = conn.prepare_cached("SELECT raw FROM users_cache WHERE user_id = ?1")?;
        let mut rows = stmt.query(params![user_id])?;
        if let Some(row) = rows.next()? {
            let raw: Vec<u8> = row.get(0)?;
            self.users_l1.insert(user_id, raw.clone());
            self.l2_hits.fetch_add(1, Ordering::Relaxed);
            return Ok(Some(raw));
        }
        Ok(None)
    }

    pub fn put_chat(&self, chat: CachedEntity) -> RustResult<()> {
        let _active = self.require_active()?;
        self.chats_l1.insert(chat.id, chat.raw_tl.clone());
        self.enqueue(WriteOp::UpsertChat(chat))
    }

    pub fn get_chat(&self, chat_id: i64) -> RustResult<Option<Vec<u8>>> {
        let _active = self.require_active()?;
        if let Some(raw) = self
            .chats_l1
            .get(&chat_id)
            .filter(|_| !self.writer_failed.load(Ordering::Acquire))
        {
            self.l1_hits.fetch_add(1, Ordering::Relaxed);
            return Ok(Some(raw));
        }
        let reader = self.next_reader(&_active);
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let mut stmt = conn.prepare_cached("SELECT raw FROM chats_cache WHERE chat_id = ?1")?;
        let mut rows = stmt.query(params![chat_id])?;
        if let Some(row) = rows.next()? {
            let raw: Vec<u8> = row.get(0)?;
            self.chats_l1.insert(chat_id, raw.clone());
            self.l2_hits.fetch_add(1, Ordering::Relaxed);
            return Ok(Some(raw));
        }
        Ok(None)
    }

    pub fn delete_message(&self, dialog_id: i64, message_id: i32) -> RustResult<()> {
        let _active = self.require_active()?;
        if let Some(ring) = self.messages_l1.get(&dialog_id) {
            if let Ok(mut guard) = ring.write() {
                guard.retain(|m| m.message_id != message_id);
            }
        }
        self.enqueue(WriteOp::DeleteMessage {
            dialog_id,
            message_id,
        })
    }

    pub fn delete_dialog(&self, dialog_id: i64) -> RustResult<()> {
        let _active = self.require_active()?;
        self.dialogs_l1.remove(&dialog_id);
        self.messages_l1.invalidate(&dialog_id);
        self.enqueue(WriteOp::DeleteDialog(dialog_id))
    }

    pub fn index_message_text(
        &self,
        dialog_id: i64,
        message_id: i32,
        date: i32,
        text: String,
    ) -> RustResult<()> {
        if text.is_empty() {
            return Ok(());
        }
        self.put_messages(vec![CachedMessage {
            dialog_id,
            message_id,
            date,
            flags: 0,
            text,
            raw_tl: Vec::new(),
        }])
    }

    pub fn search_messages_fts(
        &self,
        dialog_id: Option<i64>,
        query: &str,
        limit: u32,
    ) -> RustResult<Vec<FtsSearchHit>> {
        let _active = self.require_active()?;
        let trimmed = query.trim();
        if trimmed.is_empty() {
            return Ok(Vec::new());
        }
        let reader = self.next_reader(&_active);
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let escaped = trimmed.replace('"', "\"\"");
        let fts_query = format!("\"{}\"", escaped);
        let char_len = trimmed.chars().count();
        let mut hits = Vec::new();
        if char_len >= 3 {
            if let Some(did) = dialog_id {
                let mut stmt = conn.prepare_cached(
                    "SELECT f.dialog_id, f.message_id, COALESCE(m.date, 0), f.text
                     FROM messages_fts f
                     LEFT JOIN messages_cache m ON m.dialog_id = f.dialog_id AND m.message_id = f.message_id
                     WHERE messages_fts MATCH ?1 AND f.dialog_id = ?2
                     ORDER BY f.message_id DESC LIMIT ?3",
                )?;
                let rows = stmt.query_map(params![fts_query, did, limit], |row| {
                    Ok(FtsSearchHit {
                        dialog_id: row.get(0)?,
                        message_id: row.get(1)?,
                        date: row.get(2)?,
                        snippet: row.get(3)?,
                    })
                })?;
                for row in rows {
                    hits.push(row?);
                }
            } else {
                let mut stmt = conn.prepare_cached(
                    "SELECT f.dialog_id, f.message_id, COALESCE(m.date, 0), f.text
                     FROM messages_fts f
                     LEFT JOIN messages_cache m ON m.dialog_id = f.dialog_id AND m.message_id = f.message_id
                     WHERE messages_fts MATCH ?1
                     ORDER BY m.date DESC, f.message_id DESC LIMIT ?2",
                )?;
                let rows = stmt.query_map(params![fts_query, limit], |row| {
                    Ok(FtsSearchHit {
                        dialog_id: row.get(0)?,
                        message_id: row.get(1)?,
                        date: row.get(2)?,
                        snippet: row.get(3)?,
                    })
                })?;
                for row in rows {
                    hits.push(row?);
                }
            }
        } else {
            let like_pattern = format!("%{}%", trimmed.replace('%', "\\%").replace('_', "\\_"));
            if let Some(did) = dialog_id {
                let mut stmt = conn.prepare_cached(
                    "SELECT f.dialog_id, f.message_id, COALESCE(m.date, 0), f.text
                     FROM messages_fts f
                     LEFT JOIN messages_cache m ON m.dialog_id = f.dialog_id AND m.message_id = f.message_id
                     WHERE f.dialog_id = ?1 AND f.text LIKE ?2 ESCAPE '\\'
                     ORDER BY f.message_id DESC LIMIT ?3",
                )?;
                let rows = stmt.query_map(params![did, like_pattern, limit], |row| {
                    Ok(FtsSearchHit {
                        dialog_id: row.get(0)?,
                        message_id: row.get(1)?,
                        date: row.get(2)?,
                        snippet: row.get(3)?,
                    })
                })?;
                for row in rows {
                    hits.push(row?);
                }
            } else {
                let mut stmt = conn.prepare_cached(
                    "SELECT f.dialog_id, f.message_id, COALESCE(m.date, 0), f.text
                     FROM messages_fts f
                     LEFT JOIN messages_cache m ON m.dialog_id = f.dialog_id AND m.message_id = f.message_id
                     WHERE f.text LIKE ?1 ESCAPE '\\'
                     ORDER BY m.date DESC, f.message_id DESC LIMIT ?2",
                )?;
                let rows = stmt.query_map(params![like_pattern, limit], |row| {
                    Ok(FtsSearchHit {
                        dialog_id: row.get(0)?,
                        message_id: row.get(1)?,
                        date: row.get(2)?,
                        snippet: row.get(3)?,
                    })
                })?;
                for row in rows {
                    hits.push(row?);
                }
            }
        }
        emit_notification(self.account, 1001, hits.len() as i64, 0, "fts_search_done");
        Ok(hits)
    }

    pub fn flush(&self) -> RustResult<()> {
        let _active = self.require_active()?;
        self.flush_writer()
    }

    // A successful barrier means every preceding queued write committed. It does
    // not checkpoint SQLite, sync cache4.db/the vault, or promise power-loss durability.
    fn flush_writer(&self) -> RustResult<()> {
        let (tx, rx) = mpsc::sync_channel(1);
        let result = self.enqueue(WriteOp::Flush(tx)).and_then(|()| {
            rx.recv().map_err(|_| RustGramError::Storage {
                reason: "Storage writer stopped before flush acknowledgment".into(),
            })?
        });
        if result.is_err() {
            self.writer_failed.store(true, Ordering::Release);
            self.invalidate_l1();
        }
        result
    }

    pub fn stats(&self) -> StorageStats {
        StorageStats {
            cached_dialogs: self.dialogs_l1.len() as u64,
            cached_users: self.users_l1.entry_count(),
            cached_chats: self.chats_l1.entry_count(),
            hot_message_dialogs: self.messages_l1.entry_count(),
            l1_hits: self.l1_hits.load(Ordering::Relaxed) as u64,
            l2_hits: self.l2_hits.load(Ordering::Relaxed) as u64,
        }
    }
}

impl Drop for AccountStorage {
    fn drop(&mut self) {
        let handles = self.active.get_mut().unwrap_or_else(|e| e.into_inner());
        let _ = handles.close(&self.writer_tx);
    }
}

#[cfg(test)]
mod regression_tests {
    use super::*;

    fn message(id: i32, text: &str) -> CachedMessage {
        CachedMessage {
            dialog_id: 42,
            message_id: id,
            date: id,
            flags: 0,
            text: text.into(),
            raw_tl: id.to_le_bytes().to_vec(),
        }
    }

    #[test]
    fn loading_older_pages_keeps_the_newest_hot_messages() {
        let mut ring: VecDeque<_> = (751..=1000).rev().map(|id| message(id, "new")).collect();
        let older = message(700, "old page");
        merge_message_batch(&mut ring, &[&older]);
        assert_eq!(ring.len(), MAX_MESSAGES_PER_DIALOG);
        assert_eq!(ring.front().unwrap().message_id, 1000);
        assert_eq!(ring.back().unwrap().message_id, 751);
        assert!(!ring.iter().any(|message| message.message_id == 700));
    }

    #[test]
    fn single_message_updates_keep_order_and_replace_existing_id() {
        let mut ring: VecDeque<_> = (1..=250).rev().map(|id| message(id, "old")).collect();
        let edited = message(200, "edited");
        let newer = message(251, "new");
        merge_message_batch(&mut ring, &[&edited]);
        merge_message_batch(&mut ring, &[&newer]);

        assert_eq!(ring.len(), MAX_MESSAGES_PER_DIALOG);
        assert_eq!(ring[0].message_id, 251);
        assert_eq!(ring[51].text, "edited");
        assert_eq!(ring[249].message_id, 2);
        assert!(ring
            .iter()
            .zip(ring.iter().skip(1))
            .all(|(a, b)| a.message_id > b.message_id));
    }

    #[test]
    fn merged_message_batch_deduplicates_edits_and_bounds_large_imports() {
        let mut ring = VecDeque::from([message(600, "cached"), message(400, "old")]);
        let mut incoming: Vec<_> = (1..=500).rev().map(|id| message(id, "import")).collect();
        incoming.push(message(400, "edited"));
        let references: Vec<_> = incoming.iter().collect();
        merge_message_batch(&mut ring, &references);
        let ids: Vec<_> = ring.iter().map(|message| message.message_id).collect();
        let mut expected = vec![600];
        expected.extend((252..=500).rev());
        assert_eq!(ids, expected);
        let edited = ring
            .iter()
            .find(|message| message.message_id == 400)
            .unwrap();
        assert_eq!(edited.text, "edited");
        assert_eq!(edited.raw_tl, 400i32.to_le_bytes());
    }
}

#[cfg(test)]
mod persistence_tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    struct Fixture(std::path::PathBuf);

    impl Fixture {
        fn new() -> Self {
            let path = std::env::temp_dir().join(format!(
                "rustgram-cache-{}-{}",
                std::process::id(),
                SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .unwrap()
                    .as_nanos()
            ));
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }

        fn path(&self) -> String {
            self.0.join("rust_cache.db").to_string_lossy().into()
        }
    }

    impl Drop for Fixture {
        fn drop(&mut self) {
            std::fs::remove_dir_all(&self.0).unwrap();
        }
    }

    fn dialog(id: i64) -> CachedDialog {
        CachedDialog {
            dialog_id: id,
            date: id as i32,
            unread_count: 0,
            top_message: 1,
            raw_tl: vec![id as u8],
        }
    }

    #[test]
    fn flush_reports_rejected_write_and_keeps_error_after_successful_writes() {
        let fixture = Fixture::new();
        let storage = AccountStorage::open(32001, &fixture.path()).unwrap();
        let conn = Connection::open(fixture.path()).unwrap();
        conn.execute_batch("CREATE TRIGGER reject_dialog BEFORE INSERT ON dialogs_cache WHEN NEW.dialog_id=42 BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END;").unwrap();
        storage.put_dialog(dialog(42)).unwrap();
        assert!(storage.flush().is_err());
        assert!(
            storage.get_dialogs(1, 0).unwrap().is_empty(),
            "failed L1 write must not survive a failed flush"
        );
        storage.put_dialog(dialog(43)).unwrap();
        assert!(
            storage.flush().is_err(),
            "later success must not hide an earlier discarded write"
        );
        assert_eq!(storage.get_dialogs(1, 0).unwrap()[0].dialog_id, 43);
        assert!(storage.retire().is_err());
        let reopened = AccountStorage::open(32001, &fixture.path()).unwrap();
        assert_eq!(
            reopened
                .get_dialogs(5, 0)
                .unwrap()
                .iter()
                .map(|d| d.dialog_id)
                .collect::<Vec<_>>(),
            [43]
        );
        reopened.retire().unwrap();
    }

    #[test]
    fn failed_batch_rolls_back_all_rows_and_flush_fails() {
        let fixture = Fixture::new();
        let storage = AccountStorage::open(32002, &fixture.path()).unwrap();
        let conn = Connection::open(fixture.path()).unwrap();
        conn.execute_batch("CREATE TRIGGER reject_dialog BEFORE INSERT ON dialogs_cache WHEN NEW.dialog_id=42 BEGIN SELECT RAISE(ABORT, 'synthetic batch failure'); END;").unwrap();
        storage
            .put_dialogs(vec![dialog(41), dialog(42), dialog(43)])
            .unwrap();
        assert!(storage.flush().is_err());
        assert_eq!(
            conn.query_row("SELECT COUNT(*) FROM dialogs_cache", [], |r| r
                .get::<_, i64>(0))
                .unwrap(),
            0
        );
        assert!(storage.get_dialogs(3, 0).unwrap().is_empty());
        assert!(storage.retire().is_err());
    }

    #[test]
    fn transaction_begin_and_commit_errors_reach_write_result() {
        let mut conn = Connection::open_in_memory().unwrap();
        init_schema(&conn).unwrap();
        conn.execute_batch("BEGIN").unwrap();
        assert!(apply_write_op(&mut conn, WriteOp::UpsertDialogs(vec![dialog(1)])).is_err());
        conn.execute_batch("ROLLBACK; PRAGMA foreign_keys=ON;
            CREATE TABLE parent(id INTEGER PRIMARY KEY);
            CREATE TABLE child(id INTEGER REFERENCES parent(id) DEFERRABLE INITIALLY DEFERRED);
            CREATE TRIGGER reject_commit AFTER INSERT ON dialogs_cache BEGIN INSERT INTO child VALUES(NEW.dialog_id); END;").unwrap();
        assert!(apply_write_op(&mut conn, WriteOp::UpsertDialogs(vec![dialog(2)])).is_err());
        assert!(conn.is_autocommit());
        assert_eq!(
            conn.query_row("SELECT COUNT(*) FROM dialogs_cache", [], |r| r
                .get::<_, i64>(0))
                .unwrap(),
            0
        );
    }

    #[test]
    fn retired_handles_cannot_repopulate_reopened_identity_or_l1() {
        let fixture = Fixture::new();
        let old = Arc::new(AccountStorage::open_for_identity(32003, &fixture.path(), 101).unwrap());
        old.put_dialog(dialog(1)).unwrap();
        old.retire().unwrap();
        let current = AccountStorage::open_for_identity(32003, &fixture.path(), 101).unwrap();
        current.put_dialog(dialog(2)).unwrap();
        current.flush().unwrap();
        assert!(old.put_dialog(dialog(3)).is_err());
        assert!(old
            .index_message_text(42, 7, 123, "late content".into())
            .is_err());
        assert!(old.get_dialogs(1, 0).is_err());
        assert_eq!(current.get_dialogs(5, 0).unwrap().len(), 2);
        current.retire().unwrap();
        let other = AccountStorage::open_for_identity(32003, &fixture.path(), 202).unwrap();
        assert!(other.get_dialogs(5, 0).unwrap().is_empty());
        assert!(other
            .search_messages_fts(None, "late", 40)
            .unwrap()
            .is_empty());
        other.retire().unwrap();
    }

    #[test]
    fn retire_closes_sqlite_even_if_the_old_handle_is_retained() {
        let fixture = Fixture::new();
        let storage = AccountStorage::open(32008, &fixture.path()).unwrap();
        let retained = Arc::new(storage);
        for id in 1..=256 {
            retained.put_dialog(dialog(id)).unwrap();
        }
        retained.retire().unwrap();
        {
            let handles = retained.active.read().unwrap();
            assert!(handles.writer.is_none());
            assert!(handles.readers.is_empty());
        }
        assert!(retained.put_dialog(dialog(257)).is_err());
        let db = Connection::open(fixture.path()).unwrap();
        let count: i64 = db.query_row("SELECT COUNT(*) FROM dialogs_cache", [], |r| r.get(0)).unwrap();
        assert_eq!(count, 256);
        drop(db);
        std::fs::remove_file(fixture.path()).unwrap();
    }

    #[test]
    fn writer_channel_closure_is_not_a_successful_flush() {
        let fixture = Fixture::new();
        let storage = AccountStorage::open(32004, &fixture.path()).unwrap();
        storage.writer_tx.send(WriteOp::Shutdown).unwrap();
        assert!(storage.flush().is_err());
    }

    #[test]
    fn failed_message_index_rolls_back_payload_and_bypasses_speculative_l1() {
        let fixture = Fixture::new();
        let storage = AccountStorage::open(32005, &fixture.path()).unwrap();
        let message = |text: &str, raw: u8| CachedMessage {
            dialog_id: 42,
            message_id: 7,
            date: 123,
            flags: 0,
            text: text.into(),
            raw_tl: vec![raw],
        };
        storage
            .put_messages(vec![message("persisted original", 1)])
            .unwrap();
        storage.flush().unwrap();
        let conn = Connection::open(fixture.path()).unwrap();
        conn.execute_batch("DROP TABLE messages_fts").unwrap();
        storage
            .put_messages(vec![message("rejected index", 2)])
            .unwrap();
        assert!(storage.flush().is_err());
        let raw: Vec<u8> = conn
            .query_row(
                "SELECT raw FROM messages_cache WHERE dialog_id=42 AND message_id=7",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(
            raw,
            [1],
            "an FTS failure must roll back its preceding payload write"
        );
        assert!(
            storage.get_messages(42, 1, 0).is_err(),
            "a failed L2 read must not be hidden by speculative L1 data"
        );
        assert!(storage.retire().is_err());
    }

    #[test]
    fn failed_entity_persistence_disables_direct_l1_reads() {
        let fixture = Fixture::new();
        let storage = AccountStorage::open(32006, &fixture.path()).unwrap();
        let conn = Connection::open(fixture.path()).unwrap();
        conn.execute_batch("CREATE TRIGGER reject_user BEFORE INSERT ON users_cache WHEN NEW.user_id=42 BEGIN SELECT RAISE(ABORT, 'synthetic user failure'); END;
            CREATE TRIGGER reject_chat BEFORE INSERT ON chats_cache WHEN NEW.chat_id=42 BEGIN SELECT RAISE(ABORT, 'synthetic chat failure'); END;").unwrap();
        storage
            .put_user_with_status(
                CachedEntity {
                    id: 42,
                    raw_tl: vec![1],
                },
                777,
            )
            .unwrap();
        storage
            .put_chat(CachedEntity {
                id: 42,
                raw_tl: vec![2],
            })
            .unwrap();
        assert!(storage.flush().is_err());
        assert!(storage.get_user_with_status(42).is_none());
        assert!(storage.get_chat_l1(42).is_none());
        assert!(storage.get_user(42).unwrap().is_none());
        assert!(storage.get_chat(42).unwrap().is_none());
        storage
            .put_user_with_status(
                CachedEntity {
                    id: 43,
                    raw_tl: vec![3],
                },
                888,
            )
            .unwrap();
        assert!(storage.flush().is_err());
        assert_eq!(storage.get_user(43).unwrap(), Some(vec![3]));
        assert!(
            storage.get_user_with_status(43).is_none(),
            "later success must not re-enable speculative L1"
        );
        assert!(storage.retire().is_err());
    }
}
