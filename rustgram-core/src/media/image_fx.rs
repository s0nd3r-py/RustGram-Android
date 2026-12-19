use crate::error::{RustGramError, RustResult};

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustImagePalette {
    pub dominant_argb: u32,
    pub accent_argb: u32,
    pub is_dark: bool,
}

fn validate_rgba(len: usize, width: u32, height: u32) -> RustResult<(usize, usize)> {
    let w = width as usize;
    let h = height as usize;
    if w == 0 || h == 0 {
        return Err(RustGramError::InvalidArgument {
            reason: "Image width and height must be non-zero".to_string(),
        });
    }
    let expected = w.checked_mul(h).and_then(|px| px.checked_mul(4)).ok_or_else(|| {
        RustGramError::InvalidArgument {
            reason: "Image dimension overflow".to_string(),
        }
    })?;
    if len != expected {
        return Err(RustGramError::InvalidArgument {
            reason: format!("Expected {} RGBA bytes, got {}", expected, len),
        });
    }
    Ok((w, h))
}

pub fn stack_blur_rgba_strided_in_place(
    rgba: &mut [u8],
    width: u32,
    height: u32,
    stride_bytes: usize,
    radius: u32,
) -> RustResult<()> {
    crate::bitmap_blur::blur_rgba_in_place(rgba, width, height, stride_bytes, radius)
        .map_err(|reason| RustGramError::InvalidArgument { reason: reason.to_string() })
}

pub fn stack_blur_rgba(
    mut rgba: Vec<u8>,
    width: u32,
    height: u32,
    radius: u32,
) -> RustResult<Vec<u8>> {
    let (w, _h) = validate_rgba(rgba.len(), width, height)?;
    stack_blur_rgba_strided_in_place(&mut rgba, width, height, w * 4, radius)?;
    Ok(rgba)
}

pub fn average_color_rgba_strided(
    rgba: &[u8],
    width: u32,
    height: u32,
    stride_bytes: usize,
    left: i32,
    top: i32,
    right: i32,
    bottom: i32,
) -> u32 {
    let w = width as i32;
    let h = height as i32;
    if w <= 0 || h <= 0 || stride_bytes < (w as usize) * 4 {
        return 0xFF00_0000;
    }
    let l = left.clamp(0, w - 1) as usize;
    let t = top.clamp(0, h - 1) as usize;
    let r = right.clamp(l as i32 + 1, w) as usize;
    let b = bottom.clamp(t as i32 + 1, h) as usize;
    let step_x = ((r - l) / 24).max(1);
    let step_y = ((b - t) / 24).max(1);
    let mut acc_r = 0u64;
    let mut acc_g = 0u64;
    let mut acc_b = 0u64;
    let mut count = 0u64;
    let mut y = t;
    while y < b {
        let row = y * stride_bytes;
        let mut x = l;
        while x < r {
            let idx = row + x * 4;
            if idx + 3 < rgba.len() {
                acc_r += u64::from(rgba[idx]);
                acc_g += u64::from(rgba[idx + 1]);
                acc_b += u64::from(rgba[idx + 2]);
                count += 1;
            }
            x += step_x;
        }
        y += step_y;
    }
    if count == 0 {
        return 0xFF00_0000;
    }
    let ar = (acc_r / count) as u32;
    let ag = (acc_g / count) as u32;
    let ab = (acc_b / count) as u32;
    0xFF00_0000 | (ar << 16) | (ag << 8) | ab
}

