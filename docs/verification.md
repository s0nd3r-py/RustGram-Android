# Verification record

## Media/native stabilization, 2026-12-13

The current implementation and validation scope are recorded in
[stabilization-2026-12-13.md](stabilization-2026-12-13.md). CI results for this
revision are pending. The earlier entries below describe their own revisions;
they do not imply that new tests or device checks have passed.

## Synchronization, Python and selected icons, 2026-12-12

Source inspection found unconditional deletion of local sends in resetDialogs,
no failure cleanup for either reset RPC, and deletion of all local drafts during
reset. The reset now preserves pending/failed messages and edit data, restores
dialog anchors and clears updating flags on failure. Late RPC callbacks use a
generation check on the UI thread. Local draft dates protect against stale server
snapshots. This identifies concrete failure paths, not every possible reconnect
cause in a live MTProto session.

`python3 Tools/tests/dialog_reset.py` executes production reset SQL in SQLite.
It passed queued/failed sends, an edit colliding with a stale server row, pending
media, random IDs, unaffected dialogs and restart-visible dialog anchors.
`python3 Tools/tests/pending_messages.py` runs the production merge used before
initial/reloaded chat history clears visible messages. It covers queued and failed
sends racing a history response, date order, duplicates, copy-on-write and dialog
isolation. Scheduled, saved and merged-dialog history do not use this merge.
`python3 Tools/tests/bot_runtime_context.py` compiles the production facade on a
host JVM and passed Chaquopy's Application cast, asset priority, module APK/native
path/class-loader routing, unchanged host metadata and missing-asset rejection.
Chaquopy 17's AndroidPlatform constructor explicitly casts applicationContext to
Application; the previous ContextWrapper deterministically fails that cast.

The old runtime marker is invalidated; payload metadata must declare runtime API
2 before installation. A repaired runtime is published with the main APK build.
Full-color LauncherIconDrawable ignores settings tint filters, including later
theme rebinds. Message notifications use it as a fallback when there is no avatar.

The user's two latest screenshots were inspected locally and remain private.
Local Android debug Rust execution reproduced a 10-second timeout in the 4 MiB
queued-upload integrity test, including when run alone. With a 30-second test
deadline the unchanged transport passed every byte/order assertion in 14.25
seconds. This deadline is not a production timeout or latency target; the separate
backpressure/reply-latency regression retains its existing limit.
No ADB device is connected: native linking/CPython execution, real sends during
reconnect, Canvas rendering and light/dark notification appearance remain
unverified. Host checks do not measure latency, smoothness or power.

## Calmer typing and outgoing effects, 2026-12-12

The user reported rough typing and outgoing effects in Build 132. Source review
confirmed repeated editor drawing with clipped transforms and cancellation of
each previous insertion, plus outgoing frames that replaced complete text with
partial/scrambled text. Replaced typing rendering with bounded opacity-only
CharacterStyle/NoCopySpan instances and three restrained variants. The native
editor draws once. Outgoing frames now retain the entire text and add at most
two UTF-16 units, preserving the existing two-second pacing.

`python3 Tools/tests/typing_effect.py` passed against production code with host
fakes: monotonic opacity, overlapping insertion progress, expiry, single drawing,
composition/replacement/cluster-extension exclusions, detach cleanup and disabled
motion. Updated `chat_effects.py` passed full-text invariants and restoration of
both current and Build 132 frames. Localization source checks passed for every
currently referenced screen label. The APK asset check still gates publication.

These checks do not establish visual smoothness, keyboard behavior or shaping
on Android; no ADB device is connected. No live messages were sent. A real-device
smoke pass remains necessary before claiming the visual issue fully resolved.

## Chat effect localization correction, 2026-12-12

The user's latest gallery screenshot shows `LOC_ERR:null` in every label on the
effects screen in Build 132. The custom localization generator explicitly reads
`strings.xml` and `cg_strings.xml`; the separate `rust_chat_effects.xml` files
were valid Android resources but absent from its stable ID/localization namespace.
Moved the 35 English/Russian labels into the existing custom translation inputs.

