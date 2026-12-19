use crate::error::{RustGramError, RustResult};
use dashmap::DashMap;
use rusqlite::{params, Connection, OpenFlags};
use std::collections::HashSet;
use std::path::Path;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustDeletedMessage {
    pub dialog_id: i64,
    pub msg_id: i32,
    pub sender_id: i64,
    pub msg_date: i64,
    pub deleted_at: i64,
    pub text: String,
    pub media_kind: String,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustMessageEdit {
    pub dialog_id: i64,
    pub msg_id: i32,
    pub edited_at: i64,
    pub old_text: String,
    pub new_text: String,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustVaultStats {
    pub deleted_count: u64,
    pub edits_count: u64,
}

struct VaultDb {
    conn: Mutex<Connection>,
}

static VAULTS: OnceLock<DashMap<i32, Arc<VaultDb>>> = OnceLock::new();
static DELETED_INDEX: OnceLock<DashMap<(i32, i64), HashSet<i32>>> = OnceLock::new();

fn vault_map() -> &'static DashMap<i32, Arc<VaultDb>> {
    VAULTS.get_or_init(DashMap::new)
}

fn deleted_index() -> &'static DashMap<(i32, i64), HashSet<i32>> {
    DELETED_INDEX.get_or_init(DashMap::new)
}

fn now_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

pub fn open_vault(account: i32, db_path: &str) -> RustResult<()> {
    let path = Path::new(db_path);
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)?;
        }
    }
    let conn = Connection::open_with_flags(
        path,
        OpenFlags::SQLITE_OPEN_READ_WRITE
            | OpenFlags::SQLITE_OPEN_CREATE
            | OpenFlags::SQLITE_OPEN_FULL_MUTEX,
    )?;
    conn.execute_batch(
        "PRAGMA journal_mode=WAL;
         PRAGMA synchronous=NORMAL;
         CREATE TABLE IF NOT EXISTS deleted_messages (
             id INTEGER PRIMARY KEY AUTOINCREMENT,
             dialog_id INTEGER NOT NULL,
             msg_id INTEGER NOT NULL,
             sender_id INTEGER NOT NULL,
             msg_date INTEGER NOT NULL,
             deleted_at INTEGER NOT NULL,
             text TEXT NOT NULL,
             media_kind TEXT NOT NULL,
             UNIQUE(dialog_id, msg_id)
         );
         CREATE INDEX IF NOT EXISTS idx_deleted_dialog ON deleted_messages(dialog_id, deleted_at DESC);
         CREATE TABLE IF NOT EXISTS message_edits (
             id INTEGER PRIMARY KEY AUTOINCREMENT,
             dialog_id INTEGER NOT NULL,
             msg_id INTEGER NOT NULL,
             edited_at INTEGER NOT NULL,
             old_text TEXT NOT NULL,
             new_text TEXT NOT NULL
         );
         CREATE INDEX IF NOT EXISTS idx_edits_msg ON message_edits(dialog_id, msg_id, edited_at DESC);",
    )?;
    if let Ok(mut stmt) = conn.prepare("SELECT dialog_id, msg_id FROM deleted_messages") {
        if let Ok(mut rows) = stmt.query([]) {
            while let Ok(Some(row)) = rows.next() {
                if let (Ok(did), Ok(mid)) = (row.get::<_, i64>(0), row.get::<_, i32>(1)) {
                    deleted_index().entry((account, did)).or_default().insert(mid);
                }
            }
        }
    }
    vault_map().insert(account, Arc::new(VaultDb { conn: Mutex::new(conn) }));
    Ok(())
}

fn get_vault(account: i32) -> RustResult<Arc<VaultDb>> {
    vault_map()
        .get(&account)
        .map(|v| Arc::clone(v.value()))
        .ok_or_else(|| RustGramError::Storage {
            reason: format!("Vault not initialized for account {}", account),
        })
}

pub fn record_deleted_message(
    account: i32,
    dialog_id: i64,
    msg_id: i32,
    sender_id: i64,
    msg_date: i64,
    text: &str,
    media_kind: &str,
) -> RustResult<()> {
    let vault = get_vault(account)?;
    let guard = vault.conn.lock().map_err(|_| RustGramError::Storage {
        reason: "Vault lock poisoned".to_string(),
    })?;
    guard.execute(
        "INSERT OR REPLACE INTO deleted_messages(dialog_id, msg_id, sender_id, msg_date, deleted_at, text, media_kind)
         VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)",
        params![dialog_id, msg_id, sender_id, msg_date, now_secs(), text, media_kind],
    )?;
    deleted_index().entry((account, dialog_id)).or_default().insert(msg_id);
    Ok(())
}

