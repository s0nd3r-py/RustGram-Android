# Rust CPU, memory and concurrency audit

Audit date: 2026-12-13. Source anchor: `d9a026ef6320fce6bcb1bc9a5a61887e14f5643f`
plus the existing working-tree changes, particularly `tgnet/connection.rs`,
`mtproto.rs`, `file_loader.rs` and `RustEventDispatcher.kt`. Line references below
describe that working tree; HEAD alone does not reproduce it.

The strongest next experiments are removing repeated init-parameter clones,
measuring large-packet allocation churn, reducing command-overflow task overhead,
streaming TGS files, and fusing two direct PCM passes with identical output.
These are source-supported hypotheses, not measured bottlenecks or promised gains.
Socket scratch reuse, borrowing during container assembly, and the direct PCM JNI
path already exist. Reciprocal blur normalization is already under test and is
excluded from the new candidate set.

This pass created only this audit and the repository's `rust-performance` skill.
It ran no build, test, benchmark or device operation and changed no runtime code,
API, dependency, libc, UI, theme or liquid-glass behavior. Existing unrelated edits
were preserved. The ECC `benchmark-optimization-loop`, `rust-patterns` and
`rust-testing` skills were read first and applied to the proposed methodology.

Integration amendment: the original source observations below remain anchored
to the audited snapshot. `e789e470` now uses one FIFO overflow drain rather than
one sender task for each deferred command; its queue is still uncapped. The
manifest/CI follow-up gates the host UniFFI generator behind `bindgen-cli`, builds
Android with `--lib`, and narrows unused runtime features. These changes have no
current measured CPU, allocation or APK-size benefit. Consult
[the stabilization record](../stabilization-2026-12-13.md) for exact-revision CI
evidence and the separate historical blur measurements.

## Build and measurement facts

