<#
Comparative host benchmark for the actual shared bitmap blur kernel. Builds
production Rust source and the frozen dfa9435 implementation with identical
optimization. Includes pixel equality and warmed native allocation checks.
Does not measure Android bitmap locks, frame latency, GPU work or battery use.
#>
param(
    [ValidateRange(20, 100000)][int]$Iterations = 100,
    [ValidateSet('z', '3')][string]$OptLevel = 'z'
)
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$workPath = Join-Path ([IO.Path]::GetTempPath()) ('rustgram-bitmap-blur-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $workPath | Out-Null
Copy-Item (Join-Path $repoRoot 'rustgram-core/src/media/bitmap_blur.rs') (Join-Path $workPath 'bitmap_blur.rs')
Copy-Item (Join-Path $PSScriptRoot 'bitmap_blur_baseline.rs') (Join-Path $workPath 'baseline.rs')
$harness = @'
#![allow(dead_code)]
mod bitmap_blur;
mod baseline;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Instant;

#[derive(Debug)]
enum RustGramError { InvalidArgument { reason: String } }
type RustResult<T> = Result<T, RustGramError>;

struct CountAlloc;
static ALLOCS: AtomicUsize = AtomicUsize::new(0);
static BYTES: AtomicUsize = AtomicUsize::new(0);
unsafe impl std::alloc::GlobalAlloc for CountAlloc {
    unsafe fn alloc(&self, layout: std::alloc::Layout) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        BYTES.fetch_add(layout.size(), Ordering::Relaxed);
        std::alloc::System.alloc(layout)
    }
    unsafe fn alloc_zeroed(&self, layout: std::alloc::Layout) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        BYTES.fetch_add(layout.size(), Ordering::Relaxed);
        std::alloc::System.alloc_zeroed(layout)
    }
    unsafe fn realloc(&self, ptr: *mut u8, layout: std::alloc::Layout, size: usize) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        BYTES.fetch_add(size, Ordering::Relaxed);
        std::alloc::System.realloc(ptr, layout, size)
    }
    unsafe fn dealloc(&self, ptr: *mut u8, layout: std::alloc::Layout) {
        std::alloc::System.dealloc(ptr, layout);
    }
}
#[global_allocator] static ALLOCATOR: CountAlloc = CountAlloc;

type Run = fn(&mut [u8], u32, u32, usize, u32);
fn before(pixels: &mut [u8], w: u32, h: u32, stride: usize, radius: u32) {
    baseline::baseline(pixels, w, h, stride, radius).unwrap();
}
fn after(pixels: &mut [u8], w: u32, h: u32, stride: usize, radius: u32) {
    bitmap_blur::blur_rgba_in_place(pixels, w, h, stride, radius).unwrap();
}
fn allocation(run: Run, pixels: &mut [u8], w: u32, h: u32, stride: usize, r: u32) -> (usize, usize) {
    run(pixels, w, h, stride, r);
    let count = ALLOCS.load(Ordering::Relaxed);
    let bytes = BYTES.load(Ordering::Relaxed);
    run(std::hint::black_box(&mut *pixels), w, h, stride, r);
    std::hint::black_box(&*pixels);
    (ALLOCS.load(Ordering::Relaxed) - count, BYTES.load(Ordering::Relaxed) - bytes)
}
fn batch(run: Run, input: &[u8], pixels: &mut [u8], w: u32, h: u32, stride: usize, radius: u32, calls: usize) -> f64 {
    let mut elapsed = 0.0;
    for _ in 0..calls {
        // Reset outside the timed section, so repeated samples see the same
        // nonuniform input and cannot converge to an easy uniform frame.
        pixels.copy_from_slice(input);
        let start = Instant::now();
        run(std::hint::black_box(pixels), w, h, stride, radius);
        elapsed += start.elapsed().as_secs_f64();
        std::hint::black_box(&*pixels);
    }
    elapsed / calls as f64
}
fn median(values: &mut [f64]) -> f64 {
    values.sort_by(|a,b| a.total_cmp(b));
    (values[values.len() / 2 - 1] + values[values.len() / 2]) * 0.5
}
fn main() {
    let iterations: usize = std::env::args().nth(1).unwrap().parse().unwrap();
    for (w,h,padding,r) in [(96,48,0,7), (384,216,16,12), (1280,720,0,24)] {
        let stride = w as usize * 4 + padding;
        let mut seed = 20261212u32;
        let input: Vec<u8> = (0..stride * h as usize).map(|_| {
            seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
            (seed >> 24) as u8
        }).collect();
        let mut original = input.clone();
        let mut optimized = input.clone();
        before(&mut original, w, h, stride, r);
        after(&mut optimized, w, h, stride, r);
        assert_eq!(original, optimized, "pixel or padding mismatch at {w}x{h}");
        let old_alloc = allocation(before, &mut original, w,h,stride,r);
        let new_alloc = allocation(after, &mut optimized, w,h,stride,r);
        assert_eq!(old_alloc, (1, w as usize * h as usize * 4));
        if w as usize * h as usize * 4 + w as usize * 16 <= 1024 * 1024 {
            assert_eq!(new_alloc, (0,0), "warmed cached blur must not allocate at {w}x{h}");
        } else {
            // Full-resolution images deliberately allocate temporary scratch
            // instead of retaining megabytes on a long-lived render thread.
            assert_eq!(new_alloc, (2, w as usize * h as usize * 4 + w as usize * 16));
        }
        let mut old_samples = [0.0; 20];
        let mut new_samples = [0.0; 20];
        for pass in 0..20 {
            let calls = iterations / 20 + usize::from(pass < iterations % 20);
            if pass % 2 == 0 {
                old_samples[pass] = batch(before, &input, &mut original, w,h,stride,r,calls);
                new_samples[pass] = batch(after, &input, &mut optimized, w,h,stride,r,calls);
            } else {
                new_samples[pass] = batch(after, &input, &mut optimized, w,h,stride,r,calls);
                old_samples[pass] = batch(before, &input, &mut original, w,h,stride,r,calls);
            }
        }
        println!("{w}x{h}, stride {stride}, radius {r}: before {:.2} us, {} allocations / {} bytes; after {:.2} us, {} allocations / {} bytes",
            median(&mut old_samples) * 1e6, old_alloc.0, old_alloc.1,
            median(&mut new_samples) * 1e6, new_alloc.0, new_alloc.1);
    }
}
'@
$sourcePath = Join-Path $workPath 'main.rs'
$binaryPath = Join-Path $workPath 'bitmap-blur-bench.exe'
[IO.File]::WriteAllText($sourcePath, $harness)
& rustc --edition 2021 -C "opt-level=$OptLevel" $sourcePath -o $binaryPath
if ($LASTEXITCODE -ne 0) { throw "Bitmap blur benchmark compilation failed: $workPath" }
& $binaryPath $Iterations
if ($LASTEXITCODE -ne 0) { throw 'Bitmap blur benchmark failed' }
