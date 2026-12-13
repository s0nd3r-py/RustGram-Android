//! Stage 1 batch planner for FileLoadOperation's missing-byte ranges.
//!
//! This module handles only caller-owned range snapshots. In particular,
//! `*_64.pt` remains Java-owned and continues to encode *missing* ranges; the
//! distinct Rust `.rmeta` completed-chunk journal is not read or written here.

const MAX_RANGE_COUNT: usize = 32_768;
const REMOVE_PART: i32 = 0;
const ADD_PART: i32 = 1;
const AVAILABLE_LENGTH: i32 = 2;
const VALIDATE_RANGES: i32 = 3;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Range {
    start: i64,
    end: i64,
}

fn decode_ranges(encoded: &[i64], total_bytes: i64) -> Option<Vec<Range>> {
    if total_bytes < 0 || !encoded.len().is_multiple_of(2) || encoded.len() / 2 > MAX_RANGE_COUNT {
        return None;
    }
    let mut ranges = Vec::with_capacity(encoded.len() / 2);
    for pair in encoded.chunks_exact(2) {
        let range = Range {
            start: pair[0],
            end: pair[1],
        };
        if range.start < 0 || range.end < range.start || range.end > total_bytes {
            return None;
        }
        ranges.push(range);
    }
    Some(ranges)
}

/// Computes one whole operation over one immutable range snapshot. `None`
/// means that the request is unsafe or unsupported and Java must run its
/// original implementation without having applied any partial result.
fn compute(
    encoded: &[i64],
    operation: i32,
    start: i64,
    end: i64,
    total_bytes: i64,
    downloaded_bytes: i64,
) -> Option<Vec<i64>> {
    let mut ranges = decode_ranges(encoded, total_bytes)?;
    if downloaded_bytes < 0 {
        return None;
    }

    match operation {
        REMOVE_PART => {
            if start < 0 || end < start || end > total_bytes {
                return None;
            }
            let mut modified = false;
            for range in &mut ranges {
                if start == range.end {
                    range.end = end;
                    modified = true;
                    break;
                } else if end == range.start {
                    range.start = start;
                    modified = true;
                    break;
                }
            }

            // FileLoadOperation uses a stable start sort and merges only
            // adjacent intervals, not overlaps. Preserve that observable
            // ordering/behavior until its Java differential baseline changes.
            ranges.sort_by_key(|range| range.start);
            let mut index = 0;
            while index + 1 < ranges.len() {
                if ranges[index].end == ranges[index + 1].start {
                    ranges[index].end = ranges[index + 1].end;
                    ranges.remove(index + 1);
                } else {
                    index += 1;
                }
            }
            if !modified {
                ranges.push(Range { start, end });
            }
            Some(encode_update(modified, &ranges))
        }
        ADD_PART => {
            if start < 0 || end < start || end > total_bytes {
                return None;
            }
            let mut modified = false;
            for index in 0..ranges.len() {
                let range = ranges[index];
                if start <= range.start {
                    if end >= range.end {
                        ranges.remove(index);
                        modified = true;
                        break;
                    } else if end > range.start {
                        ranges[index].start = end;
                        modified = true;
                        break;
                    }
                } else if end < range.end {
                    // Keep the exact Java insertion point (index zero) so that
                    // the fallback and native path remain differential peers.
                    ranges.insert(
                        0,
                        Range {
                            start: range.start,
                            end: start,
                        },
                    );
                    ranges[index + 1].start = end;
                    modified = true;
                    break;
                } else if start < range.end {
                    ranges[index].end = start;
                    modified = true;
                    break;
                }
            }
            Some(encode_update(modified, &ranges))
        }
        AVAILABLE_LENGTH => {
            if start < 0 || end < 0 {
                return None;
            }
            let available = if ranges.is_empty() {
                if downloaded_bytes == 0 {
                    0
                } else {
                    end.min(downloaded_bytes.saturating_sub(start).max(0))
                }
            } else {
                let mut minimum_start = None;
                let mut covered = false;
                for range in &ranges {
                    if start <= range.start {
                        minimum_start = Some(
                            minimum_start
                                .map_or(range.start, |current: i64| current.min(range.start)),
                        );
                    }
                    if range.start <= start && range.end > start {
                        covered = true;
                        break;
                    }
                }
                if covered {
                    0
                } else if let Some(next_start) = minimum_start {
                    end.min(next_start - start)
                } else {
                    end.min(total_bytes.saturating_sub(start).max(0))
                }
            };
            Some(vec![1, available, 0])
        }
        VALIDATE_RANGES => {
            if start != 0 || end != 0 || downloaded_bytes < 0 {
                return None;
            }
            let mut previous_end = 0i64;
            let mut valid = true;
            for range in &ranges {
                if range.start >= range.end {
                    valid = false;
                    break;
                }
                if range.start < previous_end {
                    valid = false;
                    break;
                }
                if range.start > previous_end && range.start > downloaded_bytes {
                    valid = false;
                    break;
                }
                previous_end = range.end;
            }
            if previous_end < total_bytes && downloaded_bytes < total_bytes {
                valid = false;
            }
            Some(vec![1, i64::from(valid), 0])
        }
        _ => None,
    }
}

