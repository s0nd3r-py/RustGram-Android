use crate::error::{RustGramError, RustResult};
use crate::runtime::{emit_notification, is_ui_scrolling};
use dashmap::DashMap;
use moka::sync::Cache;
use rusqlite::{params, Connection, OpenFlags};
use std::collections::{HashMap, VecDeque};
use std::path::Path;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{mpsc, Arc, Mutex, RwLock};
use std::thread;
use std::time::Duration;

const MAX_MESSAGES_PER_DIALOG: usize = 250;

/// Merge a batch without re-sorting and re-locking the hot history for every
/// message. Old pages must never evict newer messages from the bounded cache.
fn merge_message_batch(ring: &mut VecDeque<CachedMessage>, messages: &[&CachedMessage]) {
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
pub struct FtsMessageText {
    pub dialog_id: i64,
    pub message_id: i32,
    pub date: i32,
    pub text: String,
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
    IndexMessageTexts(Arc<Vec<FtsMessageText>>),
    UpsertUser(CachedEntity),
    UpsertChat(CachedEntity),
    DeleteMessage { dialog_id: i64, message_id: i32 },
    DeleteDialog(i64),
    Flush(mpsc::SyncSender<RustResult<()>>),
    Shutdown,
}

pub struct AccountStorage {
    account: i32,
    dialogs_l1: DashMap<i64, CachedDialog>,
    messages_l1: Cache<i64, Arc<RwLock<VecDeque<CachedMessage>>>>,
    users_l1: Cache<i64, Vec<u8>>,
    user_status_l1: DashMap<i64, i32>,
    chats_l1: Cache<i64, Vec<u8>>,
    readers: Vec<Arc<Mutex<Connection>>>,
    reader_rr: AtomicUsize,
    writer_tx: mpsc::SyncSender<WriteOp>,
    l1_hits: Arc<AtomicUsize>,
    l2_hits: Arc<AtomicUsize>,
}

fn configure_sqlite_pragmas(conn: &Connection) -> RustResult<()> {
    conn.execute_batch(
        "PRAGMA journal_mode = WAL;
         PRAGMA synchronous = NORMAL;
         PRAGMA mmap_size = 268435456;
         PRAGMA cache_size = -65536;
         PRAGMA temp_store = MEMORY;
         PRAGMA busy_timeout = 5000;",
    )?;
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

fn apply_write_op(conn: &mut Connection, op: WriteOp) -> bool {
    match op {
        WriteOp::UpsertDialog(d) => {
            let _ = conn.execute(
                "INSERT INTO dialogs_cache (dialog_id, date, unread_count, top_message, raw)
                 VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(dialog_id) DO UPDATE SET
                 date=excluded.date, unread_count=excluded.unread_count,
                 top_message=excluded.top_message, raw=excluded.raw",
                params![d.dialog_id, d.date, d.unread_count, d.top_message, d.raw_tl],
            );
            true
        }
        WriteOp::UpsertDialogs(batch) => {
            if let Ok(tx) = conn.transaction() {
                for d in batch {
                    let _ = tx.execute(
                        "INSERT INTO dialogs_cache (dialog_id, date, unread_count, top_message, raw)
                         VALUES (?1, ?2, ?3, ?4, ?5)
                         ON CONFLICT(dialog_id) DO UPDATE SET
                         date=excluded.date, unread_count=excluded.unread_count,
                         top_message=excluded.top_message, raw=excluded.raw",
                        params![d.dialog_id, d.date, d.unread_count, d.top_message, d.raw_tl],
                    );
                }
                let _ = tx.commit();
            }
            true
        }
        WriteOp::UpsertMessages(batch) => {
            if let Ok(tx) = conn.transaction() {
                for m in batch {
                    let _ = tx.execute(
                        "INSERT INTO messages_cache (dialog_id, message_id, date, flags, raw)
                         VALUES (?1, ?2, ?3, ?4, ?5)
                         ON CONFLICT(dialog_id, message_id) DO UPDATE SET
                         date=excluded.date, flags=excluded.flags, raw=excluded.raw",
                        params![m.dialog_id, m.message_id, m.date, m.flags, m.raw_tl],
                    );
                    let _ = tx.execute(
                        "DELETE FROM messages_fts WHERE dialog_id = ?1 AND message_id = ?2",
                        params![m.dialog_id, m.message_id],
                    );
                    if !m.text.is_empty() {
                        let _ = tx.execute(
                            "INSERT INTO messages_fts (text, dialog_id, message_id) VALUES (?1, ?2, ?3)",
                            params![m.text, m.dialog_id, m.message_id],
                        );
                    }
                }
                let _ = tx.commit();
            }
            true
        }
        WriteOp::IndexMessageTexts(batch) => {
            if let Ok(tx) = conn.transaction() {
                for message in batch.iter() {
                    // Keep cached TL bytes and flags intact: this path updates only
                    // the searchable text and date metadata.
                    let _ = tx.execute(
                        "INSERT INTO messages_cache (dialog_id, message_id, date, flags, raw)
                         VALUES (?1, ?2, ?3, 0, X'')
                         ON CONFLICT(dialog_id, message_id) DO UPDATE SET date=excluded.date",
                        params![message.dialog_id, message.message_id, message.date],
                    );
                    let _ = tx.execute(
                        "DELETE FROM messages_fts WHERE dialog_id = ?1 AND message_id = ?2",
                        params![message.dialog_id, message.message_id],
                    );
                    if !message.text.is_empty() {
                        let _ = tx.execute(
                            "INSERT INTO messages_fts (text, dialog_id, message_id) VALUES (?1, ?2, ?3)",
                            params![message.text, message.dialog_id, message.message_id],
                        );
                    }
                }
                let _ = tx.commit();
            }
            true
        }
        WriteOp::UpsertUser(u) => {
            let _ = conn.execute(
                "INSERT INTO users_cache (user_id, raw) VALUES (?1, ?2)
                 ON CONFLICT(user_id) DO UPDATE SET raw=excluded.raw",
                params![u.id, u.raw_tl],
            );
            true
        }
        WriteOp::UpsertChat(c) => {
            let _ = conn.execute(
                "INSERT INTO chats_cache (chat_id, raw) VALUES (?1, ?2)
                 ON CONFLICT(chat_id) DO UPDATE SET raw=excluded.raw",
                params![c.id, c.raw_tl],
            );
            true
        }
        WriteOp::DeleteMessage {
            dialog_id,
            message_id,
        } => {
            let _ = conn.execute(
                "DELETE FROM messages_cache WHERE dialog_id = ?1 AND message_id = ?2",
                params![dialog_id, message_id],
            );
            let _ = conn.execute(
                "DELETE FROM messages_fts WHERE dialog_id = ?1 AND message_id = ?2",
                params![dialog_id, message_id],
            );
            true
        }
        WriteOp::DeleteDialog(dialog_id) => {
            if let Ok(tx) = conn.transaction() {
                let _ = tx.execute(
                    "DELETE FROM dialogs_cache WHERE dialog_id = ?1",
                    params![dialog_id],
                );
                let _ = tx.execute(
                    "DELETE FROM messages_cache WHERE dialog_id = ?1",
                    params![dialog_id],
                );
                let _ = tx.execute(
                    "DELETE FROM messages_fts WHERE dialog_id = ?1",
                    params![dialog_id],
                );
                let _ = tx.commit();
            }
            true
        }
        WriteOp::Flush(ack) => {
            let _ = ack.send(Ok(()));
            true
        }
        WriteOp::Shutdown => false,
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

        let mut writer_conn = Connection::open(path)?;
        configure_sqlite_pragmas(&writer_conn)?;
        init_schema(&writer_conn)?;

        let mut readers = Vec::with_capacity(4);
        let flags = OpenFlags::SQLITE_OPEN_READ_ONLY
            | OpenFlags::SQLITE_OPEN_NO_MUTEX
            | OpenFlags::SQLITE_OPEN_SHARED_CACHE;
        for _ in 0..4 {
            let conn = Connection::open_with_flags(path, flags)?;
            let _ = conn.execute_batch(
                "PRAGMA mmap_size = 268435456;
                 PRAGMA cache_size = -65536;
                 PRAGMA temp_store = MEMORY;
                 PRAGMA busy_timeout = 5000;",
            );
            readers.push(Arc::new(Mutex::new(conn)));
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
        let thread_name = format!("rustgram-db-writer-{}", account);
        thread::Builder::new()
            .name(thread_name)
            .spawn(move || {
                while let Ok(op) = writer_rx.recv() {
                    if is_ui_scrolling() {
                        thread::sleep(Duration::from_millis(2));
                    }
                    if !apply_write_op(&mut writer_conn, op) {
                        break;
                    }
                }
            })
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })?;

        Ok(Self {
            account,
            dialogs_l1,
            messages_l1: Cache::builder().max_capacity(256).build(),
            users_l1: Cache::builder().max_capacity(8192).build(),
            user_status_l1: DashMap::with_capacity(2048),
            chats_l1: Cache::builder().max_capacity(4096).build(),
            readers,
            reader_rr: AtomicUsize::new(0),
            writer_tx,
            l1_hits: Arc::new(AtomicUsize::new(0)),
            l2_hits: Arc::new(AtomicUsize::new(0)),
        })
    }

    fn next_reader(&self) -> &Arc<Mutex<Connection>> {
        let idx = self.reader_rr.fetch_add(1, Ordering::Relaxed) % self.readers.len();
        &self.readers[idx]
    }

    pub fn put_dialog(&self, dialog: CachedDialog) -> RustResult<()> {
        self.dialogs_l1.insert(dialog.dialog_id, dialog.clone());
        self.writer_tx
            .send(WriteOp::UpsertDialog(dialog))
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })
    }

    pub fn put_dialogs(&self, dialogs: Vec<CachedDialog>) -> RustResult<()> {
        if dialogs.is_empty() {
            return Ok(());
        }
        for d in &dialogs {
            self.dialogs_l1.insert(d.dialog_id, d.clone());
        }
        self.writer_tx
            .send(WriteOp::UpsertDialogs(dialogs))
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })
    }

    pub fn get_dialogs(&self, limit: u32, offset: u32) -> RustResult<Vec<CachedDialog>> {
        if offset == 0 && !self.dialogs_l1.is_empty() && (limit as usize) <= self.dialogs_l1.len() {
            self.l1_hits.fetch_add(1, Ordering::Relaxed);
            let mut items: Vec<CachedDialog> =
                self.dialogs_l1.iter().map(|e| e.value().clone()).collect();
            items.sort_unstable_by(|a, b| {
                b.date.cmp(&a.date).then(b.top_message.cmp(&a.top_message))
            });
            items.truncate(limit as usize);
            return Ok(items);
        }

        let reader = self.next_reader();
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let mut stmt = conn.prepare(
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
        let mut out = Vec::new();
        for item in rows {
            let d = item?;
            self.dialogs_l1.insert(d.dialog_id, d.clone());
            out.push(d);
        }
        self.l2_hits.fetch_add(1, Ordering::Relaxed);
        Ok(out)
    }

    pub fn put_messages(&self, messages: Vec<CachedMessage>) -> RustResult<()> {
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
        self.writer_tx
            .send(WriteOp::UpsertMessages(messages))
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })
    }

    pub fn get_messages(
        &self,
        dialog_id: i64,
        limit: u32,
        max_id: i32,
    ) -> RustResult<Vec<CachedMessage>> {
        if max_id == 0 || max_id == i32::MAX {
            if let Some(ring) = self.messages_l1.get(&dialog_id) {
                if let Ok(guard) = ring.read() {
                    if !guard.is_empty() && (limit as usize) <= guard.len() {
                        self.l1_hits.fetch_add(1, Ordering::Relaxed);
                        return Ok(guard.iter().take(limit as usize).cloned().collect());
                    }
                }
            }
        }

        let reader = self.next_reader();
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let effective_max = if max_id <= 0 { i32::MAX } else { max_id };
        let mut stmt = conn.prepare(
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
        let mut out = Vec::new();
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
        self.users_l1.insert(user.id, user.raw_tl.clone());
        self.writer_tx
            .send(WriteOp::UpsertUser(user))
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })
    }

    pub fn put_user_with_status(&self, user: CachedEntity, status_expires: i32) -> RustResult<()> {
        self.user_status_l1.insert(user.id, status_expires);
        self.put_user(user)
    }

    pub fn update_user_status(&self, user_id: i64, status_expires: i32) {
        self.user_status_l1.insert(user_id, status_expires);
    }

    pub fn get_user_with_status(&self, user_id: i64) -> Option<(Vec<u8>, i32)> {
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
        let raw = self.chats_l1.get(&chat_id)?;
        self.l1_hits.fetch_add(1, Ordering::Relaxed);
        Some(raw)
    }

    pub fn get_user(&self, user_id: i64) -> RustResult<Option<Vec<u8>>> {
        if let Some(raw) = self.users_l1.get(&user_id) {
            self.l1_hits.fetch_add(1, Ordering::Relaxed);
            return Ok(Some(raw));
        }
        let reader = self.next_reader();
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let mut stmt = conn.prepare("SELECT raw FROM users_cache WHERE user_id = ?1")?;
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
        self.chats_l1.insert(chat.id, chat.raw_tl.clone());
        self.writer_tx
            .send(WriteOp::UpsertChat(chat))
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })
    }

    pub fn get_chat(&self, chat_id: i64) -> RustResult<Option<Vec<u8>>> {
        if let Some(raw) = self.chats_l1.get(&chat_id) {
            self.l1_hits.fetch_add(1, Ordering::Relaxed);
            return Ok(Some(raw));
        }
        let reader = self.next_reader();
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let mut stmt = conn.prepare("SELECT raw FROM chats_cache WHERE chat_id = ?1")?;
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
        if let Some(ring) = self.messages_l1.get(&dialog_id) {
            if let Ok(mut guard) = ring.write() {
                guard.retain(|m| m.message_id != message_id);
            }
        }
        self.writer_tx
            .send(WriteOp::DeleteMessage {
                dialog_id,
                message_id,
            })
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })
    }

    pub fn delete_dialog(&self, dialog_id: i64) -> RustResult<()> {
        self.dialogs_l1.remove(&dialog_id);
        self.messages_l1.invalidate(&dialog_id);
        self.writer_tx
            .send(WriteOp::DeleteDialog(dialog_id))
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })
    }

    pub fn index_message_text(
        &self,
        dialog_id: i64,
        message_id: i32,
        date: i32,
        text: String,
    ) -> RustResult<()> {
        self.index_message_texts(vec![FtsMessageText {
            dialog_id,
            message_id,
            date,
            text,
        }])
    }

    pub fn index_message_texts(&self, messages: Vec<FtsMessageText>) -> RustResult<()> {
        if messages.is_empty() {
            return Ok(());
        }
        let messages = Arc::new(messages);
        self.writer_tx
            .send(WriteOp::IndexMessageTexts(Arc::clone(&messages)))
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })?;

        // Update only the text field for payloads already in L1. Never create a
        // fake serialized message for a text-only index update.
        for message in messages.iter() {
            if let Some(ring) = self.messages_l1.get(&message.dialog_id) {
                if let Ok(mut guard) = ring.write() {
                    if let Some(cached) = guard.iter_mut().find(|cached| cached.message_id == message.message_id) {
                        cached.date = message.date;
                        cached.text.clone_from(&message.text);
                    }
                }
            }
        }
        Ok(())
    }

    pub fn search_messages_fts(
        &self,
        dialog_id: Option<i64>,
        query: &str,
        limit: u32,
    ) -> RustResult<Vec<FtsSearchHit>> {
        let trimmed = query.trim();
        if trimmed.is_empty() {
            return Ok(Vec::new());
        }
        let reader = self.next_reader();
        let conn = reader.lock().map_err(|_| RustGramError::Storage {
            reason: "Reader mutex poisoned".to_string(),
        })?;
        let escaped = trimmed.replace('"', "\"\"");
        let fts_query = format!("\"{}\"", escaped);
        let char_len = trimmed.chars().count();
        let mut hits = Vec::new();
        if char_len >= 3 {
            if let Some(did) = dialog_id {
                let mut stmt = conn.prepare(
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
                let mut stmt = conn.prepare(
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
                let mut stmt = conn.prepare(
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
                let mut stmt = conn.prepare(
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
        let (tx, rx) = mpsc::sync_channel(1);
        self.writer_tx
            .send(WriteOp::Flush(tx))
            .map_err(|e| RustGramError::Storage {
                reason: e.to_string(),
            })?;
        rx.recv().map_err(|e| RustGramError::Storage {
            reason: e.to_string(),
        })?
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
        let _ = self.writer_tx.try_send(WriteOp::Shutdown);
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
