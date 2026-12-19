//! JNI replacement for `TMessagesProj/jni/image.cpp` in pure safe/SIMD-friendly Rust.
//!
//! Exports every active `Java_org_telegram_messenger_Utilities_*` bitmap and pixel
//! processing routine directly from `librustgram_core.so`, with lock-free RAII
//! `AndroidBitmap` guards, reusable thread-local scratch buffers, and zero-allocation
//! hot loops.

#[cfg(target_os = "android")]
use crate::image_fx;
#[cfg(target_os = "android")]
use crate::jni_buffers::{disjoint_regions, readable_direct_buffer, writable_direct_buffer};
use crate::runtime::rayon_pool;
#[cfg(target_os = "android")]
use jni::objects::{JByteBuffer, JClass, JFloatArray, JIntArray, JObject};
#[cfg(target_os = "android")]
use jni::sys::{jboolean, jfloat, jint, JNI_FALSE, JNI_TRUE};
#[cfg(target_os = "android")]
use jni::JNIEnv;
use rayon::prelude::*;
use std::cell::RefCell;
use std::sync::OnceLock;

#[cfg(target_os = "android")]
const ANDROID_BITMAP_RESULT_SUCCESS: i32 = 0;
#[cfg(target_os = "android")]
pub(crate) const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;
#[cfg(target_os = "android")]
const ANDROID_BITMAP_FORMAT_RGB_565: i32 = 4;
#[cfg(target_os = "android")]
const ANDROID_BITMAP_FORMAT_RGBA_4444: i32 = 7;
#[cfg(target_os = "android")]
pub(crate) const ANDROID_BITMAP_FORMAT_A_8: i32 = 8;
#[cfg(target_os = "android")]
const ANDROID_BITMAP_FORMAT_RGBA_F16: i32 = 9;
#[cfg(target_os = "android")]
const ANDROID_BITMAP_FORMAT_RGBA_1010102: i32 = 10;
#[cfg(target_os = "android")]
const ANDROID_BITMAP_FLAGS_IS_HARDWARE: u32 = 1u32 << 31;

#[cfg(target_os = "android")]
#[repr(C)]
#[derive(Default, Clone, Copy)]
pub(crate) struct AndroidBitmapInfo {
    pub(crate) width: u32,
    pub(crate) height: u32,
    pub(crate) stride: u32,
    pub(crate) format: i32,
    pub(crate) flags: u32,
}

#[cfg(target_os = "android")]
extern "C" {
    fn AndroidBitmap_getInfo(
        env: *mut jni::sys::JNIEnv,
        jbitmap: jni::sys::jobject,
        info: *mut AndroidBitmapInfo,
    ) -> i32;
    fn AndroidBitmap_lockPixels(
        env: *mut jni::sys::JNIEnv,
        jbitmap: jni::sys::jobject,
        addr_ptr: *mut *mut std::ffi::c_void,
    ) -> i32;
    fn AndroidBitmap_unlockPixels(
        env: *mut jni::sys::JNIEnv,
        jbitmap: jni::sys::jobject,
    ) -> i32;
}

#[cfg(target_os = "android")]
pub(crate) struct LockedBitmap {
    raw_env: *mut jni::sys::JNIEnv,
    raw_bitmap: jni::sys::jobject,
    pub(crate) info: AndroidBitmapInfo,
    pixels: *mut u8,
}

#[cfg(target_os = "android")]
impl LockedBitmap {
    pub(crate) unsafe fn get_info(env: &JNIEnv, bitmap: &JObject) -> Option<AndroidBitmapInfo> {
        if bitmap.is_null() {
            return None;
        }
        let mut info = AndroidBitmapInfo::default();
        let rc = AndroidBitmap_getInfo(env.get_raw(), bitmap.as_raw(), &mut info);
        if rc == ANDROID_BITMAP_RESULT_SUCCESS {
            Some(info)
        } else {
            None
        }
    }

    pub(crate) unsafe fn lock(env: &JNIEnv, bitmap: &JObject, info: AndroidBitmapInfo) -> Option<Self> {
        let bpp = bitmap_bytes_per_pixel(info.format);
        if bpp == 0 || info.width == 0 || info.height == 0 {
            return None;
        }
        let row_bytes = (info.width as usize).checked_mul(bpp as usize)?;
        if (info.stride as usize) < row_bytes {
            return None;
        }
        let mut ptr: *mut std::ffi::c_void = std::ptr::null_mut();
        let rc = AndroidBitmap_lockPixels(env.get_raw(), bitmap.as_raw(), &mut ptr);
        if rc != ANDROID_BITMAP_RESULT_SUCCESS || ptr.is_null() {
            return None;
        }
        Some(Self {
            raw_env: env.get_raw(),
            raw_bitmap: bitmap.as_raw(),
            info,
            pixels: ptr as *mut u8,
        })
    }

    unsafe fn lock_any(env: &JNIEnv, bitmap: &JObject) -> Option<Self> {
        let info = Self::get_info(env, bitmap)?;
        if info.width == 0 || info.height == 0 || info.stride == 0 {
            return None;
        }
        let mut ptr: *mut std::ffi::c_void = std::ptr::null_mut();
        let rc = AndroidBitmap_lockPixels(env.get_raw(), bitmap.as_raw(), &mut ptr);
        if rc != ANDROID_BITMAP_RESULT_SUCCESS || ptr.is_null() {
            return None;
        }
        Some(Self {
            raw_env: env.get_raw(),
            raw_bitmap: bitmap.as_raw(),
            info,
            pixels: ptr as *mut u8,
        })
    }

    fn pixel_region(&self) -> Option<(*mut u8, usize)> {
        let total = (self.info.height as usize).checked_mul(self.info.stride as usize)?;
        if self.pixels.is_null() || total == 0 || total > isize::MAX as usize {
            return None;
        }
        (self.pixels as usize).checked_add(total)?;
        Some((self.pixels, total))
    }

    pub(crate) unsafe fn as_slice_mut(&mut self) -> Option<&mut [u8]> {
        let (ptr, len) = self.pixel_region()?;
        Some(std::slice::from_raw_parts_mut(ptr, len))
    }

    pub(crate) unsafe fn as_slice(&self) -> Option<&[u8]> {
        let (ptr, len) = self.pixel_region()?;
        Some(std::slice::from_raw_parts(ptr, len))
    }
}

#[cfg(target_os = "android")]
impl Drop for LockedBitmap {
    fn drop(&mut self) {
        unsafe {
            let _ = AndroidBitmap_unlockPixels(self.raw_env, self.raw_bitmap);
        }
    }
}

#[cfg(target_os = "android")]
const fn bitmap_bytes_per_pixel(format: i32) -> u32 {
    match format {
        ANDROID_BITMAP_FORMAT_A_8 => 1,
        ANDROID_BITMAP_FORMAT_RGB_565 | ANDROID_BITMAP_FORMAT_RGBA_4444 => 2,
        ANDROID_BITMAP_FORMAT_RGBA_8888 | ANDROID_BITMAP_FORMAT_RGBA_1010102 => 4,
        ANDROID_BITMAP_FORMAT_RGBA_F16 => 8,
        _ => 0,
    }
}

thread_local! {
    static BLUR_SCRATCH: RefCell<Vec<u64>> = const { RefCell::new(Vec::new()) };
    static SWIRL_PIXEL_CACHE: RefCell<(usize, Vec<(f32, f32)>)> = const { RefCell::new((0, Vec::new())) };
}

#[inline(always)]
fn get_colors_rgba(p: &[u8]) -> u64 {
    (p[0] as u64)
        | ((p[1] as u64) << 16)
        | ((p[2] as u64) << 32)
        | ((p[3] as u64) << 48)
}

#[inline(always)]
fn get_colors_565(p: &[u8]) -> u64 {
    let px = u16::from_le_bytes([p[0], p[1]]) as u64;
    let r = (((px & 0xF800) >> 11) * 255) / 31;
    let g = (((px & 0x07E0) >> 5) * 255) / 63;
    let b = ((px & 0x001F) * 255) / 31;
    r | (g << 16) | (b << 32)
}

// Android bitmap rows may include alignment padding; reject short rows before indexing.
fn valid_thumbnail_layout(w: usize, h: usize, stride: usize, len: usize, bpp: usize) -> bool {
    let Some(pixels) = w.checked_mul(h) else { return false };
    let Some(row_bytes) = w.checked_mul(bpp) else { return false };
    let Some(bytes) = h.checked_mul(stride) else { return false };
    w != 0 && h != 0 && pixels <= 150 * 150 && stride >= row_bytes && len >= bytes
}

/// Fast 4-channel box/triangular blur for small thumbnails (`w * h <= 150 * 150`).
pub(crate) fn fast_blur_rgba_impl(w: usize, h: usize, stride: usize, pix: &mut [u8], radius: i32, more: bool) {
    let shift: u32 = if more {
        6
    } else {
        match radius {
            1 => 2,
            3 => 4,
            7 => 6,
            15 => 8,
            _ => return,
        }
    };
    if radius <= 0 || radius > 15 {
        return;
    }
    let r_usize = radius as usize;
    let r1 = r_usize + 1;
    let div = r_usize * 2 + 1;
    if div >= w || div >= h || !valid_thumbnail_layout(w, h, stride, pix.len(), 4) {
        return;
    }

    BLUR_SCRATCH.with(|cell| {
        let mut rgb = cell.borrow_mut();
        let wh = w * h;
        if rgb.len() < wh {
            rgb.resize(wh, 0);
        }

        let we = w - r1;
        let r_u64 = radius as u64;
        let tri_sum = ((r1 * (r1 + 1)) >> 1) as u64;

        let mut yw = 0usize;
        for y in 0..h {
            let row = &pix[yw..yw + w * 4];
            let cur0 = get_colors_rgba(&row[0..4]);
            let mut rgballsum = cur0.wrapping_mul(r_u64.wrapping_neg());
            let mut rgbsum = cur0.wrapping_mul(tri_sum);

            for i in 1..=r_usize {
                let c = get_colors_rgba(&row[i * 4..i * 4 + 4]);
                rgbsum = rgbsum.wrapping_add(c.wrapping_mul((r1 - i) as u64));
                rgballsum = rgballsum.wrapping_add(c);
            }

            let out_row = &mut rgb[y * w..(y + 1) * w];
            let mut step = |x: usize, start: usize, middle: usize, end: usize| {
                out_row[x] = (rgbsum >> shift) & 0x00FF_00FF_00FF_00FF;
                let s = get_colors_rgba(&row[start * 4..start * 4 + 4]);
                let m = get_colors_rgba(&row[middle * 4..middle * 4 + 4]);
                let e = get_colors_rgba(&row[end * 4..end * 4 + 4]);
                rgballsum = rgballsum
                    .wrapping_add(s)
                    .wrapping_sub(m.wrapping_mul(2))
                    .wrapping_add(e);
                rgbsum = rgbsum.wrapping_add(rgballsum);
            };

            let mut x = 0usize;
            while x < r1 {
                step(x, 0, x, x + r1);
                x += 1;
            }
            while x < we {
                step(x, x - r1, x, x + r1);
                x += 1;
            }
            while x < w {
                step(x, x - r1, x, w - 1);
                x += 1;
            }

            yw += stride;
        }

        let he = h - r1;
        for x in 0..w {
            let mut rgballsum = rgb[x].wrapping_mul(r_u64.wrapping_neg());
            let mut rgbsum = rgb[x].wrapping_mul(tri_sum);
            for i in 1..=r_usize {
                let v = rgb[i * w + x];
                rgbsum = rgbsum.wrapping_add(v.wrapping_mul((r1 - i) as u64));
                rgballsum = rgballsum.wrapping_add(v);
            }

            let mut yi = x * 4;
            let mut step = |start: usize, middle: usize, end: usize| {
                let res = rgbsum >> shift;
                pix[yi] = res as u8;
                pix[yi + 1] = (res >> 16) as u8;
                pix[yi + 2] = (res >> 32) as u8;
                pix[yi + 3] = (res >> 48) as u8;
                let s = rgb[x + start * w];
                let m = rgb[x + middle * w];
                let e = rgb[x + end * w];
                rgballsum = rgballsum
                    .wrapping_add(s)
                    .wrapping_sub(m.wrapping_mul(2))
                    .wrapping_add(e);
                rgbsum = rgbsum.wrapping_add(rgballsum);
                yi += stride;
            };

            let mut y = 0usize;
            while y < r1 {
                step(0, y, y + r1);
                y += 1;
            }
            while y < he {
                step(y - r1, y, y + r1);
                y += 1;
            }
            while y < h {
                step(y - r1, y, h - 1);
                y += 1;
            }
        }
    });
}

