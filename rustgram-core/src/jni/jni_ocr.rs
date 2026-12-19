//! JNI replacement for `fast-edge.cpp`, `genann.c`, and `secureid_ocr.cpp`.
//!
//! Exports all `Java_org_telegram_messenger_MrzRecognizer_*` native routines in
//! pure Rust with iterative Canny edge detection (zero stack overflow risk),
//! Hough line intersection, 120x120 Otsu character segmentation, cached MLP
//! weights via `OnceLock`, and fixed-point NV12-to-RGBA decoding.

use rayon::prelude::*;
use std::sync::OnceLock;

#[cfg(target_os = "android")]
use crate::jni_image::{
    LockedBitmap, ANDROID_BITMAP_FORMAT_A_8, ANDROID_BITMAP_FORMAT_RGBA_8888,
};
#[cfg(target_os = "android")]
use jni::objects::{JByteArray, JClass, JObject, JValue};
#[cfg(target_os = "android")]
use jni::sys::{jint, jintArray, jobjectArray, jstring};
#[cfg(target_os = "android")]
use jni::JNIEnv;

const LOW_THRESHOLD_PERCENTAGE: f64 = 0.8;
const HIGH_THRESHOLD_PERCENTAGE: f64 = 0.10;
const MRZ_ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890<";
const GENANN_INPUTS: usize = 150;
const GENANN_HIDDEN: usize = 90;
const GENANN_OUTPUTS: usize = 37;
const GENANN_TOTAL_WEIGHTS: usize =
    (GENANN_INPUTS + 1) * GENANN_HIDDEN + (GENANN_HIDDEN + 1) * GENANN_OUTPUTS;

#[cfg(target_os = "android")]
#[repr(C)]
struct AAssetManager {
    _unused: [u8; 0],
}

#[cfg(target_os = "android")]
#[repr(C)]
struct AAsset {
    _unused: [u8; 0],
}

#[cfg(target_os = "android")]
const AASSET_MODE_STREAMING: i32 = 3;

#[cfg(target_os = "android")]
extern "C" {
    fn AAssetManager_fromJava(
        env: *mut jni::sys::JNIEnv,
        asset_manager: jni::sys::jobject,
    ) -> *mut AAssetManager;
    fn AAssetManager_open(
        mgr: *mut AAssetManager,
        filename: *const std::ffi::c_char,
        mode: i32,
    ) -> *mut AAsset;
    fn AAsset_read(
        asset: *mut AAsset,
        buf: *mut std::ffi::c_void,
        count: usize,
    ) -> i32;
    fn AAsset_close(asset: *mut AAsset);
}

#[inline(always)]
fn calc_gradient_sobel(width: usize, height: usize, img_in: &[u8], g: &mut [i32], dir: &mut [u8]) {
    if width <= 6 || height <= 6 {
        return;
    }
    for y in 3..(height - 3) {
        let row = y * width;
        for x in 3..(width - 3) {
            let idx = row + x;
            let gx = 2 * img_in[idx + 1] as i32
                + img_in[idx - width + 1] as i32
                + img_in[idx + width + 1] as i32
                - 2 * img_in[idx - 1] as i32
                - img_in[idx - width - 1] as i32
                - img_in[idx + width - 1] as i32;
            let gy = 2 * img_in[idx - width] as i32
                + img_in[idx - width + 1] as i32
                + img_in[idx - width - 1] as i32
                - 2 * img_in[idx + width] as i32
                - img_in[idx + width + 1] as i32
                - img_in[idx + width - 1] as i32;

            g[idx] = ((gx as f64) * (gx as f64) + (gy as f64) * (gy as f64)).sqrt() as i32;
            dir[idx] = if gx == 0 {
                2
            } else {
                let g_div = gy as f32 / gx as f32;
                if g_div < 0.0 {
                    if g_div < -2.41421356237 {
                        0
                    } else if g_div < -0.414213562373 {
                        1
                    } else {
                        2
                    }
                } else if g_div > 2.41421356237 {
                    0
                } else if g_div > 0.414213562373 {
                    3
                } else {
                    2
                }
            };
        }
    }
}

#[inline(always)]
fn non_max_suppression(width: usize, height: usize, img_out: &mut [u8], g: &[i32], dir: &[u8]) {
    if width < 3 || height < 3 {
        return;
    }
    for y in 1..(height - 1) {
        let row = y * width;
        for x in 1..(width - 1) {
            let idx = row + x;
            let center = g[idx];
            let keep = match dir[idx] {
                0 => center > g[idx - width] && center > g[idx + width],
                1 => center > g[idx - width - 1] && center > g[idx + width + 1],
                2 => center > g[idx - 1] && center > g[idx + 1],
                3 => center > g[idx - width + 1] && center > g[idx + width - 1],
                _ => false,
            };
            img_out[idx] = if keep { center.min(255) as u8 } else { 0 };
        }
    }
}

