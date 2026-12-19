#[derive(Clone, Debug, uniffi::Record)]
pub struct StereoMixResult {
    pub mono_pcm: Vec<u8>,
    pub gain_a: f32,
    pub gain_b: f32,
    pub energy_a: f32,
    pub energy_b: f32,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct PcmBeatResult {
    pub beat: f32,
    pub next_ema: f32,
}

const BEAM_RATIO: f32 = 0.1;
const BEAM_SILENCE: f32 = 2000.0;

/// Recording hot path: writes directly to the encoder's PCM buffer without
/// serializing intermediate PCM arrays across the Kotlin/Rust boundary.
/// State is [gain_a, gain_b, energy_a, energy_b]. Keep the PCM16 quantization
/// between mixing and enhancement identical to the original two-call pipeline.
#[cfg_attr(not(any(target_os = "android", test)), allow(dead_code))]
pub fn mix_and_enhance_stereo_pcm16_into(
    stereo_pcm: &[u8],
    mono_pcm: &mut [u8],
    sample_rate: f32,
    profile: u8,
    state: &mut [f32; 4],
) -> Option<usize> {
    let frames = stereo_pcm.len() / 4;
    let output_len = frames.checked_mul(2)?;
    if mono_pcm.len() < output_len
        || (profile > 0 && (!sample_rate.is_finite() || state.iter().any(|v| !v.is_finite())))
    {
        return None;
    }
    if frames == 0 {
        return Some(0);
    }
    if profile == 0 {
        // Match Kotlin's arithmetic right shift, including negative odd sums.
        for (input, output) in stereo_pcm.chunks_exact(4).zip(mono_pcm.chunks_exact_mut(2)) {
            let a = i16::from_le_bytes([input[0], input[1]]) as i32;
            let b = i16::from_le_bytes([input[2], input[3]]) as i32;
            output.copy_from_slice(&(((a + b) >> 1) as i16).to_le_bytes());
        }
        return Some(output_len);
    }

    let [mut gain_a, mut gain_b, mut energy_a, mut energy_b] = *state;
    let safe_rate = if sample_rate > 1.0 { sample_rate } else { 48000.0 };
    let mut diff_a = 0i64;
    let mut diff_b = 0i64;
    let mut prev_a = i16::from_le_bytes([stereo_pcm[0], stereo_pcm[1]]) as i32;
    let mut prev_b = i16::from_le_bytes([stereo_pcm[2], stereo_pcm[3]]) as i32;
    for input in stereo_pcm.chunks_exact(4) {
        let a = i16::from_le_bytes([input[0], input[1]]) as i32;
        let b = i16::from_le_bytes([input[2], input[3]]) as i32;
        let da = (a - prev_a) as i64;
        let db = (b - prev_b) as i64;
        diff_a += da * da;
        diff_b += db * db;
        prev_a = a;
        prev_b = b;
    }
    let e = 1.0 - (-(frames as f32 / safe_rate) / 0.2).exp();
    let g = 1.0 - (-1.0 / (safe_rate * 0.01)).exp();
    energy_a += (diff_a as f32 / frames as f32 - energy_a) * e;
    energy_b += (diff_b as f32 / frames as f32 - energy_b) * e;
    let (target_a, target_b) = if energy_a + energy_b > BEAM_SILENCE {
        if energy_a < energy_b * BEAM_RATIO {
            (0.0, 1.0)
        } else if energy_b < energy_a * BEAM_RATIO {
            (1.0, 0.0)
        } else {
            (0.5, 0.5)
        }
    } else {
        (0.5, 0.5)
    };
    for (input, output) in stereo_pcm.chunks_exact(4).zip(mono_pcm.chunks_exact_mut(2)) {
        gain_a += (target_a - gain_a) * g;
        gain_b += (target_b - gain_b) * g;
        let a = i16::from_le_bytes([input[0], input[1]]) as f32;
        let b = i16::from_le_bytes([input[2], input[3]]) as f32;
        let mixed = (a * gain_a + b * gain_b)
            .round()
            .clamp(i16::MIN as f32, i16::MAX as f32) as i16;
        output.copy_from_slice(&mixed.to_le_bytes());
    }
    let (gate_thresh, drive, presence) = match profile {
        1 => (0.012f32, 1.35f32, 0.28f32),
        2 => (0.028f32, 1.15f32, 0.10f32),
        3 => (0.015f32, 1.55f32, 0.22f32),
        _ => (0.010f32, 1.20f32, 0.15f32),
    };
    let mut prev = 0.0f32;
    let mut env = 0.0f32;
    for output in mono_pcm[..output_len].chunks_exact_mut(2) {
        let s = f32::from(i16::from_le_bytes([output[0], output[1]])) / 32768.0;
        env = env * 0.96 + s.abs() * 0.04;
        let gate_gain = if env < gate_thresh { (env / gate_thresh).powi(2) } else { 1.0 };
        let high = s - prev;
        prev = s;
        let limited = ((s + high * presence) * gate_gain * drive).tanh();
        let quant = (limited * 32767.0).round().clamp(i16::MIN as f32, i16::MAX as f32) as i16;
        output.copy_from_slice(&quant.to_le_bytes());
    }
    *state = [gain_a, gain_b, energy_a, energy_b];
    Some(output_len)
}

pub fn mix_stereo_pcm16_to_mono(
    stereo_pcm: &[u8],
    sample_rate: f32,
    mut gain_a: f32,
    mut gain_b: f32,
    mut energy_a: f32,
    mut energy_b: f32,
) -> StereoMixResult {
    let frames = stereo_pcm.len() / 4;
    if frames == 0 {
        return StereoMixResult {
            mono_pcm: Vec::new(),
            gain_a,
            gain_b,
            energy_a,
            energy_b,
        };
    }

    let safe_rate = if sample_rate > 1.0 { sample_rate } else { 48000.0 };
    let mut diff_a: i64 = 0;
    let mut diff_b: i64 = 0;
    let mut prev_a = i16::from_le_bytes([stereo_pcm[0], stereo_pcm[1]]) as i32;
    let mut prev_b = i16::from_le_bytes([stereo_pcm[2], stereo_pcm[3]]) as i32;

    for chunk in stereo_pcm[..frames * 4].chunks_exact(4) {
        let a = i16::from_le_bytes([chunk[0], chunk[1]]) as i32;
        let b = i16::from_le_bytes([chunk[2], chunk[3]]) as i32;
        let da = (a - prev_a) as i64;
        let db = (b - prev_b) as i64;
        diff_a += da * da;
        diff_b += db * db;
        prev_a = a;
        prev_b = b;
    }

    let e = 1.0 - (-(frames as f32 / safe_rate) / 0.2).exp();
    let g = 1.0 - (-1.0 / (safe_rate * 0.01)).exp();
    energy_a += (diff_a as f32 / frames as f32 - energy_a) * e;
    energy_b += (diff_b as f32 / frames as f32 - energy_b) * e;

    let (target_a, target_b) = if energy_a + energy_b > BEAM_SILENCE {
        if energy_a < energy_b * BEAM_RATIO {
            (0.0, 1.0)
        } else if energy_b < energy_a * BEAM_RATIO {
            (1.0, 0.0)
        } else {
            (0.5, 0.5)
        }
    } else {
        (0.5, 0.5)
    };

    let mut mono_pcm = Vec::with_capacity(frames * 2);
    for chunk in stereo_pcm[..frames * 4].chunks_exact(4) {
        gain_a += (target_a - gain_a) * g;
        gain_b += (target_b - gain_b) * g;
        let a = i16::from_le_bytes([chunk[0], chunk[1]]) as f32;
        let b = i16::from_le_bytes([chunk[2], chunk[3]]) as f32;
        let mixed = (a * gain_a + b * gain_b)
            .round()
            .clamp(i16::MIN as f32, i16::MAX as f32) as i16;
        mono_pcm.extend_from_slice(&mixed.to_le_bytes());
    }

    StereoMixResult {
        mono_pcm,
        gain_a,
        gain_b,
        energy_a,
        energy_b,
    }
}

pub fn analyze_pcm_beat(pcm: &[u8], is_float: bool, prev_ema: f32) -> PcmBeatResult {
    let mut samples: usize = 0;
    let mut sum_sq: f64 = 0.0;
    if is_float {
        for chunk in pcm.chunks_exact(4).take(1024) {
            let s = f32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]) as f64;
            sum_sq += s * s;
            samples += 1;
        }
    } else {
        for chunk in pcm.chunks_exact(2).take(1024) {
            let s = (i16::from_le_bytes([chunk[0], chunk[1]]) as f64) / 32768.0;
            sum_sq += s * s;
            samples += 1;
        }
    }
    if samples == 0 {
        return PcmBeatResult {
            beat: 0.0,
            next_ema: prev_ema,
        };
    }
    let rms = (sum_sq / samples as f64).sqrt() as f32;
    let next_ema = prev_ema * 0.85 + rms * 0.15;
    let delta = (rms - next_ema * 0.8).max(0.0);
    let beat = (delta * 3.5).min(1.0);
    PcmBeatResult { beat, next_ema }
}

