---
name: rustgram-media-pipeline
description: Trace, review, or change RustGram image loading, bitmap JNI, media codecs, animation caches, blur, and video conversion using source evidence and explicit ownership, layout, and validation contracts.
---

# RustGram media pipeline

Use this skill for RustGram work involving `ImageLoader`, `ImageReceiver`, `Utilities` bitmap natives, stripped thumbnails/TGS, Rust pixel kernels, animation frame caches, or video conversion. It is a repository investigation workflow; loading it does not authorize builds, tests, device operations, code changes, delegation, or publishing beyond the current task.

Start with the [media pipeline codemap](../../../docs/codemaps/media-pipeline.md). Repository root is `../../..` from this skill directory. The codemap records a 2026-12-13 source review, not a permanently current API contract or verified APK. Recheck symbols and local changes before relying on line anchors.

## Establish scope and preserve work

1. Read root `AGENTS.md` and applicable nested instructions. Record the user's requested outcome, allowed files/actions, and explicit validation limits. A documentation-only/no-build request stays within that scope; a later implementation request may authorize additional checks.
2. Inspect `git status --short` and relevant diffs. Treat existing modifications as user work. Preserve header/layout, avatar-mask, and blur fixes, Telegram styling, intentional liquid glass, and user-selected appearance. Do not reset or overwrite unrelated files.
3. Read the available ECC guide, `benchmark-optimization-loop`, and `rust-patterns` skills when the task requests them or their workflow applies. Locate their actual `SKILL.md` files; do not assume they are installed at a fixed machine path. Use source evidence, explicit ownership/error handling, and bounded measurements. Do not delegate unless the task permits it.
4. Identify whether the deliverable is a map/review, correctness fix, or measured optimization. For a review, produce evidence and reproduction tasks. For an optimization, define an operation, primary metric, correctness constraints, representative inputs, baseline/environment, and comparison budget before implementing variants. Reuse authorization already given by the user.

## Trace the actual caller and backend

Search from the visible operation through its callers and callees. A native symbol or helper's existence does not establish that a screen uses it. Record threads, ownership transfer, synchronous calls, copies, and failure conventions at each edge.

| Area | Start here, relative to repository root |
| --- | --- |
| Request and reuse | `TMessagesProj/src/main/java/org/telegram/messenger/ImageReceiver.java`: `setImage`, `isAvatarRequest`, `setImageBitmapByKey`, `recycleBitmap`, detach/attach, crossfade, background holders. |
| Load/decode/cache | Same Java package, `ImageLoader.java`: `loadImageForImageReceiver`, `createLoadOperationForImageReceiver`, `CacheOutTask`, `fileDidLoaded`, `getStrippedPhotoBitmap`, `decompressGzip`, memory-cache construction, use counts. Inspect `LruCache.java` too. |
| JNI declarations/linkage | `Utilities.java`, `NativeLoader.java`, `me/s0nd3r/rustgram/core/RustEventDispatcher.kt`, `RustNativeBridge.java`; `TMessagesProj/jni/CMakeLists.txt`, `exports.map`; `TMessagesProj/build.gradle`; `rustgram-core/build.rs`, `src/lib.rs`. |
| Rust bytes/pixels | `rustgram-core/src/media.rs`, `jni_image.rs`, `bitmap_blur.rs`, `image_fx.rs`, `ndk_media.rs`. |
| Animation/cache | `org/telegram/ui/Components/AnimatedFileDrawable.java`, `AnimatedFileNative.java`, `RLottieDrawable.java`; `org/telegram/messenger/utils/BitmapsCache.java`; `TMessagesProj/jni/gifvideo.cpp`, `gifvideo/video_frame_reader.h`, `lottie.cpp`. |
| Video export | `SendMessagesHelper.java` → `MediaController.java` → `org/telegram/messenger/video/MediaCodecVideoConvertor.java`; sticker branch `WebmEncoder.java` → `TMessagesProj/jni/webm_encoder.c`. |
| Real blur callers | `org/telegram/ui/Components/ProfileGalleryBlurView.java`, `BlurBehindDrawable.java`, `AndroidUtilities.java`, and direct `Utilities.stackBlurBitmap` callers. |

