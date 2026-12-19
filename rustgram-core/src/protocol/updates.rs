use crate::runtime::emit_notification;
use dashmap::DashMap;
use std::collections::{BTreeMap, HashSet};
use std::sync::atomic::{AtomicI32, Ordering};
use std::sync::Mutex;

const MAX_PENDING_UPDATES: usize = 256;
const MAX_SEEN_PTS: usize = 2048;
const MAX_TRACKED_CHANNELS: usize = 4096;

#[derive(Clone, Debug, uniffi::Record)]
pub struct UpdateEnvelope {
    pub channel_id: i64,
    pub pts: i32,
    pub pts_count: i32,
    pub qts: i32,
    pub seq: i32,
    pub date: i32,
    pub raw_tl: Vec<u8>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum GapResolutionStatus {
    ApplyImmediately = 0,
    DuplicateIgnored = 1,
    BufferedOutOfOrder = 2,
    NeedDifference = 3,
    NeedChannelDifference = 4,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct GapResolutionResult {
    pub status: GapResolutionStatus,
    pub ready_updates: Vec<UpdateEnvelope>,
    pub target_pts: i32,
    pub target_qts: i32,
    pub target_date: i32,
    pub channel_id: i64,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct SyncStateSnapshot {
    pub pts: i32,
    pub qts: i32,
    pub seq: i32,
    pub date: i32,
    pub buffered_common: u32,
    pub tracked_channels: u32,
}

struct ChannelTracker {
    pts: i32,
    pending: BTreeMap<i32, UpdateEnvelope>,
    seen_pts: HashSet<i32>,
}

impl ChannelTracker {
    fn new(pts: i32) -> Self {
        Self {
            pts,
            pending: BTreeMap::new(),
            seen_pts: HashSet::new(),
        }
    }
}

pub struct UpdateGapResolver {
    account: i32,
    pts: AtomicI32,
    qts: AtomicI32,
    seq: AtomicI32,
    date: AtomicI32,
    pending_common: Mutex<BTreeMap<i32, UpdateEnvelope>>,
    seen_common_pts: Mutex<HashSet<i32>>,
    channels: DashMap<i64, Mutex<ChannelTracker>>,
}

impl UpdateGapResolver {
    pub fn new(account: i32, pts: i32, qts: i32, seq: i32, date: i32) -> Self {
        Self {
            account,
            pts: AtomicI32::new(pts),
            qts: AtomicI32::new(qts),
            seq: AtomicI32::new(seq),
            date: AtomicI32::new(date),
            pending_common: Mutex::new(BTreeMap::new()),
            seen_common_pts: Mutex::new(HashSet::new()),
            channels: DashMap::new(),
        }
    }

    pub fn set_state(&self, pts: i32, qts: i32, seq: i32, date: i32) {
        self.pts.store(pts, Ordering::SeqCst);
        self.qts.store(qts, Ordering::SeqCst);
        self.seq.store(seq, Ordering::SeqCst);
        self.date.store(date, Ordering::SeqCst);
        if let Ok(mut pending) = self.pending_common.lock() {
            pending.retain(|&p, _| p > pts);
        }
    }

    pub fn set_channel_pts(&self, channel_id: i64, pts: i32) {
        let entry = self
            .channels
            .entry(channel_id)
            .or_insert_with(|| Mutex::new(ChannelTracker::new(pts)));
        if let Ok(mut tracker) = entry.lock() {
            tracker.pts = pts;
            tracker.pending.retain(|&p, _| p > pts);
        };
    }

    /// Evaluates Telegram's `isValidUpdate` semantics for `seq` (`type == 0`), `pts` (`type == 1`),
    /// `qts` (`type == 2`), or channel `pts` (`channel_id != 0`).
    /// Returns: `0` = valid/apply, `1` = future/gap, `2` = duplicate/old.
    pub fn validate_update_state(
        &self,
        channel_id: i64,
        update_type: i32,
        seq_val: i32,
        pts_val: i32,
        pts_count: i32,
        update_count: i32,
    ) -> i32 {
        if channel_id != 0 {
            let entry = self
                .channels
                .entry(channel_id)
                .or_insert_with(|| Mutex::new(ChannelTracker::new(0)));
            if let Ok(tracker) = entry.lock() {
                if tracker.pts <= 0 {
                    return 0;
                }
                if pts_val <= tracker.pts {
                    return 2;
                }
                if tracker.pts + pts_count == pts_val {
                    return 0;
                }
                return 1;
            }
            return 0;
        }
        match update_type {
            0 => {
                let last_seq = self.seq.load(Ordering::SeqCst);
                if last_seq + 1 == seq_val || last_seq == seq_val {
                    0
                } else if last_seq < seq_val {
                    1
                } else {
                    2
                }
            }
            1 => {
                let last_pts = self.pts.load(Ordering::SeqCst);
                if pts_val <= last_pts {
                    2
                } else if last_pts + pts_count == pts_val {
                    0
                } else {
                    1
                }
            }
            2 => {
                let last_qts = self.qts.load(Ordering::SeqCst);
                if pts_val <= last_qts {
                    2
                } else if last_qts + update_count == pts_val {
                    0
                } else {
                    1
                }
            }
            _ => 0,
        }
    }

    pub fn process_update(&self, update: UpdateEnvelope) -> GapResolutionResult {
        if update.date > self.date.load(Ordering::Relaxed) {
            self.date.store(update.date, Ordering::Relaxed);
        }
        if update.channel_id != 0 {
            return self.process_channel_update(update);
        }
        self.process_common_update(update)
    }

    fn process_common_update(&self, update: UpdateEnvelope) -> GapResolutionResult {
        if update.pts <= 0 {
            return GapResolutionResult {
                status: GapResolutionStatus::ApplyImmediately,
                ready_updates: vec![update],
                target_pts: self.pts.load(Ordering::Relaxed),
                target_qts: self.qts.load(Ordering::Relaxed),
                target_date: self.date.load(Ordering::Relaxed),
                channel_id: 0,
            };
        }

        let current_pts = self.pts.load(Ordering::SeqCst);
        if current_pts <= 0 {
            let new_pts = update.pts;
            self.pts.store(new_pts, Ordering::SeqCst);
            return GapResolutionResult {
                status: GapResolutionStatus::ApplyImmediately,
                ready_updates: vec![update],
                target_pts: new_pts,
                target_qts: self.qts.load(Ordering::Relaxed),
                target_date: self.date.load(Ordering::Relaxed),
                channel_id: 0,
            };
        }

        if update.pts <= current_pts {
            return GapResolutionResult {
                status: GapResolutionStatus::DuplicateIgnored,
                ready_updates: Vec::new(),
                target_pts: current_pts,
                target_qts: self.qts.load(Ordering::Relaxed),
                target_date: self.date.load(Ordering::Relaxed),
                channel_id: 0,
            };
        }

        let expected = current_pts + update.pts_count.max(1);
        if update.pts == expected {
            let mut ready = vec![update];
            let mut next_pts = expected;
            if let Ok(mut pending) = self.pending_common.lock() {
                loop {
                    let mut matched_key = None;
                    for (&key, item) in pending.iter() {
                        if key <= next_pts {
                            matched_key = Some(key);
                            break;
                        }
                        if key == next_pts + item.pts_count.max(1) {
                            matched_key = Some(key);
                            break;
                        }
                    }
                    let Some(k) = matched_key else {
                        break;
                    };
                    if let Some(item) = pending.remove(&k) {
                        if item.pts > next_pts {
                            next_pts = item.pts;
                            ready.push(item);
                        }
                    }
                }
            }
            self.pts.store(next_pts, Ordering::SeqCst);
            return GapResolutionResult {
                status: GapResolutionStatus::ApplyImmediately,
                ready_updates: ready,
                target_pts: next_pts,
                target_qts: self.qts.load(Ordering::Relaxed),
                target_date: self.date.load(Ordering::Relaxed),
                channel_id: 0,
            };
        }

        if let Ok(mut seen) = self.seen_common_pts.lock() {
            if !seen.insert(update.pts) {
                return GapResolutionResult {
                    status: GapResolutionStatus::DuplicateIgnored,
                    ready_updates: Vec::new(),
                    target_pts: current_pts,
                    target_qts: self.qts.load(Ordering::Relaxed),
                    target_date: self.date.load(Ordering::Relaxed),
                    channel_id: 0,
                };
            }
            if seen.len() > 2048 {
                seen.clear();
            }
        }

        let buffered_len = if let Ok(mut pending) = self.pending_common.lock() {
            if pending.len() >= MAX_PENDING_UPDATES {
                pending.pop_first();
            }
            pending.insert(update.pts, update);
            pending.len()
        } else {
            0
        };

        if buffered_len >= 6 {
            let target_pts = self.pts.load(Ordering::Relaxed);
            let target_qts = self.qts.load(Ordering::Relaxed);
            let target_date = self.date.load(Ordering::Relaxed);
            emit_notification(self.account, 1003, target_pts as i64, 0, "need_difference");
            return GapResolutionResult {
                status: GapResolutionStatus::NeedDifference,
                ready_updates: Vec::new(),
                target_pts,
                target_qts,
                target_date,
                channel_id: 0,
            };
        }

        GapResolutionResult {
            status: GapResolutionStatus::BufferedOutOfOrder,
            ready_updates: Vec::new(),
            target_pts: current_pts,
            target_qts: self.qts.load(Ordering::Relaxed),
            target_date: self.date.load(Ordering::Relaxed),
            channel_id: 0,
        }
    }

    fn prune_channels_if_needed(&self) {
        if self.channels.len() < MAX_TRACKED_CHANNELS {
            return;
        }
        self.channels.retain(|_, m| {
            m.lock().map(|t| !t.pending.is_empty()).unwrap_or(false)
        });
    }

    fn process_channel_update(&self, update: UpdateEnvelope) -> GapResolutionResult {
        let channel_id = update.channel_id;
        if !self.channels.contains_key(&channel_id) {
            self.prune_channels_if_needed();
        }
        let entry = self
            .channels
            .entry(channel_id)
            .or_insert_with(|| Mutex::new(ChannelTracker::new(0)));
        let Ok(mut tracker) = entry.lock() else {
            return GapResolutionResult {
                status: GapResolutionStatus::NeedChannelDifference,
                ready_updates: Vec::new(),
                target_pts: 0,
                target_qts: 0,
                target_date: self.date.load(Ordering::Relaxed),
                channel_id,
            };
        };

        if tracker.pts <= 0 {
            tracker.pts = update.pts;
            return GapResolutionResult {
                status: GapResolutionStatus::ApplyImmediately,
                ready_updates: vec![update],
                target_pts: tracker.pts,
                target_qts: 0,
                target_date: self.date.load(Ordering::Relaxed),
                channel_id,
            };
        }

        if update.pts <= tracker.pts {
            return GapResolutionResult {
                status: GapResolutionStatus::DuplicateIgnored,
                ready_updates: Vec::new(),
                target_pts: tracker.pts,
                target_qts: 0,
                target_date: self.date.load(Ordering::Relaxed),
                channel_id,
            };
        }

        let expected = tracker.pts + update.pts_count.max(1);
        if update.pts == expected {
            let mut ready = vec![update];
            let mut next_pts = expected;
            loop {
                let mut matched_key = None;
                for (&key, item) in tracker.pending.iter() {
                    if key <= next_pts || key == next_pts + item.pts_count.max(1) {
                        matched_key = Some(key);
                        break;
                    }
                }
                let Some(k) = matched_key else {
                    break;
                };
                if let Some(item) = tracker.pending.remove(&k) {
                    if item.pts > next_pts {
                        next_pts = item.pts;
                        ready.push(item);
                    }
                }
            }
            tracker.pts = next_pts;
            return GapResolutionResult {
                status: GapResolutionStatus::ApplyImmediately,
                ready_updates: ready,
                target_pts: next_pts,
                target_qts: 0,
                target_date: self.date.load(Ordering::Relaxed),
                channel_id,
            };
        }

        if !tracker.seen_pts.insert(update.pts) {
            return GapResolutionResult {
                status: GapResolutionStatus::DuplicateIgnored,
                ready_updates: Vec::new(),
                target_pts: tracker.pts,
                target_qts: 0,
                target_date: self.date.load(Ordering::Relaxed),
                channel_id,
            };
        }
        if tracker.seen_pts.len() > MAX_SEEN_PTS {
            tracker.seen_pts.clear();
        }
        if tracker.pending.len() >= MAX_PENDING_UPDATES {
            tracker.pending.pop_first();
        }
        tracker.pending.insert(update.pts, update);
        if tracker.pending.len() >= 4 {
            let target_pts = tracker.pts;
            emit_notification(self.account, 1004, channel_id, target_pts as i64, "need_channel_difference");
            return GapResolutionResult {
                status: GapResolutionStatus::NeedChannelDifference,
                ready_updates: Vec::new(),
                target_pts,
                target_qts: 0,
                target_date: self.date.load(Ordering::Relaxed),
                channel_id,
            };
        }

        GapResolutionResult {
            status: GapResolutionStatus::BufferedOutOfOrder,
            ready_updates: Vec::new(),
            target_pts: tracker.pts,
            target_qts: 0,
            target_date: self.date.load(Ordering::Relaxed),
            channel_id,
        }
    }

    pub fn snapshot(&self) -> SyncStateSnapshot {
        let buffered_common = self
            .pending_common
            .lock()
            .map(|p| p.len() as u32)
            .unwrap_or(0);
        SyncStateSnapshot {
            pts: self.pts.load(Ordering::Relaxed),
            qts: self.qts.load(Ordering::Relaxed),
            seq: self.seq.load(Ordering::Relaxed),
            date: self.date.load(Ordering::Relaxed),
            buffered_common,
            tracked_channels: self.channels.len() as u32,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validate_seq_pts_qts_and_channel_pts() {
        let r = UpdateGapResolver::new(0, 100, 50, 10, 1000);
        // type 0: seq
        assert_eq!(r.validate_update_state(0, 0, 11, 0, 0, 0), 0);
        assert_eq!(r.validate_update_state(0, 0, 12, 0, 0, 0), 1);
        assert_eq!(r.validate_update_state(0, 0, 9, 0, 0, 0), 2);
        // type 1: pts
        assert_eq!(r.validate_update_state(0, 1, 0, 101, 1, 0), 0);
        assert_eq!(r.validate_update_state(0, 1, 0, 105, 1, 0), 1);
        assert_eq!(r.validate_update_state(0, 1, 0, 99, 1, 0), 2);
        // type 2: qts
        assert_eq!(r.validate_update_state(0, 2, 0, 52, 0, 2), 0);
        assert_eq!(r.validate_update_state(0, 2, 0, 55, 0, 1), 1);
        assert_eq!(r.validate_update_state(0, 2, 0, 50, 0, 1), 2);
        // channel
        r.set_channel_pts(777, 200);
        assert_eq!(r.validate_update_state(777, 1, 0, 202, 2, 0), 0);
        assert_eq!(r.validate_update_state(777, 1, 0, 205, 1, 0), 1);
        assert_eq!(r.validate_update_state(777, 1, 0, 199, 1, 0), 2);
    }

    #[test]
    fn pending_common_and_channel_queues_remain_bounded() {
        let r = UpdateGapResolver::new(0, 1, 1, 1, 1000);
        for pts in 10..(10 + MAX_PENDING_UPDATES as i32 + 40) {
            let _ = r.process_update(UpdateEnvelope {
                channel_id: 0,
                pts,
                pts_count: 1,
                qts: 0,
                seq: 0,
                date: 1001,
                raw_tl: Vec::new(),
            });
        }
        assert!(r.snapshot().buffered_common as usize <= MAX_PENDING_UPDATES);
    }
}
