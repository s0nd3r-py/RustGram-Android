use crate::error::{RustGramError, RustResult};
use dashmap::DashMap;
use rusqlite::{params, Connection};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicU64, Ordering};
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
    conn: Connection,
    deleted: HashMap<i64, HashSet<i32>>,
}

#[derive(Default)]
struct VaultSlot {
    generation: u64,
    db: Option<VaultDb>,
}

static VAULTS: OnceLock<DashMap<i32, Arc<Mutex<VaultSlot>>>> = OnceLock::new();
static NEXT_GENERATION: AtomicU64 = AtomicU64::new(1);

fn vault_map() -> &'static DashMap<i32, Arc<Mutex<VaultSlot>>> {
    VAULTS.get_or_init(DashMap::new)
}

fn unavailable() -> RustGramError {
    RustGramError::Storage {
        reason: "Vault identity/generation is not active".into(),
    }
}

fn with_vault<T>(
    account: i32,
    generation: u64,
    action: impl FnOnce(&mut VaultDb) -> RustResult<T>,
) -> RustResult<T> {
    let slot = vault_map()
        .get(&account)
        .map(|entry| Arc::clone(entry.value()))
        .ok_or_else(unavailable)?;
    let mut guard = slot.lock().map_err(|_| unavailable())?;
    if generation == 0 || guard.generation != generation {
        return Err(unavailable());
    }
    action(guard.db.as_mut().ok_or_else(unavailable)?)
}

pub fn close_vault(account: i32) -> RustResult<()> {
    if let Some(slot) = vault_map()
        .get(&account)
        .map(|entry| Arc::clone(entry.value()))
    {
        let mut guard = slot.lock().map_err(|_| unavailable())?;
        guard.generation = 0;
        guard.db = None;
    }
    Ok(())
}

fn now_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

pub fn open_vault(account: i32, db_path: &str) -> RustResult<()> {
    // The legacy API supplies no authenticated identity. Preserve its file, but
    // never adopt it on behalf of whichever user happens to occupy this slot.
    let _ = db_path;
    close_vault(account)?;
    Err(unavailable())
}

pub fn open_vault_for_identity(account: i32, db_path: &str, identity: i64) -> RustResult<u64> {
    let slot = Arc::clone(vault_map().entry(account).or_default().value());
    let mut guard = slot.lock().map_err(|_| unavailable())?;
    // Revoke before opening: failure must not leave the previous identity readable.
    guard.generation = 0;
    guard.db = None;
    let generation = NEXT_GENERATION
        .fetch_update(Ordering::Relaxed, Ordering::Relaxed, |value| {
            value.checked_add(1)
        })
        .map_err(|_| unavailable())?;
    let conn = crate::storage::open_identity_database(db_path, identity)?;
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
    let mut deleted: HashMap<i64, HashSet<i32>> = HashMap::new();
    {
        let mut stmt = conn.prepare("SELECT dialog_id, msg_id FROM deleted_messages")?;
        let mut rows = stmt.query([])?;
        while let Some(row) = rows.next()? {
            deleted.entry(row.get(0)?).or_default().insert(row.get(1)?);
        }
    }
    guard.db = Some(VaultDb { conn, deleted });
    guard.generation = generation;
    Ok(generation)
}

// Keep legacy exports link-compatible, but require a generation for content access.
pub fn record_deleted_message(
    _account: i32,
    _dialog_id: i64,
    _msg_id: i32,
    _sender_id: i64,
    _msg_date: i64,
    _text: &str,
    _media_kind: &str,
) -> RustResult<()> {
    Err(unavailable())
}

pub fn is_message_deleted(_account: i32, _dialog_id: i64, _msg_id: i32) -> bool {
    false
}

pub fn record_message_edit(
    _account: i32,
    _dialog_id: i64,
    _msg_id: i32,
    _old_text: &str,
    _new_text: &str,
) -> RustResult<()> {
    Err(unavailable())
}

pub fn get_deleted_messages(
    _account: i32,
    _dialog_id: i64,
    _limit: u32,
) -> RustResult<Vec<RustDeletedMessage>> {
    Err(unavailable())
}

pub fn get_message_edits(
    _account: i32,
    _dialog_id: i64,
    _msg_id: i32,
) -> RustResult<Vec<RustMessageEdit>> {
    Err(unavailable())
}

pub fn get_vault_stats(_account: i32) -> RustResult<RustVaultStats> {
    Err(unavailable())
}

pub fn record_deleted_message_for_generation(
    account: i32,
    generation: u64,
    dialog_id: i64,
    msg_id: i32,
    sender_id: i64,
    msg_date: i64,
    text: &str,
    media_kind: &str,
) -> RustResult<()> {
    with_vault(account, generation, |vault| {
        vault.conn.execute(
        "INSERT OR REPLACE INTO deleted_messages(dialog_id, msg_id, sender_id, msg_date, deleted_at, text, media_kind)
         VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)",
        params![dialog_id, msg_id, sender_id, msg_date, now_secs(), text, media_kind],
    )?;
        vault.deleted.entry(dialog_id).or_default().insert(msg_id);
        Ok(())
    })
}