Use `rg` with bounded context and batched independent reads. `MediaController.java` may be classified as binary by a reader; `rg -a -n` can inspect it without modifying or re-encoding the file. Search callers outside generated `rustgram_core.kt` when determining actual feature use.

Verify these backend distinctions against the current tree:

- JPEG/PNG/static WebP decode normally uses Android `BitmapFactory`; Rust stripped-thumbnail code reconstructs JPEG bytes, then Android decodes them.
- `Utilities` bitmap JNI is implemented by Rust `jni_image`; `RustNativeBridge` has a separate `ndk_media` wrapper. Do not assume identical lock/layout contracts.
- GIF/MP4/WebM animation uses `AnimatedFileDrawable`/FFmpeg. TGS decompression and Lottie frame rendering are separate stages. Do not infer animated WebP support from static WebP decoding.
- Ordinary video uses MediaCodec/GL or remux; sticker export uses the separate native VP9 path. `ffmpeg_jni.cc` also supplies Media3 decoder exports and is not evidence that ordinary video export uses FFmpeg.
- Inspect CMake source membership, Rust modules/exports, Gradle packaging, load order, and ABI symbols before claiming a native replacement is active. Legacy `image.cpp`/`jni.c` on disk are not live-path evidence by themselves.

## Review contracts at every boundary

For each relevant stage, write down the following facts, with file/symbol evidence:

| Contract | Review questions |
| --- | --- |
| Encoded input | Which source owns the file? Are encoded bytes, decoded pixels, decompression output, offset/length arithmetic, and temporary capacities bounded separately? What happens on null decode, bad hash, truncation, invalid dimensions, or a failed Rust bridge? Does fallback bypass a limit? |
| Pixel layout | What is the actual bitmap config/native format, bytes per pixel, row stride, active row width, and accessible byte length? Use checked arithmetic before slicing. Distinguish full `height * stride` from last-active-row requirements. Preserve padding according to the operation's contract. |
| Alpha and color | Are bytes RGBA or Java ARGB integers? Are stored channels premultiplied, and does the conversion/Canvas flag agree? Is alpha filtered, copied, extracted, or attenuated? Check transparent edges, channel order, matrix/range, and cache compression fidelity. |
| Ownership | Who owns each bitmap, raw pointer, decoder context, packet/frame, Java global reference, buffer, and file descriptor? When are locks released? Can source/destination alias? Can a frame/seek race recycle? No bitmap/JNI pointer may outlive its lock/call without an explicit ownership design. |
| Threading/cancellation | Which queue actually runs the expensive call? Does a helper merely call synchronously into a pool? Check stale key/GUID delivery, hidden work, latch completion on every worker exit, deferred destruction, feeder join, and cancellation during blocking/native calls. |
| Failure/status | Is failure returned, thrown, logged, or ignored? Verify that OK means new valid output. The converter's returned `error` boolean uses `true` for failure; do not invert it. |
| Memory/cache | Separate encoded file cache, bitmap LRU, reference-retained pixels, frame buffers, compressed frame cache, TLS scratch, Java arrays, decoder/native heap, and GPU memory. An LRU budget or one kernel's scratch cap is not a process-memory bound. |

Review the known follow-up areas in the codemap, then re-establish their current status. At the review baseline, these included frame-cache early returns before latch countdown and a no-op `cancelCreate`, unchecked lazy cache metadata/ignored decode results, whole-file secure reads, TGS fallback limits, thumbnail deletion ownership, native animation write-status gaps, sticker cancellation/cleanup, and the alternate bitmap lock wrapper. Treat source findings as hypotheses about visible failure until reproduced; do not copy them into a new report as current incidents without checking.

