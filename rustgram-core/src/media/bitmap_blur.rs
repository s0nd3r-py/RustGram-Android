//! Separable RGBA blur shared by the actual Android bitmap JNI exports.
//!
//! The vertical window advances by whole rows, keeping source, destination and
//! column sums contiguous. Scratch belongs to the calling thread; no bitmap or
//! JNI pointer outlives the call and unrelated render queues never share a lock.

use std::cell::RefCell;

// Software profile/behind-view captures are downscaled (1/6 and 1/15), so
// 1 MiB covers their repeated work without retaining full-resolution media.
const MAX_RETAINED_BYTES: usize = 1024 * 1024;

#[derive(Default)]
struct Scratch {
    horizontal: Vec<u8>,
    columns: Vec<[u32; 4]>,
}

impl Scratch {
    fn prepare(&mut self, pixels: usize, width: usize) -> Result<(), &'static str> {
        if self.horizontal.len() < pixels {
            self.horizontal
                .try_reserve_exact(pixels - self.horizontal.len())
                .map_err(|_| "Unable to reserve bitmap blur pixels")?;
            self.horizontal.resize(pixels, 0);
        }
        if self.columns.len() < width {
            self.columns
                .try_reserve_exact(width - self.columns.len())
                .map_err(|_| "Unable to reserve bitmap blur columns")?;
            self.columns.resize(width, [0; 4]);
        }
        self.columns[..width].fill([0; 4]);
        Ok(())
    }

    fn retained_bytes(&self) -> usize {
        self.horizontal.capacity()
            + self.columns.capacity() * std::mem::size_of::<[u32; 4]>()
    }
}

thread_local! {
    static SCRATCH: RefCell<Scratch> = RefCell::new(Scratch::default());
}

/// Preserve the existing two-pass box filter, including integer truncation at
/// each pass, repeated edge pixels, alpha filtering, and untouched row padding.
pub(crate) fn blur_rgba_in_place(
    rgba: &mut [u8],
    width: u32,
    height: u32,
    stride: usize,
    radius: u32,
) -> Result<(), &'static str> {
    let w = width as usize;
    let h = height as usize;
    let row_bytes = w.checked_mul(4).ok_or("Image dimension overflow")?;
    if w == 0 || h == 0 || stride < row_bytes {
        return Err("Invalid strided RGBA dimensions");
    }
    let minimum = (h - 1)
        .checked_mul(stride)
        .and_then(|n| n.checked_add(row_bytes))
        .ok_or("Image stride overflow")?;
    if rgba.len() < minimum {
        return Err("Buffer smaller than strided image size");
    }
    // Keep the historical behavior for one-dimensional images.
    if w < 2 || h < 2 {
        return Ok(());
    }
    let pixel_bytes = h.checked_mul(row_bytes).ok_or("Image dimension overflow")?;
    let scratch_bytes = w
        .checked_mul(std::mem::size_of::<[u32; 4]>())
        .and_then(|n| n.checked_add(pixel_bytes))
        .ok_or("Image scratch size overflow")?;
    let r = radius.clamp(1, 64) as usize;

    SCRATCH.with(|cell| {
        let mut cached = cell.borrow_mut();
        if scratch_bytes > MAX_RETAINED_BYTES {
            // A rare large image must not pin its full-frame allocation on a
            // long-lived UI/worker thread. Also release an earlier small cache
            // before allocating it, to keep the temporary peak bounded.
            *cached = Scratch::default();
            let mut temporary = Scratch::default();
            temporary.prepare(pixel_bytes, w)?;
            filter(rgba, w, h, stride, r, &mut temporary);
        } else {
            // Alternating a tall image and a wide image can grow the two Vecs
            // independently. Cap their *combined retained capacities* too.
            let projected_bytes = pixel_bytes.max(cached.horizontal.capacity())
                + w.max(cached.columns.capacity()) * std::mem::size_of::<[u32; 4]>();
            if projected_bytes > MAX_RETAINED_BYTES {
                *cached = Scratch::default();
            }
            cached.prepare(pixel_bytes, w)?;
            filter(rgba, w, h, stride, r, &mut cached);
            // Vec may grant more capacity than requested. Never retain that
            // extra memory past the call even with a different allocator.
            if cached.retained_bytes() > MAX_RETAINED_BYTES {
                *cached = Scratch::default();
            }
        }
        Ok(())
    })
}

