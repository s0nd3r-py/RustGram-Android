# Media, transfers and native stabilization — 2026-12-13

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

Network, SQLite and effect changes and their exact test outcomes are recorded
after integration below. No latency, battery or smoothness claim follows merely
from a build, source inspection or host timing.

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

CI and final artifact results: pending.

The new notification instrumentation test requires an Android emulator/device;
the release compilation does not execute it. Live reconnects, authenticated
media downloads, CPython native initialization, IME interaction, light/dark
appearance and frame/power measurements remain device checks. No real messages
or bots are launched by host regressions.
