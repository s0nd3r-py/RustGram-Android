use crate::runtime::tokio_runtime;
use crate::storage::{AccountStorage, CachedDialog};
use dashmap::DashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::Instant;

#[derive(Clone, Debug, uniffi::Record)]
pub struct RustWarmSnapshot {
    pub account: i32,
    pub dialogs: Vec<CachedDialog>,
    pub warmup_ms: u64,
}

static WARM_DIALOGS: OnceLock<DashMap<i32, Vec<CachedDialog>>> = OnceLock::new();
static LAST_WARMUP_MS: AtomicU64 = AtomicU64::new(0);

fn warm_dialogs() -> &'static DashMap<i32, Vec<CachedDialog>> {
    WARM_DIALOGS.get_or_init(DashMap::new)
}

pub fn prewarm_account_sync(files_dir: &str, account: i32) -> RustWarmSnapshot {
    let started = Instant::now();
    let base = PathBuf::from(files_dir);
    let db_path = if account == 0 {
        base.join("rust_cache.db")
    } else {
        base.join(format!("account{}", account)).join("rust_cache.db")
    };
    let dialogs = match AccountStorage::open(account, &db_path.to_string_lossy()) {
        Ok(storage) => storage.get_dialogs(30, 0).unwrap_or_default(),
        Err(_) => Vec::new(),
    };
    warm_dialogs().insert(account, dialogs.clone());
    let elapsed = started.elapsed().as_millis() as u64;
    LAST_WARMUP_MS.store(elapsed, Ordering::Relaxed);
    RustWarmSnapshot {
        account,
        dialogs,
        warmup_ms: elapsed,
    }
}

pub fn trigger_cold_start_prewarm(files_dir: String, account: i32) {
    if warm_dialogs().contains_key(&account) {
        return;
    }
    if let Ok(rt) = tokio_runtime() {
        rt.spawn(async move {
            let _ = prewarm_account_sync(&files_dir, account);
        });
    }
}

pub fn get_prewarmed_dialogs(account: i32) -> Vec<CachedDialog> {
    warm_dialogs()
        .get(&account)
        .map(|v| v.value().clone())
        .unwrap_or_default()
}

pub fn last_cold_start_warmup_ms() -> u64 {
    LAST_WARMUP_MS.load(Ordering::Relaxed)
}