fn encode_update(modified: bool, ranges: &[Range]) -> Vec<i64> {
    let mut result = Vec::with_capacity(3 + ranges.len() * 2);
    result.push(1);
    result.push(i64::from(modified));
    result.push(ranges.len() as i64);
    for range in ranges {
        result.push(range.start);
        result.push(range.end);
    }
    result
}

#[cfg(not(test))]
#[allow(non_snake_case)]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_FileRangesStage1_nativeComputeMissingRanges(
    env: jni::JNIEnv<'_>,
    _class: jni::objects::JClass<'_>,
    input: jni::objects::JLongArray<'_>,
    operation: jni::sys::jint,
    start: jni::sys::jlong,
    end: jni::sys::jlong,
    total_bytes: jni::sys::jlong,
    downloaded_bytes: jni::sys::jlong,
) -> jni::sys::jlongArray {
    use jni::objects::JLongArray;

    if input.is_null() {
        return std::ptr::null_mut();
    }
    let Ok(length) = env.get_array_length(&input) else {
        return std::ptr::null_mut();
    };
    if length < 0 || length as usize > MAX_RANGE_COUNT * 2 {
        return std::ptr::null_mut();
    }
    let mut encoded = vec![0i64; length as usize];
    if env.get_long_array_region(&input, 0, &mut encoded).is_err() {
        return std::ptr::null_mut();
    }
    let Ok(Some(result)) = std::panic::catch_unwind(|| {
        compute(
            &encoded,
            operation,
            start,
            end,
            total_bytes,
            downloaded_bytes,
        )
    }) else {
        return std::ptr::null_mut();
    };
    let Ok(output) = env.new_long_array(result.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_long_array_region(&output, 0, &result).is_err() {
        return std::ptr::null_mut();
    }
    let output: JLongArray<'_> = output;
    output.into_raw()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn flattened(ranges: &[Range]) -> Vec<i64> {
        ranges
            .iter()
            .flat_map(|range| [range.start, range.end])
            .collect()
    }

    // Direct executable reference for the Java 179 behavior. The bounded
    // deterministic generator below exercises whole sets, never JNI-per-range.
    fn reference_update(
        mut ranges: Vec<Range>,
        operation: i32,
        start: i64,
        end: i64,
    ) -> (bool, Vec<Range>) {
        let mut modified = false;
        match operation {
            REMOVE_PART => {
                for range in &mut ranges {
                    if start == range.end {
                        range.end = end;
                        modified = true;
                        break;
                    } else if end == range.start {
                        range.start = start;
                        modified = true;
                        break;
                    }
                }
                ranges.sort_by_key(|range| range.start);
                let mut index = 0;
                while index + 1 < ranges.len() {
                    if ranges[index].end == ranges[index + 1].start {
                        ranges[index].end = ranges[index + 1].end;
                        ranges.remove(index + 1);
                    } else {
                        index += 1;
                    }
                }
                if !modified {
                    ranges.push(Range { start, end });
                }
            }
            ADD_PART => {
                for index in 0..ranges.len() {
                    let range = ranges[index];
                    if start <= range.start {
                        if end >= range.end {
                            ranges.remove(index);
                            modified = true;
                            break;
                        } else if end > range.start {
                            ranges[index].start = end;
                            modified = true;
                            break;
                        }
                    } else if end < range.end {
                        ranges.insert(
                            0,
                            Range {
                                start: range.start,
                                end: start,
                            },
                        );
                        ranges[index + 1].start = end;
                        modified = true;
                        break;
                    } else if start < range.end {
                        ranges[index].end = start;
                        modified = true;
                        break;
                    }
                }
            }
            _ => unreachable!(),
        }
        (modified, ranges)
    }

    #[test]
    fn updates_match_java_reference_for_generated_range_sets() {
        let mut seed = 0x179_d934_0160u64;
        for _case in 0..20_000 {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
            let total = 1 + (seed % 1_000_000) as i64;
            let count = ((seed >> 21) % 12) as usize;
            let mut ranges = Vec::new();
            let mut cursor = 0i64;
            for _ in 0..count {
                seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
                if cursor >= total {
                    break;
                }
                let gap = ((seed >> 18) % 20) as i64;
                let width = 1 + ((seed >> 35) % 40) as i64;
                let start = (cursor + gap).min(total);
                let end = (start + width).min(total);
                if start < end {
                    ranges.push(Range { start, end });
                }
                cursor = end.saturating_add(1);
            }
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
            let start = (seed % (total as u64 + 1)) as i64;
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
            let end = start + (seed % (total as u64 - start as u64 + 1)) as i64;
            for operation in [REMOVE_PART, ADD_PART] {
                let expected = reference_update(ranges.clone(), operation, start, end);
                let result = compute(&flattened(&ranges), operation, start, end, total, 0).unwrap();
                assert_eq!(result[1], i64::from(expected.0));
                let actual = decode_ranges(&result[3..], total).unwrap();
                assert_eq!(
                    actual, expected.1,
                    "op={operation} ranges={ranges:?} query=({start},{end})"
                );
            }
        }
    }

    #[test]
    fn available_length_matches_missing_interval_rules_and_large_offsets() {
        let total = 5_000_000_000i64;
        let ranges = [2_147_483_700, 2_147_483_900, 4_000_000_000, 4_000_000_100];
        assert_eq!(
            compute(&ranges, AVAILABLE_LENGTH, 2_147_483_650, 999, total, 0).unwrap(),
            [1, 50, 0]
        );
        assert_eq!(
            compute(&ranges, AVAILABLE_LENGTH, 2_147_483_750, 999, total, 0).unwrap(),
            [1, 0, 0]
        );
        assert_eq!(
            compute(&ranges, AVAILABLE_LENGTH, 3_000_000_000, 999, total, 0).unwrap(),
            [1, 999, 0]
        );
        assert_eq!(
            compute(&[], AVAILABLE_LENGTH, 3_000_000_000, 500, total, 0).unwrap(),
            [1, 0, 0]
        );
        assert_eq!(
            compute(
                &[],
                AVAILABLE_LENGTH,
                3_000_000_000,
                500,
                total,
                4_000_000_000
            )
            .unwrap(),
            [1, 500, 0]
        );
    }

    #[test]
    fn rejects_corrupt_ranges_overflow_and_unsupported_sizes_without_result() {
        assert!(decode_ranges(&[2, 1], 10).is_none());
        assert!(decode_ranges(&[-1, 1], 10).is_none());
        assert!(decode_ranges(&[0, 11], 10).is_none());
        assert!(decode_ranges(&[0], 10).is_none());
        assert!(compute(&[0, 1], REMOVE_PART, 0, i64::MAX, 10, 0).is_none());
        let too_many = vec![0; (MAX_RANGE_COUNT + 1) * 2];
        assert!(compute(&too_many, AVAILABLE_LENGTH, 0, 1, 10, 0).is_none());
        assert!(compute(&[], ADD_PART, 9, 8, 10, 0).is_none());
    }

    #[test]
    fn validates_persisted_missing_ranges_against_temp_prefix() {
        assert_eq!(
            compute(&[0, 10, 20, 30], VALIDATE_RANGES, 0, 0, 30, 20),
            Some(vec![1, 1, 0])
        );
        assert_eq!(
            compute(&[0, 10, 21, 30], VALIDATE_RANGES, 0, 0, 30, 20),
            Some(vec![1, 0, 0])
        );
        assert_eq!(
            compute(&[0, 10, 9, 30], VALIDATE_RANGES, 0, 0, 30, 30),
            Some(vec![1, 0, 0])
        );
        assert_eq!(
            compute(&[0, 0], VALIDATE_RANGES, 0, 0, 30, 30),
            Some(vec![1, 0, 0])
        );
    }

    #[test]
    fn remove_normalizes_adjacent_missing_ranges_without_merging_overlaps() {
        let result = compute(&[20, 30, 0, 10], REMOVE_PART, 10, 20, 40, 0).unwrap();
        // removePart extends [0,10] to [0,20], merges [20,30], and
        // reports modified=true as the original Java implementation does.
        assert_eq!(result, [1, 1, 1, 0, 30]);
        let overlap = compute(&[0, 8, 5, 12], REMOVE_PART, 20, 21, 30, 0).unwrap();
        assert_eq!(overlap, [1, 0, 3, 0, 8, 5, 12, 20, 21]);
    }
}
