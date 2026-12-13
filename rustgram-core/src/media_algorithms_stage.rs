//! Stage 6 pure kernels for wallet sticker outlines and MP4 track timing.
//!
//! This file deliberately owns no Android bitmap, MP4 box, or filesystem state.

use std::sync::OnceLock;

pub const WALLET_OUTLINE_SIZE: usize = 288;
pub const WALLET_OUTLINE_RADIUS: usize = 7;
const CAP: usize = WALLET_OUTLINE_RADIUS + 1;
const PIXEL_COUNT: usize = WALLET_OUTLINE_SIZE * WALLET_OUTLINE_SIZE;
const RIM_LEN: usize = 2 * CAP * CAP + 1;

fn rim() -> &'static [u8; RIM_LEN] {
    static RIM: OnceLock<[u8; RIM_LEN]> = OnceLock::new();
    RIM.get_or_init(|| {
        let mut values = [0u8; RIM_LEN];
        for (d2, value) in values.iter_mut().enumerate() {
            let alpha =
                255.0 * (WALLET_OUTLINE_RADIUS as f64 + 0.5 - (d2 as f64).sqrt()).clamp(0.0, 1.0);
            *value = alpha as u8;
        }
        values
    })
}

#[inline]
fn over(color: i32, alpha: i32) -> i32 {
    let color = color as u32;
    let source_alpha = (color >> 24) as i32;
    if source_alpha == 255 {
        return color as i32;
    }
    if source_alpha == 0 {
        return ((alpha as u32) << 24 | 0x00ff_ffff) as i32;
    }
    let destination_alpha = alpha * (255 - source_alpha) / 255;
    let result_alpha = source_alpha + destination_alpha;
    let red =
        (((color >> 16 & 0xff) as i32 * source_alpha) + 255 * destination_alpha) / result_alpha;
    let green =
        (((color >> 8 & 0xff) as i32 * source_alpha) + 255 * destination_alpha) / result_alpha;
    let blue = (((color & 0xff) as i32 * source_alpha) + 255 * destination_alpha) / result_alpha;
    ((result_alpha as u32) << 24 | (red as u32) << 16 | (green as u32) << 8 | blue as u32) as i32
}

/// Computes the fixed 288×288 ARGB outline, matching `WalletStickerOutline.compose`.
///
/// `src` contains non-premultiplied ARGB pixels. On invalid buffer bounds all output
/// and scratch slices are left untouched. Returns false only for invalid bounds.
pub fn compose_wallet_sticker_outline(
    src: &[i32],
    out: &mut [i32],
    alpha: &mut [i32],
    line: &mut [i32],
) -> bool {
    if src.len() < PIXEL_COUNT
        || out.len() < PIXEL_COUNT
        || alpha.len() < PIXEL_COUNT
        || line.len() < WALLET_OUTLINE_SIZE
    {
        return false;
    }

    let n = WALLET_OUTLINE_SIZE;
    for y in 0..n {
        let row = y * n;
        let mut distance = CAP;
        for x in 0..n {
            distance = if ((src[row + x] as u32) >> 24) >= 128 {
                0
            } else {
                (distance + 1).min(CAP)
            };
            alpha[row + x] = distance as i32;
        }
        distance = CAP;
        for x in (0..n).rev() {
            distance = if alpha[row + x] == 0 {
                0
            } else {
                (distance + 1).min(CAP)
            };
            if (distance as i32) < alpha[row + x] {
                alpha[row + x] = distance as i32;
            }
        }
    }

    let rim = rim();
    for x in 0..n {
        for y in 0..n {
            line[y] = alpha[y * n + x];
        }
        for y in 0..n {
            let mut best = RIM_LEN - 1;
            let from = y.saturating_sub(CAP);
            let to = (y + CAP).min(n - 1);
            for (yy, &distance) in line.iter().enumerate().take(to + 1).skip(from) {
                let dx = distance as usize;
                if dx >= CAP {
                    continue;
                }
                let dy = yy as isize - y as isize;
                let d2 = dx * dx + (dy * dy) as usize;
                if d2 < best {
                    best = d2;
                }
            }
            alpha[y * n + x] = rim[best] as i32;
        }
    }

    for i in 0..PIXEL_COUNT {
        let source_alpha = ((src[i] as u32) >> 24) as i32;
        out[i] = over(src[i], alpha[i].max(source_alpha));
    }
    true
}