fn estimate_threshold(img: &[u8]) -> (u8, u8) {
    let mut histogram = [0usize; 256];
    for &b in img {
        histogram[b as usize] += 1;
    }
    let non_zero = img.len().saturating_sub(histogram[0]);
    let pixels = ((non_zero as f64) * HIGH_THRESHOLD_PERCENTAGE) as usize;
    let mut high_cutoff = 0usize;
    let mut i = 255isize;
    while high_cutoff < pixels && i >= 0 {
        high_cutoff += histogram[i as usize];
        i -= 1;
    }
    let high = i.clamp(1, 255) as usize;

    let mut min_bin = 1usize;
    while min_bin < 255 && histogram[min_bin] == 0 {
        min_bin += 1;
    }
    let low = (((high + min_bin) as f64) * LOW_THRESHOLD_PERCENTAGE).clamp(1.0, 255.0) as u8;
    (high as u8, low)
}

fn hysteresis(width: usize, height: usize, high: u8, low: u8, img_in: &[u8], img_out: &mut [u8]) {
    img_out.fill(0);
    let mut stack: Vec<(usize, usize)> = Vec::with_capacity(1024);

    for y in 0..height {
        for x in 0..width {
            let idx = y * width + x;
            if img_in[idx] >= high && img_out[idx] == 0 {
                img_out[idx] = 0xFF;
                stack.push((x, y));
                while let Some((cx, cy)) = stack.pop() {
                    let y0 = cy.saturating_sub(1);
                    let y1 = (cy + 1).min(height - 1);
                    let x0 = cx.saturating_sub(1);
                    let x1 = (cx + 1).min(width - 1);
                    for ny in y0..=y1 {
                        for nx in x0..=x1 {
                            if ny == cy && nx == cx {
                                continue;
                            }
                            let nidx = ny * width + nx;
                            if img_out[nidx] == 0 && img_in[nidx] >= low {
                                img_out[nidx] = 0xFF;
                                stack.push((nx, ny));
                            }
                        }
                    }
                }
            }
        }
    }
}

/// Fast Canny edge detector matching `ocr::canny_edge_detect` in `fast-edge.cpp`.
pub(crate) fn canny_edge_detect(width: usize, height: usize, img_in: &[u8], img_out: &mut [u8]) {
    let total = width.saturating_mul(height);
    if total == 0 || img_in.len() < total || img_out.len() < total {
        return;
    }
    let mut g = vec![0i32; total];
    let mut dir = vec![0u8; total];
    let mut scratch = vec![0u8; total];
    calc_gradient_sobel(width, height, img_in, &mut g, &mut dir);
    non_max_suppression(width, height, &mut scratch, &g, &dir);
    let (high, low) = estimate_threshold(&scratch);
    hysteresis(width, height, high, low, &scratch, img_out);
}

#[derive(Clone, Copy, Debug)]
struct HoughLine {
    theta: f64,
    r: f64,
}

fn detect_lines(width: usize, height: usize, img: &[u8], threshold: i32) -> Vec<HoughLine> {
    const NEIGHBOURHOOD_SIZE: isize = 4;
    const MAX_THETA: usize = 180;
    let theta_step = std::f64::consts::PI / MAX_THETA as f64;
    let hough_height = ((2.0f64.sqrt() * (height.max(width) as f64)) as isize) / 2;
    let double_height = (2 * hough_height) as usize;
    if hough_height <= 0 || double_height == 0 {
        return Vec::new();
    }

    let mut sin_cache = [0.0f64; MAX_THETA];
    let mut cos_cache = [0.0f64; MAX_THETA];
    for t in 0..MAX_THETA {
        let theta = (t as f64) * theta_step;
        (sin_cache[t], cos_cache[t]) = theta.sin_cos();
    }

    let mut hough = vec![0i32; MAX_THETA * double_height];
    let center_x = (width as isize) / 2;
    let center_y = (height as isize) / 2;
    let mut num_points = 0usize;

    for x in 0..width {
        let dx = (x as isize - center_x) as f64;
        for y in 0..height {
            if img[y * width + x] != 0 {
                let dy = (y as isize - center_y) as f64;
                for t in 0..MAX_THETA {
                    let r = ((dx * cos_cache[t]) + (dy * sin_cache[t])) as isize + hough_height;
                    if r >= 0 && (r as usize) < double_height {
                        hough[t * double_height + r as usize] += 1;
                    }
                }
                num_points += 1;
            }
        }
    }

    let mut lines = Vec::new();
    if num_points == 0 {
        return lines;
    }

    for t in 0..MAX_THETA {
        let mut r = NEIGHBOURHOOD_SIZE;
        while r < (double_height as isize - NEIGHBOURHOOD_SIZE) {
            let peak = hough[t * double_height + r as usize];
            if peak > threshold {
                let mut is_local_max = true;
                'search: for dx in -NEIGHBOURHOOD_SIZE..=NEIGHBOURHOOD_SIZE {
                    for dy in -NEIGHBOURHOOD_SIZE..=NEIGHBOURHOOD_SIZE {
                        let mut dt = (t as isize) + dx;
                        if dt < 0 {
                            dt += MAX_THETA as isize;
                        } else if dt >= MAX_THETA as isize {
                            dt -= MAX_THETA as isize;
                        }
                        let dr = (r + dy) as usize;
                        if hough[(dt as usize) * double_height + dr] > peak {
                            is_local_max = false;
                            break 'search;
                        }
                    }
                }
                if is_local_max {
                    lines.push(HoughLine {
                        theta: (t as f64) * theta_step,
                        r: (r - hough_height) as f64,
                    });
                }
            }
            r += 1;
        }
    }

    lines
}