/// Fast RGB565 box/triangular blur for small thumbnails (`w * h <= 150 * 150`).
pub(crate) fn fast_blur_565_impl(w: usize, h: usize, stride: usize, pix: &mut [u8], radius: i32, more: bool) {
    let shift: u32 = if more {
        6
    } else {
        match radius {
            1 => 2,
            3 => 4,
            7 => 6,
            15 => 8,
            _ => return,
        }
    };
    if radius <= 0 || radius > 15 {
        return;
    }
    let r_usize = radius as usize;
    let r1 = r_usize + 1;
    let div = r_usize * 2 + 1;
    if div >= w || div >= h || !valid_thumbnail_layout(w, h, stride, pix.len(), 2) {
        return;
    }

    BLUR_SCRATCH.with(|cell| {
        let mut rgb = cell.borrow_mut();
        let wh = w * h;
        if rgb.len() < wh {
            rgb.resize(wh, 0);
        }

        let we = w - r1;
        let r_u64 = radius as u64;
        let tri_sum = ((r1 * (r1 + 1)) >> 1) as u64;

        let mut yw = 0usize;
        for y in 0..h {
            let row = &pix[yw..yw + w * 2];
            let cur0 = get_colors_565(&row[0..2]);
            let mut rgballsum = cur0.wrapping_mul(r_u64.wrapping_neg());
            let mut rgbsum = cur0.wrapping_mul(tri_sum);

            for i in 1..=r_usize {
                let c = get_colors_565(&row[i * 2..i * 2 + 2]);
                rgbsum = rgbsum.wrapping_add(c.wrapping_mul((r1 - i) as u64));
                rgballsum = rgballsum.wrapping_add(c);
            }

            let out_row = &mut rgb[y * w..(y + 1) * w];
            let mut step = |x: usize, start: usize, middle: usize, end: usize| {
                out_row[x] = (rgbsum >> shift) & 0x00FF_00FF_00FF_00FF;
                let s = get_colors_565(&row[start * 2..start * 2 + 2]);
                let m = get_colors_565(&row[middle * 2..middle * 2 + 2]);
                let e = get_colors_565(&row[end * 2..end * 2 + 2]);
                rgballsum = rgballsum
                    .wrapping_add(s)
                    .wrapping_sub(m.wrapping_mul(2))
                    .wrapping_add(e);
                rgbsum = rgbsum.wrapping_add(rgballsum);
            };

            let mut x = 0usize;
            while x < r1 {
                step(x, 0, x, x + r1);
                x += 1;
            }
            while x < we {
                step(x, x - r1, x, x + r1);
                x += 1;
            }
            while x < w {
                step(x, x - r1, x, w - 1);
                x += 1;
            }

            yw += stride;
        }

        let he = h - r1;
        for x in 0..w {
            let mut rgballsum = rgb[x].wrapping_mul(r_u64.wrapping_neg());
            let mut rgbsum = rgb[x].wrapping_mul(tri_sum);
            for i in 1..=r_usize {
                let v = rgb[i * w + x];
                rgbsum = rgbsum.wrapping_add(v.wrapping_mul((r1 - i) as u64));
                rgballsum = rgballsum.wrapping_add(v);
            }

            let mut yi = x * 2;
            let mut step = |start: usize, middle: usize, end: usize| {
                let res = rgbsum >> shift;
                pix[yi] = (((res >> 13) & 0xe0) | ((res >> 35) & 0x1f)) as u8;
                pix[yi + 1] = ((res & 0xf8) | ((res >> 21) & 0x7)) as u8;
                let s = rgb[x + start * w];
                let m = rgb[x + middle * w];
                let e = rgb[x + end * w];
                rgballsum = rgballsum
                    .wrapping_add(s)
                    .wrapping_sub(m.wrapping_mul(2))
                    .wrapping_add(e);
                rgbsum = rgbsum.wrapping_add(rgballsum);
                yi += stride;
            };

            let mut y = 0usize;
            while y < r1 {
                step(0, y, y + r1);
                y += 1;
            }
            while y < he {
                step(y - r1, y, y + r1);
                y += 1;
            }
            while y < h {
                step(y - r1, y, h - 1);
                y += 1;
            }
        }
    });
}

/// Checks whether a dark translucent icon should be inverted on dark themes.
pub(crate) fn need_invert_pixels(width: usize, height: usize, stride: usize, pix: &[u8]) -> bool {
    if !valid_thumbnail_layout(width, height, stride, pix.len(), 4) {
        return false;
    }

    let mut has_alpha = false;
    let mut matching = 0.0f32;
    let mut total = 0.0f32;

    for y in 0..height {
        let row = &pix[y * stride..y * stride + width * 4];
        for px in row.chunks_exact(4) {
            let a = px[3];
            let alpha = a as f32 / 255.0;
            let r = (px[0] as f32 * alpha) as u8;
            let g = (px[1] as f32 * alpha) as u8;
            let b = (px[2] as f32 * alpha) as u8;

            let cmax = r.max(g).max(b);
            let cmin = r.min(g).min(b);
            let brightness = cmax as f32 / 255.0;
            let saturation = if cmax != 0 {
                (cmax - cmin) as f32 / cmax as f32
            } else {
                0.0
            };

            if alpha < 1.0 {
                has_alpha = true;
            }
            if alpha > 0.0 {
                total += 1.0;
                if saturation < 0.1 && brightness < 0.25 {
                    matching += 1.0;
                }
            }
        }
    }

    has_alpha && total > 0.0 && (matching / total) > 0.85
}

const PG_PHOTO_ENHANCE_HISTOGRAM_BINS: usize = 256;
const PG_PHOTO_ENHANCE_SEGMENTS: usize = 4;

struct CdtLayout {
    hsv_bytes: usize,
    out_bytes: usize,
    calc_words: usize,
    calc_bytes: usize,
}

fn calc_cdt_layout(width: usize, height: usize) -> Option<CdtLayout> {
    if width == 0 || height == 0 {
        return None;
    }
    // Check usize arithmetic on the executing ABI, including ARMv7.
    let hsv_bytes = width.checked_mul(height)?.checked_mul(4)?;
    if hsv_bytes > isize::MAX as usize {
        return None;
    }
    let segments = PG_PHOTO_ENHANCE_SEGMENTS * PG_PHOTO_ENHANCE_SEGMENTS;
    let out_bytes = segments * PG_PHOTO_ENHANCE_HISTOGRAM_BINS * 4;
    let calc_words = segments * 2 + segments * PG_PHOTO_ENHANCE_HISTOGRAM_BINS * 2;
    let calc_bytes = calc_words * std::mem::size_of::<u32>();
    Some(CdtLayout { hsv_bytes, out_bytes, calc_words, calc_bytes })
}

/// Computes clipped-histogram adaptive CDF lookup tiles (CLAHE 4x4) for PhotoEnhance.
pub(crate) fn calc_cdt_buffers(
    hsv_bytes: &[u8],
    width: usize,
    height: usize,
    out_rgba: &mut [u8],
    calc_u32: &mut [u32],
) {
    let Some(layout) = calc_cdt_layout(width, height) else {
        return;
    };
    let total_segments = PG_PHOTO_ENHANCE_SEGMENTS * PG_PHOTO_ENHANCE_SEGMENTS;
    if hsv_bytes.len() < layout.hsv_bytes
        || out_rgba.len() < layout.out_bytes
        || calc_u32.len() < layout.calc_words
    {
        return;
    }

    let image_width = width as f32;
    let image_height = height as f32;
    let clip_limit_factor = 1.25f32;
    let tile_area = ((image_width / PG_PHOTO_ENHANCE_SEGMENTS as f32).floor()
        * (image_height / PG_PHOTO_ENHANCE_SEGMENTS as f32).floor()) as u32;
    if tile_area == 0 {
        return;
    }
    let clip_limit = ((clip_limit_factor * tile_area as f32) / PG_PHOTO_ENHANCE_HISTOGRAM_BINS as f32).max(1.0) as u32;
    let scale = 255.0f32 / tile_area as f32;

    let (cdfs_min, rest) = calc_u32.split_at_mut(total_segments);
    let (cdfs_max, rest) = rest.split_at_mut(total_segments);
    let (cdfs, hist_and_tail) = rest.split_at_mut(total_segments * PG_PHOTO_ENHANCE_HISTOGRAM_BINS);
    let hist = &mut hist_and_tail[..total_segments * PG_PHOTO_ENHANCE_HISTOGRAM_BINS];
    hist.fill(0);

    let x_mul = PG_PHOTO_ENHANCE_SEGMENTS as f32 / image_width;
    let y_mul = PG_PHOTO_ENHANCE_SEGMENTS as f32 / image_height;

    for i in 0..height {
        let ty = ((i as f32 * y_mul) as usize).min(PG_PHOTO_ENHANCE_SEGMENTS - 1);
        let y_off = i * width * 4;
        for j in 0..width {
            let tx = ((j as f32 * x_mul) as usize).min(PG_PHOTO_ENHANCE_SEGMENTS - 1);
            let t = ty * PG_PHOTO_ENHANCE_SEGMENTS + tx;
            let bin = hsv_bytes[y_off + j * 4 + 2] as usize;
            hist[t * PG_PHOTO_ENHANCE_HISTOGRAM_BINS + bin] += 1;
        }
    }

    for i in 0..total_segments {
        let h_slice = &mut hist[i * PG_PHOTO_ENHANCE_HISTOGRAM_BINS..(i + 1) * PG_PHOTO_ENHANCE_HISTOGRAM_BINS];
        if clip_limit > 0 {
            let mut clipped = 0u32;
            for count in h_slice.iter_mut() {
                if *count > clip_limit {
                    clipped += *count - clip_limit;
                    *count = clip_limit;
                }
            }
            let redist_batch = clipped / PG_PHOTO_ENHANCE_HISTOGRAM_BINS as u32;
            let residual = (clipped as usize) - (redist_batch as usize) * PG_PHOTO_ENHANCE_HISTOGRAM_BINS;
            for (j, count) in h_slice.iter_mut().enumerate() {
                *count += redist_batch;
                if j < residual {
                    *count += 1;
                }
            }
        }

        let cdf_slice = &mut cdfs[i * PG_PHOTO_ENHANCE_HISTOGRAM_BINS..(i + 1) * PG_PHOTO_ENHANCE_HISTOGRAM_BINS];
        cdf_slice.copy_from_slice(h_slice);

        let mut h_min = PG_PHOTO_ENHANCE_HISTOGRAM_BINS - 1;
        for (j, &val) in cdf_slice.iter().enumerate() {
            if val != 0 {
                h_min = j;
                break;
            }
        }

        let mut cdf = 0u32;
        for val in cdf_slice[h_min..].iter_mut() {
            cdf += *val;
            *val = ((cdf as f32 * scale).min(255.0)) as u32;
        }

        cdfs_min[i] = cdf_slice[h_min];
        cdfs_max[i] = cdf_slice[PG_PHOTO_ENHANCE_HISTOGRAM_BINS - 1];
    }

    for j in 0..total_segments {
        let out_seg = &mut out_rgba[j * PG_PHOTO_ENHANCE_HISTOGRAM_BINS * 4..(j + 1) * PG_PHOTO_ENHANCE_HISTOGRAM_BINS * 4];
        let min_v = cdfs_min[j] as u8;
        let max_v = cdfs_max[j] as u8;
        let cdf_seg = &cdfs[j * PG_PHOTO_ENHANCE_HISTOGRAM_BINS..(j + 1) * PG_PHOTO_ENHANCE_HISTOGRAM_BINS];
        for (i, &cdf_val) in cdf_seg.iter().enumerate() {
            let base = i * 4;
            out_seg[base] = cdf_val as u8;
            out_seg[base + 1] = min_v;
            out_seg[base + 2] = max_v;
            out_seg[base + 3] = 255;
        }
    }
}