pub fn extract_palette_accent(
    rgba: &[u8],
    width: u32,
    height: u32,
) -> RustResult<RustImagePalette> {
    let (w, h) = validate_rgba(rgba.len(), width, height)?;
    let total_px = w * h;
    let step = (total_px / 1024).max(1);
    let mut sum_r = 0u64;
    let mut sum_g = 0u64;
    let mut sum_b = 0u64;
    let mut count = 0u64;
    let mut best_sat_score = -1.0f32;
    let mut accent_argb = 0xFF0A_84FFu32;

    let mut i = 0usize;
    while i < total_px {
        let idx = i * 4;
        let r = rgba[idx];
        let g = rgba[idx + 1];
        let b = rgba[idx + 2];
        let a = rgba[idx + 3];
        if a >= 32 {
            sum_r += u64::from(r);
            sum_g += u64::from(g);
            sum_b += u64::from(b);
            count += 1;

            let max_c = r.max(g).max(b) as f32;
            let min_c = r.min(g).min(b) as f32;
            let sat = if max_c > 0.0 { (max_c - min_c) / max_c } else { 0.0 };
            let val = max_c / 255.0;
            let score = sat * val;
            if score > best_sat_score {
                best_sat_score = score;
                accent_argb = 0xFF00_0000
                    | (u32::from(r) << 16)
                    | (u32::from(g) << 8)
                    | u32::from(b);
            }
        }
        i += step;
    }

    if count == 0 {
        return Ok(RustImagePalette {
            dominant_argb: 0xFF18_1825,
            accent_argb,
            is_dark: true,
        });
    }

    let avg_r = (sum_r / count) as u32;
    let avg_g = (sum_g / count) as u32;
    let avg_b = (sum_b / count) as u32;
    let dominant_argb = 0xFF00_0000 | (avg_r << 16) | (avg_g << 8) | avg_b;
    let lum = (0.2126 * avg_r as f32 + 0.7152 * avg_g as f32 + 0.0722 * avg_b as f32) / 255.0;
    Ok(RustImagePalette {
        dominant_argb,
        accent_argb,
        is_dark: lum < 0.5,
    })
}

// One output may contain at most 4096 * 4096 RGBA8 pixels (64 MiB). This
// accommodates a 4K square while bounding transient image work on mobile.
// Source storage and any UniFFI copies are additional to this allocation budget.
const MAX_DOWNSCALE_OUTPUT_BYTES: usize = 64 * 1024 * 1024;

fn downscale_output_len(width: u32, height: u32) -> RustResult<usize> {
    if width == 0 || height == 0 {
        return Err(RustGramError::InvalidArgument {
            reason: "Target dimensions must be non-zero".to_string(),
        });
    }
    let len = (width as usize).checked_mul(height as usize)
        .and_then(|pixels| pixels.checked_mul(4))
        .ok_or_else(|| RustGramError::InvalidArgument {
            reason: "Output image dimension overflow".to_string(),
        })?;
    if len > isize::MAX as usize || len > MAX_DOWNSCALE_OUTPUT_BYTES {
        return Err(RustGramError::InvalidArgument {
            reason: "Output image exceeds the 64 MiB allocation budget".to_string(),
        });
    }
    Ok(len)
}

/// Bilinear RGBA8 resampling with a 64 MiB output budget and fallible reservation.
pub fn downscale_rgba_bilinear(
    rgba: &[u8],
    src_w: u32,
    src_h: u32,
    dst_w: u32,
    dst_h: u32,
) -> RustResult<Vec<u8>> {
    let (sw, sh) = validate_rgba(rgba.len(), src_w, src_h)?;
    let out_len = downscale_output_len(dst_w, dst_h)?;
    let dw = dst_w as usize;
    let dh = dst_h as usize;
    let mut out = Vec::new();
    out.try_reserve_exact(out_len).map_err(|_| RustGramError::InvalidArgument {
        reason: "Unable to reserve output image storage".to_string(),
    })?;
    // Reservation succeeded, so zero-initializing these bytes cannot allocate.
    out.resize(out_len, 0u8);

    for dy in 0..dh {
        let sy_f = ((dy as f32 + 0.5) * sh as f32 / dh as f32 - 0.5).clamp(0.0, (sh - 1) as f32);
        let y0 = sy_f.floor() as usize;
        let y1 = (y0 + 1).min(sh - 1);
        let wy = sy_f - y0 as f32;

        for dx in 0..dw {
            let sx_f = ((dx as f32 + 0.5) * sw as f32 / dw as f32 - 0.5).clamp(0.0, (sw - 1) as f32);
            let x0 = sx_f.floor() as usize;
            let x1 = (x0 + 1).min(sw - 1);
            let wx = sx_f - x0 as f32;

            let idx00 = (y0 * sw + x0) * 4;
            let idx10 = (y0 * sw + x1) * 4;
            let idx01 = (y1 * sw + x0) * 4;
            let idx11 = (y1 * sw + x1) * 4;
            let dst_idx = (dy * dw + dx) * 4;

            for c in 0..4 {
                let top = rgba[idx00 + c] as f32 * (1.0 - wx) + rgba[idx10 + c] as f32 * wx;
                let bot = rgba[idx01 + c] as f32 * (1.0 - wx) + rgba[idx11 + c] as f32 * wx;
                let val = (top * (1.0 - wy) + bot * wy).round().clamp(0.0, 255.0) as u8;
                out[dst_idx + c] = val;
            }
        }
    }

    Ok(out)
}