/// Pure-Rust MRZ corner finder matching `MrzRecognizer.findCornerPoints`.
pub(crate) fn find_corner_points_rgba(
    width: usize,
    height: usize,
    stride: usize,
    pixels: &[u8],
) -> Option<[i32; 8]> {
    if width == 0 || height == 0 || stride < width * 4 || pixels.len() < height * stride {
        return None;
    }
    let mut gray = vec![0u8; width * height];
    for y in 0..height {
        let row = &pixels[y * stride..y * stride + width * 4];
        let out_row = &mut gray[y * width..(y + 1) * width];
        for (px, dst) in row.chunks_exact(4).zip(out_row.iter_mut()) {
            *dst = (((px[0] as u32) + (px[1] as u32) + (px[2] as u32)) / 3) as u8;
        }
    }

    let mut edges = vec![0u8; width * height];
    canny_edge_detect(width, height, &gray, &mut edges);
    let lines = detect_lines(width, height, &edges, 100);

    let pi = std::f64::consts::PI;
    let mut parallel_groups: [Vec<HoughLine>; 36] = std::array::from_fn(|_| Vec::new());
    let mut left: Option<HoughLine> = None;
    let mut right: Option<HoughLine> = None;

    for l in lines {
        let is_horiz = l.theta > pi * 0.4 && l.theta < pi * 0.6;
        let is_vert = l.theta < pi * 0.1 || l.theta > pi * 0.9;
        if !is_horiz && !is_vert {
            continue;
        }
        if is_vert && (l.r as i32).abs() < (height as i32) / 4 {
            continue;
        }
        if is_vert {
            let rk = if l.theta < 0.5 { 1.0 } else { -1.0 };
            if left.map_or(true, |cur| cur.r > l.r * rk) {
                left = Some(l);
            }
            if right.map_or(true, |cur| cur.r < l.r * rk) {
                right = Some(l);
            }
        }
        let bin = ((l.theta / pi) * 36.0).floor().clamp(0.0, 35.0) as usize;
        parallel_groups[bin].push(l);
    }

    let largest_group = parallel_groups
        .iter()
        .max_by_key(|g| g.len())?;

    let mut top: Option<HoughLine> = None;
    let mut bottom: Option<HoughLine> = None;
    for &l in largest_group {
        if width > height {
            if top.map_or(true, |cur| cur.r > l.r) {
                top = Some(l);
            }
        } else if top.map_or(true, |cur| l.r.abs() < cur.r.abs()) {
            top = Some(l);
        }
        if bottom.map_or(true, |cur| cur.r < l.r) {
            bottom = Some(l);
        }
    }

    let (top, bottom, left, right) = (top?, bottom?, left?, right?);
    if !(bottom.theta > 1.65 || bottom.theta < 1.55) {
        return None;
    }

    let mut points = [0i32; 8];
    let mut found_tl = false;
    let mut found_tr = false;
    let mut found_bl = false;
    let mut found_br = false;

    let cx = width as f64 / 2.0;
    let cy = height as f64 / 2.0;
    let (lt_sin, lt_cos) = left.theta.sin_cos();
    let (rt_sin, rt_cos) = right.theta.sin_cos();
    let (tt_sin, tt_cos) = top.theta.sin_cos();
    let (bt_sin, bt_cos) = bottom.theta.sin_cos();

    let h_i32 = height as i32;
    for y in -(h_i32 / 4)..h_i32 {
        let yf = y as f64;
        if !found_tl {
            let lx = (((left.r - ((yf - cy) * lt_sin)) / lt_cos) + cx) as i32;
            let ty = (((top.r - ((lx as f64 - cx) * tt_cos)) / tt_sin) + cy) as i32;
            if ty == y {
                points[0] = lx;
                points[1] = y;
                found_tl = true;
                if found_tr {
                    break;
                }
            }
        }
        if !found_tr {
            let rx = (((right.r - ((yf - cy) * rt_sin)) / rt_cos) + cx) as i32;
            let ty = (((top.r - ((rx as f64 - cx) * tt_cos)) / tt_sin) + cy) as i32;
            if ty == y {
                points[2] = rx;
                points[3] = y;
                found_tr = true;
                if found_tl {
                    break;
                }
            }
        }
    }

    for y in (0..=(h_i32 + h_i32 / 3)).rev() {
        let yf = y as f64;
        if !found_bl {
            let lx = (((left.r - ((yf - cy) * lt_sin)) / lt_cos) + cx) as i32;
            let by = (((bottom.r - ((lx as f64 - cx) * bt_cos)) / bt_sin) + cy) as i32;
            if by == y {
                points[4] = lx;
                points[5] = y;
                found_bl = true;
                if found_br {
                    break;
                }
            }
        }
        if !found_br {
            let rx = (((right.r - ((yf - cy) * rt_sin)) / rt_cos) + cx) as i32;
            let by = (((bottom.r - ((rx as f64 - cx) * bt_cos)) / bt_sin) + cy) as i32;
            if by == y {
                points[6] = rx;
                points[7] = y;
                found_br = true;
                if found_bl {
                    break;
                }
            }
        }
    }

    if found_tl && found_tr && found_bl && found_br {
        Some(points)
    } else {
        None
    }
}