/// Floyd-Steinberg dithered linear gradient using a 2-row sliding ring buffer (zero `height * stride` heap blowup).
pub(crate) fn draw_dithered_gradient_impl(
    width: usize,
    height: usize,
    stride: usize,
    pixels: &mut [u8],
    colors: &[i32; 2],
    start_x: i32,
    start_y: i32,
    end_x: i32,
    end_y: i32,
) -> bool {
    if width == 0 || height == 0 || stride < width * 4 || pixels.len() < height * stride {
        return false;
    }

    let c0 = (colors[0] as u32).to_le_bytes();
    let c1 = (colors[1] as u32).to_le_bytes();
    // Little-endian jint ARGB -> [B, G, R, A], target RGBA_8888 -> [R, G, B, A].
    let colors_f = [
        [c0[2] as f32 / 255.0, c1[2] as f32 / 255.0],
        [c0[1] as f32 / 255.0, c1[1] as f32 / 255.0],
        [c0[0] as f32 / 255.0, c1[0] as f32 / 255.0],
    ];

    let vx = (end_x - start_x) as f32;
    let vy = (end_y - start_y) as f32;
    let v_sq_mag = vx * vx + vy * vy;
    if v_sq_mag <= f32::EPSILON {
        let r = (colors_f[0][0].clamp(0.0, 1.0) * 255.0).round() as u8;
        let g = (colors_f[1][0].clamp(0.0, 1.0) * 255.0).round() as u8;
        let b = (colors_f[2][0].clamp(0.0, 1.0) * 255.0).round() as u8;
        for y in 0..height {
            let row = &mut pixels[y * stride..y * stride + width * 4];
            for px in row.chunks_exact_mut(4) {
                px[0] = r;
                px[1] = g;
                px[2] = b;
                px[3] = 255;
            }
        }
        return true;
    }

    let row_floats = width * 3;
    let mut curr_err = vec![0.0f32; row_floats];
    let mut next_err = vec![0.0f32; row_floats];

    // Fast lock-free triangular-PDF PRNG (two independent uniform 16-bit draws per pixel).
    let mut rng_state: u32 = 0x9E37_79B9 ^ ((width as u32) << 16) ^ (height as u32);
    let mut next_u16 = || -> f32 {
        rng_state ^= rng_state << 13;
        rng_state ^= rng_state >> 17;
        rng_state ^= rng_state << 5;
        ((rng_state >> 16) as f32) * (1.0 / 65535.0)
    };

    for y in 0..height {
        next_err.fill(0.0);
        let row = &mut pixels[y * stride..y * stride + width * 4];
        let y_term = vy * (y as i32 - start_y) as f32;

        for x in 0..width {
            let noise = (next_u16() - next_u16()) / 255.0;
            let fraction = (vx * (x as i32 - start_x) as f32 + y_term) / v_sq_mag;
            let px_off = x * 4;
            row[px_off + 3] = 255;

            for i in 0..3 {
                let err_idx = x * 3 + i;
                let base = colors_f[i][0] + fraction * (colors_f[i][1] - colors_f[i][0]) + noise;
                let val = (curr_err[err_idx] + base).clamp(0.0, 1.0);
                let quant = (val * 255.0).round();
                row[px_off + i] = quant as u8;

                let error = val - quant / 255.0;
                if x + 1 < width {
                    curr_err[(x + 1) * 3 + i] += error * (7.0 / 16.0);
                    if y + 1 < height {
                        next_err[(x + 1) * 3 + i] += error * (1.0 / 16.0);
                    }
                }
                if y + 1 < height {
                    next_err[x * 3 + i] += error * (5.0 / 16.0);
                    if x > 0 {
                        next_err[(x - 1) * 3 + i] += error * (3.0 / 16.0);
                    }
                }
            }
        }
        std::mem::swap(&mut curr_err, &mut next_err);
    }
    true
}

/// Renders Telegram's 4-point swirled animated wallpaper gradient into an RGBA_8888 bitmap.
pub(crate) fn generate_gradient_impl(
    width: usize,
    height: usize,
    stride: usize,
    pixels: &mut [u8],
    phase: i32,
    progress: f32,
    colors: &[i32],
) {
    if width == 0 || height == 0 || stride < width * 4 || pixels.len() < height * stride || colors.len() < 4 {
        return;
    }

    const POSITIONS: [(f32, f32); 8] = [
        (0.80, 0.10),
        (0.60, 0.20),
        (0.35, 0.25),
        (0.25, 0.60),
        (0.20, 0.90),
        (0.40, 0.80),
        (0.65, 0.75),
        (0.75, 0.40),
    ];

    let gather = |ph: i32| -> [(f32, f32); 4] {
        let mut out = [(0.0f32, 0.0f32); 4];
        for i in 0..4 {
            let mut pos = ph + (i as i32) * 2;
            pos = pos.rem_euclid(8);
            let p = POSITIONS[pos as usize];
            out[i] = (p.0, 1.0 - p.1);
        }
        out
    };

    let prev_phase = if phase + 1 > 7 { 0 } else { phase + 1 };
    let previous = gather(prev_phase);
    let current = gather(phase);

    let mut interp = [(0.0f32, 0.0f32); 4];
    for i in 0..4 {
        interp[i] = (
            previous[i].0 + (current[i].0 - previous[i].0) * progress,
            previous[i].1 + (current[i].1 - previous[i].1) * progress,
        );
    }

    let c_bytes: [[u8; 4]; 4] = [
        (colors[0] as u32).to_le_bytes(),
        (colors[1] as u32).to_le_bytes(),
        (colors[2] as u32).to_le_bytes(),
        (colors[3] as u32).to_le_bytes(),
    ];
    let colors_count = if c_bytes[3] == [0, 0, 0, 0] { 3 } else { 4 };
    let mut color_f = [[0.0f32; 3]; 4];
    for i in 0..colors_count {
        color_f[i][0] = c_bytes[i][0] as f32 / 255.0;
        color_f[i][1] = c_bytes[i][1] as f32 / 255.0;
        color_f[i][2] = c_bytes[i][2] as f32 / 255.0;
    }

    SWIRL_PIXEL_CACHE.with(|cell| {
        let mut cache = cell.borrow_mut();
        let target_len = width * height;
        if cache.0 != target_len || cache.1.len() != target_len {
            cache.0 = target_len;
            cache.1.resize(target_len, (0.0, 0.0));
            let inv_w = 1.0 / width as f32;
            let inv_h = 1.0 / height as f32;
            for y in 0..height {
                let cy = (y as f32) * inv_h - 0.5;
                let cy2 = cy * cy;
                let row_coords = &mut cache.1[y * width..(y + 1) * width];
                for x in 0..width {
                    let cx = (x as f32) * inv_w - 0.5;
                    let dist = (cx * cx + cy2).sqrt();
                    let swirl = 0.35 * dist;
                    let theta = swirl * swirl * 0.8 * 8.0;
                    let (sin_t, cos_t) = theta.sin_cos();
                    let px = (0.5 + cx * cos_t - cy * sin_t).clamp(0.0, 1.0);
                    let py = (0.5 + cx * sin_t + cy * cos_t).clamp(0.0, 1.0);
                    row_coords[x] = (px, py);
                }
            }
        }

        let coords = &cache.1;
        for y in 0..height {
            let row_coords = &coords[y * width..(y + 1) * width];
            let row = &mut pixels[y * stride..y * stride + width * 4];
            for (x, &(px, py)) in row_coords.iter().enumerate() {
                let mut dist_sum = 0.0f32;
                let mut c0_acc = 0.0f32;
                let mut c1_acc = 0.0f32;
                let mut c2_acc = 0.0f32;

                for i in 0..colors_count {
                    let dx = px - interp[i].0;
                    let dy = py - interp[i].1;
                    let mut d = (0.9 - (dx * dx + dy * dy).sqrt()).max(0.0);
                    d = d * d;
                    d = d * d;
                    dist_sum += d;
                    c0_acc += d * color_f[i][0];
                    c1_acc += d * color_f[i][1];
                    c2_acc += d * color_f[i][2];
                }

                let inv_sum = if dist_sum > 1e-6 { 255.0 / dist_sum } else { 0.0 };
                let out = &mut row[x * 4..x * 4 + 4];
                out[0] = (c2_acc * inv_sum) as u8;
                out[1] = (c1_acc * inv_sum) as u8;
                out[2] = (c0_acc * inv_sum) as u8;
                out[3] = 0xFF;
            }
        }
    });
}

#[derive(Default, Clone, Copy)]
struct QrScene {
    kind: i32,
    px: f32,
    py: f32,
    dx: f32,
    dy: f32,
    scale: f32,
    mid: f32,
    c: [[f32; 3]; 3],
}

