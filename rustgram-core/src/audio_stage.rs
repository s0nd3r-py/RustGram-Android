//! Batch PCM mixing and conversion used by the video audio pipeline.
//!
//! The arithmetic here intentionally mirrors the existing Java code, including
//! Java's narrowing casts, signed integer overflow in the stereo-to-mono mixer,
//! and the block resamplers' short-block behavior. Do not substitute the voice
//! mixer in `dsp.rs`; it has different semantics.

#[derive(Debug, PartialEq, Eq)]
pub(crate) struct ConvertedAudioBlock {
    pub(crate) samples: Vec<i16>,
}

/// Mix frame-major input snapshots. `active` and `volumes` contain one entry
/// per sample, so the caller can preserve the original per-sample availability
/// and volume reads. Returns no samples for rows after the main input ends.
pub(crate) fn mix_track_block(
    samples: &[i16],
    active: &[u8],
    volumes: &[f32],
    tracks: usize,
    frames: usize,
) -> Option<Vec<i16>> {
    let sample_count = tracks.checked_mul(frames)?;
    if tracks == 0
        || samples.len() != sample_count
        || active.len() != sample_count
        || volumes.len() != sample_count
    {
        return None;
    }

    let mut mixed = Vec::new();
    mixed.try_reserve_exact(frames).ok()?;
    for frame in 0..frames {
        let row = frame.checked_mul(tracks)?;
        // AudioRecoder checks mainInput before every output sample.
        if active[row] == 0 {
            break;
        }

        let mut result = 0i16;
        let mut put = false;
        for track in 0..tracks {
            let index = row + track;
            if active[index] != 0 {
                // Java: value = (short) (value * input.getVolume()). Float to
                // int saturates (and maps NaN to zero); the short cast then
                // keeps the low 16 bits, exactly as Java narrowing does.
                let narrowed = ((samples[index] as f32 * volumes[index]) as i32) as i16;
                let divided = (narrowed as i32 / tracks as i32) as i16;
                // Java's compound assignment to short narrows after each add.
                result = result.wrapping_add(divided);
                put = true;
            }
        }
        if put {
            mixed.push(result);
        }
    }
    Some(mixed)
}

/// Convert one interleaved PCM block using the Java remix and resample rules.
/// Invalid inputs are rejected before a result is produced or any caller-owned
/// buffer is changed.
pub(crate) fn convert_audio_block(
    input: &[i16],
    input_sample_rate: i32,
    input_channels: i32,
    output_sample_rate: i32,
    output_channels: i32,
) -> Option<ConvertedAudioBlock> {
    if input_sample_rate <= 0
        || output_sample_rate <= 0
        || !matches!(input_channels, 1 | 2 | 6)
        || !matches!(output_channels, 1 | 2)
    {
        return None;
    }

    let input_len = input.len();
    let remixed = match (input_channels, output_channels) {
        (6, 1) | (6, 2) => {
            let frames = input_len / 6;
            let consumed = frames.checked_mul(6)?;
            let mut output = Vec::new();
            output
                .try_reserve_exact(frames.checked_mul(output_channels as usize)?)
                .ok()?;
            for frame in input[..consumed].chunks_exact(6) {
                if output_channels == 2 {
                    output.push(frame[0]);
                    output.push(frame[1]);
                } else {
                    output.push(down_mix(frame[0], frame[1]));
                }
            }
            output
        }
        (2, 1) => {
            let consumed = (input_len / 2).checked_mul(2)?;
            let mut output = Vec::new();
            output.try_reserve_exact(consumed / 2).ok()?;
            for frame in input[..consumed].chunks_exact(2) {
                output.push(down_mix(frame[0], frame[1]));
            }
            output
        }
        (1, 2) => {
            let output_len = input_len.checked_mul(2)?;
            let mut output = Vec::new();
            output.try_reserve_exact(output_len).ok()?;
            for &sample in input {
                output.push(sample);
                output.push(sample);
            }
            output
        }
        _ => input.to_vec(),
    };

    let resampled = resample(
        &remixed,
        input_sample_rate,
        output_sample_rate,
        output_channels as usize,
    )?;
    Some(ConvertedAudioBlock { samples: resampled })
}