fn filter(rgba: &mut [u8], w: usize, h: usize, stride: usize, r: usize, scratch: &mut Scratch) {
    let tight_stride = w * 4;
    let divisor = (r * 2 + 1) as u32;
    // Sums are bounded by 255 * divisor and divisor <= 129. For Q = 2^24,
    // s * ceil(Q / divisor) / Q has the same integer part as s / divisor:
    // the rounding error is < s / Q < 1 / divisor. The product also fits
    // u32 (<= 255 * Q + 255 * 129 < 2^32). Compute this once per image,
    // replacing eight variable integer divisions per pixel with multiply/shift.
    let reciprocal = (1u32 << 24).div_ceil(divisor);
    let temp = &mut scratch.horizontal[..h * tight_stride];

    for y in 0..h {
        let row = &rgba[y * stride..y * stride + tight_stride];
        let destination = &mut temp[y * tight_stride..(y + 1) * tight_stride];
        let mut sum = [0u32; 4];
        for i in 0..=r * 2 {
            let x = i.saturating_sub(r).min(w - 1);
            for channel in 0..4 {
                sum[channel] += u32::from(row[x * 4 + channel]);
            }
        }
        for (x, output) in destination.chunks_exact_mut(4).enumerate() {
            let remove = x.saturating_sub(r) * 4;
            let add = (x + r + 1).min(w - 1) * 4;
            write_and_advance(output, &mut sum, &row[remove..remove + 4], &row[add..add + 4], reciprocal);
        }
    }

    let columns = &mut scratch.columns[..w];
    for i in 0..=r * 2 {
        let y = i.saturating_sub(r).min(h - 1);
        for (sum, input) in columns.iter_mut().zip(temp[y * tight_stride..(y + 1) * tight_stride].chunks_exact(4)) {
            for channel in 0..4 {
                sum[channel] += u32::from(input[channel]);
            }
        }
    }

    for y in 0..h {
        let row = &mut rgba[y * stride..y * stride + tight_stride];
        let remove_y = y.saturating_sub(r) * tight_stride;
        let add_y = (y + r + 1).min(h - 1) * tight_stride;
        let remove_row = &temp[remove_y..remove_y + tight_stride];
        let add_row = &temp[add_y..add_y + tight_stride];
        for (((output, sum), remove), add) in row
            .chunks_exact_mut(4)
            .zip(columns.iter_mut())
            .zip(remove_row.chunks_exact(4))
            .zip(add_row.chunks_exact(4))
        {
            write_and_advance(output, sum, remove, add, reciprocal);
        }
    }
}