Preserve avatar intent as an independent state: require `photoPeer` for avatar locations; keep round-video exclusion; carry current/crossfade intent through same-key reuse, static setter resets, detach backup/restore, retry, and background holders. Validate masks on ordinary media as well as avatars. Preserve general blur's two-pass truncation, repeated edges, alpha filtering, one-dimensional behavior, and padding unless an explicitly agreed behavior change supersedes those constraints.

## Choose validation appropriate to the task

For source-only work, inspect existing checks and label them **not run**. Record missing coverage as concrete follow-up tasks. Do not compile a harness, run a benchmark, build an APK, or operate the device when the user excluded it.

For implementation work that permits verification, reuse the narrow existing checks and add only reproductions needed for changed behavior:

- `rustgram-core/src/media.rs` tests: stripped-JPEG header/envelope reconstruction; `Tools/tests/stripped_jpeg.py`: production Rust/Java host harnesses and real Pillow/libjpeg decoding. The Python script compiles harnesses and stubs Android drawing/blur.
- `rustgram-core/src/jni_image.rs` tests: thumbnail padding/overflow/inversion and small pixel-effect checks. Host tests do not execute the Android-only JNI wrappers.
- `rustgram-core/src/bitmap_blur.rs` tests: independent convolution, radii/rounding, layouts, scratch retention, and thread independence.
- `Tools/tests/avatar_shape.py`: actual classifier with independent cases plus source integration guards; it does not render Canvas or run Android lifecycle scheduling.
- `Tools/benchmarks/bitmap_blur.ps1` and `bitmap_blur_division.rs`: frozen baseline/equality/allocation or timing comparisons. Read their invocation and scope comments before use. A warmed host kernel is not an Android pipeline measurement.

Use independent expected results: known JPEG dimensions/pixels, a simple convolution, padding sentinels, RGBA/A8 ramps, externally specified lifecycle outcomes, and playable/exported timestamps. Packed-vs-padded equality or comparison to an old implementation is useful regression evidence but can preserve a shared algorithmic mistake.

For Android acceptance, identify APK revision/hash, packaged ABI/native symbols, device/API/codec, and actual caller. Exercise JPEG/PNG/WebP/GIF, stripped thumbs, TGS, large/corrupt inputs, padded/odd-width layouts, opaque/translucent masks, cache hit/miss/eviction, detach/reuse/seek/cancel, remux/transcode/photo/sticker export, and resource release. Use disposable fixtures for decode/deletion failure cases. Inspect light/dark composition and avatar crossfades without changing user customization. Run relevant Rust checks and APK/device verification for permitted runtime changes according to project instructions; state anything unavailable.

## Bound performance work and report evidence

When optimization is authorized, establish the baseline before changing code. Freeze inputs, independent expected outcomes, compiler flags, environment, metric, success threshold, and search budget. Change one explanatory variable at a time; reject variants that violate correctness or lifecycle constraints.

Measure the stage being changed and the end-user operation separately. Distinguish cold/warm cache, native lock, decode, kernel, copies, allocation/retention, UI capture/publication, GL/codec, retries, and cancellation cost. Record failures/timeouts alongside successful timings. Keep host microseconds, Android latency, frame-time/jank, and power as separate claims; make no speedup claim without comparable repeated measurements. Preserve intentional glass while optimizing measured capture/render work.

Finish with:

1. The caller-to-backend path and resource/thread ownership that matter to the task, with source links and revision/working-tree context.
2. Confirmed behavior, reproduced failures, and unresolved scenarios clearly distinguished.
3. Exact files changed, checks actually run with outcomes, and tests/benchmarks/device paths not covered.
4. Concrete follow-up tasks with fixtures, expected outcomes, and acceptance evidence; no unsupported correctness or performance claim.

Update the existing codemap when an authorized change alters its contracts. Keep transient run logs and unrelated diagnostics out of the codemap; do not create additional files beyond the requested scope.
