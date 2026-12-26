//! High-speed native engine for `MessagesController` hot paths:
//! - Reusable-scratch direct-ByteBuffer `sortDialogs` / `sortDialogsList` comparator
//! - Per-account username lookup & Cyrillic<->Latin transliteration index

use std::cmp::Ordering;
use std::collections::HashMap;
use std::sync::OnceLock;

use dashmap::DashMap;

const ENTRY_BYTES: usize = 24;

#[derive(Clone, Copy, Debug)]
struct DialogSortEntry {
    orig_index: i32,
    is_folder: u8,
    is_pinned: u8,
    is_unread: u8,
    sort_by_unread: u8,
    pinned_num: i32,
    sort_date: i64,
}

impl DialogSortEntry {
    #[inline(always)]
    fn from_le_bytes(src: &[u8]) -> Self {
        Self {
            orig_index: i32::from_le_bytes([src[0], src[1], src[2], src[3]]),
            is_folder: src[4],
            is_pinned: src[5],
            is_unread: src[6],
            sort_by_unread: src[7],
            pinned_num: i32::from_le_bytes([src[8], src[9], src[10], src[11]]),
            sort_date: i64::from_le_bytes([
                src[16], src[17], src[18], src[19], src[20], src[21], src[22], src[23],
            ]),
        }
    }
}

/// Sorts `count` packed 24-byte `DialogSortEntry` records inside `buf` and writes sorted `orig_index: i32`
/// values into the leading `count * 4` bytes of `buf`.
///
/// `mode == 0`: mirrors `MessagesController.dialogComparator` (`pinnedNum` descending).
/// `mode == 1`: mirrors `MessagesController.dialogDateComparator` (`pinnedDialogs` ascending, `i32::MIN` unpinned).
pub fn sort_dialogs_in_buffer(buf: &mut [u8], count: usize, mode: i32) -> bool {
    if count == 0 {
        return true;
    }
    let needed = match count.checked_mul(ENTRY_BYTES) {
        Some(n) => n,
        None => return false,
    };
    if buf.len() < needed {
        return false;
    }

    // Most updates change just a few dialogs. Avoid sorting and scratch allocation
    // altogether if the packed keys already match Telegram's stable order.
    let mut previous = DialogSortEntry::from_le_bytes(&buf[..ENTRY_BYTES]);
    let mut sorted = true;
    for chunk in buf[ENTRY_BYTES..needed].chunks_exact(ENTRY_BYTES) {
        let current = DialogSortEntry::from_le_bytes(chunk);
        if compare_dialogs(&previous, &current, mode) == Ordering::Greater {
            sorted = false;
            break;
        }
        previous = current;
    }
    if sorted {
        // The output prefix is always behind the unread input records.
        for i in 0..count {
            let original = DialogSortEntry::from_le_bytes(&buf[i * ENTRY_BYTES..]);
            buf[i * 4..i * 4 + 4].copy_from_slice(&original.orig_index.to_le_bytes());
        }
        return true;
    }

    DIALOG_SORT_SCRATCH.with(|scratch| {
        let mut entries = scratch.borrow_mut();
        entries.clear();
        entries.extend(
            buf[..needed]
                .chunks_exact(ENTRY_BYTES)
                .map(DialogSortEntry::from_le_bytes),
        );
        entries.sort_unstable_by(|a, b| compare_dialogs(a, b, mode));
        for (i, entry) in entries.iter().enumerate() {
            let off = i * 4;
            buf[off..off + 4].copy_from_slice(&entry.orig_index.to_le_bytes());
        }
    });
    true
}

thread_local! {
    static DIALOG_SORT_SCRATCH: std::cell::RefCell<Vec<DialogSortEntry>> = const {
        std::cell::RefCell::new(Vec::new())
    };
}

#[inline(always)]
fn compare_dialogs(a: &DialogSortEntry, b: &DialogSortEntry, mode: i32) -> Ordering {
    if a.is_folder != b.is_folder {
        return b.is_folder.cmp(&a.is_folder);
    }
    if mode == 1 {
        match (a.pinned_num == i32::MIN, b.pinned_num == i32::MIN) {
            (true, false) => return Ordering::Greater,
            (false, true) => return Ordering::Less,
            // Java returns immediately for pinned dialogs, including equal pin
            // numbers. Preserve their input order rather than sorting by date.
            (false, false) => {
                return a
                    .pinned_num
                    .cmp(&b.pinned_num)
                    .then_with(|| a.orig_index.cmp(&b.orig_index))
            }
            (true, true) => {}
        }
    } else {
        if a.is_pinned != b.is_pinned {
            return b.is_pinned.cmp(&a.is_pinned);
        }
        if a.is_pinned != 0 {
            return b
                .pinned_num
                .cmp(&a.pinned_num)
                .then_with(|| a.orig_index.cmp(&b.orig_index));
        }
    }
    if a.sort_by_unread != 0 && a.is_unread != b.is_unread {
        return b.is_unread.cmp(&a.is_unread);
    }
    b.sort_date
        .cmp(&a.sort_date)
        .then_with(|| a.orig_index.cmp(&b.orig_index))
}

