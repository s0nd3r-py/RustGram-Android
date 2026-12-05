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
    let w = width as usize;
    let h = height as usize;
    if w == 0 || h == 0 || stride_bytes < w * 4 {
        return Err(RustGramError::InvalidArgument {
            reason: "Invalid strided RGBA dimensions".to_string(),
        });
    }
    let min_len = (h - 1).saturating_mul(stride_bytes).saturating_add(w * 4);
    if rgba.len() < min_len {
        return Err(RustGramError::InvalidArgument {
            reason: "Buffer smaller than strided image size".to_string(),
        });
    }
    let r = (radius as usize).clamp(1, 64);
    if w < 2 || h < 2 {
        return Ok(());
    }
    let div = r * 2 + 1;
    let tight_stride = w * 4;
    let mut temp = vec![0u8; h * tight_stride];

    for y in 0..h {
        let row_offset = y * stride_bytes;
        let out_row = y * tight_stride;
        let mut sum_r = 0u32;
        let mut sum_g = 0u32;
        let mut sum_b = 0u32;
        let mut sum_a = 0u32;
        for i in -(r as isize)..=(r as isize) {
            let sx = i.clamp(0, (w - 1) as isize) as usize;
            let idx = row_offset + sx * 4;
            sum_r += u32::from(rgba[idx]);
            sum_g += u32::from(rgba[idx + 1]);
            sum_b += u32::from(rgba[idx + 2]);
            sum_a += u32::from(rgba[idx + 3]);
        }
        for x in 0..w {
            let out_idx = out_row + x * 4;
            temp[out_idx] = (sum_r / div as u32) as u8;
            temp[out_idx + 1] = (sum_g / div as u32) as u8;
            temp[out_idx + 2] = (sum_b / div as u32) as u8;
            temp[out_idx + 3] = (sum_a / div as u32) as u8;

            let remove_x = (x as isize - r as isize).max(0) as usize;
            let add_x = (x + r + 1).min(w - 1);
            let rem_idx = row_offset + remove_x * 4;
            let add_idx = row_offset + add_x * 4;
            sum_r = sum_r + u32::from(rgba[add_idx]) - u32::from(rgba[rem_idx]);
            sum_g = sum_g + u32::from(rgba[add_idx + 1]) - u32::from(rgba[rem_idx + 1]);
            sum_b = sum_b + u32::from(rgba[add_idx + 2]) - u32::from(rgba[rem_idx + 2]);
            sum_a = sum_a + u32::from(rgba[add_idx + 3]) - u32::from(rgba[rem_idx + 3]);
        }
    }

    for x in 0..w {
        let mut sum_r = 0u32;
        let mut sum_g = 0u32;
        let mut sum_b = 0u32;
        let mut sum_a = 0u32;
        for i in -(r as isize)..=(r as isize) {
            let sy = i.clamp(0, (h - 1) as isize) as usize;
            let idx = sy * tight_stride + x * 4;
            sum_r += u32::from(temp[idx]);
            sum_g += u32::from(temp[idx + 1]);
            sum_b += u32::from(temp[idx + 2]);
            sum_a += u32::from(temp[idx + 3]);
        }
        for y in 0..h {
            let out_idx = y * stride_bytes + x * 4;
            rgba[out_idx] = (sum_r / div as u32) as u8;
            rgba[out_idx + 1] = (sum_g / div as u32) as u8;
            rgba[out_idx + 2] = (sum_b / div as u32) as u8;
            rgba[out_idx + 3] = (sum_a / div as u32) as u8;

            let remove_y = (y as isize - r as isize).max(0) as usize;
            let add_y = (y + r + 1).min(h - 1);
            let rem_idx = remove_y * tight_stride + x * 4;
            let add_idx = add_y * tight_stride + x * 4;
            sum_r = sum_r + u32::from(temp[add_idx]) - u32::from(temp[rem_idx]);
            sum_g = sum_g + u32::from(temp[add_idx + 1]) - u32::from(temp[rem_idx + 1]);
            sum_b = sum_b + u32::from(temp[add_idx + 2]) - u32::from(temp[rem_idx + 2]);
            sum_a = sum_a + u32::from(temp[add_idx + 3]) - u32::from(temp[rem_idx + 3]);
        }
    }

    Ok(())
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

pub fn downscale_rgba_bilinear(
    rgba: &[u8],
    src_w: u32,
    src_h: u32,
    dst_w: u32,
    dst_h: u32,
) -> RustResult<Vec<u8>> {
    let (sw, sh) = validate_rgba(rgba.len(), src_w, src_h)?;
    let dw = dst_w as usize;
    let dh = dst_h as usize;
    if dw == 0 || dh == 0 {
        return Err(RustGramError::InvalidArgument {
            reason: "Target dimensions must be non-zero".to_string(),
        });
    }
    let out_len = dw.checked_mul(dh).and_then(|px| px.checked_mul(4)).ok_or_else(|| {
        RustGramError::InvalidArgument {
            reason: "Output image dimension overflow".to_string(),
        }
    })?;
    let mut out = vec![0u8; out_len];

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
