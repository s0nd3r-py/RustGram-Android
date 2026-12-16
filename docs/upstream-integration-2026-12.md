# December 2026 upstream integration

This document records the integration target and its verification limits. It is
not a release-completion statement. Source lanes are reconciled; native CI has
built both packaged ABIs. Android Java compilation and device acceptance remain
pending.

## Source correspondence

| Source | Revision | Purpose |
| --- | --- | --- |
| RustGram Build 245 | `235247effc1692611ed5ca7a3c09c84020c7445f` | Local integration baseline |
| CherryGram 11.6 | `9e1c901e6fbca5a9a346683b91c6d529376f5304` | Verified upstream ancestor; its complete tree equals RustGram's imported root `e6511f27ca3d88c798241964d30d1f72b26e5cb8` |
| CherryGram 11.7 | `254241cfe5aa1ee6b73c991c4cd6818cc2c932c4` | Selected feature and source target |
| Telegram 13.4.6 | `4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7` | Target Telegram base, API layer 237 and database version 186 |

The integration uses the verified CherryGram ancestor for three-way source
comparison. It does not merge unrelated histories or replace locally modified
files solely because their upstream notices changed.

## Compatibility decisions

RustGram retains its account identity, signing, Rust transport and SQLite
ownership. The optional upstream MTProto engine and aggregate `libtgrust.a`
are excluded. WAMR, wallet protections and existing native-buffer ownership
remain part of the local build.

New deferred indexes use the existing SQLite connection and serialized storage
tasks. Each task validates its captured connection and storage generation;
generation context alone does not suppress stale Java SQL. Optional indexes
are checked before their query path is enabled. Large databases retain the
fallback queries. Feed replacement must roll back partial writes on failure.

The WebRTC M159 Java module, generated JNI, tgcalls and Opus DRED changes form
one calling cohort. Both packaged ABIs, `arm64-v8a` and `armeabi-v7a`, require
fresh floating-point Opus archives. Source-signature checks do not establish
successful Android linking or calling behavior.

Widgets use the matched upstream Rust/Nova engine, bridge, IPC and assets.
The isolated engine links into `libtwidget.so`; its standalone client links
into `libtmessages`. The client archive must retain only its `twc_*` public
definitions after a relocatable prelink. Speech archives likewise retain
their own `tinyasr_*` or `tinylid_*` API. Hiding final shared-library exports
alone does not prevent collisions among static Rust runtimes.

| Dependency | Selected revision or policy |
| --- | --- |
| tgcalls | `acbf59f0b6108af3afff0d64c7125ac25a27884a` |
| WebRTC | `f52456fd658c01de0551d23a44ebfffe0f35c128` |
| libsrtp | `cd5d177bf1fde755ddb4c7f0d9ff7693f8b49e5e` |
| sframe | `6a37f061f4eda0c6594c91ecf99b5ff498c8c124` |
| Abseil | `d9b93ccc244c39cb02fc9a3413dbeeed0ac95e70` |
| Opus | Existing `22244de5a79bd1d6d623c32e72bf1954b56235be`; rebuild with DRED/float options |
| Widget renderer | `fc24c4ebaf8cbdf4ffb4efa9b5ef2fbe504c11f4` |
| Widget sandbox | `e4601ae1873e5421d46eb4020124241531460adf` |
| Nova | `a0d05eaabffd719627c9e7304604d60af04acb32` at `nova-safe` |
| tinyasr | `70dc7786290e6481693242ab9f296b6e446576e1` |
| tinylid | `5fea3f090665ecec763589a5b1c5af43595e3e6d` |
| Media | Retain `09b6c97c0d691c50cd4541e1573995d4066d6f5c` and existing Gradle inclusion |
| jlatexmath | Target `7f5bf74af829081093b01155dbdd85acd2ee7c90`, retaining its existing directory |

Inspected new playback callers use APIs already present in the retained media
fork. The newer media target couples its composite build to AGP 9.5.2; that
toolchain migration is not included. Retention does not imply playback parity
with the newer media revision.

The widget build must use its exact Rust 1.99.1 toolchain and actual source
pins. Upstream's engine archive stamp names an older renderer revision; it is
not sufficient build provenance. Nova provenance must resolve `nova-safe`,
rather than the obsolete `nova` directory.

## Interface and preference contracts

- Preserve explicit theme, font, divider, switch and glare preferences. Style
  defaults apply only when a key is absent, without writing preferences on
  style switches. Refresh native typeface caches when the effective font changes.
- Preserve the owner's selected red profile color. Keep Liquid Glass, with
  capability, blur-setting, theme and power-saving fallbacks.
- MIUIX uses native tab gesture handling and the standard full-width 64 dp
  geometry. Cancellation must clear a held gesture without opening its menu
  or committing a scrub action; disabled transitions cannot start gestures.
- NFT orbits retain front/back ordering, inertia and software fallback. An
  aborted multi-pointer sequence keeps one event owner until its terminal
  event. Transparent or paused headers must release animation observers.
- Banner/token work captures its owner before queueing. Legacy unscoped data
  has one persistent owner; ambiguous historical ownership prevents further
  copying and retains the original bytes.
- Pet overlays require an explicit resumed host as well as visible attachment.
  Screen lifecycle hooks and the default-inactive view API must land together.

The three pet hosts now supply resume/pause and late-creation state. Menu popup
glass uses the existing renderer, with a local adapter for a helper omitted by
the public source. The legacy round-camera caller uses the new owned PiP API.
Its Camera2 session and five round-blur shaders are retained from Build 245,
along with per-account encoding preferences and server updates. Profile gifts
read the new typed configuration directly. Scroll listeners invalidate the
current glass capture instead of calling the removed legacy blur API. Snow
pause cancels pending frame callbacks and resets its animation clock on resume.