/// Fast per-account username/search index eliminating Java hash-map churn on peer resolution.
#[derive(Default)]
pub struct ControllerState {
    usernames: DashMap<String, i64>,
    user_usernames: DashMap<i64, Vec<String>>,
}

impl ControllerState {
    pub fn index_peer_usernames(&self, peer_id: i64, usernames_csv: &str) {
        let key_id = peer_id;
        if let Some((_, old)) = self.user_usernames.remove(&key_id) {
            for u in old {
                self.usernames.remove(&u);
            }
        }
        let cap = if usernames_csv.is_empty() { 0 } else { usernames_csv.bytes().filter(|&b| b == b',').count() + 1 };
        let mut stored = Vec::with_capacity(cap);
        for raw in usernames_csv.split(',') {
            let norm = raw.trim().to_ascii_lowercase();
            if !norm.is_empty() {
                self.usernames.insert(norm.clone(), peer_id);
                stored.push(norm);
            }
        }
        if !stored.is_empty() {
            self.user_usernames.insert(key_id, stored);
        }
    }

    pub fn resolve_username(&self, username: &str) -> Option<i64> {
        let norm = username.trim().trim_start_matches('@').to_ascii_lowercase();
        if norm.is_empty() {
            return None;
        }
        self.usernames.get(&norm).map(|v| *v.value())
    }
}

static CONTROLLERS: OnceLock<DashMap<i32, std::sync::Arc<ControllerState>>> = OnceLock::new();

pub fn controller_state(account: i32) -> std::sync::Arc<ControllerState> {
    CONTROLLERS
        .get_or_init(DashMap::new)
        .entry(account)
        .or_insert_with(|| std::sync::Arc::new(ControllerState::default()))
        .clone()
}

