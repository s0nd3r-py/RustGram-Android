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