[Cargo.toml](../../rustgram-core/Cargo.toml#L7) declares a `cdylib`, with no explicit
benchmark target or Criterion dependency. Release uses `opt-level = "z"`,
`lto = "thin"`, `codegen-units = 4`, and `panic = "abort"`. Dependencies include
Tokio with `full`, Rayon, JNI/UniFFI and flate2 with `zlib-rs`. This is a size-oriented
release profile; an `opt-level=3` result is a separate experiment.

The [workflow](../../.github/workflows/build_rustgram.yml#L43) runs
`cargo test --locked --lib` and `cargo check --locked --all-targets`. Its Android
[build step](../../.github/workflows/build_rustgram.yml#L196) uses:

```bash
# Working directory: rustgram-core; reference commands, not run in this audit.
cargo ndk -t arm64-v8a -t armeabi-v7a -o ../TMessagesProj/src/main/jniLibs build --release --locked
cargo run --release --locked --bin uniffi-bindgen -- generate --library --config uniffi.toml --language kotlin --out-dir ../TMessagesProj/src/main/java --no-format ../TMessagesProj/src/main/jniLibs/arm64-v8a/librustgram_core.so
```

NDK is `27.2.12479018`; the core workflow selects the moving `stable` Rust toolchain.
Record the resolved `rustc -Vv`, Cargo, cargo-ndk and NDK versions for each future
run. CI subsequently strips native libraries with `llvm-strip --strip-unneeded`.
Keep an unstripped matching artifact for profiling; compare packaged artifacts
when reporting APK/library size. No glibc substitution is needed or proposed for
the Android/bionic target.

## Active execution and ownership

### Requests, serialization and replies

1. The native library registers the tgnet JNI implementation in
   [JNI_OnLoad](../../rustgram-core/src/lib.rs#L740). Java
   [sendRequest](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L419)
   normally posts to `stageQueue`; `sendRequestSync` calls the same submission
   helper immediately. The helper computes TL size, writes into a native-backed
   `NativeByteBuffer`, then calls `native_sendRequest`.
2. [cm_send_request](../../rustgram-core/src/tgnet/jni_bridge.rs#L262) reconstructs
   ownership of that pooled buffer, copies `as_bytes()` into a `Vec<u8>`, and
   returns the original buffer to the pool on drop. This is an active full-body
   copy, even though Java initially writes into native memory. The vector moves
   into `ManagerCmd::SendJavaRequest` and then `RpcPayload::ApiRaw`.
3. The per-account [manager actor](../../rustgram-core/src/tgnet/manager.rs#L280)
   owns request/DC/session state. Its synchronous handlers run inside one async
   task. [process_request_queue](../../rustgram-core/src/tgnet/manager.rs#L3717)
   scans running requests, builds temporary maps/vectors, drains the queued vector
   with `mem::take`, requeues deferred requests, serializes bodies and dispatches
   batches. Capacity of the old queued vector is released after that drain;
   requeued items can grow a replacement vector. Empty `Vec`/map construction
   alone is not proof of a heap allocation on every call.
4. [serialize_with_invoke_after](../../rustgram-core/src/tgnet/request.rs#L200)
   calculates size by calling the same serializer, then serializes into a pooled
   buffer. [TlObject::get_object_size](../../rustgram-core/src/tgnet/buffers.rs#L747)
   uses an empty size-calculator buffer, so the calculator itself needs no payload
   storage. However, `InitConnection` serialization does
   `JsonValue::Object(params.clone())` on **both** traversals. Cloning its vector,
   keys and string/nested values can allocate despite size-only output. Layer and
   init wrappers also use `Box` and own strings during
   [construction](../../rustgram-core/src/tgnet/manager.rs#L3652).
5. `CAN_COMPRESS` requests synchronously attempt gzip in the
   [queue drain](../../rustgram-core/src/tgnet/manager.rs#L4259).
   [try_compress_if_smaller](../../rustgram-core/src/tgnet/request.rs#L178) sizes,
   serializes and compresses first, even when compression is rejected. Accepted
   compression retains both the compressed vector and boxed original payload
   for later unwrapping. Frequency, sizes and compression benefit are unmeasured.
6. [send_batch_to_connection](../../rustgram-core/src/tgnet/manager.rs#L4451)
   makes request-ID/chunk bookkeeping vectors. Its approximately 3 KiB chunk
   threshold is checked after adding a body, so it is not a strict frame-size cap.
   [wrap_in_container](../../rustgram-core/src/tgnet/manager.rs#L5356) already
   borrows bodies: cloning its iterator does not clone payload buffers. It still
   copies those bodies into one final pooled container. An ordinary single
   message can bypass container assembly.
7. [Datacenter::encrypt_packet](../../rustgram-core/src/tgnet/datacenter.rs#L673)
   writes the body and padding into a final pooled packet, hashes it and encrypts
   the packet **in place**. Do not attribute the allocating convenience crypto
   functions in `mtproto.rs` to this tgnet path. Receiving similarly decrypts
   the socket packet in place in
   [on_connection_data_received](../../rustgram-core/src/tgnet/manager.rs#L2226).
8. Decoding [rpc_result and unknown objects](../../rustgram-core/src/tgnet/mtproto_scheme.rs#L1596)
   copies body bytes into separate pooled buffers. Gzipped RPC replies additionally
   copy packed input, decompress to a vector with a 16 MiB output limit, then copy
   to another pooled buffer in
   [handle_rpc_result](../../rustgram-core/src/tgnet/manager.rs#L2990).
9. The [completion delegate](../../rustgram-core/src/tgnet/jni_bridge.rs#L1029)
   exposes a pooled buffer to Java for the duration of a synchronous call, then
   reclaims it. Java [onRequestComplete](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L577)
   immediately invokes the registered callback; the
   [callback body](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L441)
   wraps the direct buffer and **deserializes the response before posting** the
   completed object to `stageQueue`. That Java parsing time therefore extends
   the manager handler's wall time. Posting the later application callback does
   not make the entire completion asynchronous. A future offload must retain
   native-buffer ownership until parsing finishes; moving the current pointer
   across a queue without that ownership would be invalid.

The standalone `send_mtproto_request` export follows
[MtprotoEngine::send_encrypted_request](../../rustgram-core/src/mtproto.rs#L699),
which clones a replay payload/auth key, spawns socket work and waits through
`Runtime::block_on`. It is not the Java `ConnectionsManager.native_sendRequest`
route. Searches found generated bindings but no production Java/Kotlin invocation
of `sendMtprotoRequest` or `startParallelDcDownload`. Network-state notifications
do reach this engine; that does not establish active request throughput there.
The existing parallel downloader already uses admission before spawning chunks
and [spawn_blocking](../../rustgram-core/src/file_loader.rs#L274) around its
synchronous socket/disk API. Do not report that repaired path as still blocking
a Tokio worker directly.

### Socket buffers, pool and channel bounds

| Source | Confirmed behavior | Measurement needed |
| --- | --- | --- |
| [Connection runner](../../rustgram-core/src/tgnet/connection.rs#L604) | Reuses a 128 KiB media read buffer (otherwise at most 64 KiB), write/TLS buffers and frame scratch. Async reads/writes preserve partial-write position and can observe cancellation. | Buffer-capacity high water, idle retention, write-batch sizes and latency under simultaneous upload/download. |
| [Write coalescing](../../rustgram-core/src/tgnet/connection.rs#L630) | Encodes at most 16 queued packets per batch; checks a 256 KiB threshold before adding the next packet. A packet can exceed the threshold. FakeTLS then copies into retained record output. | Bytes copied and CPU per payload byte; do not call this a strict 256 KiB memory limit. |
| [Transport receive](../../rustgram-core/src/tgnet/transport.rs#L320) | Appends/decrypts into retained `rx_buf`, copies complete packets into pooled buffers and compacts once per feed. Accepted packet length is capped at 2 MiB. | Fragmented/coalesced packets, `rx_buf` capacity after a large burst, pool misses and copy cost. Reuse is not zero-copy. |
| [FakeTLS receive](../../rustgram-core/src/tgnet/transport.rs#L540) | Retains record bytes, copies application bytes to caller scratch, then feeds transport. | Separate direct/SOCKS/FakeTLS profiles; their copy counts differ. |
| [BuffersStorage](../../rustgram-core/src/tgnet/buffers.rs#L533) | All buckets share one `std::sync::Mutex`; checkout and return take it. Misses release it before allocating zeroed backing storage plus the buffer box. Capacities above 160,000 bytes are not cached. | Misses/returns by size, lock wait/hold distributions, outstanding bytes, allocator CPU. The mutex's existence does not establish contention. |
| [Pool retention](../../rustgram-core/src/tgnet/buffers.rs#L593) | Bucket count limits imply at most 2,231,920 B of cached backing storage, excluding metadata and Java global refs. Checked-out buffers and other scratch are additional memory. | Actual bucket occupancy and process/native heap after idle; cached capacity is not peak live memory or PSS. |
| [Manager channels](../../rustgram-core/src/tgnet/manager.rs#L254) | Command and socket channels each hold 1,024 messages. Full command submission spawns a sender task retaining the command until `send().await` completes. | Overflow task count/lifetime and retained payload bytes. Channel capacity does **not** bound waiting producer tasks or all pending requests. |
| [Socket event dispatch](../../rustgram-core/src/tgnet/connection.rs#L745) | Packet/quick-ACK delivery awaits a cancelable bounded send. Lifecycle disconnect delivery is also reliable/cancelable; byte-stat events use best-effort `try_send`. | Distinguish congestion from lost best-effort accounting; retain cancellation behavior under a full channel. |
| [Outbound queue](../../rustgram-core/src/tgnet/connection.rs#L371) | Capacity is 256 **packets**, not a byte budget. Full returns false without disconnecting. The manager stops the rejected batch, resets unsent requests for retry and restores unsent ACKs. | Queued bytes, rejection rate, retry delay and accepted-packet duplication. Increasing capacity can raise memory without improving service rate. |

`NativeByteBuffer::write_byte_buffer` contains a
[temporary `to_vec`](../../rustgram-core/src/tgnet/buffers.rs#L338), but no Rust
callsite was found outside its definition. `ByteStream` is exercised in tests;
the active socket runner uses its own retained vectors. Neither is promoted as
a hot-path intervention without a caller trace. Small enum clones such as
`InternalRequestKind::clone` are also different from payload/string clones.

### Work inside async tasks and mutex scopes

The [shared runtime](../../rustgram-core/src/runtime.rs#L38) has four Tokio worker
threads. [tgnet_runtime](../../rustgram-core/src/tgnet/connection.rs#L32) normally
uses that runtime; its two-worker/current-thread fallback is conditional on
initialization failure, not a second normal pool. Rayon has 2–6 workers, based on
available parallelism. [init_rust_core](../../rustgram-core/src/lib.rs#L138)
initializes both; startup thread/memory costs need device measurement.

The [actor loop](../../rustgram-core/src/tgnet/manager.rs#L763) selects command,
socket and one-second timer work, draining at most 64 **additional** messages
after the first receive. There is no `.await` inside those handlers. Each turn
can therefore run up to 65 handlers, each with serialization, crypto, gzip or JNI
work, before returning to `select!`. Other Tokio workers can service other tasks,
but replies/timers for this account still wait for its actor. Fair selection is
already present; the old unconditional command-starvation diagnosis is obsolete.

[load_config/save_config](../../rustgram-core/src/tgnet/manager.rs#L1236) perform
ordinary file work in these synchronous handlers. Saving serializes twice;
`serialize_config_into` collects session IDs on both passes.
[Config](../../rustgram-core/src/tgnet/config.rs#L65) does file metadata checks,
backup/rename, writes, flush and `sync_all` synchronously. Count save frequency and
time each phase before proposing offload. A task per save could reorder writes
and backup recovery; any later offload needs a single ordered writer, unchanged
durability/recovery behavior, and completion handling. Moving the whole actor
to `spawn_blocking` would not resolve its own reply delay.

[emit_event](../../rustgram-core/src/runtime.rs#L153) spawns a task per event,
pushes under a Tokio mutex, and schedules a roughly 4 ms flush. `mem::take` hands
the vector capacity to the batch, leaving an empty queue; later batches can
allocate again. It invokes the synchronous UniFFI callback while holding the
callback mutex, after releasing the queue mutex. This is not a lock guard held
across an explicit Rust `.await`, but callback execution still occupies a worker
and blocks callback replacement. The Kotlin
[callback](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt#L77)
normally posts UI processing, so do not claim it renders the UI under that Rust
mutex. Measure marshalling, callback duration, event rate and batch size first;
the regular tgnet JNI completion path above does not use this event queue.

There is another concrete blocking async callsite in
[cold-start prewarm](../../rustgram-core/src/cold_start.rs#L45): an async task
directly calls `prewarm_account_sync`, which opens SQLite and loads dialogs.
[ApplicationLoader](../../TMessagesProj/src/main/java/org/telegram/messenger/ApplicationLoader.java#L383)
reaches it through the dispatcher. The prewarm also clones dialog vectors for its
cache and return value. Trace its scheduling/overlap with startup before changing
it; its stored `warmup_ms` times only that function, not launch-to-first-frame.
By comparison, `storage.rs`'s scrolling sleep is on its
[dedicated DB writer thread](../../rustgram-core/src/storage.rs#L315), so a grep
hit for `thread::sleep` there is not evidence of a Tokio-worker sleep.

### Media and DSP reachability

| Path | Active caller and ownership | Implication |
| --- | --- | --- |
| TGS file decode | [ImageLoader.decompressGzip](../../TMessagesProj/src/main/java/org/telegram/messenger/ImageLoader.java#L837) → dispatcher → synchronous UniFFI file export → [decompress_tgs_file](../../rustgram-core/src/media.rs#L78). The compressed Lottie branch calls it in `CacheOutTask`; queue submissions exist at `ImageLoader.java:3278`. | The traced production path already runs on an image cache queue. `rayon_pool.install` waits synchronously for work completion; it is not an asynchronous JNI return. Do not assert this caller decodes on the UI thread. |
| TGS buffers | `File::read_to_end` holds the whole compressed file; decoder builds output with an initial `compressed.len() * 4` reservation. The gzip output read is limited to 16 MiB + 1 byte. A leading `{` instead returns a full plain-JSON copy. | The output read limit does not cap compressed-file buffering, the initial reserve or the plain-JSON fast path. Output travels back through UniFFI to `ByteArray`, then Kotlin constructs a UTF-8 `String`. Streaming input would leave those output costs. |
| UniFFI byte arrays | [Generated converter](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/rustgram_core.kt#L1943) writes bytes into an allocated RustBuffer and allocates/copies a Kotlin array when lifting. [RustBuffer conversion](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/rustgram_core.kt#L172) frees the serialized buffer after lifting. | A Rust kernel allocation count excludes Java/JNA/ART allocations and boundary copies. Do not manually edit generated bindings to optimize this. |
| Recording PCM | `MediaController.java:1235` calls `MonoMixer.read`; round-video/instant-camera code also constructs a mixer. [MonoMixer](../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/chats/AudioEnhance.kt#L293) reuses a direct stereo buffer and four-float state, attempts direct JNI, and keeps the older UniFFI fallback. | The warmed direct route already avoids intermediate PCM vectors; recorder/buffer creation and JNI validation remain outside a kernel-only measurement. Measure direct/fallback hit rates separately. |
| Direct DSP kernel | [JNI](../../rustgram-core/src/ndk_media.rs#L332) checks lengths, disjoint regions and writable output, borrows input/output memory and copies four floats of state to/from the stack. [DSP](../../rustgram-core/src/dsp.rs#L24) writes caller output, with an energy pass, quantized mix pass, then enhancement pass for nonzero profiles. | No `Vec` allocation in the kernel; there is still arithmetic and multiple passes. State/quantization/rounding are part of the output contract. |
| Fallback PCM | [AudioEnhance](../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/chats/AudioEnhance.kt#L339) copies input to a reusable byte array, calls allocating mix/enhance exports and writes output back. | Existing 2 → 0 native-allocation figures compare this two-call Rust pipeline with the direct kernel, not two current direct implementations. |
| Beat/waveform | `CGProfileMusicBeat.consume` copies at most 4,096 bytes before calling Rust; no production construction/consume call was found. `encodeVoiceWaveform` has no production caller found; [nativeEncodeWaveform](../../rustgram-core/src/ndk_media.rs#L316) copies the Java input array and produces another Java array. | Exported functions and listeners alone do not establish active media traffic. Do not use these as a claimed app-wide hot path. |

The batch TGS export uses `par_iter` inside synchronous `install`; no production
batch caller was found. Do not increase Rayon threads or parallelize every small
decode from its existence alone. Simultaneous cache loading, recording and tgnet
work need a shared-runtime/CPU-load scenario before changing worker counts.

## Five bounded experiments

All changes below are proposed for later authorized work. Keep existing JNI,
UniFFI, TL wire format, codec behavior and user-visible output. Each experiment
changes one mechanism; a failed hypothesis is a valid outcome.

| ID / priority | Hypothesis and bounded change | Baseline and acceptance |
| --- | --- | --- |
| R1 / first | Serializing init parameters through a private borrowed object view/helper can remove `params.clone()` on size and write passes without changing exported types or wrapper ownership. Only init-wrapped payloads benefit. | Pin actual `RpcPayload`/JSON sources. Compare plain raw, layer-only, init with 2/6/nested entries, invoke-after, and compressed/uncompressed payloads at 128 B, 4 KiB and 1 MiB. Include wrapper construction separately. Require identical bytes and computed sizes, removal of the targeted clone allocations on both traversals, and no meaningful plain-request regression. Report reconnect/init frequency before estimating whole-app savings. |
| R2 / measure before implementation | Packets above 160,000 B may repeatedly allocate/free despite retained socket scratch. Trial **only** large-buffer reuse with a process-wide additional cache cap of at most 4 MiB; keep the existing small buckets and mutex design. | Baseline raw pool checkout/copy/return at 160,000/160,001 B. Separately use valid aligned/encrypted frames for full transport→RPC parsing around that boundary, at 256 KiB, 1 MiB and near the 2 MiB protocol limit; include headers/padding in wire-size accounting. Exercise 1/4/8 producers and 1/3 accounts, burst then idle. Record pool miss rate, allocation count/bytes, live/high-water bytes, lock waits and CPU. Require a repeatable churn reduction, unchanged protocol results, bounded retained backing storage including all accounts, and no latency/throughput regression beyond measured noise. Drop the cache if misses or retained-memory cost do not justify it. Pool sharding needs separate contention evidence. |
| R3 / load hypothesis | One owned overflow-drain task may reduce task allocations compared with spawning one waiter per full command send. Preserve non-coalescible commands, cancellation and actor ordering requirements; account for every retained command byte. | Hold a controlled actor consumer, submit bursts of 1,024/4,096/16,384 commands with small and large payloads, then drain alongside replies/ticks. Compare spawned/peak tasks, queue and overflow bytes, enqueue-to-handle p50/p95/p99 and drain time. Require no lost/duplicate commands, defined ordering and bounded task count. A single drain **does not bound payload memory** under arbitrarily fast lossless producers. With the existing void JNI submission contract, defer any hard admission/memory bound that would require a public contract or delivery-semantics change. Do not claim a larger channel solves this. |
| R4 / media memory | Read gzip TGS from a buffered file stream into the existing owned output instead of retaining the entire compressed input and reserving from its size. Preserve the file export and synchronous return. | Use hashed fixtures spanning small/large compressed size and expansion ratio, leading-`{` JSON, malformed/truncated gzip, member/trailing-byte cases, and output at/over 16 MiB. Split warm-file decode from cold-file I/O and UniFFI/String costs. Require identical returned bytes/error behavior, preserved gzip output limit and plain-JSON semantics, lower peak live bytes for large compressed input, and no material decode regression. Do not introduce a new plain-JSON cap or claim all output/boundary copies disappear. |
| R5 / DSP CPU | After the unchanged energy pass, combine the mix and enhancement loops while preserving the intermediate **i16** quantization in a local value. Keep gains, enhancement recurrence and sample order unchanged. | Compare actual direct kernels for 1/64/1,024/4,096 frames, profiles 0/1/2/3/255, silence, alternating extremes, deterministic noise, several rates and consecutive chunks. Require byte-identical output and bit-identical four-float state on the same toolchain/target, unchanged invalid/truncated-buffer handling and zero warmed kernel allocations. Use the direct JNI harness for alias/read-only/length checks. Reject changed floating-point association, approximate `tanh`, fast-math/FMA changes or altered quantization. Pursue only if kernel time improves beyond noise. |

For CPU candidates, use a provisional practical floor of 5% paired median
improvement with a 95% confidence interval excluding no improvement. Memory
candidates may succeed on lower allocations/peak live bytes with equivalent CPU;
investigate a matched CPU/latency regression above 3% or outside baseline noise.
These are proposed decision rules, not observed results or hard shared-runner CI
timing gates. State workload weighting before making a tradeoff across cases.

Config persistence, synchronous JNI parsing, prewarm scheduling and event batching
are confirmed places to instrument, but are not extra implementation proposals
in this five-experiment set. Offloading them requires ownership/order evidence
beyond a kernel microbenchmark. Removing the request-entry copy likewise needs
proof of retry lifetime and Java buffer reuse before changing native ownership.

## Reproducible baseline and validation plan

1. Freeze a baseline commit **and dirty diff/source hashes**, candidate diff, fixture
   hashes, compiler versions, target/ABI, profile, dependency lockfile, host CPU/OS,
   allocator and runner identity. The current dirty checkout must not silently
   become a different baseline while another task edits it. Use immutable CI
   inputs or source snapshots for future comparisons.
2. Check correctness outside timing using independent expected bytes/reference
   behavior and the existing regression suites. Benchmark actual source, not a
   hand-written substitute. No new tgnet/TGS benchmark target exists today:
   implement and review a narrow harness in a separately authorized change before
   publishing numbers. `cargo bench` alone does not reproduce this plan.
3. Separate first-call initialization/pool misses from warmed work. Warm baseline
   and candidate independently. Preallocate input/output outside kernel timing,
   reset identical nonuniform input, use `black_box`, alternate AB/BA in 20 paired
   batches and run at least 10 independent process trials. Calibrate each batch
   to exceed timer noise. Keep setup/reset inside timing only when it is explicitly
   part of the measured boundary. For PCM, reset initial state per pair and also
   test a continuous stream so stateful behavior is represented.
4. Retain raw batch/trial samples. Report units, per-case medians, dispersion and
   paired confidence intervals across independent trials. Use at least 1,000
   completed operations for load-test latency percentiles; do not infer p99 from
   20 batch means. Do not discard slow runs without a documented reason. Shared
   CI correctness failures can gate changes; timings there are evidence artifacts,
   not automatic pass/fail percentages.
5. Count `alloc`, `alloc_zeroed`, `realloc` and deallocations in a scoped native
   allocator pass. Track requested bytes, current/peak live bytes, retained capacity
   and pool hits/misses separately. A realloc's requested size is not net growth;
   cumulative allocation bytes are not RSS/PSS. Process-wide counters on async
   workloads include scheduler/background allocations unless isolated. Repeat
   CPU timing without allocator instrumentation, whose atomics can change cost.
6. For manager/connection tests, add spans for enqueue wait, handler service time,
   serialization/compression/crypto, config `sync_all`, Java completion, socket
   send wait and tick lateness. Drive a controlled local peer, not public network
   RTT. Test receive progress during large uploads, partial writes, full channels,
   cancel/reconnect and 1/3-account load. Preserve existing ACK/retry/cancellation
   semantics; sample these CPU paths before moving work or changing mutex types.
7. Run correctness and Android compilation in the intended CI/build environment
   once code changes are authorized. The following existing commands are a future
   validation recipe, **not results from this audit**:

```bash
# Repository root; host checks.
cargo test --manifest-path rustgram-core/Cargo.toml --locked --lib
cargo check --manifest-path rustgram-core/Cargo.toml --locked --all-targets
# Supplemental optimized correctness; test harness settings differ from a cdylib.
cargo test --manifest-path rustgram-core/Cargo.toml --locked --release --lib
pwsh -File Tools/tests/pcm_direct_jni.ps1
pwsh -File Tools/tests/buffer_jni.ps1
pwsh -File Tools/benchmarks/dialog_sort.ps1 -DialogCount 4096 -Iterations 2000 -OptLevel z
pwsh -File Tools/benchmarks/pcm_mixer.ps1 -Iterations 10000 -OptLevel z
pwsh -File Tools/benchmarks/bitmap_blur.ps1 -Iterations 100 -OptLevel z
```

The manager's existing
[saturation regressions](../../rustgram-core/src/tgnet/manager.rs#L5648) cover
retrying rejected batches without replaying accepted packets and preserving ACKs
across full/closed queues or missing auth keys. The connection module tests
congested lifecycle delivery, observed cancellation, interleaved reads/writes,
proxy failure and receiving while an upload is backpressured. Keep these gates;
use their controlled peers for a later load harness rather than sending messages.

The already-existing reciprocal blur check uses the following actual CI flags:

```bash
# CI bash with RUNNER_TEMP defined; repository root.
rustc --edition 2021 --test Tools/benchmarks/bitmap_blur_division.rs -o "$RUNNER_TEMP/blur-division-tests"
"$RUNNER_TEMP/blur-division-tests"
for opt in z 3; do
  rustc --edition 2021 -C "opt-level=$opt" -C lto=thin -C codegen-units=4 -C panic=abort Tools/benchmarks/bitmap_blur_division.rs -o "$RUNNER_TEMP/blur-division-$opt"
  "$RUNNER_TEMP/blur-division-$opt" 200
done
```

Use the same explicit flags for any later standalone release-like kernel
comparison and publish the harness/source hash. This still omits Cargo dependency
codegen, Android target features and JNI. To compare Cargo release `z` and `3`,
change only `CARGO_PROFILE_RELEASE_OPT_LEVEL` in isolated CI builds, retaining thin
LTO/four codegen units/abort and recording output size. Build both Android ABIs
with the canonical cargo-ndk command above, then the existing APK pipeline; a host
test binary is not Android artifact validation. No profile change is proposed
without that CPU/size/device comparison.

## Corrections to existing performance claims

These figures are transcribed from
[verification.md](../verification.md#L203), not measured or independently rerun
here. They apply to historical sources and specific host fixtures.

| Historical loop | Before → after | Native allocation claim |
| --- | --- | --- |
| 4,096 sorted dialogs | 123.12 → 115.43 µs | 1 → 0 warmed calls |
| 4,096 shuffled dialogs | 867.10 → 715.14 µs | 1 → 0 warmed calls |
| 1,024-frame PCM profile 1 | 74.72 → 68.54 µs | 2 → 0 kernel/pipeline allocations |
| 1,024-frame PCM profile 2 | 71.21 → 64.53 µs | 2 → 0 kernel/pipeline allocations |
| 1,024-frame PCM profile 3 | 75.69 → 68.32 µs | 2 → 0 kernel/pipeline allocations |
| Software blur 96×48, radius 7 | 90.58 → 63.20 µs | 1 / 18,432 B → 0 warmed |
| Software blur padded 384×216, radius 12 | 1,529.29 → 1,071.97 µs | 1 / 331,776 B → 0 warmed |
| Software blur 1,280×720, radius 24 | 16,819.41 → 12,603.94 µs | 1 / 3,686,400 B → 2 / 3,706,880 B |

- **Profile equivalence:** the dialog, PCM and `bitmap_blur.ps1` scripts compile
  with `rustc --edition 2021 -C opt-level=z` by default, without explicit Cargo
  thin-LTO/four-codegen-unit/abort settings. Describe them as matching the release
  optimization **level**, not reproducing the complete production profile.
- **Baseline identity:** [dialog_sort.ps1](../../Tools/benchmarks/dialog_sort.ps1#L26)
  loads the old sorter from `e16c996` and the new sorter from the working tree.
  [pcm_mixer.ps1](../../Tools/benchmarks/pcm_mixer.ps1#L36) embeds both the fallback
  and direct DSP implementations from the current `dsp.rs`; it does not freeze
  a historical PCM commit. [bitmap_blur.ps1](../../Tools/benchmarks/bitmap_blur.ps1#L1)
  compares a frozen `dfa9435` kernel; the newer reciprocal harness separately
  identifies its frozen baseline as `47c58ba2`. Keep these comparisons distinct.
- **Statistics:** the dialog/PCM scripts alternate 20 batches but print aggregate
  elapsed time divided by calls, a mean per invocation within one script run.
  `verification.md` labels historical numbers medians; raw multi-run evidence is
  needed to establish a median across runs. The blur scripts explicitly compute
  medians of batch means. None of these outputs is a device latency percentile.
- **Allocation scope:** dialog/PCM counters instrument native `alloc`/`realloc`
  for a warmed invocation, not Java objects, JNI/JNA, recorder time, process RAM
  or retained scratch. Blur also counts `alloc_zeroed` and requested allocation
  bytes. Counters inside timed binaries can perturb CPU measurements.
- **Zero-allocation wording:** the comment on `RpcPayload` is too broad: boxes,
  init-parameter clones, gzip output and pool misses allocate. The accurate claim
  is typed wrappers with borrowed nested serialization plus pooled output.
  Direct PCM avoids intermediate kernel vectors; the entire application path is
  not proved allocation-free. Pooled/reused transport buffers still copy bytes.
- **Blur scope:** the historical [e44b194 run](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48974891018)
  is evidence for the software blur kernel and its reported correctness checks.
  The large case deliberately releases scratch and makes two allocations; cached
  scratch is capped at 1 MiB **per calling thread**, not process-wide. These data
  say nothing about RenderEffect notification GPU time or the newer reciprocal
  candidate's improvement. Neither blur change is new work from this audit.
- **Device evidence:** the historical scroll p50/p95/p99 CPU frame values
  23/53/81 → 19/44/57 ms used 2,074 versus 1,782 frames; modern jank changed from
  0 to 18 frames (1.01%). Those uncontrolled sessions do not establish a universal
  speed percentage or a current-revision startup/RAM improvement.

## ARM64 startup and memory evidence still required

| Metric | Evidence available for this audit | Future device baseline |
| --- | --- | --- |
| ARM64 process launch → first frame / usable dialogs | Unmeasured. `cold_start_warmup_ms` is only a DB-prewarm function timer. | Same release APK settings/device/content; distinguish process-cold from warm and filesystem-cold. Paired launch trials with system/Perfetto or Android benchmark timing; report TTID and a defined usable-content marker separately. |
| ARM64 CPU during decode/recording/transfers | Host loop figures above only. | Match workload, ABI and build; sample native/Java stacks and record per-operation CPU plus queue delay under concurrent load. |
| Startup/steady/peak RAM | No controlled before/after PSS, native heap or Java heap series for this revision. | Measure `dumpsys meminfo` at fixed startup, loaded, burst and idle checkpoints; correlate native/Java allocation profiles and scratch/pool capacity. Record PSS separately from native requested bytes and virtual/resident thread stacks. |
| Frame time / power | Historical uncontrolled scroll evidence; no controlled current pair or power result. | Same theme, liquid glass, content, refresh rate, thermal state and gestures; keep raw frame/jank data. Power requires a separate sustained, controlled run. |

Use the same account data without exposing it, app variant, Android version,
background load and thermal/charging conditions. Record build/APK hashes and
library ABI. Collect at least 20 paired startup trials and publish the raw
distribution; label filesystem-cache state rather than assuming a force-stop
clears it. Do not clear app data or reset user settings as a benchmark shortcut.
The existing [android_smoke.ps1](../../Tools/tests/android_smoke.ps1#L1) records an
already foreground app while scrolling; it is not a startup harness. Device
screenshots/logs stay outside the repository. No device collection was performed
in this documentation-only pass, so startup, RAM, battery and app-wide percentage
improvements remain unavailable.
