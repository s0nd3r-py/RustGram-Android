<#
Host CPU/allocation benchmark using the actual DSP source. Compares the original
mix -> enhance pipeline to the direct-output implementation for 1024-frame
recording chunks. It excludes JNI/UniFFI marshalling and Android recorder time.
Default opt-level=z matches Cargo's release optimization level (without LTO).
#>
param(
    [ValidateRange(1, 1000000)][int]$Iterations = 10000,
    [ValidateSet('z', '3')][string]$OptLevel = 'z'
)
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$dsp = [IO.File]::ReadAllText((Join-Path $repoRoot 'rustgram-core/src/media/dsp.rs')).Replace('uniffi::Record', '')
$workPath = Join-Path ([IO.Path]::GetTempPath()) ('rustgram-pcm-bench-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $workPath | Out-Null
$harness = @"
#![allow(dead_code)]
mod dsp { $dsp }
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::{Duration, Instant};
struct CountAlloc;
static ALLOCS: AtomicUsize = AtomicUsize::new(0);
unsafe impl std::alloc::GlobalAlloc for CountAlloc {
    unsafe fn alloc(&self, l: std::alloc::Layout) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        std::alloc::System.alloc(l)
    }
    unsafe fn dealloc(&self, p: *mut u8, l: std::alloc::Layout) { std::alloc::System.dealloc(p, l); }
    unsafe fn realloc(&self, p: *mut u8, l: std::alloc::Layout, n: usize) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        std::alloc::System.realloc(p, l, n)
    }
}
#[global_allocator] static ALLOC: CountAlloc = CountAlloc;
type Run = fn(&[u8], &mut [u8], u8, &mut [f32; 4]);
fn baseline(input: &[u8], output: &mut [u8], profile: u8, state: &mut [f32; 4]) {
    let mix = dsp::mix_stereo_pcm16_to_mono(input, 48000.0, state[0], state[1], state[2], state[3]);
    *state = [mix.gain_a, mix.gain_b, mix.energy_a, mix.energy_b];
    let enhanced = dsp::enhance_voice_pcm(&mix.mono_pcm, profile);
    output.copy_from_slice(&enhanced);
}
fn direct(input: &[u8], output: &mut [u8], profile: u8, state: &mut [f32; 4]) {
    assert_eq!(dsp::mix_and_enhance_stereo_pcm16_into(input, output, 48000.0, profile, state), Some(output.len()));
}
fn batch(run: Run, input: &[u8], output: &mut [u8], profile: u8, calls: usize) -> Duration {
    let mut state = [0.5, 0.5, 0.0, 0.0];
    let start = Instant::now();
    for _ in 0..calls {
        run(std::hint::black_box(input), std::hint::black_box(output), profile, &mut state);
        std::hint::black_box(&*output);
    }
    start.elapsed()
}
fn allocation_count(run: Run, input: &[u8], output: &mut [u8], profile: u8) -> usize {
    let mut state = [0.5, 0.5, 0.0, 0.0];
    run(input, output, profile, &mut state);
    let before = ALLOCS.load(Ordering::Relaxed);
    run(std::hint::black_box(input), std::hint::black_box(output), profile, &mut state);
    ALLOCS.load(Ordering::Relaxed) - before
}
fn main() {
    let mut seed = 123u32;
    let input: Vec<u8> = (0..4096).map(|_| {
        seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
        (seed >> 24) as u8
    }).collect();
    for profile in 1..=3 {
        let mut old_output = vec![0; 2048];
        let mut new_output = old_output.clone();
        let old_alloc = allocation_count(baseline, &input, &mut old_output, profile);
        let new_alloc = allocation_count(direct, &input, &mut new_output, profile);
        assert_eq!(old_output, new_output);
        let mut old_time = Duration::ZERO;
        let mut new_time = Duration::ZERO;
        let iterations: usize = $Iterations;
        for pass in 0..20 {
            let calls = iterations / 20 + usize::from(pass < iterations % 20);
            if pass % 2 == 0 {
                old_time += batch(baseline, &input, &mut old_output, profile, calls);
                new_time += batch(direct, &input, &mut new_output, profile, calls);
            } else {
                new_time += batch(direct, &input, &mut new_output, profile, calls);
                old_time += batch(baseline, &input, &mut old_output, profile, calls);
            }
        }
        println!("profile={profile}: two-call {:.2} us, {old_alloc} native allocations; direct {:.2} us, {new_alloc} native allocations",
            old_time.as_secs_f64() * 1e6 / iterations as f64, new_time.as_secs_f64() * 1e6 / iterations as f64);
    }
}
"@
$sourcePath = Join-Path $workPath 'main.rs'
$binaryPath = Join-Path $workPath 'pcm-bench.exe'
[IO.File]::WriteAllText($sourcePath, $harness)
& rustc --edition 2021 -C "opt-level=$OptLevel" $sourcePath -o $binaryPath
if ($LASTEXITCODE -ne 0) { throw "rustc failed; source: $sourcePath" }
& $binaryPath
if ($LASTEXITCODE -ne 0) { throw 'PCM benchmark failed' }