/// Computes the timing arrays produced by `Track.prepare`.
///
/// The three input arrays are aligned to the current Java list order. Outputs are
/// indexed like the Java method: durations/compositions by original sample index,
/// and sorted indices by presentation-time order. Updated DT values remain
/// aligned with the pre-sort Java list (the copied `original` list). Invalid lengths,
/// out-of-range indices, or duplicate indices cause no output mutation.
/// Returns `Some(false)` when the Java method would leave compositions unset,
/// `Some(true)` when presentation order is non-identity, and `None` for invalid input.
#[allow(clippy::too_many_arguments)] // Separate caller-owned output buffers mirror Track.prepare.
pub fn prepare_track_timing(
    presentation_times: &[i64],
    sample_indices: &[i32],
    current_dts: &[i64],
    out_durations: &mut [i64],
    out_compositions: &mut [i32],
    out_ordered_indices: &mut [i32],
    out_ordered_dts: &mut [i64],
    out_duration: &mut [i64],
) -> Option<bool> {
    let count = presentation_times.len();
    if sample_indices.len() != count
        || current_dts.len() != count
        || out_durations.len() < count
        || out_compositions.len() < count
        || out_ordered_indices.len() < count
        || out_ordered_dts.len() < count
        || out_duration.is_empty()
    {
        return None;
    }
    let mut seen = vec![false; count];
    for &index in sample_indices {
        if index < 0 || index as usize >= count || seen[index as usize] {
            return None;
        }
        seen[index as usize] = true;
    }

    // Rust's stable sort matches `Collections.sort`: equal timestamps retain input order.
    let mut order: Vec<usize> = (0..count).collect();
    order.sort_by_key(|&position| presentation_times[position]);

    let mut durations = vec![0i64; count];
    let mut duration = 0i64;
    let mut last_presentation_time = 0i64;
    let mut min_delta = i64::MAX;
    let mut out_of_order = false;
    for (sorted_position, &position) in order.iter().enumerate() {
        let timestamp = presentation_times[position];
        let delta = timestamp.wrapping_sub(last_presentation_time);
        last_presentation_time = timestamp;
        let sample_index = sample_indices[position] as usize;
        durations[sample_index] = delta;
        if sample_index != 0 {
            duration = duration.wrapping_add(delta);
        }
        if delta > 0 && delta < i32::MAX as i64 {
            min_delta = min_delta.min(delta);
        }
        if sample_index != sorted_position {
            out_of_order = true;
        }
    }
    if count > 0 {
        durations[0] = min_delta;
        duration = duration.wrapping_add(min_delta);
    }

    let mut updated_dts = current_dts.to_vec();
    for position in 1..count {
        updated_dts[position] = durations[position].wrapping_add(updated_dts[position - 1]);
    }

    let mut compositions = vec![0i32; count];
    if out_of_order {
        for &position in order.iter() {
            let sample_index = sample_indices[position] as usize;
            let composition = presentation_times[position].wrapping_sub(updated_dts[position]);
            compositions[sample_index] = composition as i32;
        }
    }

    out_durations[..count].copy_from_slice(&durations);
    out_compositions[..count].copy_from_slice(&compositions);
    for (sorted_position, &position) in order.iter().enumerate() {
        out_ordered_indices[sorted_position] = sample_indices[position];
    }
    out_ordered_dts[..count].copy_from_slice(&updated_dts);
    out_duration[0] = duration;
    Some(out_of_order)
}

#[cfg(all(target_os = "android", not(test)))]
mod jni_gateway {
    use super::{
        compose_wallet_sticker_outline, prepare_track_timing, PIXEL_COUNT, WALLET_OUTLINE_SIZE,
    };
    use jni::objects::{JClass, JIntArray, JLongArray};
    use jni::sys::{jboolean, jint, JNI_FALSE, JNI_TRUE};
    use jni::JNIEnv;