fn down_mix(input1: i16, input2: i16) -> i16 {
    const SIGNED_SHORT_LIMIT: i32 = 32768;
    const UNSIGNED_SHORT_MAX: i32 = 65535;
    let a = input1 as i32 + SIGNED_SHORT_LIMIT;
    let b = input2 as i32 + SIGNED_SHORT_LIMIT;
    let m = if a < SIGNED_SHORT_LIMIT || b < SIGNED_SHORT_LIMIT {
        a.wrapping_mul(b) / SIGNED_SHORT_LIMIT
    } else {
        2i32.wrapping_mul(a.wrapping_add(b))
            .wrapping_sub(a.wrapping_mul(b) / SIGNED_SHORT_LIMIT)
            .wrapping_sub(UNSIGNED_SHORT_MAX)
    };
    let m = if m == UNSIGNED_SHORT_MAX + 1 {
        UNSIGNED_SHORT_MAX
    } else {
        m
    };
    m.wrapping_sub(SIGNED_SHORT_LIMIT) as i16
}

fn ratio(remaining: i32, all: i32) -> f32 {
    remaining as f32 / all as f32
}

fn output_samples(input_samples: usize, input_rate: i32, output_rate: i32) -> Option<i32> {
    let value = ((input_samples as f64) * (output_rate as f64 / input_rate as f64)).ceil();
    if !value.is_finite() || value < 0.0 || value > i32::MAX as f64 {
        return None;
    }
    Some(value as i32)
}

fn resample(input: &[i16], input_rate: i32, output_rate: i32, channels: usize) -> Option<Vec<i16>> {
    if channels != 1 && channels != 2 {
        return None;
    }
    if input_rate == output_rate {
        return Some(input.to_vec());
    }

    let input_samples = input.len() / channels;
    let output_samples = output_samples(input_samples, input_rate, output_rate)?;
    let input_samples_i32 = i32::try_from(input_samples).ok()?;
    let mut output = Vec::new();
    let output_len = (output_samples as usize).checked_mul(channels)?;
    output.try_reserve_exact(output_len).ok()?;

    if input_rate < output_rate {
        let fake_samples = output_samples.checked_sub(input_samples_i32)?;
        let mut remaining_input = input_samples_i32;
        let mut remaining_fake = fake_samples;
        let mut input_position = 0usize;
        let mut input_ratio = ratio(remaining_input, input_samples_i32);
        let mut fake_ratio = ratio(remaining_fake, fake_samples);

        while remaining_input > 0 && remaining_fake > 0 {
            if input_ratio >= fake_ratio {
                for _ in 0..channels {
                    output.push(*input.get(input_position)?);
                    input_position += 1;
                }
                remaining_input -= 1;
                input_ratio = ratio(remaining_input, input_samples_i32);
            } else {
                for _ in 0..channels {
                    // Java fakeSample reads output.position() - channels;
                    // preserve that previous-frame hold behavior per channel.
                    let previous = *output.get(output.len().checked_sub(channels)?)?;
                    output.push(previous);
                }
                remaining_fake -= 1;
                fake_ratio = ratio(remaining_fake, fake_samples);
            }
        }
    } else {
        let drop_samples = input_samples_i32.checked_sub(output_samples)?;
        let mut remaining_output = output_samples;
        let mut remaining_drop = drop_samples;
        let mut input_position = 0usize;
        let mut output_ratio = ratio(remaining_output, output_samples);
        let mut drop_ratio = ratio(remaining_drop, drop_samples);

        while remaining_output > 0 && remaining_drop > 0 {
            if output_ratio >= drop_ratio {
                for _ in 0..channels {
                    output.push(*input.get(input_position)?);
                    input_position += 1;
                }
                remaining_output -= 1;
                output_ratio = ratio(remaining_output, output_samples);
            } else {
                input_position = input_position.checked_add(channels)?;
                if input_position > input.len() {
                    return None;
                }
                remaining_drop -= 1;
                drop_ratio = ratio(remaining_drop, drop_samples);
            }
        }
    }
    Some(output)
}

mod jni_exports {
    use super::{convert_audio_block, mix_track_block};
    use jni::objects::{JByteArray, JClass, JFloatArray, JShortArray};
    use jni::sys::jint;
    use jni::JNIEnv;