`python3 Tools/tests/chat_effects_localization.py` checks every effect label
referenced by the screen in those inputs. The APK build additionally runs it with
`--apk-dir TMessagesProj_App/build/outputs/apk`, decoding the actual English/Russian
binary assets and resource ID bindings in every APK before upload/publication.
This checks the failure path that compilation/XML validation previously missed.
The new APK check was run against the published Build 132 ARM64 APK and failed
on a missing English effect label, reproducing the screenshot's defect. The
corrected source input check and `git diff --check` pass locally; finished APK
verification runs in Actions.

The screenshot was read locally and is not committed. No ADB device is connected;
live UI/keyboard/theme checks remain unavailable. Existing effects preferences
and user-selected themes are preserved.

## Local appearance and chat effects, 2026-12-12

`python3 Tools/tests/chat_effects.py` passed against the production frame generator
and outgoing edit controller with a deterministic transport and Android host fakes.
It covers ten styles, exact final text, surrogate/combining/ZWJ/modifier/flag
clusters, edit pacing, cooldown, journal failure, flood wait including pause,
in-flight cancellation, restart recovery versus another client's edit, filtered
messages and account isolation. No real messages were sent by these tests.

Both localized resource files parse successfully. `git diff --check` passed.
The GitHub Actions APK build and Rust suite provide the full compilation check;
the feature PR records its exact source revision and run. No new Rust compute or
JNI boundary is introduced by these bounded UI/text effects.

Device inspection remains unperformed under the earlier no-phone instruction.
Canvas clipping, bidirectional text, keyboard composing/cursor behavior, status
picker sizing, live edit visibility/rate limits and light/dark scrolling need a
device smoke pass. Host tests do not establish frame time, power or server behavior.

The recovery journal is private app storage, keyed by the Telegram user ID, and
retains one original text per pending account until restoration or cancellation.
Server loss, process termination and permanent edit rejection prevent a guarantee
of immediate restoration; the settings description states this limitation.

## Profile banner correction, 2026-12-12

The latest user-provided profile screenshot was read from Android shared storage.
It shows a flat black band above the banner at the status bar. Source review
found no doubled top inset; the shared media rectangle allowed a positive top
coordinate from saved offsets. The corrected bounds prevent that gap without
rewriting user preferences, while wide media retains the lower fade.

AnimatedFileDrawable.checkRepeat() removes ImageReceiver parents that report no
window attachment, then stops once no eligible parent remains. Both custom header
paths constructed such unattached parents. RustBannerPlayback now owns attachment,
unlimited repeats, visible playback, hidden-parent removal and listener cleanup.
The profile's legacy GIF fallback now also prepares its decoder and bitmap on
the background queue; a separate generation invalidates results after media
replacement or destruction. Its longest bitmap edge is bounded to 1080 pixels.

| Check | Observed result |
| --- | --- |
| `python3 Tools/tests/banner_header.py` | Passed: original detached-parent failure reproduced; 400 wraps across active/resumed/reattached states, hidden and released decoder checks, 80 layouts |
| `git diff --check` | Passed before submission |
| Rust and full Android APK | Passed at `2f14da9b`, [run 49017030330](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/49017030330); APK artifact `RustGram-Release-APK` (16636050069), PR #2 remains unmerged |
| Final device/native decoder/Canvas check | Not performed: no ADB device connected |

The lifecycle harness compiles the production helpers and extracts the actual
decoder repeat policy into a minimal host fake. It verifies ownership and repeat
decisions, not FFmpeg decoding, hardware rendering, power, or frame times. Check
the final APK on-device with the saved banner, at least three full loops, tab
switching, collapsing/expanding, and light/dark status-bar appearance.

## Autonomous maintenance, 2026-12-12

