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
9. [ ] Review diffs and publish the verified fast-forward to `main`; confirm its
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