#[inline(always)]
fn binarize_bitmap_part(
    in_px: &[u8],
    out_px: &mut [u8],
    x0: usize,
    y0: usize,
    part_w: usize,
    part_h: usize,
    in_stride: usize,
    out_stride: usize,
) {
    let mut histogram = [0u32; 256];
    let mut intensity_sum = 0u64;
    for y in 0..part_h {
        let s_row = &in_px[(y0 + y) * in_stride + x0 * 4..];
        let d_row = &mut out_px[(y0 + y) * out_stride + x0..];
        for x in 0..part_w {
            let sp = x * 4;
            let l = (((s_row[sp] as u32) + (s_row[sp + 1] as u32) + (s_row[sp + 2] as u32)) / 3)
                as usize;
            d_row[x] = l as u8;
            histogram[l] += 1;
            intensity_sum += l as u64;
        }
    }

    let total = (part_w * part_h) as f64;
    let mut threshold = 0u8;
    let mut best_sigma = 0.0f64;
    let mut first_count = 0u64;
    let mut first_sum = 0u64;

    for thresh in 0..255usize {
        first_count += histogram[thresh] as u64;
        first_sum += (thresh as u64) * (histogram[thresh] as u64);
        if first_count == 0 || first_count == (part_w * part_h) as u64 {
            continue;
        }
        let first_prob = first_count as f64 / total;
        let second_prob = 1.0 - first_prob;
        let first_mean = first_sum as f64 / first_count as f64;
        let second_mean = (intensity_sum - first_sum) as f64
            / ((part_w * part_h) as u64 - first_count) as f64;
        let delta = first_mean - second_mean;
        let sigma = first_prob * second_prob * delta * delta;
        if sigma > best_sigma {
            best_sigma = sigma;
            threshold = thresh as u8;
        }
    }

    for y in 0..part_h {
        let s_row = &in_px[(y0 + y) * in_stride + x0 * 4..];
        let d_row = &mut out_px[(y0 + y) * out_stride + x0..];
        for x in 0..part_w {
            let sp = x * 4;
            d_row[x] = if s_row[sp] < threshold
                && s_row[sp + 1] < threshold
                && s_row[sp + 2] < threshold
            {
                255
            } else {
                0
            };
        }
    }
}