impl QrScene {
    fn from_slices(g: &[f32], colors: &[i32]) -> Self {
        let mut s = Self {
            kind: g[0] as i32,
            px: g[1],
            py: g[2],
            dx: g[3],
            dy: g[4],
            scale: g[5],
            mid: g[6],
            c: [[0.0; 3]; 3],
        };
        for i in 0..3 {
            let c = colors[i] as u32;
            s.c[i][0] = ((c >> 16) & 0xFF) as f32;
            s.c[i][1] = ((c >> 8) & 0xFF) as f32;
            s.c[i][2] = (c & 0xFF) as f32;
        }
        s
    }

    #[inline(always)]
    fn color_at(&self, x: f32, y: f32) -> [f32; 3] {
        let mut t = if self.kind == 1 {
            let ox = x - self.px;
            let oy = y - self.py;
            (ox * ox + oy * oy).sqrt() * self.scale
        } else {
            ((x - self.px) * self.dx + (y - self.py) * self.dy) * self.scale
        };
        t = t.clamp(0.0, 1.0);
        let (a, b, k) = if t < self.mid {
            (
                self.c[0],
                self.c[1],
                if self.mid > 0.0 { t / self.mid } else { 1.0 },
            )
        } else {
            (
                self.c[1],
                self.c[2],
                if self.mid < 1.0 {
                    (t - self.mid) / (1.0 - self.mid)
                } else {
                    1.0
                },
            )
        };
        [
            a[0] + (b[0] - a[0]) * k,
            a[1] + (b[1] - a[1]) * k,
            a[2] + (b[2] - a[2]) * k,
        ]
    }
}

#[inline(always)]
fn qr_ring_alpha(pos: &[f32], alpha: &[f32], d: f32) -> f32 {
    if d <= pos[0] || d >= pos[5] {
        return 0.0;
    }
    for i in 1..6 {
        if d <= pos[i] {
            let span = pos[i] - pos[i - 1];
            let k = if span > 0.0 { (d - pos[i - 1]) / span } else { 1.0 };
            return alpha[i - 1] + (alpha[i] - alpha[i - 1]) * k;
        }
    }
    0.0
}

#[inline(always)]
fn qr_byte(v: f32) -> u8 {
    (v + 0.5).clamp(0.0, 255.0) as u8
}

/// Renders the low-res 3-stop QR share gradient backdrop and optional recolour ring wave.
pub(crate) fn generate_qr_backdrop_impl(
    width: usize,
    height: usize,
    stride: usize,
    px: &mut [u8],
    ring_stride: usize,
    mut rpx: Option<&mut [u8]>,
    cell: f32,
    count: i32,
    geom: &[f32],
    colors: &[i32],
    wave: Option<&[f32]>,
) {
    if count < 1 || width == 0 || height == 0 || stride < width * 4 || px.len() < height * stride {
        return;
    }
    let waving = count > 1 && wave.is_some();
    let req_geom = if count > 1 { 14 } else { 7 };
    let req_colors = if waving { 7 } else { 3 };
    if geom.len() < req_geom || colors.len() < req_colors {
        return;
    }
    if let Some(wv) = wave {
        if wv.len() < 15 {
            return;
        }
    }

    let scene_a = QrScene::from_slices(&geom[0..7], &colors[0..3]);
    let scene_b = if waving {
        QrScene::from_slices(&geom[7..14], &colors[3..6])
    } else {
        QrScene::default()
    };
    let rc = if waving { colors[6] as u32 } else { 0 };
    let rr = ((rc >> 16) & 0xFF) as f32;
    let rg = ((rc >> 8) & 0xFF) as f32;
    let rb = (rc & 0xFF) as f32;
    let h4 = cell * 0.25;

    for j in 0..height {
        let y = j as f32 * cell;
        let row = &mut px[j * stride..j * stride + width * 4];
        let mut ring_row = rpx
            .as_deref_mut()
            .filter(|buf| ring_stride >= width * 4 && buf.len() >= (j + 1) * ring_stride)
            .map(|buf| &mut buf[j * ring_stride..j * ring_stride + width * 4]);

        for i in 0..width {
            let x = i as f32 * cell;
            let mut c0 = scene_a.color_at(x, y);
            let mut ra = 0.0f32;

            if let Some(wv) = wave.filter(|_| waving) {
                let ox = x - wv[0];
                let oy = y - wv[1];
                let d = (ox * ox + oy * oy).sqrt();
                let k = ((wv[2] - d) / cell + 0.5).clamp(0.0, 1.0);
                if k > 0.0 {
                    let c1 = scene_b.color_at(x, y);
                    c0[0] += (c1[0] - c0[0]) * k;
                    c0[1] += (c1[1] - c0[1]) * k;
                    c0[2] += (c1[2] - c0[2]) * k;
                }
                if ring_row.is_some() {
                    let pos = &wv[3..9];
                    let alpha = &wv[9..15];
                    ra = 0.25
                        * (qr_ring_alpha(pos, alpha, d - 1.5 * h4)
                            + qr_ring_alpha(pos, alpha, d - 0.5 * h4)
                            + qr_ring_alpha(pos, alpha, d + 0.5 * h4)
                            + qr_ring_alpha(pos, alpha, d + 1.5 * h4));
                }
            }

            let o = &mut row[i * 4..i * 4 + 4];
            o[0] = qr_byte(c0[0]);
            o[1] = qr_byte(c0[1]);
            o[2] = qr_byte(c0[2]);
            o[3] = 0xFF;

            if let Some(r_row) = ring_row.as_deref_mut() {
                let q = &mut r_row[i * 4..i * 4 + 4];
                q[0] = qr_byte(rr * ra);
                q[1] = qr_byte(rg * ra);
                q[2] = qr_byte(rb * ra);
                q[3] = qr_byte(255.0 * ra);
            }
        }
    }
}

struct SoftLightLuts {
    sl: Box<[[u8; 256]; 256]>,
    lerp: Box<[[u8; 256]; 256]>,
}

fn soft_light_luts() -> &'static SoftLightLuts {
    static LUTS: OnceLock<SoftLightLuts> = OnceLock::new();
    LUTS.get_or_init(|| {
        let mut sl = Box::new([[0u8; 256]; 256]);
        let mut lerp = Box::new([[0u8; 256]; 256]);

        for a in 0..256usize {
            for v in 0..256usize {
                lerp[a][v] = ((a * v) / 255) as u8;
            }
        }

        for cs_i in 0..256usize {
            let cs = cs_i as f32 / 255.0;
            for cb_i in 0..256usize {
                let cb = cb_i as f32 / 255.0;
                let result = if cs <= 0.5 {
                    cb * (1.0 + (2.0 * cs - 1.0) * (1.0 - cb))
                } else {
                    let g = if cb <= 0.25 {
                        (16.0 * cb * cb + 4.0 * cb) * (cb - 1.0) + 7.0 * cb
                    } else {
                        cb.sqrt() - cb
                    };
                    cb + (2.0 * cs - 1.0) * g
                };
                sl[cs_i][cb_i] = (result.clamp(0.0, 1.0) * 255.0 + 0.5) as u8;
            }
        }
        SoftLightLuts { sl, lerp }
    })
}

/// Applies Skia/Android Soft-Light blend over an opaque RGBA_8888 backdrop.
pub(crate) fn apply_soft_light_impl(
    width: usize,
    height: usize,
    in_stride: usize,
    out_stride: usize,
    src_px: &[u8],
    dst_px: &mut [u8],
    color_argb: u32,
) -> bool {
    if width == 0
        || height == 0
        || in_stride < width * 4
        || out_stride < width * 4
        || src_px.len() < height * in_stride
        || dst_px.len() < height * out_stride
    {
        return false;
    }

    let luts = soft_light_luts();
    let color_a = (color_argb >> 24) as u8;
    let color_r = (color_argb >> 16) as u8;
    let color_g = (color_argb >> 8) as u8;
    let color_b = color_argb as u8;

    if color_a == 0xFF {
        let sl_r = &luts.sl[color_r as usize];
        let sl_g = &luts.sl[color_g as usize];
        let sl_b = &luts.sl[color_b as usize];
        for y in 0..height {
            let s_row = &src_px[y * in_stride..y * in_stride + width * 4];
            let d_row = &mut dst_px[y * out_stride..y * out_stride + width * 4];
            for (s, d) in s_row.chunks_exact(4).zip(d_row.chunks_exact_mut(4)) {
                d[0] = sl_r[s[0] as usize];
                d[1] = sl_g[s[1] as usize];
                d[2] = sl_b[s[2] as usize];
                d[3] = 0xFF;
            }
        }
    } else if color_a == 0x00 {
        if in_stride == width * 4 && out_stride == width * 4 {
            let bytes = width * height * 4;
            dst_px[..bytes].copy_from_slice(&src_px[..bytes]);
        } else {
            for y in 0..height {
                dst_px[y * out_stride..y * out_stride + width * 4]
                    .copy_from_slice(&src_px[y * in_stride..y * in_stride + width * 4]);
            }
        }
    } else {
        let inv_a = 255u8 - color_a;
        let sl_r = &luts.sl[color_r as usize];
        let sl_g = &luts.sl[color_g as usize];
        let sl_b = &luts.sl[color_b as usize];
        let lerp_a = &luts.lerp[color_a as usize];
        let lerp_inv_a = &luts.lerp[inv_a as usize];
        for y in 0..height {
            let s_row = &src_px[y * in_stride..y * in_stride + width * 4];
            let d_row = &mut dst_px[y * out_stride..y * out_stride + width * 4];
            for (s, d) in s_row.chunks_exact(4).zip(d_row.chunks_exact_mut(4)) {
                let r = s[0] as usize;
                let g = s[1] as usize;
                let b = s[2] as usize;
                d[0] = lerp_a[sl_r[r] as usize] + lerp_inv_a[r];
                d[1] = lerp_a[sl_g[g] as usize] + lerp_inv_a[g];
                d[2] = lerp_a[sl_b[b] as usize] + lerp_inv_a[b];
                d[3] = 0xFF;
            }
        }
    }
    true
}

/// Computes black RGBA_8888 output with inverted scaled alpha (`v = clamp(255 - a * intensity / 255)`).
pub(crate) fn apply_alpha_invert_impl(
    width: usize,
    height: usize,
    in_is_rgba: bool,
    in_stride: usize,
    out_stride: usize,
    src_px: &[u8],
    dst_px: &mut [u8],
    intensity: i32,
) -> bool {
    let in_bpp = if in_is_rgba { 4 } else { 1 };
    if width == 0
        || height == 0
        || in_stride < width * in_bpp
        || out_stride < width * 4
        || src_px.len() < height * in_stride
        || dst_px.len() < height * out_stride
    {
        return false;
    }

    let mut lut = [0u32; 256];
    for (a, slot) in lut.iter_mut().enumerate() {
        let v = (255i64 - ((a as i64) * (intensity as i64)) / 255).clamp(0, 255) as u32;
        *slot = v << 24;
    }

    if in_is_rgba {
        for y in 0..height {
            let s_row = &src_px[y * in_stride..y * in_stride + width * 4];
            let d_row = &mut dst_px[y * out_stride..y * out_stride + width * 4];
            for (s, d) in s_row.chunks_exact(4).zip(d_row.chunks_exact_mut(4)) {
                d.copy_from_slice(&lut[s[3] as usize].to_le_bytes());
            }
        }
    } else {
        for y in 0..height {
            let s_row = &src_px[y * in_stride..y * in_stride + width];
            let d_row = &mut dst_px[y * out_stride..y * out_stride + width * 4];
            for (&a, d) in s_row.iter().zip(d_row.chunks_exact_mut(4)) {
                d.copy_from_slice(&lut[a as usize].to_le_bytes());
            }
        }
    }
    true
}