// Keep the four channels explicit: the release profile uses opt-level=z, which
// can retain a tiny per-pixel channel loop instead of unrolling it for speed.
#[inline(always)]
fn write_and_advance(output: &mut [u8], sum: &mut [u32; 4], remove: &[u8], add: &[u8], reciprocal: u32) {
    output[0] = ((sum[0] * reciprocal) >> 24) as u8;
    output[1] = ((sum[1] * reciprocal) >> 24) as u8;
    output[2] = ((sum[2] * reciprocal) >> 24) as u8;
    output[3] = ((sum[3] * reciprocal) >> 24) as u8;
    sum[0] = sum[0] + u32::from(add[0]) - u32::from(remove[0]);
    sum[1] = sum[1] + u32::from(add[1]) - u32::from(remove[1]);
    sum[2] = sum[2] + u32::from(add[2]) - u32::from(remove[2]);
    sum[3] = sum[3] + u32::from(add[3]) - u32::from(remove[3]);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reciprocal_matches_division_for_every_reachable_channel_sum() {
        for radius in 1..=64 {
            let divisor = radius * 2 + 1;
            let reciprocal = (1u32 << 24).div_ceil(divisor);
            for value in 0..=255 * divisor {
                let mut output = [0; 4];
                let mut sums = [value; 4];
                write_and_advance(&mut output, &mut sums, &[0; 4], &[0; 4], reciprocal);
                assert_eq!(output, [(value / divisor) as u8; 4],
                    "radius={radius}, sum={value}");
                assert_eq!(sums, [value; 4]);
            }
        }
    }

    #[test]
    fn every_radius_preserves_uniform_extremes_and_rounding() {
        for radius in 0..=65 {
            for value in [0, 1, 127, 254, 255] {
                let original = vec![value; 7 * 5 * 4];
                let mut actual = original.clone();
                blur_rgba_in_place(&mut actual, 7, 5, 28, radius).unwrap();
                assert_eq!(actual, original, "radius={radius}, value={value}");
            }
            let original = image(13 * 9 * 4, radius);
            let mut actual = original.clone();
            blur_rgba_in_place(&mut actual, 13, 9, 52, radius).unwrap();
            assert_eq!(actual, reference(&original, 13, 9, 52, radius));
        }
    }

    // Deliberately simple convolution, independent of sliding-window state and
    // cache layout, to catch off-by-one errors and changes in rounding/alpha.
    fn reference(bytes: &[u8], w: usize, h: usize, stride: usize, radius: u32) -> Vec<u8> {
        let mut out = bytes.to_vec();
        if w < 2 || h < 2 {
            return out;
        }
        let r = radius.clamp(1, 64) as isize;
        let divisor = (r * 2 + 1) as u32;
        let mut temp = vec![0u8; w * h * 4];
        for y in 0..h {
            for x in 0..w {
                for channel in 0..4 {
                    let sum: u32 = (-r..=r)
                        .map(|offset| {
                            let sx = (x as isize + offset).clamp(0, w as isize - 1) as usize;
                            u32::from(bytes[y * stride + sx * 4 + channel])
                        })
                        .sum();
                    temp[(y * w + x) * 4 + channel] = (sum / divisor) as u8;
                }
            }
        }
        for y in 0..h {
            for x in 0..w {
                for channel in 0..4 {
                    let sum: u32 = (-r..=r)
                        .map(|offset| {
                            let sy = (y as isize + offset).clamp(0, h as isize - 1) as usize;
                            u32::from(temp[(sy * w + x) * 4 + channel])
                        })
                        .sum();
                    out[y * stride + x * 4 + channel] = (sum / divisor) as u8;
                }
            }
        }
        out
    }

    fn image(length: usize, seed: u32) -> Vec<u8> {
        let mut state = seed;
        (0..length).map(|_| {
            state = state.wrapping_mul(1664525).wrapping_add(1013904223);
            (state >> 24) as u8
        }).collect()
    }

    #[test]
    fn blur_matches_independent_convolution_and_preserves_padding() {
        for (w, h) in [(1, 13), (17, 1), (2, 2), (3, 7), (19, 11), (63, 37)] {
            for padding in [0, 1, 7, 16] {
                let stride = w * 4 + padding;
                let input = image(h * stride + 11, (w * h + padding) as u32);
                for radius in [0, 1, 2, 7, 64, u32::MAX] {
                    let mut actual = input.clone();
                    blur_rgba_in_place(&mut actual, w as u32, h as u32, stride, radius).unwrap();
                    assert_eq!(actual, reference(&input, w, h, stride, radius),
                        "dimensions {w}x{h}, padding {padding}, radius {radius}");
                }
            }
        }
    }

    #[test]
    fn blur_validates_layout_before_modifying_pixels() {
        let mut bytes = image(64, 19);
        let original = bytes.clone();
        for (w, h, stride) in [(0, 4, 16), (4, 0, 16), (4, 4, 15), (4, 5, 16), (4, 2, usize::MAX)] {
            assert!(blur_rgba_in_place(&mut bytes, w, h, stride, 7).is_err());
            assert_eq!(bytes, original);
        }
        // Only the last row's pixels are required; trailing stride padding is
        // not accessed or created by either pass.
        let mut short_final_row = image(35, 7);
        let expected = reference(&short_final_row, 4, 2, 19, 7);
        blur_rgba_in_place(&mut short_final_row, 4, 2, 19, 7).unwrap();
        assert_eq!(short_final_row, expected);
    }

    #[test]
    fn repeated_blurs_reuse_scratch_and_larger_images_do_not_stick() {
        SCRATCH.with(|cell| *cell.borrow_mut() = Scratch::default());
        let mut pixels = image(64 * 48 * 4, 17);
        blur_rgba_in_place(&mut pixels, 64, 48, 256, 5).unwrap();
        let allocation = SCRATCH.with(|cell| {
            let scratch = cell.borrow();
            (scratch.horizontal.as_ptr(), scratch.columns.as_ptr(), scratch.retained_bytes())
        });
        for (w, h) in [(64, 48), (32, 24), (64, 48)] {
            blur_rgba_in_place(&mut pixels, w, h, w as usize * 4, 9).unwrap();
            SCRATCH.with(|cell| {
                let scratch = cell.borrow();
                assert_eq!((scratch.horizontal.as_ptr(), scratch.columns.as_ptr(), scratch.retained_bytes()), allocation);
            });
        }
        let mut large = image(512 * 512 * 4, 99);
        blur_rgba_in_place(&mut large, 512, 512, 2048, 1).unwrap();
        SCRATCH.with(|cell| assert_eq!(cell.borrow().retained_bytes(), 0));
    }

    #[test]
    fn alternating_aspect_ratios_keep_combined_cache_within_limit() {
        SCRATCH.with(|cell| *cell.borrow_mut() = Scratch::default());
        // Each individual image fits the cap, but retaining the taller frame's
        // pixels alongside the wide frame's column sums would exceed it.
        for (w, h) in [(32, 8000), (42_000, 2), (32, 8000)] {
            let mut pixels = image(w * h * 4, 27);
            blur_rgba_in_place(&mut pixels, w as u32, h as u32, w * 4, 1).unwrap();
            SCRATCH.with(|cell| assert!(cell.borrow().retained_bytes() <= MAX_RETAINED_BYTES));
        }
    }

    #[test]
    fn independent_worker_threads_preserve_their_own_frames() {
        let threads: Vec<_> = (0..4).map(|seed| std::thread::spawn(move || {
            let mut pixels = image(31 * 23 * 4, seed);
            let expected = reference(&pixels, 31, 23, 124, 7);
            blur_rgba_in_place(&mut pixels, 31, 23, 124, 7).unwrap();
            assert_eq!(pixels, expected);
        })).collect();
        for thread in threads {
            thread.join().unwrap();
        }
    }
}
