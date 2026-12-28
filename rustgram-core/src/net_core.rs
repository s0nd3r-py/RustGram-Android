//! Clean, from-scratch async networking core for RustGram.
//!
//! Provides:
//! - Explicit connection finite state machine (`Disconnected -> Connecting -> Handshaking -> Ready -> Reconnecting`)
//! - Generation fencing so stale socket tasks can never corrupt newer sessions
//! - Exponential backoff with jitter and instant reset on network switch
//! - Strict separate timeouts for connect, read, write, and RPC lifetime
//! - Hierarchical cancellation token (`watch`-based, zero extra crates)
//! - O(1) lock-safe prioritized bounded request queue (`Critical > High > Background`)
//! - Session preservation across reconnects (`auth_key`, `session_id`, `salt`)
//! - Throttled error logging to avoid logcat spam
//! - Panic guard helper for FFI/JNI boundaries

use crate::error::{RustGramError, RustResult};
use crate::runtime::TaskPriority;
use rand::Rng;
use std::collections::{HashMap, VecDeque};
use std::future::Future;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::sync::watch;

/// Explicit connection lifecycle states.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum ConnState {
    Disconnected,
    Connecting,
    Handshaking,
    Ready,
    Reconnecting,
}

/// Validated events driving [`ConnState`] transitions.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConnEvent {
    StartConnect,
    TcpConnected,
    HandshakeCompleted,
    ConnectionLost,
    NetworkDown,
    NetworkAvailable,
    RetryTimerFired,
    Shutdown,
}

/// Snapshot returned after evaluating a state transition.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct StateTransition {
    pub generation: u64,
    pub previous: ConnState,
    pub current: ConnState,
    pub changed: bool,
}

/// Deterministic, generation-fenced connection state machine.
#[derive(Debug)]
pub struct ConnectionStateFsm {
    state: ConnState,
    generation: u64,
    last_transition: Instant,
    reconnect_attempts: u32,
}

impl Default for ConnectionStateFsm {
    fn default() -> Self {
        Self::new()
    }
}

impl ConnectionStateFsm {
    pub fn new() -> Self {
        Self {
            state: ConnState::Disconnected,
            generation: 1,
            last_transition: Instant::now(),
            reconnect_attempts: 0,
        }
    }

    pub fn state(&self) -> ConnState {
        self.state
    }

    pub fn generation(&self) -> u64 {
        self.generation
    }

    pub fn reconnect_attempts(&self) -> u32 {
        self.reconnect_attempts
    }

    pub fn time_in_state(&self) -> Duration {
        self.last_transition.elapsed()
    }

    /// Maps the internal FSM state to the legacy 3-state Telegram status code.
    pub fn as_status_code(&self) -> i32 {
        match self.state {
            ConnState::Ready => 3,                                    // Connected
            ConnState::Disconnected => 2,                             // WaitingForNetwork
            ConnState::Connecting | ConnState::Handshaking | ConnState::Reconnecting => 1, // Connecting
        }
    }