/// Scales an RGBA_8888 bitmap using filterMode: 0=None, 1=Linear, 2=Bilinear, 3=Box.
pub(crate) fn scale_rgba_bitmap_impl(
    src_w: usize,
    src_h: usize,
    src_stride: usize,
    src_px: &[u8],
    dst_w: usize,
    dst_h: usize,
    dst_stride: usize,
    dst_px: &mut [u8],
    filter_mode: i32,
) -> bool {
    if src_w == 0
        || src_h == 0
        || dst_w == 0
        || dst_h == 0
        || src_stride < src_w * 4
        || dst_stride < dst_w * 4
        || src_px.len() < src_h * src_stride
        || dst_px.len() < dst_h * dst_stride
    {
        return false;
    }

    match filter_mode {
        0 => {
            // kFilterNone: fast nearest-neighbor copy.
            let x_map: Vec<usize> = (0..dst_w).map(|x| (x * src_w) / dst_w).collect();
            let scale_row = |dy: usize, d_row: &mut [u8]| {
                let sy = (dy * src_h) / dst_h;
                let s_row = &src_px[sy * src_stride..sy * src_stride + src_w * 4];
                for (dx, &sx) in x_map.iter().enumerate() {
                    let sp = sx * 4;
                    let dp = dx * 4;
                    d_row[dp..dp + 4].copy_from_slice(&s_row[sp..sp + 4]);
                }
            };

            if dst_w * dst_h >= 64 * 64 {
                if let Ok(pool) = rayon_pool() {
                    pool.install(|| {
                        dst_px
                            .par_chunks_mut(dst_stride)
                            .take(dst_h)
                            .enumerate()
                            .for_each(|(dy, d_row)| scale_row(dy, &mut d_row[..dst_w * 4]));
                    });
                    return true;
                }
            }
            for dy in 0..dst_h {
                scale_row(dy, &mut dst_px[dy * dst_stride..dy * dst_stride + dst_w * 4]);
            }
            true
        }
        1 => {
            // kFilterLinear: fixed-point 16.16 horizontal lerp, nearest vertical row.
            let max_x = ((src_w - 1) << 16) as u64;
            let x_samples: Vec<(usize, usize, u32)> = (0..dst_w)
                .map(|dx| {
                    let pos = (((dx as u64 * src_w as u64) << 16) / dst_w as u64).min(max_x);
                    let x0 = (pos >> 16) as usize;
                    let x1 = (x0 + 1).min(src_w - 1);
                    let fx = (pos & 0xFFFF) as u32;
                    (x0, x1, fx)
                })
                .collect();

            let scale_row = |dy: usize, d_row: &mut [u8]| {
                let sy = (dy * src_h) / dst_h;
                let s_row = &src_px[sy * src_stride..sy * src_stride + src_w * 4];
                for (dx, &(x0, x1, fx)) in x_samples.iter().enumerate() {
                    let inv_fx = 65536 - fx;
                    let p0 = &s_row[x0 * 4..x0 * 4 + 4];
                    let p1 = &s_row[x1 * 4..x1 * 4 + 4];
                    let dp = dx * 4;
                    for c in 0..4 {
                        let v = (p0[c] as u32 * inv_fx + p1[c] as u32 * fx + 32768) >> 16;
                        d_row[dp + c] = v as u8;
                    }
                }
            };

            if dst_w * dst_h >= 64 * 64 {
                if let Ok(pool) = rayon_pool() {
                    pool.install(|| {
                        dst_px
                            .par_chunks_mut(dst_stride)
                            .take(dst_h)
                            .enumerate()
                            .for_each(|(dy, d_row)| scale_row(dy, &mut d_row[..dst_w * 4]));
                    });
                    return true;
                }
            }
            for dy in 0..dst_h {
                scale_row(dy, &mut dst_px[dy * dst_stride..dy * dst_stride + dst_w * 4]);
            }
            true
        }
        2 | 3 => {
            // 3 (Box) uses true area box integration when downscaling, and falls back to Bilinear for upscaling.
            if filter_mode == 3 && (dst_w < src_w || dst_h < src_h) {
                let scale_row = |dy: usize, d_row: &mut [u8]| {
                    let y0 = (dy * src_h) / dst_h;
                    let y1 = (((dy + 1) * src_h + dst_h - 1) / dst_h).max(y0 + 1).min(src_h);
                    for dx in 0..dst_w {
                        let x0 = (dx * src_w) / dst_w;
                        let x1 = (((dx + 1) * src_w + dst_w - 1) / dst_w).max(x0 + 1).min(src_w);
                        let mut sums = [0u64; 4];
                        let mut count = 0u64;
                        for sy in y0..y1 {
                            let s_row = &src_px[sy * src_stride..sy * src_stride + src_w * 4];
                            for sx in x0..x1 {
                                let sp = sx * 4;
                                sums[0] += s_row[sp] as u64;
                                sums[1] += s_row[sp + 1] as u64;
                                sums[2] += s_row[sp + 2] as u64;
                                sums[3] += s_row[sp + 3] as u64;
                                count += 1;
                            }
                        }
                        let dp = dx * 4;
                        let half = count / 2;
                        for c in 0..4 {
                            d_row[dp + c] = ((sums[c] + half) / count) as u8;
                        }
                    }
                };
                if dst_w * dst_h >= 64 * 64 {
                    if let Ok(pool) = rayon_pool() {
                        pool.install(|| {
                            dst_px
                                .par_chunks_mut(dst_stride)
                                .take(dst_h)
                                .enumerate()
                                .for_each(|(dy, d_row)| scale_row(dy, &mut d_row[..dst_w * 4]));
                        });
                        return true;
                    }
                }
                for dy in 0..dst_h {
                    scale_row(dy, &mut dst_px[dy * dst_stride..dy * dst_stride + dst_w * 4]);
                }
                return true;
            }

            // kFilterBilinear: fixed-point 8.8 centered bilinear filter.
            let x_samples: Vec<(usize, usize, u32)> = (0..dst_w)
                .map(|dx| {
                    let gx = ((dx as f32 + 0.5) * src_w as f32 / dst_w as f32 - 0.5)
                        .clamp(0.0, (src_w - 1) as f32);
                    let x0 = gx.floor() as usize;
                    let x1 = (x0 + 1).min(src_w - 1);
                    let fx = ((gx - x0 as f32) * 256.0).round() as u32;
                    (x0, x1, fx)
                })
                .collect();

            let scale_row = |dy: usize, d_row: &mut [u8]| {
                let gy = ((dy as f32 + 0.5) * src_h as f32 / dst_h as f32 - 0.5)
                    .clamp(0.0, (src_h - 1) as f32);
                let y0 = gy.floor() as usize;
                let y1 = (y0 + 1).min(src_h - 1);
                let fy = ((gy - y0 as f32) * 256.0).round() as u32;
                let inv_fy = 256 - fy;

                let row0 = &src_px[y0 * src_stride..y0 * src_stride + src_w * 4];
                let row1 = &src_px[y1 * src_stride..y1 * src_stride + src_w * 4];

                for (dx, &(x0, x1, fx)) in x_samples.iter().enumerate() {
                    let inv_fx = 256 - fx;
                    let p00 = &row0[x0 * 4..x0 * 4 + 4];
                    let p10 = &row0[x1 * 4..x1 * 4 + 4];
                    let p01 = &row1[x0 * 4..x0 * 4 + 4];
                    let p11 = &row1[x1 * 4..x1 * 4 + 4];
                    let w00 = inv_fx * inv_fy;
                    let w10 = fx * inv_fy;
                    let w01 = inv_fx * fy;
                    let w11 = fx * fy;
                    let dp = dx * 4;
                    for c in 0..4 {
                        let sum = p00[c] as u32 * w00
                            + p10[c] as u32 * w10
                            + p01[c] as u32 * w01
                            + p11[c] as u32 * w11
                            + 32768;
                        d_row[dp + c] = (sum >> 16) as u8;
                    }
                }
            };

            if dst_w * dst_h >= 64 * 64 {
                if let Ok(pool) = rayon_pool() {
                    pool.install(|| {
                        dst_px
                            .par_chunks_mut(dst_stride)
                            .take(dst_h)
                            .enumerate()
                            .for_each(|(dy, d_row)| scale_row(dy, &mut d_row[..dst_w * 4]));
                    });
                    return true;
                }
            }
            for dy in 0..dst_h {
                scale_row(dy, &mut dst_px[dy * dst_stride..dy * dst_stride + dst_w * 4]);
            }
            true
        }
        _ => false,
    }
}

/// Expands `ALPHA_8` bitmap into `RGBA_8888` `(0, 0, 0, alpha)`.
pub(crate) fn expand_alpha_to_black_impl(
    width: usize,
    height: usize,
    src_stride: usize,
    dst_stride: usize,
    src_px: &[u8],
    dst_px: &mut [u8],
) -> bool {
    if width == 0
        || height == 0
        || src_stride < width
        || dst_stride < width * 4
        || src_px.len() < height * src_stride
        || dst_px.len() < height * dst_stride
    {
        return false;
    }
    for y in 0..height {
        let s_row = &src_px[y * src_stride..y * src_stride + width];
        let d_row = &mut dst_px[y * dst_stride..y * dst_stride + width * 4];
        for (&a, d) in s_row.iter().zip(d_row.chunks_exact_mut(4)) {
            d[0] = 0;
            d[1] = 0;
            d[2] = 0;
            d[3] = a;
        }
    }
    true
}

/// Extracts alpha byte from `RGBA_8888` into `ALPHA_8`.
pub(crate) fn extract_alpha_impl(
    width: usize,
    height: usize,
    src_stride: usize,
    dst_stride: usize,
    src_px: &[u8],
    dst_px: &mut [u8],
) -> bool {
    if width == 0
        || height == 0
        || src_stride < width * 4
        || dst_stride < width
        || src_px.len() < height * src_stride
        || dst_px.len() < height * dst_stride
    {
        return false;
    }
    if src_stride == width * 4 && dst_stride == width {
        let count = width * height;
        for (px, dst) in src_px[..count * 4].chunks_exact(4).zip(dst_px[..count].iter_mut()) {
            *dst = px[3];
        }
    } else {
        for y in 0..height {
            let s_row = &src_px[y * src_stride..y * src_stride + width * 4];
            let d_row = &mut dst_px[y * dst_stride..y * dst_stride + width];
            for (px, dst) in s_row.chunks_exact(4).zip(d_row.iter_mut()) {
                *dst = px[3];
            }
        }
    }
    true
}

const MAX_REPLY_PERIOD: usize = 256;

