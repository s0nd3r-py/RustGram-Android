use crate::error::{RustGramError, RustResult};
use std::future::Future;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use tokio::runtime::Runtime;
use tokio::sync::{watch, Mutex};

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, uniffi::Enum)]
pub enum TaskPriority {
    Critical = 0,
    High = 1,
    Background = 2,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct RustCoreEvent {
    pub account: i32,
    pub notification_id: i32,
    pub arg0: i64,
    pub arg1: i64,
    pub payload: Vec<u8>,
    pub tag: String,
}

#[uniffi::export(callback_interface)]
pub trait RustCoreEventCallback: Send + Sync {
    fn on_event_batch(&self, events: Vec<RustCoreEvent>);
}

static TOKIO_RUNTIME: OnceLock<Runtime> = OnceLock::new();
static TOKIO_RUNTIME_INIT: std::sync::Mutex<()> = std::sync::Mutex::new(());
static RAYON_POOL: OnceLock<rayon::ThreadPool> = OnceLock::new();
static UI_SCROLLING: AtomicBool = AtomicBool::new(false);
static SCROLL_WATCH: OnceLock<(watch::Sender<bool>, watch::Receiver<bool>)> = OnceLock::new();
static EVENT_CALLBACK: OnceLock<Mutex<Option<Box<dyn RustCoreEventCallback>>>> = OnceLock::new();
static EVENT_QUEUE: OnceLock<Mutex<Vec<RustCoreEvent>>> = OnceLock::new();
static FLUSH_SCHEDULED: AtomicBool = AtomicBool::new(false);

pub fn tokio_runtime() -> RustResult<&'static Runtime> {
    initialize_tokio_runtime(&TOKIO_RUNTIME, &TOKIO_RUNTIME_INIT)
}

fn initialize_tokio_runtime<'a>(
    cell: &'a OnceLock<Runtime>,
    init: &std::sync::Mutex<()>,
) -> RustResult<&'a Runtime> {
    if let Some(rt) = cell.get() {
        return Ok(rt);
    }
    // Concurrent first callers must not build losing runtimes: dropping one
    // inside an async caller panics while shutting down its blocking pool.
    let _guard = init.lock().map_err(|_| RustGramError::Runtime {
        reason: "Tokio initialization lock poisoned".to_string(),
    })?;
    if let Some(rt) = cell.get() {
        return Ok(rt);
    }
    let rt = tokio::runtime::Builder::new_multi_thread()
        .thread_name("rustgram-io")
        .worker_threads(4)
        .enable_all()
        .build()
        .map_err(|e| RustGramError::Runtime {
            reason: e.to_string(),
        })?;
    if let Err(unused) = cell.set(rt) {
        // Keep this fallback safe even if another initializer is introduced.
        unused.shutdown_background();
    }
    cell.get().ok_or_else(|| RustGramError::Runtime {
        reason: "Failed to initialize Tokio runtime".to_string(),
    })
}

pub fn rayon_pool() -> RustResult<&'static rayon::ThreadPool> {
    if let Some(pool) = RAYON_POOL.get() {
        return Ok(pool);
    }
    let cpus = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(4)
        .clamp(2, 6);
    let pool = rayon::ThreadPoolBuilder::new()
        .num_threads(cpus)
        .thread_name(|idx| format!("rustgram-cpu-{}", idx))
        .build()
        .map_err(|e| RustGramError::Runtime {
            reason: e.to_string(),
        })?;
    let _ = RAYON_POOL.set(pool);
    RAYON_POOL.get().ok_or_else(|| RustGramError::Runtime {
        reason: "Failed to initialize Rayon thread pool".to_string(),
    })
}

fn scroll_watch() -> &'static (watch::Sender<bool>, watch::Receiver<bool>) {
    SCROLL_WATCH.get_or_init(|| watch::channel(false))
}

pub fn set_ui_scrolling_state(is_scrolling: bool) {
    UI_SCROLLING.store(is_scrolling, Ordering::SeqCst);
    let (tx, _) = scroll_watch();
    let _ = tx.send(is_scrolling);
}

pub fn is_ui_scrolling() -> bool {
    UI_SCROLLING.load(Ordering::Relaxed)
}