    fn has_int_len(env: &JNIEnv, array: &JIntArray, needed: usize) -> bool {
        env.get_array_length(array)
            .map(|length| length >= needed as i32)
            .unwrap_or(false)
    }

    fn has_long_len(env: &JNIEnv, array: &JLongArray, needed: usize) -> bool {
        env.get_array_length(array)
            .map(|length| length >= needed as i32)
            .unwrap_or(false)
    }

    #[no_mangle]
    pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustMediaAlgorithmsJni_nativeComposeStickerOutline(
        env: JNIEnv,
        _class: JClass,
        input: JIntArray,
        output: JIntArray,
        alpha: JIntArray,
        line: JIntArray,
    ) -> jboolean {
        if input.is_null()
            || output.is_null()
            || alpha.is_null()
            || line.is_null()
            || !has_int_len(&env, &input, PIXEL_COUNT)
            || !has_int_len(&env, &output, PIXEL_COUNT)
            || !has_int_len(&env, &alpha, PIXEL_COUNT)
            || !has_int_len(&env, &line, WALLET_OUTLINE_SIZE)
        {
            return JNI_FALSE;
        }
        let mut src = vec![0i32; PIXEL_COUNT];
        if env.get_int_array_region(&input, 0, &mut src).is_err() {
            return JNI_FALSE;
        }
        let mut out = vec![0i32; PIXEL_COUNT];
        let mut alpha_scratch = vec![0i32; PIXEL_COUNT];
        let mut line_scratch = vec![0i32; WALLET_OUTLINE_SIZE];
        if !compose_wallet_sticker_outline(&src, &mut out, &mut alpha_scratch, &mut line_scratch) {
            return JNI_FALSE;
        }
        // All Java array bounds were validated before computation; no caller output
        // is touched on invalid input or an algorithm failure.
        if env.set_int_array_region(&output, 0, &out).is_err()
            || env.set_int_array_region(&alpha, 0, &alpha_scratch).is_err()
            || env.set_int_array_region(&line, 0, &line_scratch).is_err()
        {
            return JNI_FALSE;
        }
        JNI_TRUE
    }