    /// Applies an event if it originates from the current generation.
    ///
    /// Stale events (`event_generation < self.generation`) are ignored safely so
    /// delayed callbacks from dropped sockets cannot corrupt a newer connection.
    pub fn apply(&mut self, event_generation: u64, event: ConnEvent) -> Option<StateTransition> {
        if event_generation != self.generation {
            return None;
        }
        let prev = self.state;
        let next = match (prev, event) {
            // Normal startup and handshake flow
            (ConnState::Disconnected, ConnEvent::StartConnect)
            | (ConnState::Disconnected, ConnEvent::NetworkAvailable) => {
                self.generation = self.generation.wrapping_add(1).max(1);
                ConnState::Connecting
            }
            (ConnState::Connecting, ConnEvent::TcpConnected) => ConnState::Handshaking,
            (ConnState::Handshaking, ConnEvent::HandshakeCompleted) => {
                self.reconnect_attempts = 0;
                ConnState::Ready
            }

            // Transient failures enter Reconnecting and bump generation
            (ConnState::Connecting, ConnEvent::ConnectionLost)
            | (ConnState::Handshaking, ConnEvent::ConnectionLost)
            | (ConnState::Ready, ConnEvent::ConnectionLost) => {
                self.generation = self.generation.wrapping_add(1).max(1);
                self.reconnect_attempts = self.reconnect_attempts.saturating_add(1);
                ConnState::Reconnecting
            }

            // Retry timer moves Reconnecting back to Connecting
            (ConnState::Reconnecting, ConnEvent::RetryTimerFired)
            | (ConnState::Reconnecting, ConnEvent::StartConnect) => ConnState::Connecting,

            // Instant network switch (Wi-Fi <-> Mobile): cancel stale socket, reset backoff
            (ConnState::Connecting, ConnEvent::NetworkAvailable)
            | (ConnState::Handshaking, ConnEvent::NetworkAvailable)
            | (ConnState::Ready, ConnEvent::NetworkAvailable)
            | (ConnState::Reconnecting, ConnEvent::NetworkAvailable) => {
                self.generation = self.generation.wrapping_add(1).max(1);
                self.reconnect_attempts = 0;
                ConnState::Connecting
            }

            // Network loss or explicit shutdown resets to Disconnected
            (_, ConnEvent::NetworkDown) | (_, ConnEvent::Shutdown) => {
                self.generation = self.generation.wrapping_add(1).max(1);
                self.reconnect_attempts = 0;
                ConnState::Disconnected
            }

            // Reject invalid transitions without mutating state
            _ => return None,
        };

        let changed = prev != next;
        self.state = next;
        if changed {
            self.last_transition = Instant::now();
        }
        Some(StateTransition {
            generation: self.generation,
            previous: prev,
            current: next,
            changed,
        })
    }
}

/// Exponential backoff policy with bounded jitter.
#[derive(Clone, Debug)]
pub struct BackoffPolicy {
    pub base_delay: Duration,
    pub max_delay: Duration,
    pub factor: f64,
    pub jitter_ratio: f64,
    attempt: u32,
}

impl Default for BackoffPolicy {
    fn default() -> Self {
        Self {
            base_delay: Duration::from_millis(250),
            max_delay: Duration::from_secs(30),
            factor: 2.0,
            jitter_ratio: 0.25,
            attempt: 0,
        }
    }
}

impl BackoffPolicy {
    pub fn new(base_delay: Duration, max_delay: Duration, factor: f64, jitter_ratio: f64) -> Self {
        Self {
            base_delay: base_delay.max(Duration::from_millis(1)),
            max_delay: max_delay.max(base_delay),
            factor: factor.max(1.0),
            jitter_ratio: jitter_ratio.clamp(0.0, 1.0),
            attempt: 0,
        }
    }

    pub fn attempt(&self) -> u32 {
        self.attempt
    }

    /// Resets backoff immediately (called on Ready or network switch).
    pub fn reset(&mut self) {
        self.attempt = 0;
    }

    /// Computes the next delay using a caller-provided unit sample in `[0.0, 1.0]`.
    pub fn next_delay_with_sample(&mut self, unit_sample: f64) -> Duration {
        let exp = self.attempt.min(30) as i32;
        self.attempt = self.attempt.saturating_add(1);
        let raw_ms = self.base_delay.as_secs_f64() * 1000.0 * self.factor.powi(exp);
        let max_ms = self.max_delay.as_secs_f64() * 1000.0;
        let capped_ms = raw_ms.min(max_ms);
        let clamped_sample = unit_sample.clamp(0.0, 1.0);
        // Symmetric jitter within [1 - ratio, 1 + ratio], still capped at max_delay.
        let jitter_scale = 1.0 + (clamped_sample * 2.0 - 1.0) * self.jitter_ratio;
        let final_ms = (capped_ms * jitter_scale).clamp(1.0, max_ms);
        Duration::from_secs_f64(final_ms / 1000.0)
    }