/// Pure-Rust MRZ character segmentation returning `[left, top, right, bottom]` rects per MRZ line.
pub(crate) fn binarize_and_find_characters_impl(
    width: usize,
    height: usize,
    in_stride: usize,
    in_px: &[u8],
    out_stride: usize,
    out_px: &mut [u8],
) -> Vec<Vec<[i32; 4]>> {
    if width < 2
        || height < 2
        || in_stride < width * 4
        || out_stride < width
        || in_px.len() < height * in_stride
        || out_px.len() < height * out_stride
    {
        return Vec::new();
    }

    for y in (0..height).step_by(120) {
        let part_h = (height - y).min(120);
        for x in (0..width).step_by(120) {
            let part_w = (width - x).min(120);
            binarize_bitmap_part(in_px, out_px, x, y, part_w, part_h, in_stride, out_stride);
        }
    }

    for y in (height / 2).max(1)..(height - 1) {
        let prev = (y - 1) * out_stride;
        let curr = y * out_stride;
        let next = (y + 1) * out_stride;
        for x in 1..(width - 1) {
            let mut pixel_count = 0u8;
            if out_px[prev + x - 1] != 0 {
                pixel_count += 1;
            }
            if out_px[prev + x] != 0 {
                pixel_count += 1;
            }
            if out_px[prev + x + 1] != 0 {
                pixel_count += 1;
            }
            if out_px[curr + x - 1] != 0 {
                pixel_count += 1;
            }
            if out_px[curr + x] != 0 {
                pixel_count += 1;
            }
            if out_px[curr + x + 1] != 0 {
                pixel_count += 1;
            }
            if out_px[next + x - 1] != 0 {
                pixel_count += 1;
            }
            if out_px[next + x] != 0 {
                pixel_count += 1;
            }
            if out_px[next + x + 1] != 0 {
                pixel_count += 1;
            }
            if pixel_count < 3 {
                out_px[curr + x] = 0;
            }
        }
    }

    let mut consecutive_empty_rows = 0usize;
    let mut empty_area_ys: Vec<(usize, usize)> = Vec::new();
    for y in (height / 2..height).rev() {
        let row = &out_px[y * out_stride..y * out_stride + width];
        let mut consecutive_empty_px = 0usize;
        let mut max_empty_px = 0usize;
        for &b in row {
            if b == 0 {
                consecutive_empty_px += 1;
            } else {
                max_empty_px = max_empty_px.max(consecutive_empty_px);
                consecutive_empty_px = 0;
            }
        }
        max_empty_px = max_empty_px.max(consecutive_empty_px);
        if max_empty_px > (width / 10) * 8 {
            consecutive_empty_rows += 1;
        } else if consecutive_empty_rows > 0 {
            empty_area_ys.push((y, y + consecutive_empty_rows));
            consecutive_empty_rows = 0;
        }
    }

    let mut result: Vec<Vec<[i32; 4]>> = Vec::new();
    for pair in empty_area_ys.windows(2) {
        let p = pair[0];
        let next = pair[1];
        if p.0 <= next.1 {
            continue;
        }
        let line_height = p.0 - next.1;
        if line_height < 10 {
            continue;
        }

        let mut consecutive_empty_cols = 0usize;
        let mut empty_area_xs: Vec<(usize, usize)> = Vec::new();
        for x in 0..width {
            let mut consecutive_empty_px = 0usize;
            let mut bottom_filled_px = 0usize;
            for y in next.1..p.0 {
                if out_px[y * out_stride + x] == 0 {
                    consecutive_empty_px += 1;
                } else {
                    consecutive_empty_px = 0;
                    if y > p.0.saturating_sub(3) {
                        bottom_filled_px += 1;
                    }
                }
            }
            let max_empty_px = consecutive_empty_px;
            if line_height.saturating_sub(max_empty_px) <= line_height / 15
                && bottom_filled_px == 0
            {
                consecutive_empty_cols += 1;
            } else if consecutive_empty_cols > 0 {
                empty_area_xs.push((x - consecutive_empty_cols, x));
                consecutive_empty_cols = 0;
            }
        }
        if consecutive_empty_cols > 0 {
            empty_area_xs.push((width - consecutive_empty_cols, width));
        }

        if empty_area_xs.len() > 30 {
            let mut found_left_padding = false;
            let mut rects: Vec<[i32; 4]> = Vec::new();
            for pair_x in empty_area_xs.windows(2) {
                let h = pair_x[0];
                let next_h = pair_x[1];
                if !found_left_padding && h.1 - h.0 > width / 35 {
                    found_left_padding = true;
                } else if found_left_padding && h.1 - h.0 > width / 30 {
                    if rects.len() >= 30 {
                        break;
                    } else {
                        rects.clear();
                    }
                }

                if found_left_padding {
                    let mut top = next.1;
                    let mut bottom = p.0;
                    'top_scan: for y in top..bottom {
                        for x in h.1..next_h.0 {
                            if out_px[y * out_stride + x] != 0 {
                                top = y;
                                break 'top_scan;
                            }
                        }
                    }
                    'bot_scan: for y in (top + 1..=bottom).rev() {
                        for x in h.1..next_h.0 {
                            if out_px[y * out_stride + x] != 0 {
                                bottom = y;
                                break 'bot_scan;
                            }
                        }
                    }
                    if bottom.saturating_sub(top) < line_height / 4 {
                        continue;
                    }
                    if rects.len() < 44 {
                        rects.push([h.1 as i32, top as i32, next_h.0 as i32, bottom as i32]);
                    }
                }
            }
            let rects_len = rects.len();
            result.push(rects);
            if (rects_len >= 44 && result.len() == 2) || (rects_len >= 30 && result.len() == 3) {
                break;
            }
        }
    }

    result.reverse();
    result
}

/// Pure-Rust `genann` neural-network evaluator (150 -> 90 -> 37) with cached sigmoid lookup.
pub(crate) struct MrzAnn {
    weights: Vec<f64>,
}

fn sigmoid_lookup_table() -> &'static ([f64; 4096], f64) {
    static TABLE: OnceLock<([f64; 4096], f64)> = OnceLock::new();
    TABLE.get_or_init(|| {
        const MIN_X: f64 = -15.0;
        const MAX_X: f64 = 15.0;
        let interval = (MAX_X - MIN_X) / 4096.0;
        let mut arr = [0.0f64; 4096];
        for (i, slot) in arr.iter_mut().enumerate() {
            let a = MIN_X + interval * (i as f64);
            *slot = if a < -45.0 {
                0.0
            } else if a > 45.0 {
                1.0
            } else {
                1.0 / (1.0 + (-a).exp())
            };
        }
        (arr, interval)
    })
}

