//! Frozen production bitmap_blur.rs (without tests) at
//! 47c58ba2c84b12a0502fcbd40f2110c55d2bf39e.
//! Preserve the cache, row traversal, validation and variable divisions so the
//! benchmark isolates reciprocal normalization from earlier blur optimizations.

use std::cell::RefCell;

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
            *cached = Scratch::default();
            let mut temporary = Scratch::default();
            temporary.prepare(pixel_bytes, w)?;
            filter(rgba, w, h, stride, r, &mut temporary);
        } else {
            let projected_bytes = pixel_bytes.max(cached.horizontal.capacity())
                + w.max(cached.columns.capacity()) * std::mem::size_of::<[u32; 4]>();
            if projected_bytes > MAX_RETAINED_BYTES {
                *cached = Scratch::default();
            }
            cached.prepare(pixel_bytes, w)?;
            filter(rgba, w, h, stride, r, &mut cached);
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
            write_and_advance(output, &mut sum, &row[remove..remove + 4], &row[add..add + 4], divisor);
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
            write_and_advance(output, sum, remove, add, divisor);
        }
    }
}

#[inline(always)]
fn write_and_advance(output: &mut [u8], sum: &mut [u32; 4], remove: &[u8], add: &[u8], divisor: u32) {
    output[0] = (sum[0] / divisor) as u8;
    output[1] = (sum[1] / divisor) as u8;
    output[2] = (sum[2] / divisor) as u8;
    output[3] = (sum[3] / divisor) as u8;
    sum[0] = sum[0] + u32::from(add[0]) - u32::from(remove[0]);
    sum[1] = sum[1] + u32::from(add[1]) - u32::from(remove[1]);
    sum[2] = sum[2] + u32::from(add[2]) - u32::from(remove[2]);
    sum[3] = sum[3] + u32::from(add[3]) - u32::from(remove[3]);
}