## Feature integration and public-source limits

The feature lane covers settings search, launcher locking, sender/type search,
direct replies and timecodes, shared-media tab ordering, maximum video quality,
Gemini proxy/mirror settings, Uzbek resources and snow controls. A setting or
class being present is not proof that its screen and runtime caller work.
Cross-lane callers and resource references must be checked after integration.
The bounded caller audit confirmed local-search pagination/cancellation,
timecode dispatch, settings-search navigation, shared-media ordering and News
availability. It also found and repaired compact-menu direct-reply removal and
CameraX quality settings that were not consumed by the actual binding path.
CameraX profile negotiation and menu rendering still require device checks.

CherryGram's public target omits several current chat, profile and camera
implementations. RustGram retains and adapts its local implementations where
the corresponding new implementation is unavailable. In-menu selection uses
the local helper with Telegram selection handles and existing copy, quote and
no-forward checks; this is not claimed to be a copy of unavailable source.

CherryGram source notices, GPL v3-or-later terms and the About attribution link
must accompany the covered changes. The widget renderer's BSD-3-Clause and
Nova's MPL-2.0 notices were found at the selected pins. No grant for
sandbox-authored code was found in the sandbox root or inspected package
manifests; that source-license evidence gap remains unresolved for distribution.
An exact-pin follow-up found no general grant in the sandbox README, root/core
package manifests or Rust manifests. Its QuickJS MIT declaration and third-party
notices cover named components. The official GitHub license endpoint queried
with this pin returned 404; current repository metadata reports a null license.
These observations do not establish permission for sandbox-authored code.

## Verification recorded so far

| Check | Observed result | Limit |
| --- | --- | --- |
| Banner ownership regression, legacy seed and fresh-process restart | Compiler and all phases exit 0 | Preference/network fakes; no real upload or logout reproduction |
| Effective-font switching with extracted production cache/controller | Java/Kotlin compilation and regression exit 0 | Android resource/typeface runtime represented by fakes |
| Inline font and emoji metric fixtures | 96 checks, exit 0 | Synthetic font metrics; device placement still required |
| New calling cohort | 44 JNI signatures and 1365 CMake source paths checked; both native CI jobs passed at `f224dc0e4` | Physical calling behavior remains unverified |
| Calling coordinator host tests | 16 tests, exit 0 with ASan/UBSan | LeakSanitizer unsupported under this Termux tracing environment; leak scan disabled for the successful execution |
| Chat-message cell port | 58 upstream hunks accounted for, 10 geometry cases and 20 entity cases pass | Parsing and geometry stubs do not resolve all Android types or rendering |
| Pet lifecycle fixture | Extracted Kotlin compiles; pause/visibility/preview checks pass | Simulated scheduling, not device power or frame-time measurements |
| Reconciled UI source | 408 Java and 3 Kotlin syntax parses; 38 XML files; 185 typed-config references checked | All 468 committed UI paths match the integrated tree; full Android type resolution pending |
| DB181–185 to DB186 and feed/index faults | Settled production-JNI fixture exit 0; all 13 new DDL/version failure positions and retry covered | Android scheduling and account predicates use doubles |
| Offer/feed recovery | Five focused recovery/schema cases exit 0; offer IDs, message/state bytes and NULL preserved | Host recovery harness; no account-bearing device corruption |
| Speech and image follow-up | Two isolated aarch64 archives and combined shared link pass; image ASan/UBSan fixture passes; both production native CI jobs passed at `f224dc0e4` after ARMv7 NEON and Breakpad C++20 repairs | Physical speech/image behavior remains unverified |
| Compact direct reply | 16 actual-injector Kotlin combinations pass | Clipboard and menu rendering unverified on device |
| CameraX quality | Both changed Kotlin sources compile against CameraX 1.6.2/SDK36; size/profile fallback fixtures pass | Application collaborators use scaffolding; physical camera negotiation unverified |
| Settled Rust library tests | 196 tests passed; remaining layer assertion passed after updating expected 233 to 237 | Original full run exited 101 on that stale assertion; focused final rerun exits 0, with production sources unchanged |
| Settled banner and font regression reruns | Both suites exit 0, including fresh-JVM owner migration and warmed native cache | First local compiler invocation lacked kotlin-reflect; corrected classpath and reran both suites successfully |
| GitHub CI build 249, run `49824602400`, `f224dc0e4` | `verify`, `verify-media`, `verify-worker`, both WAMR x86 jobs, Rust/wallet and both native ABI jobs passed | `build-android` failed Java compilation with 51 diagnostics for missing integration APIs/resources; no APK published |
| Compiler repair focused checks | Restored Camera2 class compiles against SDK36; actual snow pause/scheduling bodies pass cancellation/resume and retained-callback checks; 12 changed/restored Java files parse | Application camera collaborators use doubles; complete Android type resolution and APK packaging remain CI checks |
| Bottom-folder bulletin offset | Entire modified Kotlin helper compiles against SDK36; Java caller and 16 hidden/top/bottom/translation/pre-layout cases pass | Host geometry doubles; device placement remains unverified |
| Retained recorder/account contracts | Actual extracted production preference loads, server updates, restart, aspect preference and network callback pass; invalid numeric values and bitrate multiplication overflow are rejected | Host application/preference doubles; no real account or camera invocation |

The settled build must run relevant Rust/storage checks and produce an Android
APK with the official signing identity. Device acceptance must then cover
profile/bio/orbits, pinned rows, corner blur, MIUIX hold/scroll/cancel,
selection/copy/quote, light/dark appearance, scrolling, keyboard/system insets,
fonts and inline emoji. No device is currently connected through ADB; the saved
`kc24yr` screenshot is a baseline capture, not an after-change verification.
