# RustGram autonomous maintenance — 2026-12-12

## Scope and constraints

Preserve the current RustGram screens, layout, features, liquid glass, and user
configuration. Improve implementation, state handling, safety, network behavior,
and measured CPU/allocation costs. No phone access during this maintenance run.
An APK build or host test does not establish device behavior or battery savings.

## Recovery points

Created and pushed before new source changes:

- `backup/pre-marathon-main` and annotated tag `v-pre-marathon`:
  `e16c9969c778afbb8e0b2261c0fc6a3d2ad25396` (original `main`).
- `backup/pre-marathon-work`:
  `1b3b2e6dcc9610897b641c703964720cbebd32d2` (existing reviewed work).

Do not overwrite these refs. A separate checkout of a recovery ref preserves
history without resetting an installation or its preferences. APK downgrades may
require a compatible version code and signing identity; never uninstall to
silently work around a downgrade restriction.

## Execution plan

1. [x] Read the full task, inspect the working tree, preserve remote recovery refs.
2. [x] Record baseline Rust tests and Android CI status.
3. [x] Audit repository structure and build paths. Organize documentation and
   helper scripts without relocating Telegram/vendor trees unnecessarily.
4. [x] Replace unsupported README claims with buildable architecture and developer
   instructions; retain `.github/assets/banner.jpg`; add a versioned changelog.
5. [x] Audit added UI lifecycle, themes, insets, async media, gestures, and glass
   capture. Fix reproducible source defects without redesigning screens.
6. [x] Audit Rust network reconnects, queues, parsing, cancellation, bounds, and
   allocations; add regression coverage for concrete defects.
7. [x] Audit native boundaries, compute hot paths, dependency compatibility and
   advisories. Preserve JNI contracts and existing configuration.
8. [ ] Run Rust tests/checks, host JNI and Java integration checks, worker checks,
   and full Android APK CI for the final code.
9. [ ] Review diffs and merge the verified PR into protected `main`; confirm its
   workflow outcome and document artifacts and verification limits.

## Baseline

- Working tree clean before this run; starting work branch:
  `codex/ios-network-performance` at `1b3b2e6`.
- Android CI at that commit succeeded:
  [run 48864290992](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48864290992).
- Rust baseline: `cargo test --locked --lib --quiet` passed all 82 tests (0 failures).
- No device tests in this maintenance run: the owner explicitly withdrew phone
  access. Earlier device evidence must be identified by its own tested commit.

## Completed blocks and findings

- Recovery refs are present on the public remote.
- Audits are split between network, native/dependencies, UI, and build/docs.
- CI currently removes the PowerShell installation in a job that later invokes
  `pwsh` for the JNI harness on a cache miss. Preserve that required tool.

Update this file after each completed block with actual commands, results,
commit references, and remaining limits. Do not record credentials, private
device logs, screenshots, account identifiers, or local configuration.

### UI, native and network audit

- UI: synchronized banner download waiters, account-specific activity lookup,
  notification replacement/detach guards, resize handling, and bounded background
  GIF fallback decoding. Kept existing screens and styling. APK check pending.
- Network: fixed unsent RPC retry eligibility, terminal disconnect delivery under
  actor backpressure, and invalid persisted MTProto auth-key bounds. New network
  regressions: 36 passed (baseline 29). Full suite: 89 passed (baseline 82).
- Native: validated writable direct buffers and disjoint regions for the active
  spoiler/pet JNI exports. The actual-export host JVM harness passed.
- Dependency audit of `rustgram-core/Cargo.lock`: four RustSec findings resolved
  by compatible SQLite/serde updates. Three informational unmaintained UniFFI
  transitive packages remain. Vendor/prebuilt dependency contents are not covered
  by this result; see the verification document for the separate inventory.
- Worker tools: upgraded Wrangler 3 to 4, retained Workers types 4 and TypeScript 5,
  added a lockfile. TypeScript and `wrangler deploy --dry-run` passed; npm install
  reported 0 vulnerabilities. No Worker source/protocol or migration changed.
- Build: host tests now run independently of the native binary cache. Added all
  Rust code-generation inputs to Gradle and CI cache keys, and locked Cargo builds.
- Environment: moved generated Cargo output and old downloaded APKs to the larger
  local drive after disk exhaustion. Restored the interrupted source write from
  the original commit and the already-tested JNI export; revalidation follows.

### Host validation completed

- All 89 core tests passed, including 36 network tests.
- cargo check --locked --all-targets passed (existing host dead-code warnings).
- Both Android Rust target checks passed with NDK 27.2.12479018.
- Actual-export PCM and rendering JNI harnesses and Java dialog tests passed.
- Worker typecheck, audit (0 vulnerabilities), and dry-run packaging passed.
- Native source/toolchain revisions and selected Rust ABIs now invalidate stale
  binary caches. Final full APK CI and main publication follow.