#[inline(always)]
fn act_sigmoid_cached(a: f64) -> f64 {
    let (lookup, interval) = sigmoid_lookup_table();
    let idx = ((a - (-15.0)) / *interval + 0.5) as isize;
    if idx <= 0 {
        lookup[0]
    } else if idx >= 4096 {
        lookup[4095]
    } else {
        lookup[idx as usize]
    }
}

impl MrzAnn {
    pub(crate) fn from_le_bytes(raw: &[u8]) -> Option<Self> {
        if raw.len() < GENANN_TOTAL_WEIGHTS * 8 {
            return None;
        }
        let weights = raw[..GENANN_TOTAL_WEIGHTS * 8]
            .chunks_exact(8)
            .map(|c| {
                let Ok(arr) = c.try_into() else {
                    return 0.0;
                };
                f64::from_le_bytes(arr)
            })
            .collect();
        Some(Self { weights })
    }

    pub(crate) fn classify_glyph(&self, input: &[f64; GENANN_INPUTS]) -> char {
        let mut w_idx = 0usize;
        let mut hidden = [0.0f64; GENANN_HIDDEN];
        for h_out in hidden.iter_mut() {
            let mut sum = self.weights[w_idx] * -1.0;
            w_idx += 1;
            for &x in input.iter() {
                sum += self.weights[w_idx] * x;
                w_idx += 1;
            }
            *h_out = act_sigmoid_cached(sum);
        }

        let mut best_idx = 0usize;
        let mut best_val = f64::NEG_INFINITY;
        for out_idx in 0..GENANN_OUTPUTS {
            let mut sum = self.weights[w_idx] * -1.0;
            w_idx += 1;
            for &h in hidden.iter() {
                sum += self.weights[w_idx] * h;
                w_idx += 1;
            }
            let act = act_sigmoid_cached(sum);
            if act > best_val {
                best_val = act;
                best_idx = out_idx;
            }
        }
        MRZ_ALPHABET[best_idx] as char
    }

    pub(crate) fn recognize_bitmap(
        &self,
        num_rows: usize,
        num_cols: usize,
        stride: usize,
        pixels: &[u8],
    ) -> String {
        let mut out = String::with_capacity(num_rows * (num_cols + 1));
        let mut nn_input = [0.0f64; GENANN_INPUTS];
        for row in 0..num_rows {
            for col in 0..num_cols {
                let off_x = col * 10;
                let off_y = row * 15;
                for y in 0..15 {
                    let row_start = (off_y + y) * stride + off_x;
                    if row_start + 10 > pixels.len() {
                        return out;
                    }
                    for x in 0..10 {
                        nn_input[y * 10 + x] = pixels[row_start + x] as f64 / 255.0;
                    }
                }
                out.push(self.classify_glyph(&nn_input));
            }
            if row + 1 != num_rows {
                out.push('\n');
            }
        }
        out
    }
}

/// Converts NV12 camera frame (`Y` + interleaved `UV` plane) directly to `RGBA_8888`.
pub(crate) fn nv12_to_rgba_impl(
    width: usize,
    height: usize,
    yuv: &[u8],
    rgba_stride: usize,
    rgba_out: &mut [u8],
) -> bool {
    let y_size = width * height;
    let uv_size = ((width + 1) / 2) * 2 * ((height + 1) / 2);
    if width == 0
        || height == 0
        || rgba_stride < width * 4
        || yuv.len() < y_size + uv_size
        || rgba_out.len() < height * rgba_stride
    {
        return false;
    }

    let y_plane = &yuv[..y_size];
    let uv_plane = &yuv[y_size..];
    let uv_stride = ((width + 1) / 2) * 2;

    let convert_row = |y: usize, d_row: &mut [u8]| {
        let y_row = &y_plane[y * width..(y + 1) * width];
        let uv_row = &uv_plane[(y >> 1) * uv_stride..];
        for x in 0..width {
            let y_val = (y_row[x] as i32 - 16).max(0) * 298;
            let uv_idx = x & !1;
            let u = uv_row[uv_idx] as i32 - 128;
            let v = uv_row[uv_idx + 1] as i32 - 128;
            let r = ((y_val + 409 * v + 128) >> 8).clamp(0, 255) as u8;
            let g = ((y_val - 100 * u - 208 * v + 128) >> 8).clamp(0, 255) as u8;
            let b = ((y_val + 516 * u + 128) >> 8).clamp(0, 255) as u8;
            let dp = x * 4;
            d_row[dp] = r;
            d_row[dp + 1] = g;
            d_row[dp + 2] = b;
            d_row[dp + 3] = 0xFF;
        }
    };

    if width * height >= 128 * 128 {
        if let Ok(pool) = crate::runtime::rayon_pool() {
            pool.install(|| {
                rgba_out
                    .par_chunks_mut(rgba_stride)
                    .take(height)
                    .enumerate()
                    .for_each(|(y, d_row)| convert_row(y, &mut d_row[..width * 4]));
            });
            return true;
        }
    }

    for y in 0..height {
        convert_row(y, &mut rgba_out[y * rgba_stride..y * rgba_stride + width * 4]);
    }
    true
}

