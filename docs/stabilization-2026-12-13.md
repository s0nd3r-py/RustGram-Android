# Media, transfers and native stabilization — 2026-12-13

## Follow-up build scope (pending CI)

Head `ecc533e781ab22292b56414cd522b95233baeffe` ran in
[49051131535](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/49051131535).
All eight prerequisite jobs passed, including all four WAMR ABI validations and
their `ndk-wamr-evidence-*` artifacts. APK compilation reached Java and failed at
`DatabaseMigrationHelper.syncRecoveryPath`: `OsConstants.O_DIRECTORY` is absent
from the public Android SDK. The host fixture had incorrectly exposed that
constant and therefore missed this compatibility defect.

The parent replaces it with public `O_RDONLY`, then validates the opened
descriptor using `S_ISDIR(Os.fstat(fd).st_mode)` before directory `fsync`.
The descriptor remains closed in `finally`, including type rejection. The host
adapter removes the unavailable constant. A focused case checks regular-file
rejection before sync, successful directory/file sync, preserved file contents
and descriptor cleanup. Existing recovery interruption scenarios remain active.
The SDK compile failure is observed RED; the new behavioral case's baseline is
unrun and GREEN awaits CI. No local compilation or application tests were run.

RV-SDK-17 (`ses_d92f0e1ddffeYGWj4PDXJiaFWy`) returned zero confirmed
caller-reachable defects in its six-file current-source scope at `508db679`.
It traced recovery ordering and cited Android 7.0's public API signature file
for all replacement APIs. The child's baseline diff was denied by the tool
permission layer; the parent separately inspected the exact `ecc533e7` to
`508db679` diff. This is bounded static evidence. The host descriptor adapter
does not establish Android descriptor identity under path replacement, syscall
behavior on ART, or power-loss durability. Device acceptance remains deferred.

Follow-up head `51756c0e2c5b3ffcc945b03865c495a0db7b4fbe` ran in
[49050462513](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/49050462513).
Its complete `verify` job passed: 158/158 Rust tests, locked checks and Clippy,
blur equivalence/host measurements, JNI buffers/ownership/writability, SQLite
lifecycle and recovery, Java callbacks and inbound generations, game replay,
Kotlin identity/flush, uploads, effects/typing, Python linkage, JPEG decoding
and 293 avatar cases. Worker, wallet and Android Rust output also passed.
Four WAMR gates still failed, now printing the actual Linux SDK banner:
`cmake version 3.22.1-g37088a8`. The earlier `-dirty` candidate came from a
different host and was incorrect for these jobs. The parent updates the strict
expected banner and fixture to the observed value, rejecting the `-dirty`
variant explicitly. The synthetic fixture passed in that run but could not
establish the actual SDK banner; only the archive jobs supplied that evidence.
APK assembly/publication were skipped. Coverage remains **not measured**.

Full integration `983c4ced8b8a4d3a14d011289a5c97964ded9d80` was pushed and
tested in [49049271134](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/49049271134).
Actions checked out PR merge commit `bacff13db9f5ff204543e45bb50b803a9f991fb6`
(head `983c4ced` into base `47c58ba2`), as recorded in the checkout log.
Its `verify` job passed 155 of 158 Rust tests, then stopped: two older vault
fixtures failed their `vault_open` success assertions, and the secondary-DC 401
fixture did not observe the expected queued authorization export. Root-cause
investigation was assigned to CI-RUST-15; its subsequent GREEN is recorded above.
Both x86 WAMR archives built, then failed provenance validation on
`cmake_version`; ARM64 and ARMv7 native linking also completed before the same
validation failure. CI-WAMR-14 owns the tool-resolution diagnosis. Worker,
wallet and Android Rust output jobs passed. The run concluded **failure**;
APK assembly and publication were skipped. Later host/JNI/recovery checks were
not reached after the Rust failure.

CI-RUST-15 repairs the test setup without changing production code: vault cases
now use authenticated generation-scoped exports and check legacy rejection,
exact content, stale generations and account separation. The 401 test checks
the immediate export across queued/running requests and decodes the primary
writer's packet against fixed TL bytes, preserving no-duplicate callback checks.
The original three failures are observed CI RED; the corrected and extended
fixtures passed in run 49050462513 and again in run 49051131535.