pub fn enhance_voice_pcm(pcm: &[u8], profile: u8) -> Vec<u8> {
    if profile == 0 || pcm.len() < 2 {
        return pcm.to_vec();
    }
    let samples = pcm.len() / 2;
    let mut out = Vec::with_capacity(samples * 2);
    let (gate_thresh, drive, presence) = match profile {
        1 => (0.012f32, 1.35f32, 0.28f32),
        2 => (0.028f32, 1.15f32, 0.10f32),
        3 => (0.015f32, 1.55f32, 0.22f32),
        _ => (0.010f32, 1.20f32, 0.15f32),
    };
    let mut prev = 0.0f32;
    let mut env = 0.0f32;
    for chunk in pcm.chunks_exact(2) {
        let s = f32::from(i16::from_le_bytes([chunk[0], chunk[1]])) / 32768.0;
        let abs_s = s.abs();
        env = env * 0.96 + abs_s * 0.04;
        let gate_gain = if env < gate_thresh {
            (env / gate_thresh).powi(2)
        } else {
            1.0
        };
        let high = s - prev;
        prev = s;
        let shaped = (s + high * presence) * gate_gain * drive;
        let limited = shaped.tanh();
        let quant = (limited * 32767.0).round().clamp(i16::MIN as f32, i16::MAX as f32) as i16;
        out.extend_from_slice(&quant.to_le_bytes());
    }
    out
}