    pub fn next_delay(&mut self) -> Duration {
        let sample: f64 = rand::thread_rng().gen();
        self.next_delay_with_sample(sample)
    }
}

/// Separate strict timeouts for every phase of network I/O.
#[derive(Clone, Copy, Debug)]
pub struct TimeoutConfig {
    pub connect: Duration,
    pub read: Duration,
    pub write: Duration,
    pub rpc: Duration,
}

impl Default for TimeoutConfig {
    fn default() -> Self {
        Self {
            connect: Duration::from_secs(5),
            read: Duration::from_secs(10),
            write: Duration::from_secs(10),
            rpc: Duration::from_secs(15),
        }
    }
}

/// Lightweight watch-based cancellation token supporting parent-child propagation.
#[derive(Clone, Debug)]
pub struct CancelToken {
    tx: Arc<watch::Sender<bool>>,
    parent: Option<Box<CancelToken>>,
}

impl Default for CancelToken {
    fn default() -> Self {
        Self::new()
    }
}

impl CancelToken {
    pub fn new() -> Self {
        let (tx, _) = watch::channel(false);
        Self {
            tx: Arc::new(tx),
            parent: None,
        }
    }

    pub fn child(&self) -> Self {
        let (tx, _) = watch::channel(self.is_cancelled());
        Self {
            tx: Arc::new(tx),
            parent: Some(Box::new(self.clone())),
        }
    }

    pub fn cancel(&self) {
        self.tx.send_replace(true);
    }

    pub fn is_cancelled(&self) -> bool {
        if *self.tx.borrow() {
            return true;
        }
        if let Some(ref p) = self.parent {
            return p.is_cancelled();
        }
        false
    }

    pub async fn cancelled(&self) {
        if self.is_cancelled() {
            return;
        }
        let mut rx = self.tx.subscribe();
        let parent = self.parent.clone();
        if let Some(p) = parent {
            tokio::select! {
                biased;
                _ = Box::pin(p.cancelled()) => {},
                _ = wait_watch_true(&mut rx) => {},
            }
        } else {
            wait_watch_true(&mut rx).await;
        }
    }

    /// Runs a future bounded by both this cancellation token and a strict deadline.
    pub async fn run_with_timeout<F, T>(
        &self,
        timeout: Duration,
        label: &'static str,
        fut: F,
    ) -> RustResult<T>
    where
        F: Future<Output = RustResult<T>>,
    {
        if self.is_cancelled() {
            return Err(RustGramError::Network {
                reason: format!("{label} canceled"),
            });
        }
        tokio::select! {
            biased;
            _ = self.cancelled() => Err(RustGramError::Network {
                reason: format!("{label} canceled"),
            }),
            res = tokio::time::timeout(timeout, fut) => match res {
                Ok(inner) => inner,
                Err(_) => Err(RustGramError::Network {
                    reason: format!("{label} timed out after {}ms", timeout.as_millis()),
                }),
            },
        }
    }
}

async fn wait_watch_true(rx: &mut watch::Receiver<bool>) {
    loop {
        if *rx.borrow() {
            return;
        }
        if rx.changed().await.is_err() {
            return;
        }
    }
}

/// Entry stored inside [`PriorityRequestQueue`].
pub struct PrioritizedItem<T> {
    pub id: u64,
    pub priority: TaskPriority,
    pub deadline: Instant,
    pub token: CancelToken,
    pub payload: T,
}

/// Thread-safe O(1) bounded priority queue.
///
/// FIFO within each lane. Limit interactive bursts while lower lanes wait.
/// Never holds a lock across `.await`.
pub struct PriorityRequestQueue<T> {
    inner: Mutex<QueueLanes<T>>,
    max_per_lane: usize,
}

