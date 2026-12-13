//! Batch planner for keep-media expiration candidates.
//!
//! Java owns preferences, chat exceptions, file metadata, in-use locks and all
//! filesystem effects. This module receives only parallel primitive snapshots
//! and returns positions whose Java-computed expiration cutoff has passed.

#![allow(non_snake_case)]

use jni::objects::{JClass, JIntArray, JLongArray};
use jni::sys::jintArray;
use jni::JNIEnv;

const MIN_VALID_LAST_USAGE: i64 = 316_000_000;

/// Return the eligible positions whose last usage is strictly older than the
/// Java-computed cutoff. `None` means the snapshot is malformed or allocation
/// failed; the JNI caller reports that as a null array for Java fallback.
pub fn plan_expired_candidates(
    last_usage_times: &[i64],
    expires_before: &[i64],
    eligible: &[i32],
) -> Option<Vec<i32>> {
    if last_usage_times.len() != expires_before.len() || last_usage_times.len() != eligible.len() {
        return None;
    }

    let mut candidates = Vec::new();
    candidates.try_reserve_exact(last_usage_times.len()).ok()?;
    for (index, ((last_usage, cutoff), is_eligible)) in last_usage_times
        .iter()
        .zip(expires_before.iter())
        .zip(eligible.iter())
        .enumerate()
    {
        if *is_eligible != 0 && *last_usage > MIN_VALID_LAST_USAGE && *last_usage < *cutoff {
            candidates.push(i32::try_from(index).ok()?);
        }
    }
    Some(candidates)
}

fn zeroed<T: Clone>(len: usize, value: T) -> Option<Vec<T>> {
    let mut result = Vec::new();
    result.try_reserve_exact(len).ok()?;
    result.resize(len, value);
    Some(result)
}

fn select_expired_candidates(
    env: JNIEnv<'_>,
    last_usage_array: JLongArray<'_>,
    expires_before_array: JLongArray<'_>,
    eligible_array: JIntArray<'_>,
) -> Option<jintArray> {
    if last_usage_array.is_null() || expires_before_array.is_null() || eligible_array.is_null() {
        return None;
    }

    let len = env.get_array_length(&last_usage_array).ok()?;
    if len < 0
        || env.get_array_length(&expires_before_array).ok()? != len
        || env.get_array_length(&eligible_array).ok()? != len
    {
        return None;
    }
    let len = len as usize;

    let mut last_usage_times = zeroed(len, 0_i64)?;
    let mut expires_before = zeroed(len, 0_i64)?;
    let mut eligible = zeroed(len, 0_i32)?;
    if env
        .get_long_array_region(&last_usage_array, 0, &mut last_usage_times)
        .is_err()
        || env
            .get_long_array_region(&expires_before_array, 0, &mut expires_before)
            .is_err()
        || env
            .get_int_array_region(&eligible_array, 0, &mut eligible)
            .is_err()
    {
        return None;
    }

    let candidates = plan_expired_candidates(&last_usage_times, &expires_before, &eligible)?;
    let count = i32::try_from(candidates.len()).ok()?;
    let result = env.new_int_array(count).ok()?;
    if !candidates.is_empty() && env.set_int_array_region(&result, 0, &candidates).is_err() {
        return None;
    }
    Some(result.into_raw())
}

/// One JNI call per Java-built directory batch. Null signals any native-side
/// failure, allowing the Java gateway to run the same policy before deletion.
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_FileExpirationPolicyGateway_nativeSelectExpiredCandidates(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    last_usage_times: JLongArray<'_>,
    expires_before: JLongArray<'_>,
    eligible: JIntArray<'_>,
) -> jintArray {
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        select_expired_candidates(env, last_usage_times, expires_before, eligible)
    })) {
        Ok(Some(result)) => result,
        Ok(None) | Err(_) => std::ptr::null_mut(),
    }
}

#[cfg(test)]
mod tests {
    use super::plan_expired_candidates;

    fn reference(last_usage: &[i64], cutoff: &[i64], eligible: &[i32]) -> Option<Vec<i32>> {
        if last_usage.len() != cutoff.len() || last_usage.len() != eligible.len() {
            return None;
        }
        let mut result = Vec::new();
        for index in 0..last_usage.len() {
            if eligible[index] != 0
                && last_usage[index] > 316_000_000
                && last_usage[index] < cutoff[index]
            {
                result.push(index as i32);
            }
        }
        Some(result)
    }

    #[test]
    fn matches_reference_for_per_chat_cutoffs_and_exclusions() {
        // Different cutoffs model per-chat keep-media rules. Ineligible slots
        // model forever/unknown cache policy and a file locked by an active user.
        let last_usage = [
            316_000_000,
            316_000_001,
            319_999_999,
            320_000_000,
            319_000_000,
            319_000_000,
            319_000_000,
            319_000_000,
            0,
        ];
        let expires_before = [
            400_000_000,
            400_000_000,
            320_000_000,
            320_000_000,
            318_000_000,
            320_000_000,
            320_000_000,
            320_000_000,
            320_000_000,
        ];
        let eligible = [1, 1, 1, 1, 1, 1, 0, 0, 1];
        let expected = Some(vec![1, 2, 5]);

        assert_eq!(
            plan_expired_candidates(&last_usage, &expires_before, &eligible),
            expected
        );
        assert_eq!(
            plan_expired_candidates(&last_usage, &expires_before, &eligible),
            reference(&last_usage, &expires_before, &eligible)
        );
    }

    #[test]
    fn rejects_mismatched_primitive_snapshots() {
        assert_eq!(plan_expired_candidates(&[400_000_000], &[], &[1]), None);
    }
}