pub fn encode_telegram_waveform(pcm_i16_bytes: &[u8]) -> Vec<u8> {
    let total_samples = pcm_i16_bytes.len() / 2;
    if total_samples == 0 {
        return Vec::new();
    }
    const BARS: usize = 100;
    let out_bytes = (BARS * 5 + 7) / 8;
    let mut peaks = [0u16; BARS];
    let step = (total_samples as f32 / BARS as f32).max(1.0);
    let mut max_peak = 1u32;

    for (bar, peak_slot) in peaks.iter_mut().enumerate() {
        let start = ((bar as f32) * step).floor() as usize;
        let end = (((bar + 1) as f32) * step).ceil() as usize;
        let clamped_end = end.min(total_samples).max(start + 1);
        let mut peak = 0u16;
        for idx in start..clamped_end {
            let off = idx * 2;
            if off + 1 < pcm_i16_bytes.len() {
                let sample = i16::from_le_bytes([pcm_i16_bytes[off], pcm_i16_bytes[off + 1]]);
                let mag = sample.unsigned_abs();
                if mag > peak {
                    peak = mag;
                }
            }
        }
        *peak_slot = peak;
        if u32::from(peak) > max_peak {
            max_peak = u32::from(peak);
        }
    }

    let mut result = vec![0u8; out_bytes];
    for (i, &peak) in peaks.iter().enumerate() {
        let level = ((u32::from(peak) * 31) / max_peak).min(31) as u8;
        let bit_pos = i * 5;
        let byte_idx = bit_pos / 8;
        let bit_shift = bit_pos % 8;
        result[byte_idx] |= level << bit_shift;
        if bit_shift > 3 && byte_idx + 1 < result.len() {
            result[byte_idx + 1] |= level >> (8 - bit_shift);
        }
    }
    result
}

#[cfg(test)]
mod recording_tests {
    use super::*;