#[inline(always)]
fn argb_to_native_rgba(argb: u32) -> u32 {
    (argb & 0xFF00_FF00) | ((argb >> 16) & 0xFF) | ((argb & 0xFF) << 16)
}

#[inline(always)]
fn premultiply_rgba(rgba: u32) -> u32 {
    let a = rgba >> 24;
    if a == 0xFF {
        return rgba;
    }
    if a == 0x00 {
        return 0;
    }
    let r = (rgba & 0xFF) * a / 255;
    let g = ((rgba >> 8) & 0xFF) * a / 255;
    let b = ((rgba >> 16) & 0xFF) * a / 255;
    r | (g << 8) | (b << 16) | (a << 24)
}

#[inline(always)]
fn swar_avg_color(p: u32, q: u32) -> u32 {
    (p & q) + (((p ^ q) >> 1) & 0x7F7F_7F7F)
}

/// Fills an RGBA_8888 bitmap with the 45-degree anti-aliased reply-line stripe pattern.
pub(crate) fn draw_reply_line_pattern_impl(
    width: usize,
    height: usize,
    stride: usize,
    pixels: &mut [u8],
    color1_argb: u32,
    color2_argb: u32,
    color3_argb: u32,
    bar_height: i32,
    has_color3: bool,
) -> bool {
    if width == 0
        || height == 0
        || height > MAX_REPLY_PERIOD
        || width > height
        || stride < width * 4
        || bar_height <= 0
        || (bar_height as usize) > height
        || pixels.len() < height * stride
    {
        return false;
    }

    let c1 = premultiply_rgba(argb_to_native_rgba(color1_argb));
    let c2 = premultiply_rgba(argb_to_native_rgba(color2_argb));
    let c3 = if has_color3 {
        premultiply_rgba(argb_to_native_rgba(color3_argb))
    } else {
        0
    };

    let period = height;
    let bh = bar_height as usize;
    let bars_total = if has_color3 { 2 * bh } else { bh };
    let gap_size = period.saturating_sub(bars_total);
    let bar2_end = gap_size + bh;

    let mut ref_bytes = [0u8; MAX_REPLY_PERIOD * 4];
    for i in 0..period {
        let ci = if i < gap_size {
            c1
        } else if i < bar2_end {
            c2
        } else {
            c3
        };
        let ni = if i + 1 < period { i + 1 } else { 0 };
        let cn = if ni < gap_size {
            c1
        } else if ni < bar2_end {
            c2
        } else {
            c3
        };
        let px = if ci != cn { swar_avg_color(ci, cn) } else { ci };
        ref_bytes[i * 4..i * 4 + 4].copy_from_slice(&px.to_le_bytes());
    }

    for y in 0..height {
        let row = &mut pixels[y * stride..y * stride + width * 4];
        let split = period - y;
        if split >= width {
            row.copy_from_slice(&ref_bytes[y * 4..(y + width) * 4]);
        } else {
            row[..split * 4].copy_from_slice(&ref_bytes[y * 4..period * 4]);
            let rem = width - split;
            row[split * 4..].copy_from_slice(&ref_bytes[..rem * 4]);
        }
    }
    true
}