pub fn is_message_deleted_for_generation(
    account: i32,
    generation: u64,
    dialog_id: i64,
    msg_id: i32,
) -> bool {
    with_vault(account, generation, |vault| {
        Ok(vault
            .deleted
            .get(&dialog_id)
            .is_some_and(|ids| ids.contains(&msg_id)))
    })
    .unwrap_or(false)
}

pub fn record_message_edit_for_generation(
    account: i32,
    generation: u64,
    dialog_id: i64,
    msg_id: i32,
    old_text: &str,
    new_text: &str,
) -> RustResult<()> {
    with_vault(account, generation, |vault| {
        if old_text == new_text {
            return Ok(());
        }
        vault.conn.execute(
            "INSERT INTO message_edits(dialog_id, msg_id, edited_at, old_text, new_text)
         VALUES(?1, ?2, ?3, ?4, ?5)",
            params![dialog_id, msg_id, now_secs(), old_text, new_text],
        )?;
        Ok(())
    })
}

pub fn get_deleted_messages_for_generation(
    account: i32,
    generation: u64,
    dialog_id: i64,
    limit: u32,
) -> RustResult<Vec<RustDeletedMessage>> {
    with_vault(account, generation, |vault| {
        let guard = &vault.conn;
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
    })
}

pub fn get_message_edits_for_generation(
    account: i32,
    generation: u64,
    dialog_id: i64,
    msg_id: i32,
) -> RustResult<Vec<RustMessageEdit>> {
    with_vault(account, generation, |vault| {
        let guard = &vault.conn;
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
    })
}

pub fn get_vault_stats_for_generation(account: i32, generation: u64) -> RustResult<RustVaultStats> {
    with_vault(account, generation, |vault| {
        let guard = &vault.conn;
        let deleted: i64 =
            guard.query_row("SELECT COUNT(*) FROM deleted_messages", [], |r| r.get(0))?;
        let edits: i64 = guard.query_row("SELECT COUNT(*) FROM message_edits", [], |r| r.get(0))?;
        Ok(RustVaultStats {
            deleted_count: deleted.max(0) as u64,
            edits_count: edits.max(0) as u64,
        })
    })
}

#[cfg(test)]
mod identity_tests {
    use super::*;
    use std::sync::atomic::{AtomicI32, Ordering};

    static NEXT_ACCOUNT: AtomicI32 = AtomicI32::new(31000);

    struct Fixture {
        account: i32,
        dir: std::path::PathBuf,
        path: String,
    }

    impl Fixture {
        fn new() -> Self {
            let account = NEXT_ACCOUNT.fetch_add(1, Ordering::Relaxed);
            let dir = std::env::temp_dir().join(format!(
                "rustgram-vault-{}-{}-{}",
                std::process::id(),
                account,
                SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .unwrap()
                    .as_nanos()
            ));
            std::fs::create_dir_all(&dir).unwrap();
            Self {
                account,
                path: dir.join("rust_cache_vault.db").to_string_lossy().into(),
                dir,
            }
        }

        fn open(&self, identity: i64) -> u64 {
            open_vault_for_identity(self.account, &self.path, identity).unwrap()
        }

        fn record(&self, generation: u64, text: &str) -> RustResult<()> {
            record_deleted_message_for_generation(
                self.account,
                generation,
                42,
                7,
                11,
                123,
                text,
                "text",
            )
        }

        fn text(&self, generation: u64) -> Vec<String> {
            get_deleted_messages_for_generation(self.account, generation, 0, 40)
                .unwrap()
                .into_iter()
                .map(|message| message.text)
                .collect()
        }
    }

    impl Drop for Fixture {
        fn drop(&mut self) {
            close_vault(self.account).unwrap();
            std::fs::remove_dir_all(&self.dir).unwrap();
        }
    }

    #[test]
    fn identity_reuse_keeps_same_identity_content_and_separates_two_slots() {
        let first = Fixture::new();
        let second = Fixture::new();
        let a = first.open(101);
        first.record(a, "synthetic A").unwrap();
        record_message_edit_for_generation(first.account, a, 42, 7, "before A", "after A").unwrap();
        let other = second.open(202);
        second.record(other, "synthetic second slot").unwrap();
        close_vault(first.account).unwrap();
        let b = first.open(202);
        assert!(first.text(b).is_empty());
        assert!(!is_message_deleted_for_generation(first.account, b, 42, 7));
        assert!(get_message_edits_for_generation(first.account, b, 42, 7)
            .unwrap()
            .is_empty());
        assert_eq!(
            get_vault_stats_for_generation(first.account, b)
                .unwrap()
                .deleted_count,
            0
        );
        first.record(b, "synthetic B").unwrap();
        assert_eq!(second.text(other), ["synthetic second slot"]);
        let a_restart = first.open(101);
        assert_ne!(a, a_restart);
        assert_eq!(first.text(a_restart), ["synthetic A"]);
        assert!(is_message_deleted_for_generation(
            first.account,
            a_restart,
            42,
            7
        ));
        assert_eq!(
            get_message_edits_for_generation(first.account, a_restart, 42, 7).unwrap()[0].old_text,
            "before A"
        );
        assert!(first.record(a, "late same-identity generation").is_err());
        assert_eq!(first.text(a_restart), ["synthetic A"]);
        assert_eq!(first.text(first.open(202)), ["synthetic B"]);
    }