pub async fn throttle_for_priority(priority: TaskPriority) {
    if priority != TaskPriority::Background {
        return;
    }
    if !is_ui_scrolling() {
        return;
    }
    let mut rx = scroll_watch().1.clone();
    let deadline = tokio::time::sleep(std::time::Duration::from_millis(120));
    tokio::pin!(deadline);
    loop {
        if !*rx.borrow() {
            break;
        }
        tokio::select! {
            changed = rx.changed() => {
                if changed.is_err() || !*rx.borrow() {
                    break;
                }
            }
            _ = &mut deadline => {
                tokio::time::sleep(std::time::Duration::from_millis(24)).await;
                break;
            }
        }
    }
}

#[allow(dead_code)]
pub fn spawn_prioritized<F>(priority: TaskPriority, fut: F) -> RustResult<()>
where
    F: Future<Output = ()> + Send + 'static,
{
    let rt = tokio_runtime()?;
    rt.spawn(async move {
        throttle_for_priority(priority).await;
        fut.await;
    });
    Ok(())
}

pub fn register_event_callback(callback: Box<dyn RustCoreEventCallback>) -> RustResult<()> {
    let holder = EVENT_CALLBACK.get_or_init(|| Mutex::new(None));
    let rt = tokio_runtime()?;
    rt.block_on(async {
        let mut guard = holder.lock().await;
        *guard = Some(callback);
    });
    Ok(())
}

pub fn clear_event_callback() {
    if let Some(holder) = EVENT_CALLBACK.get() {
        if let Ok(rt) = tokio_runtime() {
            rt.spawn(async move {
                let mut guard = holder.lock().await;
                *guard = None;
            });
        }
    }
}

pub fn emit_event(event: RustCoreEvent) {
    let queue = EVENT_QUEUE.get_or_init(|| Mutex::new(Vec::with_capacity(64)));
    let Ok(rt) = tokio_runtime() else {
        return;
    };
    rt.spawn(async move {
        {
            let mut q = queue.lock().await;
            q.push(event);
        }
        if !FLUSH_SCHEDULED.swap(true, Ordering::AcqRel) {
            tokio::time::sleep(std::time::Duration::from_millis(4)).await;
            FLUSH_SCHEDULED.store(false, Ordering::Release);
            let batch = {
                let mut q = queue.lock().await;
                if q.is_empty() {
                    return;
                }
                std::mem::take(&mut *q)
            };
            if let Some(holder) = EVENT_CALLBACK.get() {
                let guard = holder.lock().await;
                if let Some(cb) = guard.as_ref() {
                    cb.on_event_batch(batch);
                }
            }
        }
    });
}

pub fn emit_notification(account: i32, notification_id: i32, arg0: i64, arg1: i64, tag: &str) {
    emit_event(RustCoreEvent {
        account,
        notification_id,
        arg0,
        arg1,
        payload: Vec::new(),
        tag: tag.to_string(),
    });
}

#[cfg(test)]
mod initialization_tests {
    use super::*;
    use std::sync::{Arc, Barrier};

    #[test]
    fn concurrent_first_async_callers_share_one_runtime_without_dropping_a_loser() {
        // A fresh cell exercises startup even when another test initialized the
        // process runtime. Each caller enters its own async context first.
        let cell = Arc::new(OnceLock::new());
        let init = Arc::new(std::sync::Mutex::new(()));
        let ready = Arc::new(Barrier::new(8));
        let callers: Vec<_> = (0..8).map(|_| {
            let cell = Arc::clone(&cell);
            let init = Arc::clone(&init);
            let ready = Arc::clone(&ready);
            std::thread::spawn(move || {
                let caller = tokio::runtime::Builder::new_current_thread().build().unwrap();
                caller.block_on(async {
                    ready.wait();
                    initialize_tokio_runtime(&cell, &init).unwrap() as *const Runtime as usize
                })
            })
        }).collect();
        let addresses: Vec<_> = callers.into_iter().map(|t| t.join().unwrap()).collect();
        assert!(addresses.iter().all(|address| *address == addresses[0]));
        assert_eq!(addresses[0], cell.get().unwrap() as *const Runtime as usize);
        // The sole runtime is dropped here, outside every async context.
        drop(cell);
    }
}