#[cfg(target_os = "android")]
static CACHED_MRZ_ANN: OnceLock<MrzAnn> = OnceLock::new();

#[cfg(target_os = "android")]
fn load_or_get_ann(env: &JNIEnv, asset_manager: &JObject) -> Option<&'static MrzAnn> {
    if let Some(ann) = CACHED_MRZ_ANN.get() {
        return Some(ann);
    }
    let mgr = unsafe { AAssetManager_fromJava(env.get_raw(), asset_manager.as_raw()) };
    if mgr.is_null() {
        return None;
    }
    let fname = c"secureid_ocr_nn.dat";
    let asset = unsafe { AAssetManager_open(mgr, fname.as_ptr(), AASSET_MODE_STREAMING) };
    if asset.is_null() {
        return None;
    }
    let mut raw = vec![0u8; GENANN_TOTAL_WEIGHTS * 8];
    let mut offset = 0usize;
    while offset < raw.len() {
        let n = unsafe {
            AAsset_read(
                asset,
                raw[offset..].as_mut_ptr() as *mut std::ffi::c_void,
                raw.len() - offset,
            )
        };
        if n <= 0 {
            break;
        }
        offset += n as usize;
    }
    unsafe { AAsset_close(asset) };
    if offset < raw.len() {
        return None;
    }
    let ann = MrzAnn::from_le_bytes(&raw)?;
    let _ = CACHED_MRZ_ANN.set(ann);
    CACHED_MRZ_ANN.get()
}