Recovery refs and the execution checklist are in [marathon-progress.md](marathon-progress.md).
The source of each CI artifact is its workflow head SHA; app version 0.1.0 and
core version 0.3.0 alone do not identify the tested code.

| Check | Observed result |
| --- | --- |
| Baseline Rust unit tests at 1b3b2e6 | 82 passed |
| Updated Rust unit tests | 89 passed (including 36 network tests) |
| Network regressions | 36 passed, including full queue/drain/retry, handshake padding, cancelable disconnect and invalid keys |
| cargo check --locked --all-targets | Passed; existing host-only dead-code warnings remain |
| Actual pet/spoiler exports on host JVM | Passed writable/readonly, overlapping sliced buffers, adjacent buffers, short/heap/null/unaligned memory and array bounds |
| Actual PCM export on host JVM | Passed PCM values, cursors, bounds, read-only/heap, slices, aliasing and reusable state |
| Java dialog permutation integration | Passed |
| Worker TypeScript | Passed |
| Worker package audit | 0 known vulnerabilities at the recorded check |
| Worker Wrangler dry-run | Passed; no deployment from the local check |
| Android ARM64/ARMv7 Rust targets | Both passed with NDK 27.2.12479018, cargo ndk check --locked --lib |
| Full Android APK and optional runtimes | Passed for dfa9435, [GitHub run 48967726243](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48967726243); subsequent wallet-source update requires a fresh run |
| Phone/ART/visual checks in this maintenance run | Not performed; owner requested no phone access |

## Dependency audit boundaries

