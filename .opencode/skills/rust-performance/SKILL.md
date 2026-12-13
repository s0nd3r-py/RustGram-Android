---
name: rust-performance
description: Audit or optimize RustGram CPU, allocations, buffers and async concurrency using traced production callers, reproducible baselines and separate host/device evidence.
---

# RustGram performance workflow

Use this skill for RustGram performance audits, profiling plans or measured Rust
optimization work, especially tgnet, media decoding, DSP and JNI ownership.
Start with [the source audit](../../../docs/audits/rust-performance.md). Its
references describe the 2026-12-13 working tree; verify current code before reusing
a finding or number.

## Respect the authorized scope

Read the repository's `AGENTS.md` and the user's current constraints. Record HEAD,
dirty paths and allowed outputs before editing. Preserve existing changes.
When the task is documentation-only or forbids local builds, tests, benchmarks,
device use, commits or pushes, keep commands as proposed recipes and explicitly
mark measurements unavailable. Do not let this workflow expand that scope or
trigger a redundant permission request. Run implementation validation in the
authorized environment when implementation is part of the task.

Preserve Telegram visual behavior, intentional liquid glass, themes and account
data. Keep JNI/UniFFI contracts, wire formats and PCM/pixel output stable unless
the user explicitly requests a contract change. Do not add glibc, an allocator,
SIMD/dependency/profile changes or a public API as an incidental optimization.

For the full reference workflow, use ECC `benchmark-optimization-loop`,
`rust-patterns` and `rust-testing` when available in the setup-sources checkout.
Apply their baseline/change/compare loop, ownership and scoped-lock guidance, and
meaningful correctness tests within the current authorization. Do not add a
benchmark dependency or broad test suite just because a template mentions one.

## Trace the work before choosing a change

1. Find the real Android caller and initialization path. Follow Java/Kotlin →
   JNI/UniFFI → implementation → callback/output consumer. An exported function,
   generated binding or test is not proof of production traffic. State fallbacks,
   feature gates and missing callers.
2. At each boundary, identify borrowed/moved/cloned data, allocations and copies,
   owner/lifetime, pool misses and retained capacity. Cite paths, symbols and lines.
   Distinguish small enum/`Arc`/iterator clones from deep payload/string clones.
3. Follow async execution: actor handler, worker, disk/network waits, callback,
   `block_on`, Rayon `install`, `spawn_blocking`, channels and cancellation. Check
   which thread actually executes a synchronous function. Task spawning is not
   automatically nonblocking execution; Rayon `install` waits for its result.
4. Inventory each mutex's protected state and scope, including callbacks or I/O
   executed under its guard. Measure wait/hold time before replacing a mutex or
   proposing sharding. Separate a synchronous callback occupying a worker from
   a Rust guard held across `.await`.
5. Express bounds in both items and bytes across producers/accounts/threads.
   Include tasks waiting outside bounded channels, checked-out buffers, temporary
   copies and scratch retained after a burst. Check thresholds before/after adding
   an item; do not turn an approximate batching threshold into a hard byte cap.

For tgnet, start at `ConnectionsManager.java` and `tgnet/jni_bridge.rs`, then
`manager.rs`, `request.rs`, `buffers.rs`, `datacenter.rs`, `connection.rs` and
`transport.rs`. Check completion parsing as well as submission. The normal tgnet
route and standalone `MtprotoEngine` exports have different ownership and crypto
costs. Re-read current saturation/cancellation tests before changing scheduling.

For media, confirm the `ImageLoader` cache-queue route before claiming UI-thread
decode. Include compressed input, output capacity, format limits, UniFFI arrays
and Kotlin strings. For PCM, start at `AudioEnhance.MonoMixer`: the direct route
already borrows input/output and uses four-float state; the allocating fallback
is a separate comparison. Preserve intermediate i16 quantization and state.

## Make a small, falsifiable candidate set

