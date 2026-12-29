use crate::error::{RustGramError, RustResult};
use std::collections::VecDeque;
use std::future::Future;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use tokio::runtime::Runtime;
use tokio::sync::watch;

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
static EVENTS: EventDispatcher = EventDispatcher(Mutex::new(EventQueue {
    callback: None,
    pending: VecDeque::new(),
    scheduled: false,
}));
const EVENT_BATCH_SIZE: usize = 128;

pub fn tokio_runtime() -> RustResult<&'static Runtime> {
    initialize_tokio_runtime(&TOKIO_RUNTIME, &TOKIO_RUNTIME_INIT)
}

/// Synchronous Java/UniFFI network calls can re-enter through a Tokio worker.
/// Give its scheduler a replacement thread while IO is pending. A single-thread
/// runtime cannot make progress while its sole worker is blocked.
pub(crate) fn block_on_network<F: Future>(future: F) -> RustResult<F::Output> {
    match tokio::runtime::Handle::try_current() {
        Err(_) => Ok(tokio_runtime()?.block_on(future)),
        Ok(handle) if handle.runtime_flavor() == tokio::runtime::RuntimeFlavor::MultiThread => {
            let runtime = tokio_runtime()?;
            Ok(tokio::task::block_in_place(|| runtime.block_on(future)))
        }
        Ok(_) => Err(RustGramError::Runtime {
            reason: "Synchronous network call on a single-thread executor".into(),
        }),
    }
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
    let workers = std::thread::available_parallelism()
        .map(|n| n.get().clamp(4, 6))
        .unwrap_or(4);
    let rt = tokio::runtime::Builder::new_multi_thread()
        .thread_name("rustgram-io")
        .worker_threads(workers)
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

#[derive(Default)]
struct EventQueue {
    callback: Option<Arc<dyn RustCoreEventCallback>>,
    pending: VecDeque<RustCoreEvent>,
    scheduled: bool,
}

#[derive(Default)]
struct EventDispatcher(Mutex<EventQueue>);

impl EventDispatcher {
    fn replace_callback(&self, callback: Option<Arc<dyn RustCoreEventCallback>>) {
        let mut state = self.0.lock().unwrap_or_else(|err| err.into_inner());
        let previous = std::mem::replace(&mut state.callback, callback);
        let discarded = std::mem::take(&mut state.pending);
        // A batch already being delivered owns its original callback. Leave the
        // single worker scheduled across replacement so callbacks cannot overlap.
        drop(state);
        drop(discarded);
        // Releasing a UniFFI callback may itself enter foreign code.
        drop(previous);
    }

    // The producer holding the transfer lock enqueues progress before completion.
    // Spawning a Tokio task per producer here would lose that ordering.
    fn enqueue(&self, event: RustCoreEvent) -> bool {
        let mut state = self.0.lock().unwrap_or_else(|err| err.into_inner());
        if state.callback.is_none() {
            return false;
        }
        if event.notification_id == 1006 && event.tag == "file_progress" {
            if let Some(last) = state.pending.back_mut() {
                if last.notification_id == event.notification_id && last.account == event.account
                    && last.arg0 == event.arg0 && last.tag == event.tag && last.arg1 <= event.arg1
                {
                    *last = event;
                    return false;
                }
            }
        }
        state.pending.push_back(event);
        !std::mem::replace(&mut state.scheduled, true)
    }

    fn dispatch_batch(&self) {
        let (callback, batch) = {
            let mut state = self.0.lock().unwrap_or_else(|err| err.into_inner());
            let Some(callback) = state.callback.clone() else { return };
            let count = state.pending.len().min(EVENT_BATCH_SIZE);
            if count == 0 { return; }
            (callback, state.pending.drain(..count).collect())
        };
        callback.on_event_batch(batch);
    }

    fn reschedule(&self) -> bool {
        let mut state = self.0.lock().unwrap_or_else(|err| err.into_inner());
        state.scheduled = !state.pending.is_empty();
        state.scheduled
    }
}

pub fn register_event_callback(callback: Box<dyn RustCoreEventCallback>) -> RustResult<()> {
    tokio_runtime()?;
    EVENTS.replace_callback(Some(Arc::from(callback)));
    Ok(())
}

pub fn clear_event_callback() {
    EVENTS.replace_callback(None);
}

pub fn emit_event(event: RustCoreEvent) {
    // Registration initializes the process runtime before installing the callback.
    let Some(rt) = TOKIO_RUNTIME.get() else { return };
    if EVENTS.enqueue(event) {
        rt.spawn(async {
            loop {
                tokio::time::sleep(std::time::Duration::from_millis(4)).await;
                // Keep synchronous JNA calls off network workers. A panicking
                // callback cannot strand future batches behind a stale flag.
                if tokio::task::spawn_blocking(|| EVENTS.dispatch_batch()).await.is_err() {
                    log::warn!("Event callback did not complete");
                }
                if !EVENTS.reschedule() {
                    break;
                }
            }
        });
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
mod event_tests {
    use super::*;

    #[derive(Default)]
    struct Recorder(Mutex<Vec<Vec<RustCoreEvent>>>);

    impl RustCoreEventCallback for Recorder {
        fn on_event_batch(&self, batch: Vec<RustCoreEvent>) {
            self.0.lock().unwrap().push(batch);
        }
    }

    fn event(account: i32, id: i32, file: i64, bytes: i64) -> RustCoreEvent {
        RustCoreEvent {
            account, notification_id: id, arg0: file, arg1: bytes, payload: Vec::new(),
            tag: if id == 1006 { "file_progress" } else { "file_completed" }.into(),
        }
    }

    #[test]
    fn coalescing_preserves_order_across_file_account_and_completion_boundaries() {
        let dispatcher = EventDispatcher::default();
        let callback = Arc::new(Recorder::default());
        dispatcher.replace_callback(Some(callback.clone()));
        assert!(dispatcher.enqueue(event(0, 1006, 1, 2)));
        assert!(!dispatcher.enqueue(event(0, 1006, 1, 3)));
        assert!(!dispatcher.enqueue(event(0, 1006, 2, 4)));
        assert!(!dispatcher.enqueue(event(1, 1006, 2, 5)));
        assert!(!dispatcher.enqueue(event(1, 1005, 2, 6)));
        assert!(!dispatcher.enqueue(event(1, 1006, 2, 1)));
        dispatcher.dispatch_batch();
        assert!(!dispatcher.reschedule());
        let batches = callback.0.lock().unwrap();
        assert_eq!(batches.len(), 1);
        let bytes: Vec<_> = batches[0].iter().map(|e| e.arg1).collect();
        assert_eq!(bytes, [3, 4, 5, 6, 1]);
    }

    #[test]
    fn replacing_a_listener_never_delivers_an_old_batch_to_a_new_registration() {
        let dispatcher = EventDispatcher::default();
        let old = Arc::new(Recorder::default());
        let current = Arc::new(Recorder::default());
        assert!(!dispatcher.enqueue(event(0, 1005, 0, 0)));
        dispatcher.replace_callback(Some(old.clone()));
        assert!(dispatcher.enqueue(event(0, 1005, 1, 1)));
        dispatcher.replace_callback(None);
        dispatcher.replace_callback(Some(current.clone()));
        assert!(!dispatcher.enqueue(event(0, 1005, 2, 2)));
        dispatcher.dispatch_batch();
        assert!(!dispatcher.reschedule());
        assert!(old.0.lock().unwrap().is_empty());
        let batches = current.0.lock().unwrap();
        assert_eq!(batches[0].len(), 1);
        assert_eq!(batches[0][0].arg0, 2);
    }

    #[test]
    fn a_single_worker_drains_bounded_batches_and_allows_callback_reentry() {
        struct Reentrant(std::sync::Weak<EventDispatcher>);
        impl RustCoreEventCallback for Reentrant {
            fn on_event_batch(&self, batch: Vec<RustCoreEvent>) {
                assert_eq!(batch.len(), EVENT_BATCH_SIZE);
                let dispatcher = self.0.upgrade().unwrap();
                assert!(dispatcher.0.try_lock().is_ok());
                assert!(!dispatcher.enqueue(event(0, 1005, 1, 1)));
            }
        }
        let dispatcher = Arc::new(EventDispatcher::default());
        dispatcher.replace_callback(Some(Arc::new(Reentrant(Arc::downgrade(&dispatcher)))));
        for i in 0..=EVENT_BATCH_SIZE {
            assert_eq!(dispatcher.enqueue(event(0, 1005, i as i64, 0)), i == 0);
        }
        dispatcher.dispatch_batch();
        assert!(dispatcher.reschedule());
        let state = dispatcher.0.lock().unwrap();
        assert_eq!(state.pending.len(), 2);
        assert_eq!(state.pending[0].arg0, EVENT_BATCH_SIZE as i64);
        assert_eq!(state.pending[1].arg1, 1);
        drop(state);
        dispatcher.replace_callback(None);
        assert!(!dispatcher.reschedule());
    }
}

#[cfg(test)]
mod initialization_tests {
    use super::*;
    use std::sync::Barrier;

    #[test]
    fn sync_network_reentry_releases_the_runtime_worker() {
        let rt = tokio_runtime().unwrap();
        let nested = rt.spawn(async {
            block_on_network(async {
                tokio::task::yield_now().await;
                42
            })
        });
        assert_eq!(rt.block_on(nested).unwrap().unwrap(), 42);
    }

    #[test]
    fn sync_network_reentry_rejects_a_single_thread_without_polling_or_panicking() {
        let rt = tokio::runtime::Builder::new_current_thread().build().unwrap();
        rt.block_on(async {
            let result = block_on_network(async { panic!("must not poll the network future") });
            assert!(matches!(result, Err(RustGramError::Runtime { .. })));
        });
    }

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
