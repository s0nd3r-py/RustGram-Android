//! High-speed native engine for `MessagesController` hot paths:
//! - Zero-allocation direct-ByteBuffer `sortDialogs` / `sortDialogsList` comparator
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
    #[inline]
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

    let mut entries = Vec::with_capacity(count);
    for chunk in buf[..needed].chunks_exact(ENTRY_BYTES) {
        entries.push(DialogSortEntry::from_le_bytes(chunk));
    }

    entries.sort_unstable_by(|a, b| {
        if a.is_folder != b.is_folder {
            return b.is_folder.cmp(&a.is_folder);
        }
        if mode == 1 {
            let ap = a.pinned_num;
            let bp = b.pinned_num;
            match (ap == i32::MIN, bp == i32::MIN) {
                (true, false) => return Ordering::Greater,
                (false, true) => return Ordering::Less,
                (false, false) => {
                    let c = ap.cmp(&bp);
                    if c != Ordering::Equal {
                        return c;
                    }
                }
                (true, true) => {}
            }
        } else {
            if a.is_pinned != b.is_pinned {
                return b.is_pinned.cmp(&a.is_pinned);
            }
            if a.is_pinned != 0 {
                let c = b.pinned_num.cmp(&a.pinned_num);
                if c != Ordering::Equal {
                    return c;
                }
            }
        }

        if a.sort_by_unread != 0 && a.is_unread != b.is_unread {
            return b.is_unread.cmp(&a.is_unread);
        }

        let date_cmp = b.sort_date.cmp(&a.sort_date);
        if date_cmp != Ordering::Equal {
            return date_cmp;
        }
        a.orig_index.cmp(&b.orig_index)
    });

    for (i, entry) in entries.iter().enumerate() {
        let off = i * 4;
        buf[off..off + 4].copy_from_slice(&entry.orig_index.to_le_bytes());
    }
    true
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
        let mut stored = Vec::new();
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
            ('а', "a"), ('б', "b"), ('в', "v"), ('г', "g"), ('д', "d"),
            ('е', "e"), ('ё', "yo"), ('ж', "zh"), ('з', "z"), ('и', "i"),
            ('й', "y"), ('к', "k"), ('л', "l"), ('м', "m"), ('н', "n"),
            ('о', "o"), ('п', "p"), ('р', "r"), ('с', "s"), ('т', "t"),
            ('у', "u"), ('ф', "f"), ('х', "kh"), ('ц', "ts"), ('ч', "ch"),
            ('ш', "sh"), ('щ', "shch"), ('ъ', ""), ('ы', "y"), ('ь', ""),
            ('э', "e"), ('ю', "yu"), ('я', "ya"), ('і', "i"), ('ї', "yi"),
            ('є', "ye"), ('ґ', "g"),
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
}
