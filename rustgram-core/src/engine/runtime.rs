use crate::error::{RustGramError, RustResult};
use std::collections::VecDeque;
use std::future::Future;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex as StdMutex, OnceLock, RwLock as StdRwLock};
use tokio::runtime::Runtime;
use tokio::sync::{watch, Notify};

const MAX_EVENT_QUEUE: usize = 1024;
const EVENT_FLUSH_WINDOW_MS: u64 = 4;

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
static RAYON_POOL: OnceLock<rayon::ThreadPool> = OnceLock::new();
static UI_SCROLLING: AtomicBool = AtomicBool::new(false);
static SCROLL_WATCH: OnceLock<(watch::Sender<bool>, watch::Receiver<bool>)> = OnceLock::new();
static EVENT_CALLBACK: OnceLock<StdRwLock<Option<Arc<dyn RustCoreEventCallback>>>> = OnceLock::new();
static EVENT_QUEUE: OnceLock<StdMutex<VecDeque<RustCoreEvent>>> = OnceLock::new();
static EVENT_NOTIFY: OnceLock<Arc<Notify>> = OnceLock::new();
static FLUSHER_STARTED: OnceLock<()> = OnceLock::new();

pub fn tokio_runtime() -> RustResult<&'static Runtime> {
    if let Some(rt) = TOKIO_RUNTIME.get() {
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
    let _ = TOKIO_RUNTIME.set(rt);
    TOKIO_RUNTIME.get().ok_or_else(|| RustGramError::Runtime {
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

fn event_callback_holder() -> &'static StdRwLock<Option<Arc<dyn RustCoreEventCallback>>> {
    EVENT_CALLBACK.get_or_init(|| StdRwLock::new(None))
}

fn event_queue() -> &'static StdMutex<VecDeque<RustCoreEvent>> {
    EVENT_QUEUE.get_or_init(|| StdMutex::new(VecDeque::with_capacity(64)))
}

fn enqueue_event(event: RustCoreEvent) {
    let mut q = event_queue().lock().unwrap_or_else(|e| e.into_inner());
    if q.len() >= MAX_EVENT_QUEUE {
        q.pop_front();
    }
    q.push_back(event);
}

fn drain_event_batch() -> Vec<RustCoreEvent> {
    let mut q = event_queue().lock().unwrap_or_else(|e| e.into_inner());
    q.drain(..).collect()
}

fn ensure_flusher_started() {
    if FLUSHER_STARTED.get().is_some() {
        return;
    }
    let Ok(rt) = tokio_runtime() else {
        return;
    };
    let notify = EVENT_NOTIFY.get_or_init(|| Arc::new(Notify::new())).clone();
    FLUSHER_STARTED.get_or_init(|| {
        rt.spawn(async move {
            loop {
                notify.notified().await;
                tokio::time::sleep(std::time::Duration::from_millis(EVENT_FLUSH_WINDOW_MS)).await;
                let batch = drain_event_batch();
                if batch.is_empty() {
                    continue;
                }
                let callback = {
                    let guard = event_callback_holder()
                        .read()
                        .unwrap_or_else(|e| e.into_inner());
                    guard.clone()
                };
                if let Some(cb) = callback {
                    cb.on_event_batch(batch);
                }
            }
        });
    });
}

pub fn register_event_callback(callback: Box<dyn RustCoreEventCallback>) -> RustResult<()> {
    let mut guard = event_callback_holder()
        .write()
        .unwrap_or_else(|e| e.into_inner());
    *guard = Some(Arc::from(callback));
    Ok(())
}

pub fn clear_event_callback() {
    if let Some(holder) = EVENT_CALLBACK.get() {
        let mut guard = holder.write().unwrap_or_else(|e| e.into_inner());
        *guard = None;
    }
}

pub fn emit_event(event: RustCoreEvent) {
    enqueue_event(event);
    ensure_flusher_started();
    if let Some(notify) = EVENT_NOTIFY.get() {
        notify.notify_one();
    }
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
mod tests {
    use super::*;

    #[test]
    fn event_queue_caps_capacity_and_evicts_oldest() {
        let _ = drain_event_batch();
        for i in 0..(MAX_EVENT_QUEUE + 17) {
            enqueue_event(RustCoreEvent {
                account: 0,
                notification_id: i as i32,
                arg0: 0,
                arg1: 0,
                payload: Vec::new(),
                tag: String::new(),
            });
        }
        let drained = drain_event_batch();
        assert_eq!(drained.len(), MAX_EVENT_QUEUE);
        assert_eq!(drained.first().map(|e| e.notification_id), Some(17));
        assert_eq!(
            drained.last().map(|e| e.notification_id),
            Some((MAX_EVENT_QUEUE + 16) as i32)
        );
    }
}