    #[test]
    fn unopened_and_late_callbacks_cannot_write_or_repopulate_indexes() {
        let fixture = Fixture::new();
        assert!(fixture.record(0, "unopened").is_err());
        assert!(!is_message_deleted_for_generation(
            fixture.account,
            0,
            42,
            7
        ));
        assert!(get_deleted_messages_for_generation(fixture.account, 0, 0, 40).is_err());
        let a = fixture.open(101);
        let barrier = Arc::new(std::sync::Barrier::new(2));
        let ready = Arc::clone(&barrier);
        let account = fixture.account;
        let late = std::thread::spawn(move || {
            ready.wait();
            record_deleted_message_for_generation(account, a, 42, 7, 11, 123, "late A", "text")
        });
        let b = fixture.open(202);
        barrier.wait();
        assert!(late.join().unwrap().is_err());
        assert!(record_message_edit_for_generation(account, a, 42, 7, "late", "edit").is_err());
        assert!(fixture.text(b).is_empty());
        assert!(!is_message_deleted_for_generation(account, b, 42, 7));
        close_vault(account).unwrap();
        assert!(fixture.record(b, "closed").is_err());
        assert!(!is_message_deleted_for_generation(account, b, 42, 7));
    }

    #[test]
    fn unbound_legacy_data_is_preserved_without_guessing_its_owner() {
        let fixture = Fixture::new();
        let conn = Connection::open(&fixture.path).unwrap();
        conn.execute_batch("CREATE TABLE legacy_marker(text TEXT); INSERT INTO legacy_marker VALUES('unbound synthetic private data');").unwrap();
        drop(conn);
        let original = std::fs::read(&fixture.path).unwrap();
        let a = fixture.open(101);
        assert!(fixture.text(a).is_empty());
        first_legacy_api_is_closed(&fixture);
        assert_eq!(std::fs::read(&fixture.path).unwrap(), original);
        assert!(fixture.record(a, "revoked by unbound open").is_err());
    }

    fn first_legacy_api_is_closed(fixture: &Fixture) {
        assert!(open_vault(fixture.account, &fixture.path).is_err());
        assert!(get_deleted_messages(fixture.account, 0, 40).is_err());
        assert!(!is_message_deleted(fixture.account, 42, 7));
        assert!(
            record_deleted_message(fixture.account, 42, 7, 11, 123, "unbound", "text").is_err()
        );
    }

    #[test]
    fn failed_open_revokes_old_generation_and_refuses_unbound_namespaced_files() {
        let fixture = Fixture::new();
        let a = fixture.open(101);
        fixture.record(a, "retained A").unwrap();
        let b_path = crate::storage::identity_db_path(&fixture.path, 202).unwrap();
        std::fs::create_dir_all(b_path.parent().unwrap()).unwrap();
        let conn = Connection::open(&b_path).unwrap();
        conn.execute_batch(
            "CREATE TABLE unbound(text TEXT); INSERT INTO unbound VALUES('retain me');",
        )
        .unwrap();
        drop(conn);
        assert!(open_vault_for_identity(fixture.account, &fixture.path, 202).is_err());
        assert!(fixture.record(a, "after failed transition").is_err());
        assert_eq!(
            Connection::open(&b_path)
                .unwrap()
                .query_row("SELECT text FROM unbound", [], |row| row
                    .get::<_, String>(0))
                .unwrap(),
            "retain me"
        );
        assert_eq!(fixture.text(fixture.open(101)), ["retained A"]);
        assert!(open_vault_for_identity(fixture.account, &fixture.path, 0).is_err());
    }

    #[test]
    fn mismatched_persisted_owner_is_rejected_without_reassigning_rows() {
        let fixture = Fixture::new();
        let a = fixture.open(101);
        fixture.record(a, "retained owner marker").unwrap();
        close_vault(fixture.account).unwrap();
        let path = crate::storage::identity_db_path(&fixture.path, 101).unwrap();
        let conn = Connection::open(path).unwrap();
        conn.execute("UPDATE rustgram_identity SET user_id=202", [])
            .unwrap();
        assert!(open_vault_for_identity(fixture.account, &fixture.path, 101).is_err());
        assert!(fixture.record(a, "stale marker").is_err());
        assert_eq!(
            conn.query_row("SELECT user_id FROM rustgram_identity", [], |row| row
                .get::<_, i64>(0))
                .unwrap(),
            202
        );
        assert_eq!(
            conn.query_row("SELECT text FROM deleted_messages", [], |row| row
                .get::<_, String>(0))
                .unwrap(),
            "retained owner marker"
        );
    }
}
