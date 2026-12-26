//! Batched dialog-filter membership rules used by `MessagesController`.
//!
//! The caller snapshots account-owned state into primitive records on the UI
//! thread. This module deliberately keeps no account or dialog state of its
//! own; a result is valid only for the snapshot supplied in that invocation.

#![allow(non_snake_case)]

#[cfg(target_os = "android")]
use jni::objects::{JByteBuffer, JClass};
#[cfg(target_os = "android")]
use jni::sys::{jboolean, jint, JNI_FALSE, JNI_TRUE};
#[cfg(target_os = "android")]
use jni::JNIEnv;

const HEADER_BYTES: usize = 8;
const DIALOG_BYTES: usize = 36;
const FILTER_HEADER_BYTES: usize = 12;

const FLAG_CONTACTS: i32 = 0x0000_0001;
const FLAG_NON_CONTACTS: i32 = 0x0000_0002;
const FLAG_GROUPS: i32 = 0x0000_0004;
const FLAG_CHANNELS: i32 = 0x0000_0008;
const FLAG_BOTS: i32 = 0x0000_0010;
const FLAG_EXCLUDE_MUTED: i32 = 0x0000_0020;
const FLAG_EXCLUDE_READ: i32 = 0x0000_0040;
const FLAG_EXCLUDE_ARCHIVED: i32 = 0x0000_0080;
const FLAG_ALL_CHATS: i32 =
    FLAG_CONTACTS | FLAG_NON_CONTACTS | FLAG_GROUPS | FLAG_CHANNELS | FLAG_BOTS;

const KIND_CONTACT: i32 = 1;
const KIND_NON_CONTACT: i32 = 2;
const KIND_BOT: i32 = 3;
const KIND_COMMUNITY: i32 = 4;
const KIND_CHANNEL: i32 = 5;
const KIND_GROUP: i32 = 6;

#[derive(Clone, Copy, Debug)]
struct DialogSnapshot {
    effective_id: i64,
    folder_id: i32,
    muted: bool,
    mentions: i32,
    unread: i32,
    unread_mark: bool,
    kind: i32,
    collapsed: bool,
}

#[derive(Debug)]
struct FilterSnapshot {
    flags: i32,
    never_show: Vec<i64>,
    always_show: Vec<i64>,
}

fn read_i32(src: &[u8], offset: usize) -> Option<i32> {
    let end = offset.checked_add(4)?;
    Some(i32::from_le_bytes(src.get(offset..end)?.try_into().ok()?))
}

fn read_i64(src: &[u8], offset: usize) -> Option<i64> {
    let end = offset.checked_add(8)?;
    Some(i64::from_le_bytes(src.get(offset..end)?.try_into().ok()?))
}

fn read_bool(src: &[u8], offset: usize) -> Option<bool> {
    match read_i32(src, offset)? {
        0 => Some(false),
        1 => Some(true),
        _ => None,
    }
}

fn parse_snapshots(
    input: &[u8],
    dialog_count: usize,
    filter_count: usize,
) -> Option<(Vec<DialogSnapshot>, Vec<FilterSnapshot>)> {
    let expected_dialog_count = usize::try_from(read_i32(input, 0)?).ok()?;
    let expected_filter_count = usize::try_from(read_i32(input, 4)?).ok()?;
    if expected_dialog_count != dialog_count || expected_filter_count != filter_count {
        return None;
    }
    let dialogs_bytes = dialog_count.checked_mul(DIALOG_BYTES)?;
    let filters_offset = HEADER_BYTES.checked_add(dialogs_bytes)?;
    if filters_offset > input.len()
        || filter_count > input.len().checked_sub(filters_offset)? / FILTER_HEADER_BYTES
    {
        return None;
    }

    let mut dialogs = Vec::new();
    dialogs.try_reserve_exact(dialog_count).ok()?;
    let mut offset = HEADER_BYTES;
    for _ in 0..dialog_count {
        dialogs.push(DialogSnapshot {
            effective_id: read_i64(input, offset)?,
            folder_id: read_i32(input, offset.checked_add(8)?)?,
            muted: read_bool(input, offset.checked_add(12)?)?,
            mentions: read_i32(input, offset.checked_add(16)?)?,
            unread: read_i32(input, offset.checked_add(20)?)?,
            unread_mark: read_bool(input, offset.checked_add(24)?)?,
            kind: read_i32(input, offset.checked_add(28)?)?,
            collapsed: read_bool(input, offset.checked_add(32)?)?,
        });
        offset = offset.checked_add(DIALOG_BYTES)?;
    }
    if offset != filters_offset {
        return None;
    }

    let mut filters = Vec::new();
    filters.try_reserve_exact(filter_count).ok()?;
    for _ in 0..filter_count {
        let flags = read_i32(input, offset)?;
        let never_count = usize::try_from(read_i32(input, offset.checked_add(4)?)?).ok()?;
        let always_count = usize::try_from(read_i32(input, offset.checked_add(8)?)?).ok()?;
        offset = offset.checked_add(FILTER_HEADER_BYTES)?;
        let never_bytes = never_count.checked_mul(8)?;
        let always_bytes = always_count.checked_mul(8)?;
        let end_never = offset.checked_add(never_bytes)?;
        let end_always = end_never.checked_add(always_bytes)?;
        if end_always > input.len() {
            return None;
        }
        let mut never_show = Vec::new();
        never_show.try_reserve_exact(never_count).ok()?;
        for index in 0..never_count {
            never_show.push(read_i64(input, offset.checked_add(index.checked_mul(8)?)?)?);
        }
        let mut always_show = Vec::new();
        always_show.try_reserve_exact(always_count).ok()?;
        for index in 0..always_count {
            always_show.push(read_i64(
                input,
                end_never.checked_add(index.checked_mul(8)?)?,
            )?);
        }
        // Membership is evaluated once per dialog for every filter. Keep the
        // snapshot compact, then sort larger exception lists so the hot loop
        // can use binary search instead of rescanning a Vec. Short lists stay
        // unsorted because their linear scan avoids sort and branch overhead.
        // Sorting preserves contains() semantics, including duplicate IDs.
        if never_show.len() > 8 {
            never_show.sort_unstable();
        }
        if always_show.len() > 8 {
            always_show.sort_unstable();
        }
        filters.push(FilterSnapshot {
            flags,
            never_show,
            always_show,
        });
        offset = end_always;
    }
    if offset != input.len() {
        return None;
    }
    Some((dialogs, filters))
}