CI-WAMR-14 returned a read-only handoff because Python/shell edits exceed that
profile's eligible build-input scope. The parent pins the expected Android SDK
banner candidate `cmake version 3.22.1-g37088a8-dirty`, adds expected/actual
diagnostics, and adds a synthetic provenance fixture covering cache-independent
validation, altered archives/scripts, source/ABI/feature drift and other banners.
The initial failed run did not print the recorded banner; the candidate was
subsequently rejected and corrected using all four archive-job logs, as recorded
above. The new fixture's baseline reproduction was unrun; its integrated version
passed in both subsequent CI runs.
No local application compilation, tests or benchmarks were run.

The same run's downloaded `rust-jnilibs` contains stripped Rust libraries of
5,226,592 bytes (ARM64) and 3,698,748 bytes (ARMv7), with generated Kotlin
bindings from `warm-rust` in that run. These are intermediate artifacts, not
final APK measurements or evidence of Android performance improvement.

The earlier completed run for `f4b09aab` is
[49043762187](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/49043762187).
It failed `verify`: 121 Rust tests passed and two failed. One exposed concurrent
first initialization building and dropping an unused Tokio runtime from an
async context; the working patch serializes fallible startup and adds a fresh-cell
concurrent regression. The other failed the manager lifecycle snapshot assertion
and now has an isolated actor-lifecycle regression awaiting execution. Wallet,
Worker, Rust Android output and both NDK
prerequisites passed; APK assembly was skipped. This run supplies no passing
evidence for the subsequent integration.

The current CI definition adds actual Java/native-buffer/SQLite lifecycle,
file-backed transaction faults, recovery interruption, request callback,
game-replay, dispatcher identity and JNI writability harnesses. WAMR provenance
and archives are checked on both ARM release ABIs and separately on x86/x86_64.
Checks after the failed Rust step remain **NOT RUN** for `983c4ced`.
Coverage is **not measured**; device acceptance remains deferred by the user.

Independent integration review also found that OkHttp 5.5.1's Android AAR
requires compile SDK 37, while the project uses 36. Commit `145be375` retains
5.4.0, with AAR metadata checks added alongside JVM compatibility
fixtures. The upstream certificate-distrust safeguard remains outstanding.
Recovery review found obsolete table names and default `params` shadowing the
original row. Commit `ed3ffcf8` repairs selection and adds production-extraction
fixtures; the storage lifecycle integration reloads persisted fields and treats
a successfully reopened original backup as usable. Runtime verification remains
pending. Trusted-main signing now requires the existing keystore secret and
checks the published certificate digest on app and optional-runtime APKs;
it must fail instead of generating a replacement production key.

Final read-only review returned zero additional native/SQLite/JNI defects after
the consuming-send fixture was aligned with the detached-address handoff. The
workflow/WAMR/signing review also returned zero confirmed concrete findings;
the workflow is integrated in `2c2edf49`. These are static findings, not build
or archive/signature verification. Network review found cleanup/admission and
overflow/cancel ordering races. Identity review found lost generations across
update continuations and valid pre-open work retaining zero tokens. Assigned
owners integrated these paths with focused regressions before `983c4ced` was
pushed. Their runtime acceptance depends on the complete CI sequence.

Network integration is now committed in `e789e470`. Follow-up `RV-NET-10`
returned zero blockers in the inspected patch: cleanup/send epochs share the
admission boundary, one FIFO drain preserves overflow order, and pending-send
cancellation survives connected state. Inspected regressions include a saturated
channel, a fresh send before cleanup executes, cancel before admission, terminal
callback ownership, late chunks and expiry without a server answer. The Rust
suite executed in `49049271134`; the secondary-DC fixture failed as recorded
above, and later Java host checks were not reached.

Storage/identity integration is committed in `2ab099c0`, including authenticated
pending epochs, bound update callbacks and replay, namespaced vault/cache files,
retired-handle rejection, flush failure propagation, recovery lifecycle and
production-extraction identity fixtures. The owner completed the admin-role and
reaction callback corrections from RV-IDENTITY-11. NET-INT-13, integrated in
`50b7c5e8`, carries the originating token through the final inbound update seam
and stage queue in `ConnectionsManager.onUnparsedMessageReceived`.
The identity fixture uses synthetic services/native boundaries; it does not
establish authenticated end-to-end isolation or runtime acceptance.

RV-IDENTITY-12 returned zero unresolved blockers in that narrow static review
of the integrated admin/reaction callbacks, fixture assembly and pending-token
acceptance/rejection cases. Its assertions remain unexecuted and do not cover
the separately assigned native inbound-update seam.

A subsequent narrow recovery review (`RV-RECOVERY-09`, `7945a71b` plus the
inspected dirty storage lifecycle) returned zero new confirmed findings. It
checked usable-original returns, startup backup restoration, reset/params reload,
the four transaction branches and fixture extraction signatures. The lifecycle
adapter declaration was aligned with production. Interruption and busy-COMMIT
cases still require their configured CI execution.