    #[no_mangle]
    pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustAudioStageBridge_nativeMixBlock(
        env: JNIEnv,
        _class: JClass,
        samples_array: JShortArray,
        active_array: JByteArray,
        volumes_array: JFloatArray,
        tracks: jint,
        frames: jint,
        output_array: JShortArray,
    ) -> jint {
        if samples_array.is_null()
            || active_array.is_null()
            || volumes_array.is_null()
            || output_array.is_null()
            || tracks <= 0
            || frames < 0
        {
            return -1;
        }
        let (Ok(sample_len), Ok(active_len), Ok(volume_len), Ok(output_len)) = (
            env.get_array_length(&samples_array),
            env.get_array_length(&active_array),
            env.get_array_length(&volumes_array),
            env.get_array_length(&output_array),
        ) else {
            return -1;
        };
        let Some(expected) = (tracks as usize).checked_mul(frames as usize) else {
            return -1;
        };
        if sample_len < 0
            || active_len < 0
            || volume_len < 0
            || output_len < 0
            || sample_len as usize != expected
            || active_len as usize != expected
            || volume_len as usize != expected
            || (output_len as usize) < frames as usize
        {
            return -1;
        }

        let mut samples = vec![0i16; expected];
        let mut active = vec![0i8; expected];
        let mut volumes = vec![0f32; expected];
        if env
            .get_short_array_region(&samples_array, 0, &mut samples)
            .is_err()
            || env
                .get_byte_array_region(&active_array, 0, &mut active)
                .is_err()
            || env
                .get_float_array_region(&volumes_array, 0, &mut volumes)
                .is_err()
        {
            return -1;
        }
        let active: Vec<u8> = active.into_iter().map(|value| value as u8).collect();
        let Some(output) = mix_track_block(
            &samples,
            &active,
            &volumes,
            tracks as usize,
            frames as usize,
        ) else {
            return -1;
        };
        if output.len() > output_len as usize || output.len() > jint::MAX as usize {
            return -1;
        }
        if env
            .set_short_array_region(&output_array, 0, &output)
            .is_err()
        {
            return -1;
        }
        output.len() as jint
    }

    #[no_mangle]
    pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustAudioStageBridge_nativeConvertBlock(
        env: JNIEnv,
        _class: JClass,
        input_array: JShortArray,
        input_sample_rate: jint,
        input_channels: jint,
        output_sample_rate: jint,
        output_channels: jint,
        output_array: JShortArray,
    ) -> jint {
        if input_array.is_null() || output_array.is_null() {
            return -1;
        }
        let (Ok(input_len), Ok(output_len)) = (
            env.get_array_length(&input_array),
            env.get_array_length(&output_array),
        ) else {
            return -1;
        };
        if input_len < 0 || output_len < 0 {
            return -1;
        }
        let mut input = vec![0i16; input_len as usize];
        if env
            .get_short_array_region(&input_array, 0, &mut input)
            .is_err()
        {
            return -1;
        }
        let Some(converted) = convert_audio_block(
            &input,
            input_sample_rate,
            input_channels,
            output_sample_rate,
            output_channels,
        ) else {
            return -1;
        };
        if converted.samples.len() > output_len as usize
            || converted.samples.len() > jint::MAX as usize
        {
            return -1;
        }
        if env
            .set_short_array_region(&output_array, 0, &converted.samples)
            .is_err()
        {
            return -1;
        }
        converted.samples.len() as jint
    }
}

#[cfg(test)]
mod tests {
    use super::{convert_audio_block, mix_track_block};

    #[test]
    fn mix_keeps_java_short_casts_and_main_input_boundary() {
        let samples = [i16::MIN, i16::MAX, 2, -3, 123, -234, 10, 20];
        let active = [1, 1, 1, 1, 0, 1, 0, 1];
        let volumes = [1.0, 1.0, f32::NAN, 1.0, 0.5, 0.0, 1.0, 1.0];
        assert_eq!(
            mix_track_block(&samples, &active, &volumes, 2, 4),
            Some(vec![-1, -1])
        );
    }

    #[test]
    fn convert_preserves_short_block_resampler_behavior() {
        let input = [10i16, -20];
        // 48k -> 44.1k rounds the one-frame output count up to one. Java's
        // downsampler then has no drop sample, so its loop emits nothing.
        let result = convert_audio_block(&input, 48_000, 2, 44_100, 2).unwrap();
        assert!(result.samples.is_empty());
    }
}