#[inline]
fn contains_exception(ids: &[i64], effective_id: i64) -> bool {
    if ids.len() > 8 {
        ids.binary_search(&effective_id).is_ok()
    } else {
        ids.contains(&effective_id)
    }
}

#[inline]
fn includes_dialog(dialog: &DialogSnapshot, filter: &FilterSnapshot) -> bool {
    if contains_exception(&filter.never_show, dialog.effective_id) {
        return false;
    }
    if contains_exception(&filter.always_show, dialog.effective_id) {
        return true;
    }
    if dialog.folder_id != 0 && filter.flags & FLAG_EXCLUDE_ARCHIVED != 0 {
        return false;
    }
    if (filter.flags & FLAG_EXCLUDE_MUTED != 0 && dialog.muted && dialog.mentions == 0)
        || (filter.flags & FLAG_EXCLUDE_READ != 0
            && dialog.unread == 0
            && !dialog.unread_mark
            && dialog.mentions == 0)
    {
        return false;
    }
    match dialog.kind {
        KIND_CONTACT => filter.flags & FLAG_CONTACTS != 0,
        KIND_NON_CONTACT => filter.flags & FLAG_NON_CONTACTS != 0,
        KIND_BOT => filter.flags & FLAG_BOTS != 0,
        KIND_COMMUNITY => (filter.flags & FLAG_ALL_CHATS) == FLAG_ALL_CHATS,
        KIND_CHANNEL => !dialog.collapsed && filter.flags & FLAG_CHANNELS != 0,
        KIND_GROUP => !dialog.collapsed && filter.flags & FLAG_GROUPS != 0,
        _ => false,
    }
}

/// Reads a little-endian snapshot and writes filter-major inclusion bytes.
/// Returns false without changing `output` when the snapshot is malformed.
fn evaluate_snapshot(
    input: &[u8],
    output: &mut [u8],
    dialog_count: usize,
    filter_count: usize,
) -> bool {
    let Some(output_len) = dialog_count.checked_mul(filter_count) else {
        return false;
    };
    if output.len() < output_len {
        return false;
    }
    let Some((dialogs, filters)) = parse_snapshots(input, dialog_count, filter_count) else {
        return false;
    };
    for (filter_index, filter) in filters.iter().enumerate() {
        let Some(row_start) = filter_index.checked_mul(dialog_count) else {
            return false;
        };
        for (dialog_index, dialog) in dialogs.iter().enumerate() {
            output[row_start + dialog_index] = u8::from(includes_dialog(dialog, filter));
        }
    }
    true
}