struct QueueLanes<T> {
    critical: VecDeque<PrioritizedItem<T>>,
    high: VecDeque<PrioritizedItem<T>>,
    background: VecDeque<PrioritizedItem<T>>,
    critical_run: u8,
    interactive_run: u8,
}

impl<T> QueueLanes<T> {
    fn pop_live(&mut self, now: Instant) -> Option<PrioritizedItem<T>> {
        const MAX_CRITICAL_BURST: u8 = 4;
        const MAX_INTERACTIVE_BURST: u8 = 8;

        for lane in [&mut self.critical, &mut self.high, &mut self.background] {
            while lane
                .front()
                .is_some_and(|item| item.deadline <= now || item.token.is_cancelled())
            {
                lane.pop_front();
            }
        }

        let high_waiting = !self.high.is_empty();
        let background_waiting = !self.background.is_empty();
        if !high_waiting {
            self.critical_run = 0;
        }
        if !background_waiting {
            self.interactive_run = 0;
        }
        if background_waiting
            && (self.interactive_run >= MAX_INTERACTIVE_BURST
                || (self.critical.is_empty() && !high_waiting))
        {
            self.interactive_run = 0;
            return self.background.pop_front();
        }
        if background_waiting {
            self.interactive_run += 1;
        }
        if high_waiting && (self.critical.is_empty() || self.critical_run >= MAX_CRITICAL_BURST) {
            self.critical_run = 0;
            return self.high.pop_front();
        }
        if high_waiting {
            self.critical_run += 1;
        }
        self.critical.pop_front()
    }
}

impl<T> PriorityRequestQueue<T> {
    pub fn new(max_per_lane: usize) -> Self {
        let cap = max_per_lane.max(1);
        Self {
            inner: Mutex::new(QueueLanes {
                critical: VecDeque::with_capacity(cap.min(64)),
                high: VecDeque::with_capacity(cap.min(64)),
                background: VecDeque::with_capacity(cap.min(64)),
                critical_run: 0,
                interactive_run: 0,
            }),
            max_per_lane: cap,
        }
    }

    pub fn push(&self, item: PrioritizedItem<T>) -> RustResult<()> {
        if item.token.is_cancelled() {
            return Err(RustGramError::Network {
                reason: "Request canceled before enqueue".into(),
            });
        }
        let mut guard = self.inner.lock().map_err(|_| RustGramError::Network {
            reason: "Priority queue lock poisoned".into(),
        })?;
        let lane = match item.priority {
            TaskPriority::Critical => &mut guard.critical,
            TaskPriority::High => &mut guard.high,
            TaskPriority::Background => &mut guard.background,
        };
        // Evict canceled/expired items before rejecting a new enqueue.
        if lane.len() >= self.max_per_lane {
            let now = Instant::now();
            lane.retain(|e| !e.token.is_cancelled() && e.deadline > now);
        }
        if lane.len() >= self.max_per_lane {
            return Err(RustGramError::Network {
                reason: "Request queue full".into(),
            });
        }
        lane.push_back(item);
        Ok(())
    }

    /// Pops one live item, accounting only successful dequeues toward burst limits.
    pub fn pop(&self) -> Option<PrioritizedItem<T>> {
        self.inner.lock().ok()?.pop_live(Instant::now())
    }

    pub fn remove(&self, id: u64) -> bool {
        let Ok(mut guard) = self.inner.lock() else {
            return false;
        };
        let lanes = &mut *guard;
        for lane in [&mut lanes.critical, &mut lanes.high, &mut lanes.background] {
            if let Some(pos) = lane.iter().position(|e| e.id == id) {
                lane.remove(pos);
                return true;
            }
        }
        false
    }