    #[no_mangle]
    pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustMediaAlgorithmsJni_nativePrepareTrackTiming(
        env: JNIEnv,
        _class: JClass,
        presentation_times: JLongArray,
        sample_indices: JIntArray,
        current_dts: JLongArray,
        out_durations: JLongArray,
        out_compositions: JIntArray,
        out_ordered_indices: JIntArray,
        out_ordered_dts: JLongArray,
        out_duration: JLongArray,
    ) -> jint {
        if presentation_times.is_null()
            || sample_indices.is_null()
            || current_dts.is_null()
            || out_durations.is_null()
            || out_compositions.is_null()
            || out_ordered_indices.is_null()
            || out_ordered_dts.is_null()
            || out_duration.is_null()
        {
            return -1;
        }
        let Ok(count) = env.get_array_length(&presentation_times) else {
            return -1;
        };
        let count = count as usize;
        if !has_int_len(&env, &sample_indices, count)
            || !has_long_len(&env, &current_dts, count)
            || !has_long_len(&env, &out_durations, count)
            || !has_int_len(&env, &out_compositions, count)
            || !has_int_len(&env, &out_ordered_indices, count)
            || !has_long_len(&env, &out_ordered_dts, count)
            || !has_long_len(&env, &out_duration, 1)
        {
            return -1;
        }
        let mut times = vec![0i64; count];
        let mut indices = vec![0i32; count];
        let mut dts = vec![0i64; count];
        if env
            .get_long_array_region(&presentation_times, 0, &mut times)
            .is_err()
            || env
                .get_int_array_region(&sample_indices, 0, &mut indices)
                .is_err()
            || env
                .get_long_array_region(&current_dts, 0, &mut dts)
                .is_err()
        {
            return -1;
        }
        let mut durations = vec![0i64; count];
        let mut compositions = vec![0i32; count];
        let mut ordered_indices = vec![0i32; count];
        let mut ordered_dts = vec![0i64; count];
        let mut duration = [0i64; 1];
        let Some(out_of_order) = prepare_track_timing(
            &times,
            &indices,
            &dts,
            &mut durations,
            &mut compositions,
            &mut ordered_indices,
            &mut ordered_dts,
            &mut duration,
        ) else {
            return -1;
        };
        if env
            .set_long_array_region(&out_durations, 0, &durations)
            .is_err()
            || env
                .set_int_array_region(&out_compositions, 0, &compositions)
                .is_err()
            || env
                .set_int_array_region(&out_ordered_indices, 0, &ordered_indices)
                .is_err()
            || env
                .set_long_array_region(&out_ordered_dts, 0, &ordered_dts)
                .is_err()
            || env
                .set_long_array_region(&out_duration, 0, &duration)
                .is_err()
        {
            return -1;
        }
        if out_of_order {
            1
        } else {
            0
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reference_over(color: i32, alpha: i32) -> i32 {
        let color = color as u32;
        let sa = (color >> 24) as i32;
        if sa == 255 {
            return color as i32;
        }
        if sa == 0 {
            return ((alpha as u32) << 24 | 0x00ff_ffff) as i32;
        }
        let da = alpha * (255 - sa) / 255;
        let ra = sa + da;
        let r = (((color >> 16 & 0xff) as i32 * sa) + 255 * da) / ra;
        let g = (((color >> 8 & 0xff) as i32 * sa) + 255 * da) / ra;
        let b = (((color & 0xff) as i32 * sa) + 255 * da) / ra;
        ((ra as u32) << 24 | (r as u32) << 16 | (g as u32) << 8 | b as u32) as i32
    }

    // Independent, literal Java-algorithm reference used for per-pixel differential checks.
    fn java_compose(src: &[i32], out: &mut [i32], alpha: &mut [i32], line: &mut [i32]) {
        let n = WALLET_OUTLINE_SIZE;
        let cap = WALLET_OUTLINE_RADIUS + 1;
        let mut rim = vec![0i32; 2 * cap * cap + 1];
        for (d2, value) in rim.iter_mut().enumerate() {
            *value = (255.0
                * (WALLET_OUTLINE_RADIUS as f64 + 0.5 - (d2 as f64).sqrt()).clamp(0.0, 1.0))
                as i32;
        }
        for y in 0..n {
            let row = y * n;
            let mut d = cap;
            for x in 0..n {
                d = if ((src[row + x] as u32) >> 24) >= 128 {
                    0
                } else {
                    (d + 1).min(cap)
                };
                alpha[row + x] = d as i32;
            }
            d = cap;
            for x in (0..n).rev() {
                d = if alpha[row + x] == 0 {
                    0
                } else {
                    (d + 1).min(cap)
                };
                if (d as i32) < alpha[row + x] {
                    alpha[row + x] = d as i32;
                }
            }
        }
        for x in 0..n {
            for y in 0..n {
                line[y] = alpha[y * n + x];
            }
            for y in 0..n {
                let mut best = rim.len() - 1;
                let from = y.saturating_sub(cap);
                let to = (y + cap).min(n - 1);
                for (yy, &dx) in line.iter().enumerate().take(to + 1).skip(from) {
                    if dx >= cap as i32 {
                        continue;
                    }
                    let dy = yy as isize - y as isize;
                    let d2 = dx * dx + (dy * dy) as i32;
                    if (d2 as usize) < best {
                        best = d2 as usize;
                    }
                }
                alpha[y * n + x] = rim[best];
            }
        }
        for i in 0..n * n {
            let sa = ((src[i] as u32) >> 24) as i32;
            out[i] = reference_over(src[i], alpha[i].max(sa));
        }
    }

    fn assert_compose_matches(src: Vec<i32>) {
        let mut actual_out = vec![0x1357_9bdfu32 as i32; PIXEL_COUNT];
        let mut actual_alpha = vec![0x2468_ace0u32 as i32; PIXEL_COUNT];
        let mut actual_line = vec![0x1122_3344i32; WALLET_OUTLINE_SIZE];
        let mut expected_out = actual_out.clone();
        let mut expected_alpha = actual_alpha.clone();
        let mut expected_line = actual_line.clone();
        assert!(compose_wallet_sticker_outline(
            &src,
            &mut actual_out,
            &mut actual_alpha,
            &mut actual_line
        ));
        java_compose(
            &src,
            &mut expected_out,
            &mut expected_alpha,
            &mut expected_line,
        );
        for i in 0..PIXEL_COUNT {
            assert_eq!(actual_out[i], expected_out[i], "pixel {i}");
        }
        assert_eq!(actual_alpha, expected_alpha);
        assert_eq!(actual_line, expected_line);
    }

    #[test]
    fn sticker_outline_matches_java_for_all_alpha_boundaries_and_empty_image() {
        let cases = [0u32, 1, 126, 127, 128, 129, 254, 255];
        let mut src = vec![0u32 as i32; PIXEL_COUNT];
        for i in 0..PIXEL_COUNT {
            let alpha = cases[i % cases.len()];
            let rgb = ((i.wrapping_mul(0x045d_9f3b)) & 0x00ff_ffff) as u32;
            src[i] = ((alpha << 24) | rgb) as i32;
        }
        assert_compose_matches(src);
        assert_compose_matches(vec![0x00ab_cdefu32 as i32; PIXEL_COUNT]);
    }

    #[test]
    fn sticker_outline_matches_java_for_seeded_noise_and_bounds_are_transactional() {
        let mut state = 0x9e37_79b9u32;
        let mut src = Vec::with_capacity(PIXEL_COUNT);
        for _ in 0..PIXEL_COUNT {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            src.push(state as i32);
        }
        assert_compose_matches(src);

        let src = vec![0; PIXEL_COUNT - 1];
        let mut out = vec![17; PIXEL_COUNT];
        let mut alpha = vec![18; PIXEL_COUNT];
        let mut line = vec![19; WALLET_OUTLINE_SIZE];
        assert!(!compose_wallet_sticker_outline(
            &src, &mut out, &mut alpha, &mut line
        ));
        assert!(out.iter().all(|&v| v == 17));
        assert!(alpha.iter().all(|&v| v == 18));
        assert!(line.iter().all(|&v| v == 19));
    }

    #[derive(Clone)]
    struct RefTime {
        index: usize,
        pts: i64,
        dt: i64,
    }

    fn java_prepare_reference(
        mut original: Vec<RefTime>,
    ) -> (Vec<i64>, Vec<i32>, i64, Vec<RefTime>, Vec<RefTime>, bool) {
        let mut sorted = original.clone();
        sorted.sort_by_key(|entry| entry.pts);
        let count = sorted.len();
        let mut durations = vec![0i64; count];
        let mut duration = 0i64;
        let mut min_delta = i64::MAX;
        let mut last = 0i64;
        let mut out_of_order = false;
        for (position, entry) in sorted.iter().enumerate() {
            let delta = entry.pts.wrapping_sub(last);
            last = entry.pts;
            durations[entry.index] = delta;
            if entry.index != 0 {
                duration = duration.wrapping_add(delta);
            }
            if delta > 0 && delta < i32::MAX as i64 {
                min_delta = min_delta.min(delta);
            }
            if entry.index != position {
                out_of_order = true;
            }
        }
        if !durations.is_empty() {
            durations[0] = min_delta;
            duration = duration.wrapping_add(min_delta);
        }
        for position in 1..original.len() {
            original[position].dt = durations[position].wrapping_add(original[position - 1].dt);
        }
        let mut compositions = vec![0i32; count];
        if out_of_order {
            for entry in &sorted {
                let original_entry = original
                    .iter()
                    .find(|item| item.index == entry.index)
                    .unwrap();
                compositions[entry.index] = entry.pts.wrapping_sub(original_entry.dt) as i32;
            }
        }
        (
            durations,
            compositions,
            duration,
            sorted,
            original,
            out_of_order,
        )
    }

    fn assert_timing_matches_java(entries: Vec<RefTime>) {
        let times: Vec<i64> = entries.iter().map(|v| v.pts).collect();
        let indices: Vec<i32> = entries.iter().map(|v| v.index as i32).collect();
        let dts: Vec<i64> = entries.iter().map(|v| v.dt).collect();
        let (
            expected_durations,
            expected_comps,
            expected_duration,
            expected_order,
            expected_updated,
            expected_ooo,
        ) = java_prepare_reference(entries);
        let count = times.len();
        let mut durations = vec![i64::MIN; count];
        let mut compositions = vec![i32::MIN; count];
        let mut order = vec![i32::MIN; count];
        let mut ordered_dts = vec![i64::MIN; count];
        let mut duration = [i64::MIN];
        let actual_ooo = prepare_track_timing(
            &times,
            &indices,
            &dts,
            &mut durations,
            &mut compositions,
            &mut order,
            &mut ordered_dts,
            &mut duration,
        )
        .expect("valid Java sample list");
        assert_eq!(actual_ooo, expected_ooo);
        assert_eq!(durations, expected_durations);
        assert_eq!(duration[0], expected_duration);
        assert_eq!(compositions, expected_comps);
        assert_eq!(
            order,
            expected_order
                .iter()
                .map(|v| v.index as i32)
                .collect::<Vec<_>>()
        );
        assert_eq!(
            ordered_dts,
            expected_updated.iter().map(|v| v.dt).collect::<Vec<_>>()
        );
    }

    #[test]
    fn track_timing_matches_java_for_duplicate_times_empty_and_limits() {
        assert_timing_matches_java(vec![]);
        assert_timing_matches_java(vec![RefTime {
            index: 0,
            pts: 0,
            dt: 0,
        }]);
        assert_timing_matches_java(vec![
            RefTime {
                index: 0,
                pts: 0,
                dt: 0,
            },
            RefTime {
                index: 1,
                pts: 0,
                dt: 0,
            },
            RefTime {
                index: 2,
                pts: 0,
                dt: 0,
            },
            RefTime {
                index: 3,
                pts: 4,
                dt: 0,
            },
        ]);
        assert_timing_matches_java(vec![
            RefTime {
                index: 0,
                pts: 300,
                dt: 0,
            },
            RefTime {
                index: 1,
                pts: 100,
                dt: 0,
            },
            RefTime {
                index: 2,
                pts: 100,
                dt: 0,
            },
            RefTime {
                index: 3,
                pts: 900,
                dt: 0,
            },
        ]);
        assert_timing_matches_java(vec![
            RefTime {
                index: 0,
                pts: i64::MIN,
                dt: 11,
            },
            RefTime {
                index: 1,
                pts: i64::MAX,
                dt: 22,
            },
            RefTime {
                index: 2,
                pts: -1,
                dt: 33,
            },
        ]);
    }

    #[test]
    fn track_timing_random_differential_and_bounds_are_transactional() {
        let mut state = 0xa341_316cu32;
        for count in 0..40usize {
            let mut entries = Vec::with_capacity(count);
            for index in 0..count {
                state ^= state << 13;
                state ^= state >> 17;
                state ^= state << 5;
                // Deliberately small range supplies many duplicate timestamps.
                entries.push(RefTime {
                    index,
                    pts: (state % 31) as i64 - 15,
                    dt: (index as i64) * 7,
                });
            }
            assert_timing_matches_java(entries);
        }

        let times = [2i64, 1];
        let indices = [0i32, 1];
        let dts = [0i64, 0];
        let mut durations = [71i64; 2];
        let mut compositions = [72i32; 2];
        let mut order = [73i32; 1];
        let mut ordered_dts = [74i64; 2];
        let mut duration = [75i64];
        assert_eq!(
            prepare_track_timing(
                &times,
                &indices,
                &dts,
                &mut durations,
                &mut compositions,
                &mut order,
                &mut ordered_dts,
                &mut duration,
            ),
            None
        );
        assert_eq!(durations, [71, 71]);
        assert_eq!(compositions, [72, 72]);
        assert_eq!(order, [73]);
        assert_eq!(ordered_dts, [74, 74]);
        assert_eq!(duration, [75]);
    }
}