/// Transliterates Cyrillic <-> Latin query text matching Telegram `LocaleController.getTranslitString`.
pub fn transliterate_query(text: &str) -> String {
    static MAP: OnceLock<HashMap<char, &'static str>> = OnceLock::new();
    let table = MAP.get_or_init(|| {
        let pairs = [
            ('а', "a"),
            ('б', "b"),
            ('в', "v"),
            ('г', "g"),
            ('д', "d"),
            ('е', "e"),
            ('ё', "yo"),
            ('ж', "zh"),
            ('з', "z"),
            ('и', "i"),
            ('й', "y"),
            ('к', "k"),
            ('л', "l"),
            ('м', "m"),
            ('н', "n"),
            ('о', "o"),
            ('п', "p"),
            ('р', "r"),
            ('с', "s"),
            ('т', "t"),
            ('у', "u"),
            ('ф', "f"),
            ('х', "kh"),
            ('ц', "ts"),
            ('ч', "ch"),
            ('ш', "sh"),
            ('щ', "shch"),
            ('ъ', ""),
            ('ы', "y"),
            ('ь', ""),
            ('э', "e"),
            ('ю', "yu"),
            ('я', "ya"),
            ('і', "i"),
            ('ї', "yi"),
            ('є', "ye"),
            ('ґ', "g"),
        ];
        pairs.into_iter().collect()
    });
    let lower = text.to_lowercase();
    let mut out = String::with_capacity(lower.len() * 2);
    for ch in lower.chars() {
        if let Some(rep) = table.get(&ch) {
            out.push_str(rep);
        } else {
            out.push(ch);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pack_entry(
        dst: &mut [u8],
        idx: usize,
        orig_index: i32,
        is_folder: u8,
        is_pinned: u8,
        is_unread: u8,
        sort_by_unread: u8,
        pinned_num: i32,
        sort_date: i64,
    ) {
        let base = idx * ENTRY_BYTES;
        dst[base..base + 4].copy_from_slice(&orig_index.to_le_bytes());
        dst[base + 4] = is_folder;
        dst[base + 5] = is_pinned;
        dst[base + 6] = is_unread;
        dst[base + 7] = sort_by_unread;
        dst[base + 8..base + 12].copy_from_slice(&pinned_num.to_le_bytes());
        dst[base + 12..base + 16].copy_from_slice(&0i32.to_le_bytes());
        dst[base + 16..base + 24].copy_from_slice(&sort_date.to_le_bytes());
    }

    #[test]
    fn sort_dialogs_buffer_matches_java_comparators() {
        let mut buf = vec![0u8; 4 * ENTRY_BYTES];
        // 0: normal old read
        pack_entry(&mut buf, 0, 0, 0, 0, 0, 1, 0, 100);
        // 1: normal unread newer
        pack_entry(&mut buf, 1, 1, 0, 0, 1, 1, 0, 50);
        // 2: pinned (pinnedNum=10)
        pack_entry(&mut buf, 2, 2, 0, 1, 0, 1, 10, 10);
        // 3: dialog folder (must always be first)
        pack_entry(&mut buf, 3, 3, 1, 0, 0, 1, 0, 1);

        assert!(sort_dialogs_in_buffer(&mut buf, 4, 0));
        let order: Vec<i32> = (0..4)
            .map(|i| i32::from_le_bytes(buf[i * 4..i * 4 + 4].try_into().unwrap()))
            .collect();
        // Expect: [folder=3, pinned=2, unread=1, read=0]
        assert_eq!(order, vec![3, 2, 1, 0]);
    }

    #[test]
    fn username_index_and_translit_work() {
        let state = controller_state(91);
        state.index_peer_usernames(12345, "AlphaUser,AltName");
        assert_eq!(state.resolve_username("@alphauser"), Some(12345));
        assert_eq!(state.resolve_username("altname"), Some(12345));
        state.index_peer_usernames(12345, "NewHandle");
        assert_eq!(state.resolve_username("alphauser"), None);
        assert_eq!(state.resolve_username("newhandle"), Some(12345));
        assert_eq!(transliterate_query("Привет Мир"), "privet mir");
    }
    fn pack_entries(entries: &[DialogSortEntry]) -> Vec<u8> {
        let mut buf = vec![0; entries.len() * ENTRY_BYTES];
        for (i, e) in entries.iter().enumerate() {
            pack_entry(
                &mut buf,
                i,
                e.orig_index,
                e.is_folder,
                e.is_pinned,
                e.is_unread,
                e.sort_by_unread,
                e.pinned_num,
                e.sort_date,
            );
        }
        buf
    }

    fn read_order(buf: &[u8], count: usize) -> Vec<i32> {
        buf[..count * 4]
            .chunks_exact(4)
            .map(|bytes| i32::from_le_bytes(bytes.try_into().unwrap()))
            .collect()
    }

    // Intentionally follows Java's early returns: equal pinned numbers remain
    // stable even when drafts, unread state, or message dates differ.
    fn java_reference(a: &DialogSortEntry, b: &DialogSortEntry, mode: i32) -> Ordering {
        if a.is_folder != b.is_folder {
            return b.is_folder.cmp(&a.is_folder);
        }
        if mode == 1 {
            if a.pinned_num == i32::MIN && b.pinned_num != i32::MIN {
                return Ordering::Greater;
            }
            if a.pinned_num != i32::MIN && b.pinned_num == i32::MIN {
                return Ordering::Less;
            }
            if a.pinned_num != i32::MIN {
                return a.pinned_num.cmp(&b.pinned_num);
            }
        } else {
            if a.is_pinned != b.is_pinned {
                return b.is_pinned.cmp(&a.is_pinned);
            }
            if a.is_pinned != 0 {
                return b.pinned_num.cmp(&a.pinned_num);
            }
        }
        if a.sort_by_unread != 0 && a.is_unread != b.is_unread {
            return b.is_unread.cmp(&a.is_unread);
        }
        b.sort_date.cmp(&a.sort_date)
    }

    #[test]
    fn native_sort_matches_stable_java_order_for_pins_folders_and_unread() {
        use rand::{Rng, SeedableRng};
        let mut rng = rand::rngs::StdRng::seed_from_u64(0x52555354);
        for mode in [0, 1] {
            for unread in [0, 1] {
                for count in [1, 2, 16, 257, 4096] {
                    let mut entries = Vec::with_capacity(count);
                    for i in 0..count {
                        entries.push(DialogSortEntry {
                            orig_index: i as i32,
                            is_folder: rng.gen_range(0..2),
                            is_pinned: rng.gen_range(0..2),
                            is_unread: rng.gen_range(0..2),
                            sort_by_unread: unread,
                            pinned_num: if mode == 1 && rng.gen_bool(0.5) {
                                i32::MIN
                            } else {
                                rng.gen_range(0..4)
                            },
                            sort_date: rng.gen_range(0..5),
                        });
                    }
                    let mut expected = entries.clone();
                    expected.sort_by(|a, b| java_reference(a, b, mode));
                    let mut packed = pack_entries(&entries);
                    assert!(sort_dialogs_in_buffer(&mut packed, count, mode));
                    assert_eq!(
                        read_order(&packed, count),
                        expected.iter().map(|e| e.orig_index).collect::<Vec<_>>()
                    );
                    // Repeat in the already-sorted order to cover the linear path.
                    for (i, entry) in expected.iter_mut().enumerate() {
                        entry.orig_index = i as i32;
                    }
                    let mut packed = pack_entries(&expected);
                    assert!(sort_dialogs_in_buffer(&mut packed, count, mode));
                    assert_eq!(
                        read_order(&packed, count),
                        (0..count as i32).collect::<Vec<_>>()
                    );
                }
            }
        }
    }

    #[test]
    fn truncated_sort_buffer_is_rejected_without_overwriting_input() {
        let mut buf = vec![0x5a; ENTRY_BYTES * 2 - 1];
        let original = buf.clone();
        assert!(!sort_dialogs_in_buffer(&mut buf, 2, 0));
        assert_eq!(buf, original);
        assert!(!sort_dialogs_in_buffer(&mut buf, usize::MAX, 0));
    }
}