// ---------------------------------------------------------------------------
// JNI Exports matching `org.telegram.messenger.MrzRecognizer`
// ---------------------------------------------------------------------------

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_MrzRecognizer_findCornerPoints(
    env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
) -> jintArray {
    let corners = unsafe {
        let Some(info) = LockedBitmap::get_info(&env, &bitmap) else {
            return std::ptr::null_mut();
        };
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 {
            return std::ptr::null_mut();
        }
        let Some(guard) = LockedBitmap::lock(&env, &bitmap, info) else {
            return std::ptr::null_mut();
        };
        let Some(slice) = guard.as_slice() else {
            return std::ptr::null_mut();
        };
        find_corner_points_rgba(
            guard.info.width as usize,
            guard.info.height as usize,
            guard.info.stride as usize,
            slice,
        )
    };

    let Some(points) = corners else {
        return std::ptr::null_mut();
    };
    let Ok(arr) = env.new_int_array(8) else {
        return std::ptr::null_mut();
    };
    if env.set_int_array_region(&arr, 0, &points).is_err() {
        return std::ptr::null_mut();
    }
    arr.into_raw()
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_MrzRecognizer_binarizeAndFindCharacters(
    mut env: JNIEnv,
    _class: JClass,
    in_bmp: JObject,
    out_bmp: JObject,
) -> jobjectArray {
    let lines = unsafe {
        let Some(in_info) = LockedBitmap::get_info(&env, &in_bmp) else {
            return std::ptr::null_mut();
        };
        let Some(out_info) = LockedBitmap::get_info(&env, &out_bmp) else {
            return std::ptr::null_mut();
        };
        if in_info.width != out_info.width
            || in_info.height != out_info.height
            || in_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || out_info.format != ANDROID_BITMAP_FORMAT_A_8
        {
            return std::ptr::null_mut();
        }
        let Some(in_guard) = LockedBitmap::lock(&env, &in_bmp, in_info) else {
            return std::ptr::null_mut();
        };
        let Some(mut out_guard) = LockedBitmap::lock(&env, &out_bmp, out_info) else {
            return std::ptr::null_mut();
        };
        let Some(in_px) = in_guard.as_slice() else {
            return std::ptr::null_mut();
        };
        let Some(out_px) = out_guard.as_slice_mut() else {
            return std::ptr::null_mut();
        };
        binarize_and_find_characters_impl(
            in_info.width as usize,
            in_info.height as usize,
            in_info.stride as usize,
            in_px,
            out_info.stride as usize,
            out_px,
        )
    };

    if lines.is_empty() {
        return std::ptr::null_mut();
    }

    let Ok(rect_class) = env.find_class("android/graphics/Rect") else {
        return std::ptr::null_mut();
    };
    let Ok(rect_arr_class) = env.find_class("[Landroid/graphics/Rect;") else {
        return std::ptr::null_mut();
    };
    let Ok(outer) = env.new_object_array(lines.len() as i32, &rect_arr_class, JObject::null())
    else {
        return std::ptr::null_mut();
    };

    for (line_idx, rects) in lines.iter().enumerate() {
        let Ok(line_arr) = env.new_object_array(rects.len() as i32, &rect_class, JObject::null())
        else {
            return std::ptr::null_mut();
        };
        for (i, r) in rects.iter().enumerate() {
            let Ok(obj) = env.new_object(
                &rect_class,
                "(IIII)V",
                &[
                    JValue::Int(r[0]),
                    JValue::Int(r[1]),
                    JValue::Int(r[2]),
                    JValue::Int(r[3]),
                ],
            ) else {
                return std::ptr::null_mut();
            };
            if env.set_object_array_element(&line_arr, i as i32, obj).is_err() {
                return std::ptr::null_mut();
            }
        }
        if env
            .set_object_array_element(&outer, line_idx as i32, line_arr)
            .is_err()
        {
            return std::ptr::null_mut();
        }
    }

    outer.into_raw()
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_MrzRecognizer_performRecognition(
    env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    num_rows: jint,
    num_cols: jint,
    asset_manager: JObject,
) -> jstring {
    if num_rows <= 0 || num_cols <= 0 || asset_manager.is_null() {
        return std::ptr::null_mut();
    }
    let Some(ann) = load_or_get_ann(&env, &asset_manager) else {
        return std::ptr::null_mut();
    };
    let text = unsafe {
        let Some(info) = LockedBitmap::get_info(&env, &bitmap) else {
            return std::ptr::null_mut();
        };
        let Some(guard) = LockedBitmap::lock(&env, &bitmap, info) else {
            return std::ptr::null_mut();
        };
        let Some(pixels) = guard.as_slice() else {
            return std::ptr::null_mut();
        };
        ann.recognize_bitmap(
            num_rows as usize,
            num_cols as usize,
            guard.info.stride as usize,
            pixels,
        )
    };
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_MrzRecognizer_setYuvBitmapPixels<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    jpixels: JByteArray<'local>,
) {
    if bitmap.is_null() || jpixels.is_null() {
        return;
    }
    let Ok(yuv_bytes) = env.convert_byte_array(&jpixels) else {
        return;
    };
    unsafe {
        let Some(info) = LockedBitmap::get_info(&env, &bitmap) else {
            return;
        };
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 {
            return;
        }
        let Some(mut guard) = LockedBitmap::lock(&env, &bitmap, info) else {
            return;
        };
        let w = guard.info.width as usize;
        let h = guard.info.height as usize;
        let stride = guard.info.stride as usize;
        if let Some(rgba) = guard.as_slice_mut() {
            let _ = nv12_to_rgba_impl(w, h, &yuv_bytes, stride, rgba);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn canny_edge_detect_finds_strong_step_edge() {
        let w = 24usize;
        let h = 24usize;
        let mut img = vec![0u8; w * h];
        for y in 0..h {
            img[y * w + 11] = 128;
            for x in 12..w {
                img[y * w + x] = 255;
            }
        }
        let mut out = vec![0u8; w * h];
        canny_edge_detect(w, h, &img, &mut out);
        let edge_pixels = out.iter().filter(|&&b| b == 0xFF).count();
        assert!(edge_pixels > 0);
    }

    #[test]
    fn corner_points_and_character_binarizer_handle_synthetic_frames() {
        let w = 64usize;
        let h = 64usize;
        let rgba = vec![200u8; w * h * 4];
        assert!(find_corner_points_rgba(w, h, w * 4, &rgba).is_none());

        let mut a8 = vec![0u8; w * h];
        let rects = binarize_and_find_characters_impl(w, h, w * 4, &rgba, w, &mut a8);
        assert!(rects.is_empty());
    }

    #[test]
    fn nv12_to_rgba_converts_white_and_black_cleanly() {
        let w = 4usize;
        let h = 4usize;
        let mut yuv = vec![16u8; w * h + w * h / 2];
        // Neutral chroma (128)
        for v in &mut yuv[w * h..] {
            *v = 128;
        }
        let mut rgba = vec![0u8; w * h * 4];
        assert!(nv12_to_rgba_impl(w, h, &yuv, w * 4, &mut rgba));
        assert_eq!(&rgba[0..4], &[0, 0, 0, 255]);

        yuv[..w * h].fill(235);
        assert!(nv12_to_rgba_impl(w, h, &yuv, w * 4, &mut rgba));
        assert_eq!(&rgba[0..4], &[255, 255, 255, 255]);
    }

    #[test]
    fn mrz_ann_loads_weights_and_classifies() {
        let mut raw = vec![0u8; GENANN_TOTAL_WEIGHTS * 8];
        // Strongly excite hidden neuron 0 via bias (-1.0 * -5.0 = +5.0) and output neuron 2 ('C')
        let w_bytes = (-5.0f64).to_le_bytes();
        raw[0..8].copy_from_slice(&w_bytes);
        let out_bias_idx = (GENANN_INPUTS + 1) * GENANN_HIDDEN + 2 * (GENANN_HIDDEN + 1);
        let out_bias = (-4.0f64).to_le_bytes();
        raw[out_bias_idx * 8..(out_bias_idx + 1) * 8].copy_from_slice(&out_bias);

        let ann = MrzAnn::from_le_bytes(&raw).expect("valid weights");
        let pixels = vec![0u8; 15 * 10];
        let recognized = ann.recognize_bitmap(1, 1, 10, &pixels);
        assert_eq!(recognized, "C");
    }
}