The updated rustgram-core lockfile has no vulnerability findings in the RustSec
snapshot used on 2026-12-12. Updates resolve
[SQLite RUSTSEC-2026-0459](https://rustsec.org/advisories/RUSTSEC-2026-0459.html)
and serde_json findings
[0649](https://rustsec.org/advisories/RUSTSEC-2026-0649.html),
[0650](https://rustsec.org/advisories/RUSTSEC-2026-0650.html) and
[0659](https://rustsec.org/advisories/RUSTSEC-2026-0659.html).
SQLite is used by the core storage path. serde_json is pulled through UniFFI
build tooling; this is not evidence of a vulnerable JSON endpoint in the app.
rusqlite is updated to 0.44.0 / libsqlite3-sys 0.41.0. Host storage/FTS roundtrip
coverage remains enabled. Three informational unmaintained dependencies
(basic-toml, bincode, paste) remain through UniFFI 0.28; replacing its ABI was
outside this compatibility-preserving update.

A separate read-only vendor lockfile inventory found 5 vulnerability entries in
gram-wallet and 19 in wallet-engine. tlottie had 0 vulnerability entries and a
yanked package notice. Some vendor yanked checks lacked index entries, so this
inventory is incomplete. CMake imports prebuilt libwallet_engine.a and
libtlottie.a: a nearby lockfile does not prove what those binaries contain.
That inventory was the baseline before the additional wallet repair. The wallet
update now rebuilds both ARM archives and matching C++ bindings with the pinned
engine revision and a hash-verified compatible dependency patch. Run 48974076194
compiled both archives and passed all six adapter tests, then failed artifact
manifest generation. Corrected run 48974891018 passed the complete wallet job,
including both archives, all six adapter tests and source/output provenance
verification; the final APK is pending. The runtime lock
updates include serde_json, URL, anyhow, rustix and pin-project-lite. This does
not establish a vulnerability-free vendor ecosystem: non-runtime/dev lockfile
entries and architecture-specific crypto advisories require separate analysis,
and the tlottie prebuilt remains outside the wallet provenance result.

Worker tooling was audited before/after the update: 8 affected dependency entries
(1 moderate, 7 high) became 0. Worker source, sync protocol and Durable Object
migrations were preserved; dry-run packaging does not exercise the hosted service.

## Existing performance work carried into this branch

The direct PCM JNI path replaces intermediate sample vectors in a stereo chunk
with direct input/output and reusable stream state. Rust dialog sorting reuses
scratch storage; Java applies its returned permutation in place. These are active
call paths, not parallel demo implementations. Source scripts are in Tools/benchmarks.

Previously recorded host microbenchmarks compared e16c996 with the corresponding
optimized implementation using the release size-optimized profile, warmed runs:

| Loop | Before median | After median | Native allocations |
| --- | --- | --- | --- |
| 4096 sorted dialogs | 123.12 µs | 115.43 µs | 1 → 0 |
| 4096 shuffled dialogs | 867.10 µs | 715.14 µs | 1 → 0 |
| 1024-frame PCM, profile 1 | 74.72 µs | 68.54 µs | 2 → 0 |
| 1024-frame PCM, profile 2 | 71.21 µs | 64.53 µs | 2 → 0 |
| 1024-frame PCM, profile 3 | 75.69 µs | 68.32 µs | 2 → 0 |

These measure native loops, not JNI/ART overhead or network/app speed. The current
maintenance removes futile encryption after the first queue rejection and stops
hidden media work, but no new device throughput, power or battery claim is made.

## Earlier device evidence and remaining limits

Before the no-phone instruction, build 120 / commit 9946277 was installed and
examined in light/dark profile appearance, tab selection, banner fade, gift
placement and navigation. The newer light-header glyph commit 1b3b2e6 passed CI;
it was not installed in that device session. Earlier build 113 also exercised
notification preview/dismissal and a live Devices/server request.

One comparable profile scroll pass changed CPU frame p50/p95/p99 from 23/53/81 ms
to 19/44/57 ms (2074 vs 1782 frames). Modern jank was 0 in the first pass and 18
frames (1.01%) in the second. The sessions are not a controlled benchmark; this
is evidence of remaining frame delays, not a universal performance percentage.
No crash was recorded by those smoke passes.

The top banner strip in an earlier screenshot still needs a device recheck with
its saved crop/offset: source review found no doubled top inset, but selected
media offsets can expose the header fill. Configuration was preserved and no
speculative layout change was applied. Multi-account activity, rotation,
notification replacement during touch, GIF fallback and the new JNI guards also
need Android device verification on the final APK. No claim is made that every
Telegram screen or every possible error state has been tested.

## README screenshots

The gallery contains unchanged real screenshots saved during earlier device
sessions: appearance from build 120 and plugins/power saving from build 113.
They show user-selected appearance and features; they are not a new device
validation of the current commit. Images were reviewed before publication and
contain no chats, account names or diagnostic identifiers.

## Additional software blur checks

Five new regressions compare the shared kernel against independent convolution,
including alpha, radius clamp, padding, one-dimensional images, truncated and
overflow layouts, scratch reuse/bounds and independent render threads. The CI
benchmark compares the prior kernel and production source under the same
opt-level=z, alternating 20 batches on identical nonuniform input. It checks
pixel equality and allocation counts before timing 96x48, padded 384x216 and
1280x720 frames. Run [48974891018](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48974891018) passed all 94 core tests and the benchmark at `e44b194`.

| Software blur frame | Before median | After median | Warm native allocations |
| --- | --- | --- | --- |
| 96x48, radius 7 | 90.58 µs | 63.20 µs | 1 / 18,432 B → 0 |
| 384x216 with padded stride, radius 12 | 1529.29 µs | 1071.97 µs | 1 / 331,776 B → 0 |
| 1280x720, radius 24 | 16819.41 µs | 12603.94 µs | 1 / 3,686,400 B → 2 / 3,706,880 B |

The large case intentionally releases scratch instead of retaining it on a
long-lived thread: two temporary allocations and 20,480 extra bytes buy the
contiguous column sums. Cached scratch is bounded to 1 MiB per calling thread.
This is the software profile/gallery/background path, not the RenderEffect
notification GPU path or Android end-to-end frame latency.