The external ECC V2/Bionic adapter now supports native multi-file patch
attribution. Its owner observed four failures among the six initial targeted
regressions and then 26 passing adapter/Memory Vault tests. These are OpenCode
adapter checks, not RustGram application tests. The correctly encoded location
registry reported `ecc-hooks` active; an earlier empty registry snapshot did
not reproduce. After all owners finished, the active-session API listed only
the parent. A bodyless server-wide reload exited 0; in the adapter directory,
one real two-file patch then yielded both paths as `added` in the same session's
`changed-files` store, whose baseline was empty. Sanitized external evidence is
`evidence/ecc-live-02/parent-live-smoke.json`. Historical attribution and another
live session's isolation were not claimed. Global provider settings and
credentials were not changed by this follow-up.

The parent also searched the project Memory Vault before saving a sanitized
lifecycle/recovery/compatibility lesson (`mem_20261213_79360ada5738472cbdc8`).
The source CLI reported a complete empty initial search and a successful
create-only write; `doctor` then reported one valid memory, no duplicates,
broken links or truncation. This is manual, unreviewed context linked to the
repository evidence. The project vault keeps its bodies out of Git, and the
automatic observer remains disabled.

The core now gates its host-only UniFFI generator behind `bindgen-cli` and
builds only the library for Android. Runtime UniFFI disables default metadata
and the unused Tokio bridge; direct Tokio enables only runtime, networking,
I/O, synchronization, time and macros. SQLite keeps its bundled engine but
omits unused high-level incremental-blob/backup APIs. Public bindings, JNI
signatures and core version remain unchanged by this manifest patch.

`cargo update --offline --workspace` performed dependency resolution only:
zero package upgrades, four removed lock entries (`async-compat`, `errno`,
`futures-io`, `signal-hook-registry`). Locked metadata parsing succeeded.
No local compilation, tests or benchmarks were run. CI checks the host
generator separately and records the Android runtime/feature graphs. Build
time, APK-size savings and Android compatibility remain pending; lock-entry
counts do not measure packaged code or runtime memory.

This work continues from Build 140 (`47c58ba2`) on
`fix/media-avatar-effects`. App/core versions, account data, user themes,
customizations and intentional liquid glass are preserved.

## Evidence and scope

The owner's private screenshots showed missing images, avatar masks affecting
other media, broken effect previews and Python startup failure. During the
earlier Wi-Fi ADB connection, the installed app reported JPEG decode errors
including `SOS before SOF` and `18 extraneous bytes before marker 0xc4`.
No personal screenshots, message contents or account identifiers are included
in the repository. The prior ADB endpoint is now closed; validation of this
revision on the phone remains pending.

The existing Rust core already owns the active Android MTProto transport,
SQLite JNI wrappers and several pixel/DSP kernels. File size alone is not a
reason to move Android view lifecycle and rendering into Rust. This revision
repairs and optimizes existing native compute, transfer and JNI paths while
retaining the framework components they depend on.

## Changes under verification

- Restore the canonical Telegram stripped-JPEG header in Rust. Reject invalid
  envelopes and let Java callers use their normal placeholder when decoding
  fails, instead of returning an opaque black pixel.
- Validate thumbnail row lengths with checked arithmetic, support padded rows,
  and select RGB565/RGBA processing by bitmap format rather than stride.
- Replace repeated blur normalization divisions with a mathematically exact
  reciprocal multiply/shift for the bounded radius/channel domain. Keep scratch
  ownership and allocation limits. A frozen Build 140 kernel allows an isolated
  comparison rather than attributing earlier optimizations to this revision.
- Preserve Kotlin and the AndroidX groups excluded from the downloaded Python
  module in the host R8 output. Host shrinking cannot see the module's dynamic
  dependency references. This retains API2 compatibility and increases retained
  host code; APK size must be assessed after the release build.
- Restrict custom avatar masks to avatar requests, including request reuse,
  crossfade and background draw snapshots. Round messages and unrelated sticker
  images keep their native clipping.
- Derive monochrome notification small icons from the selected foreground and
  cache launcher resolution. Conversation avatars remain intact. OEM SystemUI
  may use the package application icon for its own badge; this change cannot
  guarantee replacement of such a badge.
- Reject negative and oversized SQLite blob lengths before the JNI wrapper
  exposes a direct-buffer pointer to SQLite's copying bind operation. Preserve
  previous bindings on rejected input and the existing string encoding contract.

