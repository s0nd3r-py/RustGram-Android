<#
Reproduces the Rust dialog-sort CPU/allocation comparison against commit e16c996.
Run from any directory:
  pwsh -File Tools/benchmarks/dialog_sort.ps1
Requires git and rustc on PATH and e16c996 in this checkout's history.

Conditions: rustc opt-level=z by default (matching production), 4096 normal
dialogs (no pins/folders), 2000 calls,
first already sorted and then permuted by (index * 7919) % count. Each timed
iteration resets the 24-byte packed input and invokes the native sorting code.
The old/new sort alternate in 20 timed batches to reduce scheduling/frequency bias.
Allocation counts cover one invocation after warmup. The script embeds the
actual old/new function sources, not a separate reimplementation of either.

This is a host CPU microbenchmark, not an Android/JNI/UI frame measurement.
Use -OptLevel 3 to compare the maximum-speed optimization profile. Repeat
measurements on the target phone before making claims about end-to-end
application speed or battery use; this harness does not reproduce Cargo's LTO.
#>
param(
    [ValidateRange(2, 1000000)][int]$DialogCount = 4096,
    [ValidateRange(1, 1000000)][int]$Iterations = 2000,
    [ValidateSet('z', '3')][string]$OptLevel = 'z'
)
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$sourcePath = Join-Path $repoRoot 'rustgram-core/src/engine/controller.rs'
$referenceLines = & git -C $repoRoot show 'e16c996:rustgram-core/src/controller.rs'
if ($LASTEXITCODE -ne 0) { throw 'Cannot read reference commit e16c996' }
$reference = $referenceLines -join "`n"
$current = [IO.File]::ReadAllText($sourcePath)
function Get-SortSource([string]$source) {
    $end = $source.IndexOf('/// Fast per-account')
    if ($end -lt 0) { throw 'Cannot find the dialog-sort source boundary' }
    return $source.Substring(0, $end).Replace('use dashmap::DashMap;', '')
}
$referenceSort = Get-SortSource $reference
$currentSort = Get-SortSource $current
$workPath = Join-Path ([IO.Path]::GetTempPath()) ('rustgram-dialog-bench-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $workPath | Out-Null
$harness = @"
#![allow(unused_imports)]
mod baseline { $referenceSort }
mod optimized { $currentSort }
use std::time::Instant;
use std::sync::atomic::{AtomicUsize, Ordering};
struct CountAlloc;
static ALLOCS: AtomicUsize = AtomicUsize::new(0);
unsafe impl std::alloc::GlobalAlloc for CountAlloc {
    unsafe fn alloc(&self, layout: std::alloc::Layout) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        std::alloc::System.alloc(layout)
    }
    unsafe fn dealloc(&self, p: *mut u8, layout: std::alloc::Layout) {
        std::alloc::System.dealloc(p, layout)
    }
    unsafe fn realloc(&self, p: *mut u8, layout: std::alloc::Layout, size: usize) -> *mut u8 {
        ALLOCS.fetch_add(1, Ordering::Relaxed);
        std::alloc::System.realloc(p, layout, size)
    }
}
#[global_allocator] static ALLOC: CountAlloc = CountAlloc;
fn input(count: usize, shuffled: bool) -> Vec<u8> {
    let mut out = vec![0; count * 24];
    for i in 0..count {
        let b = &mut out[i * 24..i * 24 + 24];
        b[..4].copy_from_slice(&(i as i32).to_le_bytes());
        let rank = if shuffled { (i * 7919) % count } else { i };
        b[16..24].copy_from_slice(&((count - rank) as i64).to_le_bytes());
    }
    out
}
fn allocations(sort: fn(&mut [u8], usize, i32) -> bool, buf: &mut [u8], source: &[u8], count: usize) -> usize {
    buf.copy_from_slice(source);
    assert!(sort(buf, count, 0));
    buf.copy_from_slice(source);
    let before = ALLOCS.load(Ordering::Relaxed);
    assert!(sort(buf, count, 0));
    ALLOCS.load(Ordering::Relaxed) - before
}
fn batch(sort: fn(&mut [u8], usize, i32) -> bool, buf: &mut [u8], source: &[u8], count: usize, iterations: usize) -> std::time::Duration {
    let start = Instant::now();
    for _ in 0..iterations {
        buf.copy_from_slice(source);
        std::hint::black_box(sort(std::hint::black_box(&mut *buf), count, 0));
    }
    start.elapsed()
}
fn bench_pair(source: &[u8], count: usize) {
    let old = baseline::sort_dialogs_in_buffer;
    let new = optimized::sort_dialogs_in_buffer;
    let mut old_buf = source.to_vec();
    let mut new_buf = source.to_vec();
    let old_alloc = allocations(old, &mut old_buf, source, count);
    let new_alloc = allocations(new, &mut new_buf, source, count);
    assert_eq!(&old_buf[..count * 4], &new_buf[..count * 4]);
    let iterations: usize = $Iterations;
    let mut old_time = std::time::Duration::ZERO;
    let mut new_time = std::time::Duration::ZERO;
    // Alternate first/second order in short batches to reduce load/frequency bias.
    for pass in 0..20 {
        let calls = iterations / 20 + usize::from(pass < iterations % 20);
        if pass % 2 == 0 {
            old_time += batch(old, &mut old_buf, source, count, calls);
            new_time += batch(new, &mut new_buf, source, count, calls);
        } else {
            new_time += batch(new, &mut new_buf, source, count, calls);
            old_time += batch(old, &mut old_buf, source, count, calls);
        }
    }
    println!("baseline e16c996: {:.2} us/call, {} warmed allocations/call", old_time.as_secs_f64() * 1e6 / iterations as f64, old_alloc);
    println!("working tree: {:.2} us/call, {} warmed allocations/call", new_time.as_secs_f64() * 1e6 / iterations as f64, new_alloc);
}
fn main() {
    let n = $DialogCount;
    for shuffled in [false, true] {
        let source = input(n, shuffled);
        println!("{} dialogs, shuffled={}", n, shuffled);
        bench_pair(&source, n);
    }
}
"@
$harnessPath = Join-Path $workPath 'main.rs'
$binaryPath = Join-Path $workPath 'sort-bench.exe'
[IO.File]::WriteAllText($harnessPath, $harness)
Write-Output "rustc opt-level=$OptLevel; dialogs=$DialogCount; iterations=$Iterations"
& rustc --edition 2021 -C "opt-level=$OptLevel" $harnessPath -o $binaryPath
if ($LASTEXITCODE -ne 0) { throw "rustc failed; generated source: $harnessPath" }
& $binaryPath
if ($LASTEXITCODE -ne 0) { throw 'Benchmark failed' }
Write-Output "Generated source and executable: $workPath"