pub fn directional_motion_blur_rgba(
    rgba: &[u8],
    width: u32,
    height: u32,
    vx: f32,
    vy: f32,
    intensity: f32,
) -> RustResult<Vec<u8>> {
    use rayon::prelude::*;
    let (w, h) = validate_rgba(rgba.len(), width, height)?;
    let strength = intensity.clamp(0.0, 1.0);
    if strength <= 0.01 || (vx.abs() < 0.05 && vy.abs() < 0.05) {
        return Ok(rgba.to_vec());
    }
    let mag = (vx * vx + vy * vy).sqrt().max(0.001);
    let dx = (vx / mag) * strength * 14.0;
    let dy = (vy / mag) * strength * 14.0;
    let taps: usize = ((strength * 8.0).round() as usize).clamp(3, 9);
    let stride = w * 4;
    let mut out = vec![0u8; rgba.len()];

    out.par_chunks_mut(stride).enumerate().for_each(|(y, row_out)| {
        for x in 0..w {
            let mut acc_r = 0.0f32;
            let mut acc_g = 0.0f32;
            let mut acc_b = 0.0f32;
            let mut acc_a = 0.0f32;
            let mut weight_sum = 0.0f32;
            for t in 0..taps {
                let frac = (t as f32 / (taps - 1).max(1) as f32) - 0.5;
                let sx = (x as f32 + dx * frac).round().clamp(0.0, (w - 1) as f32) as usize;
                let sy = (y as f32 + dy * frac).round().clamp(0.0, (h - 1) as f32) as usize;
                let weight = 1.0 - (frac.abs() * 0.6);
                let idx = sy * stride + sx * 4;
                acc_r += f32::from(rgba[idx]) * weight;
                acc_g += f32::from(rgba[idx + 1]) * weight;
                acc_b += f32::from(rgba[idx + 2]) * weight;
                acc_a += f32::from(rgba[idx + 3]) * weight;
                weight_sum += weight;
            }
            let out_idx = x * 4;
            row_out[out_idx] = (acc_r / weight_sum).clamp(0.0, 255.0) as u8;
            row_out[out_idx + 1] = (acc_g / weight_sum).clamp(0.0, 255.0) as u8;
            row_out[out_idx + 2] = (acc_b / weight_sum).clamp(0.0, 255.0) as u8;
            row_out[out_idx + 3] = (acc_a / weight_sum).clamp(0.0, 255.0) as u8;
        }
    });

    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn downscale_rejects_output_budget_and_layout_overflow_before_allocation() {
        // Check the exact budget edge without allocating a 64 MiB test image.
        assert_eq!(downscale_output_len(4096, 4096).unwrap(), 64 * 1024 * 1024);
        assert!(downscale_output_len(4097, 4096).is_err());
        for (width, height) in [(0, 1), (1, 0), (u32::MAX, u32::MAX), (1 << 29, 1)] {
            assert!(matches!(
                downscale_rgba_bilinear(&[1, 2, 3, 255], 1, 1, width, height),
                Err(RustGramError::InvalidArgument { .. })
            ));
        }
    }

    #[test]
    fn downscale_preserves_identity_and_bilinear_center_sample() {
        let pixel = [18, 52, 86, 255];
        assert_eq!(downscale_rgba_bilinear(&pixel, 1, 1, 1, 1).unwrap(), pixel);
        let square = [
            0, 0, 0, 255, 64, 64, 64, 255,
            128, 128, 128, 255, 64, 64, 64, 255,
        ];
        assert_eq!(downscale_rgba_bilinear(&square, 2, 2, 1, 1).unwrap(), [64, 64, 64, 255]);
    }
}