### Additional wallet dependency repair

Source investigation identified the existing wallet archive builder and exact
upstream dependency pins. A lockfile-only change would leave the bundled binary
unchanged. A conservative versioned upstream patch plus adapter lock update and
CI rebuild of both ARM archives/matching C++ bindings is in progress. This work
must pass before final publication; earlier vendor limitations above are the
baseline inventory, not the final outcome.

### GitHub validation and branch protection

- GitHub run [48967726243](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48967726243) passed all jobs for `dfa9435`, including release APK and optional runtimes.
- At the owner's request, further compilation, tests and APK builds run only in GitHub Actions. No local task build processes remained when checked.
- Enabled and read back protection on `main`: no force-push/deletion, applies to administrators, PR required, branch must be current, and GitHub Actions checks `verify`, `verify-worker`, `build-android` must pass. No external approval is required for this single-owner workflow.
- The wallet security source rebuild below is additional work and is not part of the already-passed APK.

### Wallet CI result and artifact fix

- Run [48974076194](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48974076194) compiled both patched ARM wallet archives and generated their six matching C++ bindings. All 6 wallet adapter tests passed.
- The job then failed while generating artifact source hashes: a wildcard included the existing ffmpeg patch directory. Replaced it with explicit wallet source/patch files. Full APK with this wallet remains pending the corrected run.

### Software bitmap blur and README gallery

- Replaced the active shared Rust software blur kernel with contiguous vertical row processing and reusable thread-local scratch, capped at 1 MiB combined per thread; larger buffers are released after the call. Preserves old edge, alpha, rounding and stride behavior.
- Added 5 regressions and a CI comparative benchmark against the frozen previous kernel, checking pixels and native allocations before reporting time. Results are pending GitHub; current GPU notification glass is not accelerated by this CPU change.
- Added real saved appearance/plugins/power screenshots to README; moved client provenance to docs/credits.md while preserving source attribution and licenses. No new device access.

### Software blur measurement in GitHub

- At `e44b194`, all 94 Rust tests, host JNI checks and Java ordering passed.
- Benchmark pixel/padding equality passed. Median native loop times on the same runner: 96x48 90.58→63.20 µs; 384x216 1529.29→1071.97 µs; 1280x720 16819.41→12603.94 µs.
- Warm small-frame allocations fell from 1 to 0. The large-frame case releases scratch and uses 2 temporary allocations vs 1 previously, +20,480 B. No notification GPU/device/battery claim.

- Corrected run 48974891018 passed the entire wallet job: ARM64/ARMv7 rebuilds, six adapter tests, source identity and output/provenance checks. Both NDK jobs now consume the verified new wallet and bindings before linking the APK.

### Protected-branch workflow support

- PR checks now trigger for main/master independently of source branch naming; removed duplicate codex push builds. No pull_request_target execution.
- Checks use a read-only token and disposable CI signing key with public API configuration. Only trusted main/master pushes use release credentials.
- Release publication is a separate write-token job consuming APK/runtime artifacts from its successful build. Required check names are preserved.
- Added checksum-pinned actionlint validation inside GitHub CI.

- New PR-triggered run 48976002988 proved the event wiring. Its actionlint step found two existing repeated GITHUB_ENV redirect style errors; grouped those writes without changing values. Native cache jobs continue while the corrected verification runs next.

- Branch protection additionally requires warm-rust, warm-wallet and both warm-ndk ABI results. This prevents skipped downstream APK jobs from masking a failed prerequisite. The server returned all seven GitHub Actions contexts with strict/up-to-date enforcement.

### Protected merge and release validation

- PR run [48976137900](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48976137900) passed all seven required checks at `2170ba5`: 94 core tests, real-export JNI and Java harnesses, Worker verification, patched wallet and both ARM native builds, and full APK assembly. Its APK uses the temporary PR signing key.
- Independent read-only review found no concrete merge/release blocker. PR #1 merged through normal branch protection into `main` as `8fe5704515e57268d8ccc2c7d3ea6b0637ecee89`; no administrator bypass or direct main push.
- Release-signed APK/publication run [48980468484](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48980468484) and Worker deployment [48980468436](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/48980468436) started on that merge. Publication and deployment success are not established yet.
- Next migration candidates were checked against active call sites: Java download range/resume state, upload chunk preparation, and batched local dialog search/transliteration. Existing MTProto/AES/image/SQLite Rust replacements are already active; their source size is not a new migration opportunity. No additional migration or device speedup is claimed by this source review.