The Rust `ParallelFileLoader` and its separate `MtprotoEngine` socket helper are
exported APIs. Normal Android media downloads still use `FileLoadOperation` and
`ConnectionsManager.sendRequest`; their Rust hook supplies chunk policy. No
production caller of `startParallelDcDownload` or separate engine auth-key setup
was found. Changes to the exported scheduler therefore do not establish recovery
of normal app downloads. That socket helper also lacks full MTProto
container/service-frame dispatch and is not an end-to-end download replacement.

Typing now recognizes unchanged-prefix IME composing-word appends and defers
appearance spans until the input callback completes. Replacements remain
immediate. Effect previews use Telegram's editor/message components; the emoji
status picker uses its own window lifecycle. Outgoing effects respect disabled
motion and retain flood waits through recovery. Host regressions cover these
contracts; execution results and Android keyboard/rendering validation remain
pending.

Final network changes and exact test outcomes are recorded after integration
below. No latency, battery or smoothness claim follows merely from a build,
source inspection or host timing.

## Validation

Compilations, tests, benchmarks and APK builds run in GitHub Actions, following
the owner's existing preference. Production release builds include both ARM64
and ARMv7 Rust libraries and both Python runtime payloads. Relevant checks:

- Locked Rust unit tests and all-target checks, including padded thumbnail and
  all-reachable-sum blur normalization regressions.
- Frozen-kernel pixel/stride equivalence and alternating host timing batches at
  production `opt-level=z`, plus `opt-level=3` for comparison. These do not
  measure Android JNI bitmap locks, GPU glass, frame latency or energy use.
- Real Pillow/libjpeg decoding of Rust and Java reconstructed JPEG bytes for
  five synthetic Telegram-compatible fixtures; no private media fixtures.
- Production R8 rules applied to real Kotlin/AndroidX classes, with an unseen
  downloaded module and a negative control reproducing missing `Intrinsics`.
- Host Java avatar-intent regression and existing message preservation, effect,
  localization, Python Application facade and direct JNI regressions.
- Actual SQLite JNI exports with bundled SQLite under `-Xcheck:jni`, including
  slice capacities, rejected binding preservation, read-only inputs and transient
  copies.

Initial CI run for `d9a026ef`:
[49037193625](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/49037193625),
PR [#5](https://github.com/s0nd3r-py/RustGram-Android/pull/5).
This initial revision excludes the network and effect review follow-ups. All
seven required checks passed, including both native ABIs and the Android release
build. It ran 103 Rust library tests, eight standalone blur tests, 293 independent
avatar cases, and the JPEG, JVM/JNI, R8 and existing message/effect regressions.
These results apply to `d9a026ef`, not to subsequent uncommitted changes.

The frozen-kernel host comparison at production `opt-level=z` measured
1.544–2.457× throughput improvement over Build 140 across the 15 tested
size/radius cases. At 384×216, padded stride 1552 and radius 12, time fell from
1002.13 to 428.88 microseconds. At 1280×720 and radius 12 it fell from 11634.20
to 5216.35 microseconds. `opt-level=3` measured 2.183–4.016× across the same
cases. Each kernel used identical compiler flags and 20 alternating batches,
200 calls per kernel/case. These are x86_64 GitHub-runner CPU measurements,
not Android UI latency, GPU work, power or end-to-end speedups.

Downloaded PR APK ZIP metadata for `d9a026ef` measures 53,258,147 bytes (ARM64),
51,575,430 bytes (ARMv7) and 66,362,732 bytes (universal). Seven DEX files total
49,664,856 uncompressed bytes: +3,920,844 versus Build 140. APK increases are
1,157,984, 1,154,673 and 1,158,299 bytes respectively. Packaged Rust core sizes
are 5,139,040 bytes (ARM64) and 3,643,324 bytes (ARMv7). PR artifacts use
disposable signing; these measurements do not establish production signing or
isolate the cost of individual keep rules.

For the eventual size comparison, the downloaded production Build 140 APKs have
52,100,163 bytes (ARM64), 50,420,757 bytes (ARMv7) and 65,204,433 bytes
(universal). Each contains seven DEX files totaling 45,744,012 uncompressed
bytes. A final revision delta includes all changes, not just the shared-runtime
keep rules.

The new notification instrumentation test requires an Android emulator/device;
the release compilation does not execute it. Live reconnects, authenticated
media downloads, CPython native initialization, IME interaction, light/dark
appearance and frame/power measurements remain device checks. No real messages
or bots are launched by host regressions.