/// Java contract: 8-byte header (dialog/filter counts), 36-byte dialog records,
/// then each filter's 12-byte header followed by neverShow and alwaysShow i64s.
/// Output is one byte per (filter, dialog), filter-major. Inputs are snapshots;
/// no Rust-side cache survives this call.
#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustDialogRules_nativeEvaluate(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    input: JByteBuffer<'_>,
    output: JByteBuffer<'_>,
    dialog_count: jint,
    filter_count: jint,
) -> jboolean {
    let (Ok(dialog_count), Ok(filter_count)) =
        (usize::try_from(dialog_count), usize::try_from(filter_count))
    else {
        return JNI_FALSE;
    };
    let Some((input_ptr, input_capacity)) =
        crate::jni_buffers::readable_direct_buffer(&env, &input, 1)
    else {
        return JNI_FALSE;
    };
    let Some((output_ptr, output_capacity)) =
        crate::jni_buffers::writable_direct_buffer(&mut env, &output, 1)
    else {
        return JNI_FALSE;
    };
    if !crate::jni_buffers::disjoint_regions(
        (input_ptr, input_capacity),
        (output_ptr, output_capacity),
    ) {
        return JNI_FALSE;
    }
    let input_slice = unsafe { std::slice::from_raw_parts(input_ptr, input_capacity) };
    let output_slice = unsafe { std::slice::from_raw_parts_mut(output_ptr, output_capacity) };
    if evaluate_snapshot(input_slice, output_slice, dialog_count, filter_count) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const KIND_MISSING: i32 = 0;

    fn write_i32(dst: &mut Vec<u8>, value: i32) {
        dst.extend_from_slice(&value.to_le_bytes());
    }

    fn write_i64(dst: &mut Vec<u8>, value: i64) {
        dst.extend_from_slice(&value.to_le_bytes());
    }

    fn pack(dialogs: &[DialogSnapshot], filters: &[(i32, Vec<i64>, Vec<i64>)]) -> Vec<u8> {
        let mut input = Vec::new();
        write_i32(&mut input, dialogs.len() as i32);
        write_i32(&mut input, filters.len() as i32);
        for dialog in dialogs {
            write_i64(&mut input, dialog.effective_id);
            write_i32(&mut input, dialog.folder_id);
            write_i32(&mut input, i32::from(dialog.muted));
            write_i32(&mut input, dialog.mentions);
            write_i32(&mut input, dialog.unread);
            write_i32(&mut input, i32::from(dialog.unread_mark));
            write_i32(&mut input, dialog.kind);
            write_i32(&mut input, i32::from(dialog.collapsed));
        }
        for (flags, never, always) in filters {
            write_i32(&mut input, *flags);
            write_i32(&mut input, never.len() as i32);
            write_i32(&mut input, always.len() as i32);
            for id in never {
                write_i64(&mut input, *id);
            }
            for id in always {
                write_i64(&mut input, *id);
            }
        }
        input
    }

    // Independent translation of DialogFilter.includesDialog's Java precedence.
    fn java_reference(dialog: &DialogSnapshot, flags: i32, never: &[i64], always: &[i64]) -> bool {
        if never.contains(&dialog.effective_id) {
            return false;
        }
        if always.contains(&dialog.effective_id) {
            return true;
        }
        if dialog.folder_id != 0 && flags & 0x80 != 0 {
            return false;
        }
        if (flags & 0x20 != 0 && dialog.muted && dialog.mentions == 0)
            || (flags & 0x40 != 0
                && dialog.unread == 0
                && !dialog.unread_mark
                && dialog.mentions == 0)
        {
            return false;
        }
        match dialog.kind {
            1 => flags & 0x01 != 0,
            2 => flags & 0x02 != 0,
            3 => flags & 0x10 != 0,
            4 => (flags & 0x1f) == 0x1f,
            5 => !dialog.collapsed && flags & 0x08 != 0,
            6 => !dialog.collapsed && flags & 0x04 != 0,
            _ => false,
        }
    }

    #[test]
    fn flags_overrides_and_combinations_match_reference() {
        let dialogs = [
            DialogSnapshot {
                effective_id: 1,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 1,
                unread_mark: false,
                kind: KIND_CONTACT,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 2,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_NON_CONTACT,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 3,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_BOT,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 4,
                folder_id: 0,
                muted: true,
                mentions: 1,
                unread: 0,
                unread_mark: false,
                kind: KIND_CHANNEL,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 5,
                folder_id: 1,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: true,
                kind: KIND_GROUP,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 6,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_GROUP,
                collapsed: true,
            },
            DialogSnapshot {
                effective_id: 7,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_COMMUNITY,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 8,
                folder_id: 1,
                muted: true,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_CONTACT,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 9,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_MISSING,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 10,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_MISSING,
                collapsed: false,
            },
        ];
        let filters: Vec<_> = (0..=0x7ff)
            .map(|flags| (flags, vec![8, 5], vec![8, 9]))
            .collect();
        let input = pack(&dialogs, &filters);
        let mut output = vec![0; dialogs.len() * filters.len()];
        assert!(evaluate_snapshot(
            &input,
            &mut output,
            dialogs.len(),
            filters.len()
        ));
        for (filter_index, (flags, never, always)) in filters.iter().enumerate() {
            for (dialog_index, dialog) in dialogs.iter().enumerate() {
                assert_eq!(
                    output[filter_index * dialogs.len() + dialog_index] != 0,
                    java_reference(dialog, *flags, never, always),
                    "flags={flags:#x}, dialog={dialog_index}"
                );
            }
        }
        assert_eq!(output[7], 0, "neverShow precedes alwaysShow");
        assert_eq!(
            output[8], 1,
            "alwaysShow includes a missing peer before category tests"
        );
        assert_eq!(output[9], 0, "missing peers are otherwise excluded");
        let category_filter = FilterSnapshot {
            flags: FLAG_ALL_CHATS,
            never_show: vec![],
            always_show: vec![],
        };
        assert!(
            includes_dialog(&dialogs[6], &category_filter),
            "community exact category mask"
        );

        // Shared data row for the host Java-vs-Rust differential runner.
        let shared_flags: Vec<_> = (0..=0x7ff).collect();
        let shared_dialogs = [
            &dialogs[0],
            &dialogs[3],
            &dialogs[4],
            &dialogs[5],
            &dialogs[6],
            &dialogs[7],
            &dialogs[8],
        ];
        let shared_filters: Vec<_> = shared_flags
            .into_iter()
            .map(|flags| (flags, vec![8, 5], vec![8, 9]))
            .collect();
        let shared_input = pack(
            &shared_dialogs
                .iter()
                .map(|dialog| **dialog)
                .collect::<Vec<_>>(),
            &shared_filters,
        );
        let mut shared_output = vec![0; 7 * shared_filters.len()];
        assert!(evaluate_snapshot(
            &shared_input,
            &mut shared_output,
            7,
            shared_filters.len()
        ));
        println!(
            "STAGE3_MASK={}",
            shared_output
                .iter()
                .map(|b| if *b == 0 { '0' } else { '1' })
                .collect::<String>()
        );
    }

    #[test]
    fn malformed_snapshot_does_not_modify_output() {
        let mut output = [0x5a; 4];
        assert!(!evaluate_snapshot(&[0, 0], &mut output, 1, 1));
        assert_eq!(output, [0x5a; 4]);
        assert!(!evaluate_snapshot(&[0; 8], &mut output, usize::MAX, 2));
        assert_eq!(output, [0x5a; 4]);
        assert!(!evaluate_snapshot(&[0; 8], &mut output, 0, usize::MAX));
        assert_eq!(output, [0x5a; 4]);
        let mut huge_filter_header = Vec::new();
        huge_filter_header.extend_from_slice(&0_i32.to_le_bytes());
        huge_filter_header.extend_from_slice(&1_000_000_i32.to_le_bytes());
        assert!(parse_snapshots(&huge_filter_header, 0, 1_000_000).is_none());
    }

    #[test]
    fn output_indices_preserve_input_order_for_ties() {
        let dialogs = [
            DialogSnapshot {
                effective_id: 42,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_CONTACT,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 43,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_CONTACT,
                collapsed: false,
            },
            DialogSnapshot {
                effective_id: 42,
                folder_id: 0,
                muted: false,
                mentions: 0,
                unread: 0,
                unread_mark: false,
                kind: KIND_CONTACT,
                collapsed: false,
            },
        ];
        let input = pack(&dialogs, &[(FLAG_CONTACTS, vec![], vec![])]);
        let mut output = [0; 3];
        assert!(evaluate_snapshot(&input, &mut output, 3, 1));
        let stable_ids: Vec<_> = dialogs
            .iter()
            .zip(output)
            .filter_map(|(d, included)| (included != 0).then_some(d.effective_id))
            .collect();
        assert_eq!(stable_ids, [42, 43, 42]);
    }

    #[test]
    fn exception_membership_sorts_once_and_keeps_unsorted_input_semantics() {
        let input = pack(
            &[],
            &[(
                FLAG_CONTACTS,
                vec![30, 10, 20, 10, 60, 50, 70, 80, 90],
                vec![40, 5, 40, 25, 15, 35, 45, 55, 65],
            )],
        );
        let (_, filters) = parse_snapshots(&input, 0, 1).expect("valid snapshot");
        assert_eq!(filters[0].never_show, [10, 10, 20, 30, 50, 60, 70, 80, 90]);
        assert_eq!(filters[0].always_show, [5, 15, 25, 35, 40, 40, 45, 55, 65]);
        let contact = DialogSnapshot {
            effective_id: 25,
            folder_id: 0,
            muted: false,
            mentions: 0,
            unread: 0,
            unread_mark: false,
            kind: KIND_CONTACT,
            collapsed: false,
        };
        assert!(includes_dialog(&contact, &filters[0]));
        let excluded = DialogSnapshot { effective_id: 20, ..contact };
        assert!(!includes_dialog(&excluded, &filters[0]));
    }
}