    fn random_pcm(frames: usize, seed: &mut u32) -> Vec<u8> {
        (0..frames * 4).map(|_| {
            *seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
            (*seed >> 24) as u8
        }).collect()
    }

    #[test]
    fn direct_mixer_matches_two_call_pipeline_across_chunks() {
        for rate in [0.0, 1.0, 16000.0, 44100.0, 48000.0, 96000.0] {
            for profile in [1, 2, 3, 4, 255] {
                let mut old_state = [0.5, 0.5, 0.0, 0.0];
                let mut new_state = old_state;
                let mut seed = 123;
                for frames in [1, 2, 3, 127, 1024, 2048, 7] {
                    let input = random_pcm(frames, &mut seed);
                    let mixed = mix_stereo_pcm16_to_mono(
                        &input, rate, old_state[0], old_state[1], old_state[2], old_state[3],
                    );
                    old_state = [mixed.gain_a, mixed.gain_b, mixed.energy_a, mixed.energy_b];
                    let expected = enhance_voice_pcm(&mixed.mono_pcm, profile);
                    let mut output = vec![0xA5; frames * 2 + 7];
                    assert_eq!(mix_and_enhance_stereo_pcm16_into(
                        &input, &mut output, rate, profile, &mut new_state,
                    ), Some(frames * 2));
                    assert_eq!(&output[..frames * 2], expected, "rate={rate}, profile={profile}, frames={frames}");
                    assert_eq!(&output[frames * 2..], &[0xA5; 7]);
                    assert_eq!(new_state, old_state);
                }
            }
        }
    }

    #[test]
    fn direct_mixer_off_matches_kotlin_arithmetic_average() {
        let mut seed = 42;
        let mut input = random_pcm(4096, &mut seed);
        for (a, b) in [(i16::MIN, i16::MIN), (i16::MAX, i16::MAX), (-1, 0), (0, 1), (i16::MIN, i16::MAX)] {
            input.extend_from_slice(&a.to_le_bytes());
            input.extend_from_slice(&b.to_le_bytes());
        }
        input.extend_from_slice(&[1, 2, 3]); // Incomplete trailing stereo frame is ignored.
        let expected: Vec<u8> = input.chunks_exact(4).flat_map(|c| {
            let a = i16::from_le_bytes([c[0], c[1]]) as i32;
            let b = i16::from_le_bytes([c[2], c[3]]) as i32;
            (((a + b) >> 1) as i16).to_le_bytes()
        }).collect();
        let mut output = vec![0; expected.len()];
        let mut state = [0.1, 0.9, 32.0, 64.0];
        let before = state;
        assert_eq!(mix_and_enhance_stereo_pcm16_into(&input, &mut output, 48000.0, 0, &mut state), Some(expected.len()));
        assert_eq!(output, expected);
        assert_eq!(state, before);
    }

    #[test]
    fn direct_mixer_rejects_invalid_input_without_mutation() {
        let input = [0, 1, 2, 3];
        let mut state = [0.5, 0.5, 0.0, 0.0];
        let before = state;
        let mut short = [0xA5];
        assert_eq!(mix_and_enhance_stereo_pcm16_into(&input, &mut short, 48000.0, 1, &mut state), None);
        assert_eq!(short, [0xA5]);
        assert_eq!(state, before);
        for rate in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
            let mut output = [0xA5; 2];
            assert_eq!(mix_and_enhance_stereo_pcm16_into(&input, &mut output, rate, 1, &mut state), None);
            assert_eq!(output, [0xA5; 2]);
            assert_eq!(state, before);
        }
        state[0] = f32::NAN;
        let bits = state.map(f32::to_bits);
        let mut output = [0xA5; 2];
        assert_eq!(mix_and_enhance_stereo_pcm16_into(&input, &mut output, 48000.0, 1, &mut state), None);
        assert_eq!(output, [0xA5; 2]);
        assert_eq!(state.map(f32::to_bits), bits);
        state = before;
        assert_eq!(mix_and_enhance_stereo_pcm16_into(&[], &mut output, 48000.0, 1, &mut state), Some(0));
        assert_eq!(output, [0xA5; 2]);
        assert_eq!(state, before);
    }
}