pub fn is_message_deleted(account: i32, dialog_id: i64, msg_id: i32) -> bool {
    deleted_index()
        .get(&(account, dialog_id))
        .map(|s| s.contains(&msg_id))
        .unwrap_or(false)
}

pub fn record_message_edit(
    account: i32,
    dialog_id: i64,
    msg_id: i32,
    old_text: &str,
    new_text: &str,
) -> RustResult<()> {
    if old_text == new_text {
        return Ok(());
    }
    let vault = get_vault(account)?;
    let guard = vault.conn.lock().map_err(|_| RustGramError::Storage {
        reason: "Vault lock poisoned".to_string(),
    })?;
    guard.execute(
        "INSERT INTO message_edits(dialog_id, msg_id, edited_at, old_text, new_text)
         VALUES(?1, ?2, ?3, ?4, ?5)",
        params![dialog_id, msg_id, now_secs(), old_text, new_text],
    )?;
    Ok(())
}

pub fn get_deleted_messages(
    account: i32,
    dialog_id: i64,
    limit: u32,
) -> RustResult<Vec<RustDeletedMessage>> {
    let vault = get_vault(account)?;
    let guard = vault.conn.lock().map_err(|_| RustGramError::Storage {
        reason: "Vault lock poisoned".to_string(),
    })?;
    let lim = i64::from(limit.clamp(1, 500));
    let mut stmt = if dialog_id == 0 {
        guard.prepare(
            "SELECT dialog_id, msg_id, sender_id, msg_date, deleted_at, text, media_kind
             FROM deleted_messages ORDER BY deleted_at DESC LIMIT ?1",
        )?
    } else {
        guard.prepare(
            "SELECT dialog_id, msg_id, sender_id, msg_date, deleted_at, text, media_kind
             FROM deleted_messages WHERE dialog_id = ?2 ORDER BY deleted_at DESC LIMIT ?1",
        )?
    };

    let mut out = Vec::new();
    if dialog_id == 0 {
        let mut rows = stmt.query(params![lim])?;
        while let Some(row) = rows.next()? {
            out.push(RustDeletedMessage {
                dialog_id: row.get(0)?,
                msg_id: row.get(1)?,
                sender_id: row.get(2)?,
                msg_date: row.get(3)?,
                deleted_at: row.get(4)?,
                text: row.get(5)?,
                media_kind: row.get(6)?,
            });
        }
    } else {
        let mut rows = stmt.query(params![lim, dialog_id])?;
        while let Some(row) = rows.next()? {
            out.push(RustDeletedMessage {
                dialog_id: row.get(0)?,
                msg_id: row.get(1)?,
                sender_id: row.get(2)?,
                msg_date: row.get(3)?,
                deleted_at: row.get(4)?,
                text: row.get(5)?,
                media_kind: row.get(6)?,
            });
        }
    }
    Ok(out)
}

pub fn get_message_edits(
    account: i32,
    dialog_id: i64,
    msg_id: i32,
) -> RustResult<Vec<RustMessageEdit>> {
    let vault = get_vault(account)?;
    let guard = vault.conn.lock().map_err(|_| RustGramError::Storage {
        reason: "Vault lock poisoned".to_string(),
    })?;
    let mut stmt = guard.prepare(
        "SELECT dialog_id, msg_id, edited_at, old_text, new_text
         FROM message_edits WHERE dialog_id = ?1 AND msg_id = ?2 ORDER BY edited_at DESC LIMIT 100",
    )?;
    let mut rows = stmt.query(params![dialog_id, msg_id])?;
    let mut out = Vec::new();
    while let Some(row) = rows.next()? {
        out.push(RustMessageEdit {
            dialog_id: row.get(0)?,
            msg_id: row.get(1)?,
            edited_at: row.get(2)?,
            old_text: row.get(3)?,
            new_text: row.get(4)?,
        });
    }
    Ok(out)
}

pub fn get_vault_stats(account: i32) -> RustResult<RustVaultStats> {
    let vault = get_vault(account)?;
    let guard = vault.conn.lock().map_err(|_| RustGramError::Storage {
        reason: "Vault lock poisoned".to_string(),
    })?;
    let deleted: i64 = guard.query_row("SELECT COUNT(*) FROM deleted_messages", [], |r| r.get(0))?;
    let edits: i64 = guard.query_row("SELECT COUNT(*) FROM message_edits", [], |r| r.get(0))?;
    Ok(RustVaultStats {
        deleted_count: deleted.max(0) as u64,
        edits_count: edits.max(0) as u64,
    })
}