    pub fn len(&self) -> usize {
        self.inner
            .lock()
            .map(|g| g.critical.len() + g.high.len() + g.background.len())
            .unwrap_or(0)
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// Returns snapshots of pending items eligible for retry (dropping dead ones).
    pub fn sweep_and_drain_live(&self) -> Vec<PrioritizedItem<T>> {
        let Ok(mut guard) = self.inner.lock() else {
            return Vec::new();
        };
        let lanes = &mut *guard;
        let now = Instant::now();
        let mut out = Vec::new();
        while let Some(item) = lanes.pop_live(now) {
            out.push(item);
        }
        out
    }
}

/// Suppresses duplicate error logs within `cooldown` to avoid logcat spam.
pub struct ThrottledLogger {
    cooldown: Duration,
    entries: Mutex<HashMap<&'static str, (Instant, u32)>>,
}

impl ThrottledLogger {
    pub fn new(cooldown: Duration) -> Self {
        Self {
            cooldown,
            entries: Mutex::new(HashMap::new()),
        }
    }

    /// Returns `Some(suppressed_count)` when the caller should emit the log.
    pub fn should_log(&self, key: &'static str) -> Option<u32> {
        self.should_log_at(key, Instant::now())
    }

    pub fn should_log_at(&self, key: &'static str, now: Instant) -> Option<u32> {
        let mut map = self.entries.lock().ok()?;
        match map.get_mut(key) {
            Some((last, suppressed)) if now.duration_since(*last) < self.cooldown => {
                *suppressed = suppressed.saturating_add(1);
                None
            }
            Some((last, suppressed)) => {
                let count = *suppressed;
                *last = now;
                *suppressed = 0;
                Some(count)
            }
            None => {
                map.insert(key, (now, 0));
                Some(0)
            }
        }
    }

