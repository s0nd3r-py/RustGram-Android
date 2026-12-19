# JNI boundary regression integration

This separate harness covers JNI-03/04/05/06 from the static boundary audit.
It is prepared for CI; no Rust compilation, test execution, Java fixture
execution, APK build, or device checks were performed while writing the change.
Coverage is not measured.

The parent should add this step to the existing `verify` job in
`.github/workflows/build_rustgram.yml`, after JDK setup and the locked core checks
that populate the registry cache, alongside the existing direct JNI scripts:

```yaml
- name: Verify image JNI boundary contracts
  run: pwsh -File Tools/tests/jni_boundary.ps1
```

Keep the existing locked core tests/checks, host buffer/PCM/SQLite harnesses,
both Android release ABI builds, generated UniFFI bindings and APK assembly.
The workflow is owned by the parent and is intentionally not edited here.

## What runs in the new step

The script copies the complete current `jni_image.rs`, `image_fx.rs`,
`jni_buffers.rs` and `bitmap_blur.rs` into a temporary fixture crate. It removes
only the image module's Android cfg attributes and the image record's UniFFI
derive. It builds a release cdylib with the production optimization/panic
settings, runs the included Rust unit cases, and calls the actual CDT, scaler
and QR JNI exports from five separate JVM processes under `-Xcheck:jni`.

The fixture substitutes the three NDK bitmap calls with Java-backed pixel
storage, tracks successful/failed locks and unlocks, and permits distinct mock
bitmap objects to share direct memory. It does not replace the production image
algorithms, direct-buffer helpers or JNI validation. The downscale test adapter
calls the production compute routine and maps its existing error into a Java
exception; that adapter is not shipped or added to the production ABI.

| Case | Assertions |
| --- | --- |
| CDT valid | Independent one-pixel-per-tile CDF fixture; read-only input; unaligned byte views; aligned scratch; disjoint used spans with overlapping unused capacities; unchanged cursors, input and guard bytes |
| CDT invalid | All alias pairs and identical outputs; scratch offsets 1/2/3; read-only output/scratch; null/heap/short buffers; invalid dimensions; no mutation before rejection |
| Scaler | Same-object rejection before any lock; overlapping storage in distinct objects rejected; all four valid filter modes preserve a constant image and padding; nearest-neighbor disjoint shared-owner views; cleanup after a failed second lock |
| QR | Same-object rejection before locking when the ring participates; distinct aliased storage rejected; independent solid-color/transparent-ring fixture; differing row padding; disjoint shared-owner views; single-scene rendering still ignores an unused ring |
| Downscale | Exact identity and bilinear center sample; zero/short input and excessive output/layout rejection through the existing error variant |
| Rust compute | Target-width CDT overflow/slice-size rejection without mutation; output budget edge checked without allocating a huge image; existing image and blur cases copied from production |

The downscale output budget is **64 MiB**, equivalent to a 4096 × 4096 RGBA8
output. Checked arithmetic and the `isize::MAX` layout bound precede fallible
reservation; zero initialization uses the reserved capacity. Source memory and
UniFFI copies are additional. Allocator failure is mapped to the existing
`InvalidArgument` error; this harness does not force allocator exhaustion.

## Remaining CI and device evidence

- The step is not integrated until the parent adds it to the workflow and
  obtains a result for the final revision. Its temporary manifest resolves
  cached `jni`/`rayon` dependencies offline, like the existing JNI scripts;
  this does not replace the locked production dependency checks.
- Host mocks verify JNI rejection order and pixel-range checks, not real ART
  bitmap behavior, hardware/recycled bitmaps, or Android lock implementation.
  Exercise the same contracts on ARM64 and ARMv7 with production libraries.
- A 64-bit JVM cannot establish ARMv7 arithmetic behavior. The Rust case is
  target-width-aware and the Java dimension case is portable, but actual 32-bit
  execution remains required; an ARMv7 build alone is not that execution.
- The fixture bypasses production `JNI_OnLoad` and UniFFI scaffolding. Check
  registration/linkage and invoke generated `fxDownscaleRgba` on ART with matching
  native/Kotlin artifacts. The JVM adapter only verifies the compute error path.
- Release JNI calls use `panic = "abort"`; Cargo's Rust test harness uses its
  normal test panic behavior. Neither a passing build nor `-Xcheck:jni` proves
  Rust aliasing safety or a measured coverage percentage.

## JNI-08 handoff

JNI-08 remains pending. At implementation time this tree has no `jni_crypto.rs`
or `jni_dialogs.rs`; its crypto mutators are in `jni_utilities.rs` and
`ndk_media.rs`, and dialog sorting is in `jni_storage.rs`. Those files are outside
this task's assigned ownership. No duplicate exports or module moves were
introduced. The parent should apply `writable_direct_buffer` before mutable
borrows in the six AES mutators and `nativeSortDialogsBuffer`, preserve current
offset/IV/error semantics, and add actual-export read-only rejection checks with
unchanged storage/IV and writable controls. Recheck the final module split first.
JNI-01/02/07 and native pool/SQLite/wrapper files were not modified by this task.
