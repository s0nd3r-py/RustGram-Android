//! Standalone CI benchmark; compile both kernels together with identical flags:
//! rustc --edition 2021 -C opt-level=z -C lto=thin -C codegen-units=4 -C panic=abort \
//!   Tools/benchmarks/bitmap_blur_division.rs -o "$RUNNER_TEMP/blur-division"
//! "$RUNNER_TEMP/blur-division" 200
//! Also supports --test to run pixel equivalence and production regressions.
//! Host CPU time includes scratch management; excludes JNI/bitmap locks, capture,
//! rendering, GPU, Android frame time and power. No timing threshold in CI.

#[path = "../../rustgram-core/src/bitmap_blur.rs"]
mod optimized;
#[path = "bitmap_blur_division_baseline.rs"]
mod baseline;

use std::hint::black_box;
use std::time::Instant;

type Kernel = fn(&mut [u8], u32, u32, usize, u32) -> Result<(), &'static str>;

#[derive(Clone, Copy)]
struct Case {
    width: u32,
    height: u32,
    padding: usize,
    radius: u32,
}

impl Case {
    fn stride(self) -> usize { self.width as usize * 4 + self.padding }

    fn run(self, kernel: Kernel, pixels: &mut [u8]) {
        kernel(black_box(pixels), black_box(self.width), black_box(self.height),
            black_box(self.stride()), black_box(self.radius)).unwrap();
    }

    fn input(self) -> Vec<u8> {
        let mut state = 20261213u32;
        // Include nonzero padding and trailing bytes in every equality check.
        (0..self.stride() * self.height as usize + 11).map(|_| {
            state = state.wrapping_mul(1664525).wrapping_add(1013904223);
            (state >> 24) as u8
        }).collect()
    }
}

fn batch(case: Case, kernel: Kernel, input: &[u8], pixels: &mut [u8], calls: usize) -> f64 {
    let mut seconds = 0.0;
    for _ in 0..calls {
        // Reset outside timing; never converge to a uniform blurred image.
        pixels.copy_from_slice(input);
        let start = Instant::now();
        case.run(kernel, pixels);
        seconds += start.elapsed().as_secs_f64();
        black_box(&*pixels);
    }
    seconds / calls as f64
}

fn median(samples: &mut [f64; 20]) -> f64 {
    samples.sort_by(f64::total_cmp);
    (samples[9] + samples[10]) * 0.5
}

fn main() {
    let calls: usize = std::env::args().nth(1).unwrap_or_else(|| "200".into())
        .parse().expect("iterations must be an integer in 20..=100000");
    assert!((20..=100_000).contains(&calls));
    println!("frozen baseline 47c58ba2; runtime radii; 20 alternating batches; {calls} calls/kernel/case");
    for (width, height, padding) in [(96, 48, 0), (384, 216, 16), (1280, 720, 0)] {
        for radius in [1, 7, 12, 24, 64] {
            let case = Case { width, height, padding, radius };
            let input = case.input();
            let mut old = input.clone();
            let mut new = input.clone();
            // First call warms each implementation's independent scratch cache.
            case.run(baseline::blur_rgba_in_place, &mut old);
            case.run(optimized::blur_rgba_in_place, &mut new);
            assert_eq!(old, new, "{width}x{height}, radius={radius}");
            let mut before = [0.0; 20];
            let mut after = [0.0; 20];
            for pass in 0..20 {
                let iterations = calls / 20 + usize::from(pass < calls % 20);
                if pass % 2 == 0 {
                    before[pass] = batch(case, baseline::blur_rgba_in_place, &input, &mut old, iterations);
                    after[pass] = batch(case, optimized::blur_rgba_in_place, &input, &mut new, iterations);
                } else {
                    after[pass] = batch(case, optimized::blur_rgba_in_place, &input, &mut new, iterations);
                    before[pass] = batch(case, baseline::blur_rgba_in_place, &input, &mut old, iterations);
                }
            }
            let before = median(&mut before) * 1e6;
            let after = median(&mut after) * 1e6;
            println!("{width}x{height}, stride={}, radius={radius}: division {before:.2} us; reciprocal {after:.2} us; {:.3}x",
                case.stride(), before / after);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn frozen_production_equivalence_for_all_radii_and_strided_edges() {
        for (width, height) in [(1, 13), (17, 1), (2, 2), (3, 7), (19, 11), (63, 37)] {
            for padding in [0, 1, 7, 16] {
                for radius in (0..=65).chain([u32::MAX]) {
                    let case = Case { width, height, padding, radius };
                    let mut old = case.input();
                    let mut new = old.clone();
                    case.run(baseline::blur_rgba_in_place, &mut old);
                    case.run(optimized::blur_rgba_in_place, &mut new);
                    assert_eq!(old, new, "{width}x{height}, padding={padding}, radius={radius}");
                }
            }
        }
    }
}