Choose at most five candidates with a source-supported cost and a real caller.
For each, state the trigger, bounded internal change, expected resource effect,
baseline/fixture, correctness invariant, measurements and keep/drop gate.
Rank by measured impact when available; otherwise label the ranking provisional.
Account for setup/initialization frequency before extrapolating a hot loop to the
application. Do not repeat optimizations already present or call an allocation
site a measured bottleneck.

Avoid arbitrary queue/worker increases, unconditional buffer shrinking, unbounded
thread-local caches, per-event blocking-task offloads and approximate media math.
Bound cache retention process-wide when that is the claimed bound. Lossless,
nonblocking producers with a void submission API cannot acquire a hard memory
bound just by moving pending commands into another queue. Ordered config writes
and borrowed JNI reply buffers need explicit durability/lifetime treatment before
offloading.

## Freeze and compare

- Record baseline commit plus dirty diff/source hashes, candidate diff, fixture
  hashes, compiler/dependency versions, target, exact flags, CPU/OS and allocator.
  Keep the baseline immutable while other work proceeds.
- Read actual Cargo settings and scripts. At the audit anchor, release is
  `opt-level=z`, thin LTO, four codegen units, panic abort. The crate is a `cdylib`
  without an explicit benchmark target. Existing PowerShell dialog/PCM/blur
  scripts specify only the optimization level; the reciprocal-blur standalone
  harness also specifies LTO/codegen/panic. Recheck these facts after changes.
- Compare actual implementations under identical flags and input. Warm both
  independently; separate cold/pool-miss cases. Alternate AB/BA across 20 batches
  and at least 10 independent process trials. Use nonuniform deterministic input,
  `black_box`, appropriately long batches and saved raw samples. Keep setup and
  reset placement consistent with the declared measurement boundary.
- Check correctness outside timing with expected bytes/reference behavior and
  relevant regression cases. For stateful PCM, compare consecutive chunks and
  returned state, not only one output buffer. Preserve alias/read-only/length
  rejection at JNI boundaries. For tgnet, exercise partial writes, receive progress,
  congestion, cancellation, retry and ACK preservation with a controlled peer.
- Run a separate allocation pass covering alloc/alloc_zeroed/realloc/dealloc.
  Distinguish allocation calls, requested bytes, peak live bytes, cached capacity
  and PSS. Scope async counters to avoid blaming unrelated tasks. Time without
  allocator atomics as well; their overhead can change an apparent speedup.
- Report per-case paired medians, spread and confidence intervals. A mean per call
  or median of batch means is not p95/p99 latency. CPU and memory tradeoffs need
  explicit workload weighting and a declared acceptance rule. Use shared CI to
  gate correctness and archive timing evidence, not enforce noisy speed thresholds.

## Validate and report precisely

For authorized runtime changes, use the existing locked Rust checks, relevant
JNI/codec regressions, both Android ABI builds and APK pipeline described in the
audit. Add only tests that verify behavior or a material regression risk. Change
one mechanism per experiment; discard only your own unsuccessful candidate and
preserve unrelated work. Do not report commands as passed unless run evidence
exists for the reviewed source.

Keep three classes of evidence explicit: source-confirmed costs, measured host
results and measured device results. Historical results need their revision,
harness, profile, fixture and run link. The PCM script's fallback baseline comes
from current DSP source; do not silently label it a frozen historical commit.
Explain whether statistics are per-call means, batch medians or medians across
independent trials. Limit zero-allocation/zero-copy claims to their actual boundary.

ARM64 startup, native/Java heap, PSS, frame latency and power require matched device
runs. A prewarm function timer is not startup time; requested native allocation
bytes are not RAM. Keep themes, liquid glass, account data, thermal conditions,
content and build variant comparable, and store private logs outside the repo.
If device measurements are unavailable, state that directly and provide a
reproducible future plan without inventing gains.

Deliver the traced findings, a bounded candidate table, exact baseline/validation
commands, corrected claims and remaining evidence limits. For a documentation-only
task, finish by reviewing only the owned documents and their links/diff; no local
build or benchmark is needed to substantiate source inspection.