// ---------------------------------------------------------------------------
// JNI Exports matching `org.telegram.messenger.Utilities`
// ---------------------------------------------------------------------------

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_needInvert(
    env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
) -> jint {
    unsafe {
        let Some(guard) = LockedBitmap::lock_any(&env, &bitmap) else {
            return 0;
        };
        if guard.info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 {
            return 0;
        }
        let Some(slice) = guard.as_slice() else {
            return 0;
        };
        if need_invert_pixels(
            guard.info.width as usize,
            guard.info.height as usize,
            guard.info.stride as usize,
            slice,
        ) {
            1
        } else {
            0
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_blurBitmap(
    env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    radius: jint,
) {
    unsafe {
        let Some(mut guard) = LockedBitmap::lock_any(&env, &bitmap) else {
            return;
        };
        let w = guard.info.width as usize;
        let h = guard.info.height as usize;
        let stride = guard.info.stride as usize;
        let format = guard.info.format;
        let Some(slice) = guard.as_slice_mut() else {
            return;
        };
        let more = radius > 3;
        match format {
            ANDROID_BITMAP_FORMAT_RGB_565 => fast_blur_565_impl(w, h, stride, slice, radius, more),
            ANDROID_BITMAP_FORMAT_RGBA_8888 => fast_blur_rgba_impl(w, h, stride, slice, radius, more),
            _ => {}
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_calcCDT<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    hsv_buffer: JByteBuffer<'local>,
    width: jint,
    height: jint,
    buffer: JByteBuffer<'local>,
    calc_buffer: JByteBuffer<'local>,
) {
    if width <= 0 || height <= 0 {
        return;
    }
    let Some(layout) = calc_cdt_layout(width as usize, height as usize) else {
        return;
    };
    let Some((hsv_ptr, hsv_cap)) = readable_direct_buffer(&env, &hsv_buffer, 1) else {
        return;
    };
    let Some((out_ptr, out_cap)) = writable_direct_buffer(&mut env, &buffer, 1) else {
        return;
    };
    let Some((calc_ptr, calc_cap)) = writable_direct_buffer(
        &mut env, &calc_buffer, std::mem::align_of::<u32>(),
    ) else {
        return;
    };
    if hsv_cap < layout.hsv_bytes || out_cap < layout.out_bytes || calc_cap < layout.calc_bytes {
        return;
    }
    let hsv_region = (hsv_ptr, layout.hsv_bytes);
    let out_region = (out_ptr, layout.out_bytes);
    let calc_region = (calc_ptr, layout.calc_bytes);
    if !disjoint_regions(hsv_region, out_region)
        || !disjoint_regions(hsv_region, calc_region)
        || !disjoint_regions(out_region, calc_region)
    {
        return;
    }

    // All three used spans are valid, aligned where typed, and disjoint. The
    // Java owners remain live for this synchronous call; unused tails are unborrowed.
    unsafe {
        let hsv_slice = std::slice::from_raw_parts(hsv_ptr, layout.hsv_bytes);
        let out_slice = std::slice::from_raw_parts_mut(out_ptr, layout.out_bytes);
        let calc_slice = std::slice::from_raw_parts_mut(calc_ptr.cast::<u32>(), layout.calc_words);
        calc_cdt_buffers(hsv_slice, width as usize, height as usize, out_slice, calc_slice);
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_stackBlurBitmap(
    env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    radius: jint,
) {
    if radius < 1 {
        return;
    }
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
        let w = guard.info.width;
        let h = guard.info.height;
        let stride = guard.info.stride;
        if let Some(slice) = guard.as_slice_mut() {
            let _ = image_fx::stack_blur_rgba_strided_in_place(
                slice,
                w,
                h,
                stride as usize,
                radius as u32,
            );
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_drawDitheredGradient<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    colors: JIntArray<'local>,
    start_x: jint,
    start_y: jint,
    end_x: jint,
    end_y: jint,
) -> jboolean {
    unsafe {
        let Some(info) = LockedBitmap::get_info(&env, &bitmap) else {
            return JNI_FALSE;
        };
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 {
            return JNI_FALSE;
        }
        let Some(mut guard) = LockedBitmap::lock(&env, &bitmap, info) else {
            return JNI_FALSE;
        };
        let mut c_buf = [0i32; 2];
        if env.get_int_array_region(&colors, 0, &mut c_buf).is_err() {
            return JNI_FALSE;
        }
        let w = guard.info.width as usize;
        let h = guard.info.height as usize;
        let stride = guard.info.stride as usize;
        let Some(slice) = guard.as_slice_mut() else {
            return JNI_FALSE;
        };
        if draw_dithered_gradient_impl(w, h, stride, slice, &c_buf, start_x, start_y, end_x, end_y) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_generateGradient<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    phase: jint,
    progress: jfloat,
    colors: JIntArray<'local>,
) {
    unsafe {
        let Some(mut guard) = LockedBitmap::lock_any(&env, &bitmap) else {
            return;
        };
        let mut c_buf = [0i32; 4];
        if env.get_int_array_region(&colors, 0, &mut c_buf).is_err() {
            return;
        }
        let w = guard.info.width as usize;
        let h = guard.info.height as usize;
        let stride = guard.info.stride as usize;
        if let Some(slice) = guard.as_slice_mut() {
            generate_gradient_impl(w, h, stride, slice, phase, progress, &c_buf);
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_generateQrBackdrop<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bitmap: JObject<'local>,
    ring_bitmap: JObject<'local>,
    cell: jfloat,
    count: jint,
    geom: JFloatArray<'local>,
    colors: JIntArray<'local>,
    wave: JFloatArray<'local>,
) {
    if count < 1 || geom.is_null() || colors.is_null() {
        return;
    }
    let waving = count > 1 && !wave.is_null();
    if waving && !ring_bitmap.is_null() && env.is_same_object(&bitmap, &ring_bitmap).unwrap_or(true) {
        return;
    }
    unsafe {
        let Some(info) = LockedBitmap::get_info(&env, &bitmap) else {
            return;
        };
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0 {
            return;
        }
        let geom_len = env.get_array_length(&geom).unwrap_or(0);
        let colors_len = env.get_array_length(&colors).unwrap_or(0);
        let wave_len = if waving {
            env.get_array_length(&wave).unwrap_or(0)
        } else {
            0
        };
        if geom_len < (if count > 1 { 14 } else { 7 })
            || colors_len < (if waving { 7 } else { 3 })
            || (waving && wave_len < 15)
        {
            return;
        }

        let mut g_buf = [0.0f32; 14];
        let g_count = if count > 1 { 14 } else { 7 };
        if env.get_float_array_region(&geom, 0, &mut g_buf[..g_count]).is_err() {
            return;
        }
        let mut c_buf = [0i32; 7];
        let c_count = if waving { 7 } else { 3 };
        if env.get_int_array_region(&colors, 0, &mut c_buf[..c_count]).is_err() {
            return;
        }
        let mut wv_buf = [0.0f32; 15];
        let wv_opt = if waving && env.get_float_array_region(&wave, 0, &mut wv_buf).is_ok() {
            Some(&wv_buf[..])
        } else {
            None
        };

        let Some(mut main_guard) = LockedBitmap::lock(&env, &bitmap, info) else {
            return;
        };
        let mut ring_guard = if waving && !ring_bitmap.is_null() {
            LockedBitmap::get_info(&env, &ring_bitmap)
                .filter(|ri| {
                    ri.format == ANDROID_BITMAP_FORMAT_RGBA_8888
                        && ri.width == info.width
                        && ri.height == info.height
                })
                .and_then(|ri| LockedBitmap::lock(&env, &ring_bitmap, ri))
        } else {
            None
        };

        let Some(main_region) = main_guard.pixel_region() else {
            return;
        };
        if let Some(guard) = ring_guard.as_ref() {
            let Some(ring_region) = guard.pixel_region() else {
                return;
            };
            if !disjoint_regions(main_region, ring_region) {
                return;
            }
        }

        let main_w = main_guard.info.width as usize;
        let main_h = main_guard.info.height as usize;
        let main_stride = main_guard.info.stride as usize;
        let ring_stride = ring_guard.as_ref().map(|g| g.info.stride as usize).unwrap_or(0);
        let Some(main_px) = main_guard.as_slice_mut() else {
            return;
        };
        let ring_px = ring_guard.as_mut().and_then(|g| g.as_slice_mut());

        generate_qr_backdrop_impl(
            main_w,
            main_h,
            main_stride,
            main_px,
            ring_stride,
            ring_px,
            cell,
            count,
            &g_buf[..g_count],
            &c_buf[..c_count],
            wv_opt,
        );
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_copyBitmaps(
    env: JNIEnv,
    _class: JClass,
    src: JObject,
    dst: JObject,
) -> jboolean {
    if src.is_null() || dst.is_null() {
        return JNI_FALSE;
    }
    if env.is_same_object(&src, &dst).unwrap_or(false) {
        return JNI_TRUE;
    }
    unsafe {
        let Some(src_info) = LockedBitmap::get_info(&env, &src) else {
            return JNI_FALSE;
        };
        let Some(dst_info) = LockedBitmap::get_info(&env, &dst) else {
            return JNI_FALSE;
        };
        if (src_info.flags & ANDROID_BITMAP_FLAGS_IS_HARDWARE) != 0
            || (dst_info.flags & ANDROID_BITMAP_FLAGS_IS_HARDWARE) != 0
        {
            return JNI_FALSE;
        }
        if src_info.width != dst_info.width
            || src_info.height != dst_info.height
            || src_info.format != dst_info.format
            || src_info.width == 0
            || src_info.height == 0
        {
            return JNI_FALSE;
        }
        let bpp = bitmap_bytes_per_pixel(src_info.format);
        if bpp == 0 {
            return JNI_FALSE;
        }
        let row_bytes = match (src_info.width as usize).checked_mul(bpp as usize) {
            Some(v) => v,
            None => return JNI_FALSE,
        };
        if (src_info.stride as usize) < row_bytes || (dst_info.stride as usize) < row_bytes {
            return JNI_FALSE;
        }
        let Some(src_guard) = LockedBitmap::lock(&env, &src, src_info) else {
            return JNI_FALSE;
        };
        let Some(mut dst_guard) = LockedBitmap::lock(&env, &dst, dst_info) else {
            return JNI_FALSE;
        };
        let Some(src_px) = src_guard.as_slice() else {
            return JNI_FALSE;
        };
        let Some(dst_px) = dst_guard.as_slice_mut() else {
            return JNI_FALSE;
        };

        let s_stride = src_info.stride as usize;
        let d_stride = dst_info.stride as usize;
        let h = src_info.height as usize;
        if s_stride == row_bytes && d_stride == row_bytes {
            let total = row_bytes * h;
            dst_px[..total].copy_from_slice(&src_px[..total]);
        } else {
            for y in 0..h {
                dst_px[y * d_stride..y * d_stride + row_bytes]
                    .copy_from_slice(&src_px[y * s_stride..y * s_stride + row_bytes]);
            }
        }
        JNI_TRUE
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_applySoftLight(
    env: JNIEnv,
    _class: JClass,
    input_bitmap: JObject,
    output_bitmap: JObject,
    color: jint,
) -> jboolean {
    if input_bitmap.is_null() || output_bitmap.is_null() {
        return JNI_FALSE;
    }
    if env.is_same_object(&input_bitmap, &output_bitmap).unwrap_or(false) {
        return JNI_FALSE;
    }
    unsafe {
        let Some(in_info) = LockedBitmap::get_info(&env, &input_bitmap) else {
            return JNI_FALSE;
        };
        let Some(out_info) = LockedBitmap::get_info(&env, &output_bitmap) else {
            return JNI_FALSE;
        };
        if in_info.width != out_info.width
            || in_info.height != out_info.height
            || in_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || out_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        {
            return JNI_FALSE;
        }
        let Some(in_guard) = LockedBitmap::lock(&env, &input_bitmap, in_info) else {
            return JNI_FALSE;
        };
        let Some(mut out_guard) = LockedBitmap::lock(&env, &output_bitmap, out_info) else {
            return JNI_FALSE;
        };
        let Some(in_px) = in_guard.as_slice() else {
            return JNI_FALSE;
        };
        let Some(out_px) = out_guard.as_slice_mut() else {
            return JNI_FALSE;
        };
        if apply_soft_light_impl(
            in_info.width as usize,
            in_info.height as usize,
            in_info.stride as usize,
            out_info.stride as usize,
            in_px,
            out_px,
            color as u32,
        ) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_applyAlphaInvert(
    env: JNIEnv,
    _class: JClass,
    input_bitmap: JObject,
    output_bitmap: JObject,
    intensity: jint,
) -> jboolean {
    if input_bitmap.is_null() || output_bitmap.is_null() {
        return JNI_FALSE;
    }
    if env.is_same_object(&input_bitmap, &output_bitmap).unwrap_or(false) {
        return JNI_FALSE;
    }
    unsafe {
        let Some(in_info) = LockedBitmap::get_info(&env, &input_bitmap) else {
            return JNI_FALSE;
        };
        let Some(out_info) = LockedBitmap::get_info(&env, &output_bitmap) else {
            return JNI_FALSE;
        };
        let in_is_rgba = in_info.format == ANDROID_BITMAP_FORMAT_RGBA_8888;
        let in_is_a8 = in_info.format == ANDROID_BITMAP_FORMAT_A_8;
        if (!in_is_rgba && !in_is_a8)
            || out_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || in_info.width != out_info.width
            || in_info.height != out_info.height
        {
            return JNI_FALSE;
        }
        let Some(in_guard) = LockedBitmap::lock(&env, &input_bitmap, in_info) else {
            return JNI_FALSE;
        };
        let Some(mut out_guard) = LockedBitmap::lock(&env, &output_bitmap, out_info) else {
            return JNI_FALSE;
        };
        let Some(in_px) = in_guard.as_slice() else {
            return JNI_FALSE;
        };
        let Some(out_px) = out_guard.as_slice_mut() else {
            return JNI_FALSE;
        };
        if apply_alpha_invert_impl(
            in_info.width as usize,
            in_info.height as usize,
            in_is_rgba,
            in_info.stride as usize,
            out_info.stride as usize,
            in_px,
            out_px,
            intensity,
        ) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_nLibyuvARGBSaleBitmap(
    env: JNIEnv,
    _class: JClass,
    input_bitmap: JObject,
    output_bitmap: JObject,
    filter_mode: jint,
) -> jboolean {
    if input_bitmap.is_null() || output_bitmap.is_null() || !(0..=3).contains(&filter_mode) {
        return JNI_FALSE;
    }
    if env.is_same_object(&input_bitmap, &output_bitmap).unwrap_or(true) {
        return JNI_FALSE;
    }
    unsafe {
        let Some(in_info) = LockedBitmap::get_info(&env, &input_bitmap) else {
            return JNI_FALSE;
        };
        let Some(out_info) = LockedBitmap::get_info(&env, &output_bitmap) else {
            return JNI_FALSE;
        };
        if in_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || out_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || in_info.width > (i32::MAX as u32) / 4
            || out_info.width > (i32::MAX as u32) / 4
            || in_info.height > i32::MAX as u32
            || out_info.height > i32::MAX as u32
            || in_info.stride > i32::MAX as u32
            || out_info.stride > i32::MAX as u32
        {
            return JNI_FALSE;
        }
        let Some(in_guard) = LockedBitmap::lock(&env, &input_bitmap, in_info) else {
            return JNI_FALSE;
        };
        let Some(mut out_guard) = LockedBitmap::lock(&env, &output_bitmap, out_info) else {
            return JNI_FALSE;
        };
        let Some(in_region) = in_guard.pixel_region() else {
            return JNI_FALSE;
        };
        let Some(out_region) = out_guard.pixel_region() else {
            return JNI_FALSE;
        };
        if !disjoint_regions(in_region, out_region) {
            return JNI_FALSE;
        }
        let Some(in_px) = in_guard.as_slice() else {
            return JNI_FALSE;
        };
        let Some(out_px) = out_guard.as_slice_mut() else {
            return JNI_FALSE;
        };
        if scale_rgba_bitmap_impl(
            in_info.width as usize,
            in_info.height as usize,
            in_info.stride as usize,
            in_px,
            out_info.width as usize,
            out_info.height as usize,
            out_info.stride as usize,
            out_px,
            filter_mode,
        ) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_averageBitmapColor(
    env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    left: jint,
    top: jint,
    right: jint,
    bottom: jint,
) -> jint {
    if bitmap.is_null() || left < 0 || top < 0 || right <= left || bottom <= top {
        return 0;
    }
    unsafe {
        let Some(info) = LockedBitmap::get_info(&env, &bitmap) else {
            return 0;
        };
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || info.width == 0
            || info.height == 0
            || info.width > (i32::MAX as u32) / 4
            || info.height > i32::MAX as u32
            || info.stride > i32::MAX as u32
            || right > info.width as jint
            || bottom > info.height as jint
        {
            return 0;
        }
        let Some(guard) = LockedBitmap::lock(&env, &bitmap, info) else {
            return 0;
        };
        let Some(slice) = guard.as_slice() else {
            return 0;
        };
        image_fx::average_color_rgba_strided(
            slice,
            info.width,
            info.height,
            info.stride as usize,
            left,
            top,
            right,
            bottom,
        ) as jint
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_expandAlphaToBlack(
    env: JNIEnv,
    _class: JClass,
    src_bitmap: JObject,
    dst_bitmap: JObject,
) -> jboolean {
    if src_bitmap.is_null() || dst_bitmap.is_null() {
        return JNI_FALSE;
    }
    if env.is_same_object(&src_bitmap, &dst_bitmap).unwrap_or(false) {
        return JNI_FALSE;
    }
    unsafe {
        let Some(src_info) = LockedBitmap::get_info(&env, &src_bitmap) else {
            return JNI_FALSE;
        };
        let Some(dst_info) = LockedBitmap::get_info(&env, &dst_bitmap) else {
            return JNI_FALSE;
        };
        if src_info.format != ANDROID_BITMAP_FORMAT_A_8
            || dst_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || src_info.width != dst_info.width
            || src_info.height != dst_info.height
        {
            return JNI_FALSE;
        }
        let Some(src_guard) = LockedBitmap::lock(&env, &src_bitmap, src_info) else {
            return JNI_FALSE;
        };
        let Some(mut dst_guard) = LockedBitmap::lock(&env, &dst_bitmap, dst_info) else {
            return JNI_FALSE;
        };
        let Some(src_px) = src_guard.as_slice() else {
            return JNI_FALSE;
        };
        let Some(dst_px) = dst_guard.as_slice_mut() else {
            return JNI_FALSE;
        };
        if expand_alpha_to_black_impl(
            src_info.width as usize,
            src_info.height as usize,
            src_info.stride as usize,
            dst_info.stride as usize,
            src_px,
            dst_px,
        ) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_extractAlpha(
    env: JNIEnv,
    _class: JClass,
    src_bitmap: JObject,
    dst_bitmap: JObject,
) -> jboolean {
    if src_bitmap.is_null() || dst_bitmap.is_null() {
        return JNI_FALSE;
    }
    if env.is_same_object(&src_bitmap, &dst_bitmap).unwrap_or(false) {
        return JNI_FALSE;
    }
    unsafe {
        let Some(src_info) = LockedBitmap::get_info(&env, &src_bitmap) else {
            return JNI_FALSE;
        };
        let Some(dst_info) = LockedBitmap::get_info(&env, &dst_bitmap) else {
            return JNI_FALSE;
        };
        if src_info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
            || dst_info.format != ANDROID_BITMAP_FORMAT_A_8
            || src_info.width != dst_info.width
            || src_info.height != dst_info.height
        {
            return JNI_FALSE;
        }
        let Some(src_guard) = LockedBitmap::lock(&env, &src_bitmap, src_info) else {
            return JNI_FALSE;
        };
        let Some(mut dst_guard) = LockedBitmap::lock(&env, &dst_bitmap, dst_info) else {
            return JNI_FALSE;
        };
        let Some(src_px) = src_guard.as_slice() else {
            return JNI_FALSE;
        };
        let Some(dst_px) = dst_guard.as_slice_mut() else {
            return JNI_FALSE;
        };
        if extract_alpha_impl(
            src_info.width as usize,
            src_info.height as usize,
            src_info.stride as usize,
            dst_info.stride as usize,
            src_px,
            dst_px,
        ) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_org_telegram_messenger_Utilities_drawReplyLinePattern(
    env: JNIEnv,
    _class: JClass,
    bitmap: JObject,
    color1: jint,
    color2: jint,
    color3: jint,
    bar_height: jint,
    has_color3: jboolean,
) -> jboolean {
    unsafe {
        let Some(info) = LockedBitmap::get_info(&env, &bitmap) else {
            return JNI_FALSE;
        };
        if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 {
            return JNI_FALSE;
        }
        let Some(mut guard) = LockedBitmap::lock(&env, &bitmap, info) else {
            return JNI_FALSE;
        };
        let w = guard.info.width as usize;
        let h = guard.info.height as usize;
        let stride = guard.info.stride as usize;
        let Some(slice) = guard.as_slice_mut() else {
            return JNI_FALSE;
        };
        if draw_reply_line_pattern_impl(
            w,
            h,
            stride,
            slice,
            color1 as u32,
            color2 as u32,
            color3 as u32,
            bar_height,
            has_color3 != JNI_FALSE,
        ) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cdt_rejects_invalid_dimensions_without_mutation() {
        let mut out = vec![0xa5; 16 * 256 * 4];
        let mut scratch = vec![0xa5a5_a5a5; 8224];
        for (width, height) in [
            (0, 4),
            (4, 0),
            (usize::MAX, 2),
            (usize::MAX / 4 + 1, 1),
            (isize::MAX as usize / 4 + 1, 1),
            (65536, 16384),
        ] {
            calc_cdt_buffers(&[0], width, height, &mut out, &mut scratch);
            assert!(out.iter().all(|&byte| byte == 0xa5));
            assert!(scratch.iter().all(|&word| word == 0xa5a5_a5a5));
        }
        assert!(calc_cdt_layout(usize::MAX / 4 + 1, 1).is_none());
        assert!(calc_cdt_layout(isize::MAX as usize / 4 + 1, 1).is_none());
        #[cfg(target_pointer_width = "32")]
        assert!(calc_cdt_layout(65536, 16384).is_none());
    }

    #[test]
    fn thumbnail_blur_preserves_padding_and_matches_packed_pixels() {
        let (w, h) = (23, 19);
        for bpp in [2, 4] {
            let row = w * bpp;
            let stride = row + 10;
            let source: Vec<u8> = (0..row * h).map(|i| ((i * 31 + i / row * 17) % 256) as u8).collect();
            for (radius, more) in [(1, false), (3, false), (7, false), (7, true)] {
                let mut packed = source.clone();
                let mut padded = vec![0xA5; stride * h];
                for y in 0..h {
                    padded[y * stride..y * stride + row].copy_from_slice(&source[y * row..(y + 1) * row]);
                }
                if bpp == 2 {
                    fast_blur_565_impl(w, h, row, &mut packed, radius, more);
                    fast_blur_565_impl(w, h, stride, &mut padded, radius, more);
                } else {
                    fast_blur_rgba_impl(w, h, row, &mut packed, radius, more);
                    fast_blur_rgba_impl(w, h, stride, &mut padded, radius, more);
                }
                assert_ne!(packed, source, "blur must actually process the image");
                for y in 0..h {
                    assert_eq!(&padded[y * stride..y * stride + row], &packed[y * row..(y + 1) * row]);
                    assert!(padded[y * stride + row..(y + 1) * stride].iter().all(|&v| v == 0xA5));
                }
            }
        }
    }

    #[test]
    fn thumbnail_blur_rejects_short_rows_and_overflow_without_mutation() {
        let mut pixels = vec![0xA5; 32 * 32 * 4];
        let original = pixels.clone();
        fast_blur_rgba_impl(32, 32, 127, &mut pixels, 3, false);
        fast_blur_565_impl(32, 32, 63, &mut pixels, 3, false);
        fast_blur_rgba_impl(usize::MAX, 32, usize::MAX, &mut pixels, 3, false);
        fast_blur_565_impl(32, 32, usize::MAX, &mut pixels, 3, false);
        fast_blur_rgba_impl(32, 32, 129, &mut pixels, 3, false);
        assert_eq!(pixels, original);
        assert!(!need_invert_pixels(usize::MAX, 32, usize::MAX, &pixels));
    }

    #[test]
    fn thumbnail_invert_ignores_row_padding() {
        let (w, h, stride) = (9, 10, 40);
        let mut pixels = vec![255; stride * h];
        for y in 0..h {
            for p in pixels[y * stride..y * stride + w * 4].chunks_exact_mut(4) {
                p.copy_from_slice(&[10, 10, 10, 180]);
            }
        }
        assert!(need_invert_pixels(w, h, stride, &pixels));
    }

    #[test]
    fn fast_blur_rgba_and_565_preserve_solid_color() {
        let mut rgba = vec![120u8; 32 * 32 * 4];
        fast_blur_rgba_impl(32, 32, 32 * 4, &mut rgba, 3, false);
        assert!(rgba.iter().all(|&b| b == 120));

        let mut rgb565 = vec![0xFFu8; 32 * 32 * 2];
        fast_blur_565_impl(32, 32, 32 * 2, &mut rgb565, 3, false);
        assert!(rgb565.chunks_exact(2).all(|p| p == [0xFF, 0xFF]));
    }

    #[test]
    fn need_invert_detects_dark_translucent_icons() {
        let mut pix = vec![0u8; 10 * 10 * 4];
        for px in pix.chunks_exact_mut(4) {
            px[0] = 10;
            px[1] = 10;
            px[2] = 10;
            px[3] = 180;
        }
        assert!(need_invert_pixels(10, 10, 40, &pix));
        for px in pix.chunks_exact_mut(4) {
            px[0] = 240;
            px[1] = 240;
            px[2] = 240;
            px[3] = 180;
        }
        assert!(!need_invert_pixels(10, 10, 40, &pix));
    }

    #[test]
    fn soft_light_and_alpha_transforms_work_exact() {
        let src = [100u8, 150, 200, 128, 50, 80, 120, 255];
        let mut dst = [0u8; 8];
        assert!(apply_soft_light_impl(2, 1, 8, 8, &src, &mut dst, 0x80FF_8040));
        assert_eq!(dst[3], 255);
        assert_eq!(dst[7], 255);

        let mut alpha_only = [0u8; 2];
        assert!(extract_alpha_impl(2, 1, 8, 2, &src, &mut alpha_only));
        assert_eq!(alpha_only, [128, 255]);

        let mut expanded = [0u8; 8];
        assert!(expand_alpha_to_black_impl(2, 1, 2, 8, &alpha_only, &mut expanded));
        assert_eq!(expanded, [0, 0, 0, 128, 0, 0, 0, 255]);

        let mut inverted = [0u8; 8];
        assert!(apply_alpha_invert_impl(2, 1, false, 2, 8, &alpha_only, &mut inverted, 255));
        assert_eq!(inverted[3], 127);
        assert_eq!(inverted[7], 0);
    }

    #[test]
    fn reply_line_pattern_skews_diagonally_and_averages_boundary() {
        let mut buf = vec![0u8; 8 * 8 * 4];
        assert!(draw_reply_line_pattern_impl(
            8,
            8,
            32,
            &mut buf,
            0xFF00_0000,
            0xFFFF_FFFF,
            0,
            2,
            false
        ));
        // Diagonal shift: row 1 pixel (0) equals row 0 pixel (1).
        assert_eq!(&buf[32..36], &buf[4..8]);
    }

    #[test]
    fn cdt_and_gradients_and_scale_modes_execute_cleanly() {
        let hsv = vec![200u8; 16 * 16 * 4];
        let mut out = vec![0u8; 16 * 256 * 4];
        let mut calc = vec![0u32; 32 + 16 * 256 * 2];
        calc_cdt_buffers(&hsv, 16, 16, &mut out, &mut calc);
        assert_eq!(out[200 * 4], 255);

        let mut grad = vec![0u8; 16 * 16 * 4];
        assert!(draw_dithered_gradient_impl(16, 16, 64, &mut grad, &[0xFF102030u32 as i32, 0xFF405060u32 as i32], 0, 0, 16, 16));
        generate_gradient_impl(16, 16, 64, &mut grad, 0, 0.5, &[0xFF112233u32 as i32, 0xFF445566u32 as i32, 0xFF778899u32 as i32, 0]);
        assert!(grad.chunks_exact(4).all(|p| p[3] == 255));

        let mut qr_bg = vec![0u8; 8 * 8 * 4];
        let mut qr_ring = vec![0u8; 8 * 8 * 4];
        let geom = [0.0f32, 0.0, 0.0, 1.0, 0.0, 0.1, 0.5, 1.0, 4.0, 4.0, 0.0, 0.0, 0.2, 0.5];
        let colors = [0xFF101010u32 as i32, 0xFF808080u32 as i32, 0xFFFFFFFFu32 as i32, 0xFF202020u32 as i32, 0xFF909090u32 as i32, 0xFFE0E0E0u32 as i32, 0xFFFFFFFFu32 as i32];
        let wave = [4.0f32, 4.0, 3.0, 0.0, 1.0, 2.0, 3.0, 4.0, 5.0, 0.0, 0.5, 1.0, 0.5, 0.2, 0.0];
        generate_qr_backdrop_impl(8, 8, 32, &mut qr_bg, 32, Some(&mut qr_ring), 1.0, 2, &geom, &colors, Some(&wave));
        assert!(qr_bg.chunks_exact(4).all(|p| p[3] == 255));

        for mode in 0..=3 {
            let mut scaled = vec![0u8; 4 * 4 * 4];
            assert!(scale_rgba_bitmap_impl(8, 8, 32, &qr_bg, 4, 4, 16, &mut scaled, mode));
        }
    }
}
