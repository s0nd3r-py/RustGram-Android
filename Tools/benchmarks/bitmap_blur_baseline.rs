// Frozen from image_fx.rs at dfa9435 for comparative host benchmarks.
// Allocation and the original column-strided vertical pass are intentional.
use crate::{RustGramError, RustResult};

pub fn baseline(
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
