//! Dominant banner gradient extraction and adaptive resize utilities in Rust.

use crate::image_fx::downscale_rgba_bilinear;

pub fn extract_banner_gradient_from_rgba(rgba: &[u8], width: u32, height: u32) -> (String, String) {
    let total_pixels = (width as usize).saturating_mul(height as usize);
    if width == 0 || height == 0 || rgba.len() < total_pixels.saturating_mul(4) {
        return ("#2C6FB8".to_string(), "#163B66".to_string());
    }

    let step = (total_pixels / 400).max(1);
    let mut sum_r: u64 = 0;
    let mut sum_g: u64 = 0;
    let mut sum_b: u64 = 0;
    let mut count: u64 = 0;

    let mut idx = 0usize;
    while idx < total_pixels {
        let base = idx * 4;
        let a = rgba[base + 3];
        if a > 32 {
            sum_r += rgba[base] as u64;
            sum_g += rgba[base + 1] as u64;
            sum_b += rgba[base + 2] as u64;
            count += 1;
        }
        idx += step;
    }

    if count == 0 {
        return ("#2C6FB8".to_string(), "#163B66".to_string());
    }

    let r0 = (sum_r / count) as f32;
    let g0 = (sum_g / count) as f32;
    let b0 = (sum_b / count) as f32;

    // Top stop: slightly brighter & saturated; Bottom stop: rich darker backdrop for smooth fade.
    let c1 = format!(
        "#{:02X}{:02X}{:02X}",
        (r0 * 1.08).clamp(24.0, 232.0) as u8,
        (g0 * 1.08).clamp(24.0, 232.0) as u8,
        (b0 * 1.10).clamp(24.0, 236.0) as u8
    );
    let c2 = format!(
        "#{:02X}{:02X}{:02X}",
        (r0 * 0.56).clamp(12.0, 148.0) as u8,
        (g0 * 0.56).clamp(12.0, 148.0) as u8,
        (b0 * 0.62).clamp(16.0, 160.0) as u8
    );
    (c1, c2)
}

pub fn compute_banner_fit_dimensions(src_w: u32, src_h: u32) -> (u32, u32) {
    let max_w = 1280u32;
    let max_h = 540u32;
    if src_w == 0 || src_h == 0 {
        return (max_w, max_h);
    }
    let scale = (max_w as f32 / src_w as f32).min(max_h as f32 / src_h as f32).min(1.0);
    let dst_w = ((src_w as f32 * scale).round() as u32).max(16);
    let dst_h = ((src_h as f32 * scale).round() as u32).max(16);
    (dst_w, dst_h)
}

#[allow(dead_code)]
pub fn resize_banner_rgba(rgba: &[u8], src_w: u32, src_h: u32) -> (u32, u32, Vec<u8>) {
    let (dst_w, dst_h) = compute_banner_fit_dimensions(src_w, src_h);
    if dst_w == src_w && dst_h == src_h {
        return (src_w, src_h, rgba.to_vec());
    }
    let out = downscale_rgba_bilinear(rgba, src_w, src_h, dst_w, dst_h).unwrap_or_else(|_| rgba.to_vec());
    (dst_w, dst_h, out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gradient_extraction_and_resize_fit_bounds() {
        let mut rgba = vec![0u8; 32 * 32 * 4];
        for px in rgba.chunks_exact_mut(4) {
            px[0] = 60;
            px[1] = 150;
            px[2] = 240;
            px[3] = 255;
        }
        let (c1, c2) = extract_banner_gradient_from_rgba(&rgba, 32, 32);
        assert!(c1.starts_with('#') && c1.len() == 7);
        assert!(c2.starts_with('#') && c2.len() == 7);
        assert_ne!(c1, c2);

        let (rw, rh) = compute_banner_fit_dimensions(2560, 1440);
        assert!(rw <= 1280 && rh <= 540);
    }
}