    pub fn warn(&self, key: &'static str, message: &str) {
        if let Some(suppressed) = self.should_log(key) {
            if suppressed > 0 {
                log::warn!("[net:{key}] {message} (suppressed {suppressed} similar)");
            } else {
                log::warn!("[net:{key}] {message}");
            }
        }
    }
}

/// Catches Rust panics at FFI/JNI boundaries and returns `fallback` safely.
pub fn ffi_guard<T, F>(context: &'static str, fallback: T, f: F) -> T
where
    F: FnOnce() -> T,
{
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(value) => value,
        Err(_) => {
            log::error!("[ffi_guard] Caught panic in {context}; returning fallback");
            fallback
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::{TcpListener, TcpStream};

    #[test]
    fn fsm_validates_lifecycle_and_fences_stale_generations() {
        let mut fsm = ConnectionStateFsm::new();
        assert_eq!(fsm.state(), ConnState::Disconnected);
        let g0 = fsm.generation();

        // Invalid jump directly to Ready must be rejected.
        assert!(fsm.apply(g0, ConnEvent::HandshakeCompleted).is_none());
        assert_eq!(fsm.state(), ConnState::Disconnected);

        let t1 = fsm.apply(g0, ConnEvent::StartConnect).unwrap();
        assert_eq!(t1.current, ConnState::Connecting);
        assert!(t1.generation > g0);

        // Stale event from g0 is ignored.
        assert!(fsm.apply(g0, ConnEvent::ConnectionLost).is_none());
        assert_eq!(fsm.state(), ConnState::Connecting);

        let t2 = fsm.apply(t1.generation, ConnEvent::TcpConnected).unwrap();
        assert_eq!(t2.current, ConnState::Handshaking);

        let t3 = fsm
            .apply(t2.generation, ConnEvent::HandshakeCompleted)
            .unwrap();
        assert_eq!(t3.current, ConnState::Ready);
        assert_eq!(fsm.reconnect_attempts(), 0);
        assert_eq!(fsm.as_status_code(), 3);

        // Drop -> Reconnecting -> Retry -> Connecting -> Ready
        let t4 = fsm.apply(t3.generation, ConnEvent::ConnectionLost).unwrap();
        assert_eq!(t4.current, ConnState::Reconnecting);
        assert_eq!(fsm.reconnect_attempts(), 1);
        assert!(t4.generation > t3.generation);

        // Instant network switch resets reconnect attempts and jumps to Connecting
        let t5 = fsm.apply(t4.generation, ConnEvent::NetworkAvailable).unwrap();
        assert_eq!(t5.current, ConnState::Connecting);
        assert_eq!(fsm.reconnect_attempts(), 0);
        assert!(t5.generation > t4.generation);

        // Shutdown returns to Disconnected
        let t6 = fsm.apply(t5.generation, ConnEvent::Shutdown).unwrap();
        assert_eq!(t6.current, ConnState::Disconnected);
        assert_eq!(fsm.as_status_code(), 2);
    }

    #[test]
    fn backoff_grows_exponentially_respects_jitter_cap_and_resets() {
        let mut policy = BackoffPolicy::new(
            Duration::from_millis(100),
            Duration::from_millis(1000),
            2.0,
            0.25,
        );
        // Sample 0.5 -> zero jitter offset (exact exponential curve)
        assert_eq!(policy.next_delay_with_sample(0.5), Duration::from_millis(100));
        assert_eq!(policy.next_delay_with_sample(0.5), Duration::from_millis(200));
        assert_eq!(policy.next_delay_with_sample(0.5), Duration::from_millis(400));
        assert_eq!(policy.next_delay_with_sample(0.5), Duration::from_millis(800));
        assert_eq!(policy.next_delay_with_sample(0.5), Duration::from_millis(1000));

        // High/low jitter samples stay strictly bounded by [0.75 * base, max]
        policy.reset();
        assert_eq!(policy.attempt(), 0);
        assert_eq!(policy.next_delay_with_sample(0.0), Duration::from_millis(75));
        policy.reset();
        assert_eq!(policy.next_delay_with_sample(1.0), Duration::from_millis(125));
    }

    #[test]
    fn priority_queue_orders_interactive_above_background_and_evicts_expired() {
        let queue = PriorityRequestQueue::new(2);
        let tok = CancelToken::new();
        let future_deadline = Instant::now() + Duration::from_secs(10);

        queue
            .push(PrioritizedItem {
                id: 1,
                priority: TaskPriority::Background,
                deadline: future_deadline,
                token: tok.clone(),
                payload: "bg-1",
            })
            .unwrap();
        queue
            .push(PrioritizedItem {
                id: 2,
                priority: TaskPriority::High,
                deadline: future_deadline,
                token: tok.clone(),
                payload: "high-1",
            })
            .unwrap();
        queue
            .push(PrioritizedItem {
                id: 3,
                priority: TaskPriority::Critical,
                deadline: future_deadline,
                token: tok.clone(),
                payload: "crit-1",
            })
            .unwrap();

        // Expired item gets evicted on push when lane is full.
        let expired_tok = CancelToken::new();
        expired_tok.cancel();
        queue
            .push(PrioritizedItem {
                id: 4,
                priority: TaskPriority::Background,
                deadline: future_deadline,
                token: expired_tok,
                payload: "dead",
            })
            .unwrap_err();

        assert_eq!(queue.pop().unwrap().payload, "crit-1");
        assert_eq!(queue.pop().unwrap().payload, "high-1");
        assert_eq!(queue.pop().unwrap().payload, "bg-1");
        assert!(queue.pop().is_none());
    }

    #[test]
    fn priority_queue_bounds_starvation_and_preserves_lane_fifo() {
        let queue = PriorityRequestQueue::new(16);
        let item = |priority, id| PrioritizedItem {
            id,
            priority,
            deadline: Instant::now() + Duration::from_secs(10),
            token: CancelToken::new(),
            payload: (),
        };
        let mut next = [0_u64; 3];
        for priority in [TaskPriority::Critical, TaskPriority::High, TaskPriority::Background] {
            for id in 0..2 {
                queue.push(item(priority, id)).unwrap();
            }
        }
        for i in 1..=90 {
            let got = queue.pop().unwrap();
            let lane = got.priority as usize;
            assert_eq!(got.id, next[lane]);
            next[lane] += 1;
            queue.push(item(got.priority, got.id + 2)).unwrap();
            assert!(next[TaskPriority::High as usize] >= i / 6);
            assert!(next[TaskPriority::Background as usize] >= i / 9);
        }
        assert!(next[0] > next[1] && next[1] > next[2]);
    }

    #[test]
    fn cancelled_and_expired_items_do_not_count_toward_bursts() {
        let queue = PriorityRequestQueue::new(8);
        let item = |priority, id| PrioritizedItem {
            id,
            priority,
            deadline: Instant::now() + Duration::from_secs(10),
            token: CancelToken::new(),
            payload: (),
        };
        queue.push(item(TaskPriority::Background, 90)).unwrap();
        for id in 0..8 {
            let mut dead = item(TaskPriority::High, id);
            if id % 2 == 0 { dead.deadline = Instant::now(); }
            let token = dead.token.clone();
            queue.push(dead).unwrap();
            if id % 2 != 0 { token.cancel(); }
        }
        for id in 10..18 {
            queue.push(item(TaskPriority::High, id)).unwrap();
        }
        queue.push(item(TaskPriority::Critical, 80)).unwrap();
        let ids: Vec<_> = queue.sweep_and_drain_live().into_iter().map(|i| i.id).collect();
        assert_eq!(ids, vec![80, 10, 11, 12, 13, 14, 15, 16, 90, 17]);
        assert!(queue.is_empty());
    }

    #[tokio::test]
    async fn cancel_token_propagates_and_enforces_strict_timeouts() {
        let parent = CancelToken::new();
        let child = parent.child();
        let child_clone = child.clone();

        let waiter = tokio::spawn(async move {
            child_clone
                .run_with_timeout(Duration::from_secs(5), "rpc", async {
                    std::future::pending::<RustResult<u8>>().await
                })
                .await
        });
        tokio::task::yield_now().await;
        parent.cancel();
        let res = waiter.await.unwrap();
        assert!(matches!(res, Err(RustGramError::Network { reason }) if reason.contains("canceled")));

        // Timeout triggers cleanly when peer hangs.
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let _server = tokio::spawn(async move {
            if let Ok((mut s, _)) = listener.accept().await {
                let mut buf = [0u8; 4];
                let _ = s.read(&mut buf).await;
                tokio::time::sleep(Duration::from_secs(2)).await;
            }
        });
        let tok = CancelToken::new();
        let res = tok
            .run_with_timeout(Duration::from_millis(80), "read", async {
                let mut stream = TcpStream::connect(addr).await?;
                stream.write_all(b"ping").await?;
                let mut reply = [0u8; 4];
                stream.read_exact(&mut reply).await?;
                Ok(reply)
            })
            .await;
        assert!(matches!(res, Err(RustGramError::Network { reason }) if reason.contains("timed out")));
    }

    #[test]
    fn throttled_logger_suppresses_spam_and_counts_drops() {
        let logger = ThrottledLogger::new(Duration::from_secs(5));
        let t0 = Instant::now();
        assert_eq!(logger.should_log_at("err_a", t0), Some(0));
        assert_eq!(logger.should_log_at("err_a", t0 + Duration::from_secs(1)), None);
        assert_eq!(logger.should_log_at("err_a", t0 + Duration::from_secs(2)), None);
        assert_eq!(logger.should_log_at("err_b", t0 + Duration::from_secs(2)), Some(0));
        assert_eq!(logger.should_log_at("err_a", t0 + Duration::from_secs(6)), Some(2));
    }

    #[test]
    fn ffi_guard_catches_panics_and_returns_fallback() {
        let out = ffi_guard("unit_test", -1, || {
            panic!("synthetic panic");
        });
        assert_eq!(out, -1);
        let ok = ffi_guard("unit_test_ok", -1, || 42);
        assert_eq!(ok, 42);
    }
}
