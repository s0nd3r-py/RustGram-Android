# RustGram parallel optimization and stabilization log

Baseline: GitHub main at 8fe5704515e57268d8ccc2c7d3ea6b0637ecee89 (2026-12-12).
Working branch: codex/rust-hotpath-optimization-20261212.
Recovery refs, pushed before new source changes: backup/pre-sol-swarm and annotated tag v-pre-sol-swarm, both pointing to the baseline commit above.

## Constraints and evidence rules

- Preserve the existing Telegram/iOS-style RustGram UI, screens and features. Fix proven implementation defects without redesigning the client or inventing placeholder content.
- No phone or ADB access for this run. Use checked-in host regressions and GitHub Actions; don't treat host timings as device performance.
- Benchmark before/after on equivalent inputs and builds. Keep a change only when correctness and resource bounds pass. Report measurements with their scope and limits; do not assert unmeasured end-to-end speed or zero battery use.
- Keep agents in distinct, read-only audit scopes until findings are integrated by the lead. Route source edits through the working branch and required protected-branch PR checks; do not push directly to protected main.
- This runtime supports at most three concurrent child agents. The 16 requested workstreams will be covered in focused waves; this log records actual completed/in-progress work, not fictional simultaneous agents.

## Confirmed baseline

- Recovery branch and tag were verified on origin at the baseline commit.
- Pull request #1 is already merged to main at the baseline. Full release build/publication run 48980468484 and Cloudflare Worker run 48980468436 completed successfully. The release pipeline rebuilt wallet archives and bindings, both Android native ABIs, Rust checks/tests, APKs and staged runtimes. This is the baseline, not evidence for future edits.
- Existing CI host benchmarks include dialog sorting, PCM mixing and software bitmap blur. They exclude Android JNI/UI timing, device frame latency, network RTT and battery use.
- Device-only profile/banner and background-power observations remain unverified because this task is explicitly no-phone.

## Workstreams

| # | Scope | State | Evidence / next gate |
|---|---|---|---|
| 01 | Architecture and ownership map | In progress | Lead consolidates source map and agent boundaries after audits return. |
| 02 | Repository structure | Pending | Inventory only; move/delete files only when build references and ownership are proven. |
| 03 | Rust network and transport | Audit in progress | Review CTR cost, FakeTLS copies, pooled frame delivery; add comparable benchmarks before implementation. |
| 04 | Heavy non-UI Rust paths | Initial audit complete | Existing PCM/dialog/blur measurements are available; select any new change from fresh call-path evidence. |
| 05 | Rust dependency and safety review | In progress | Check lockfiles and unsafe/bounds/panic paths; avoid exposing secret values. |
| 06 | Cloudflare Worker / Durable Objects | Pending | Preserve protocol, hibernation and migration semantics; verify tests/typecheck and deploy gate if changed. |
| 07 | UI architecture, stable appearance | Pending | Source-level lifecycle/layout review; no device verification. |
| 08 | Themes, splash and app branding | Pending | Keep existing RustGram appearance; change only verified inconsistencies. |
| 09 | Profile banners, supporter badge and presence | Pending | Preserve existing features; verify account/cache state and avoid fabricated activities. |
| 10 | Pet interaction / multitouch / floor bounds | Pending | Review gesture state and account/chat ownership; device tests remain unavailable. |
| 11 | Login, message guards, TL_initConnection | Pending | Offline/source tests only; do not contact a real phone number or account. |
| 12 | Background activity / battery | Pending | Audit lifecycle and timers; no zero-use claim without measurement. |
| 13 | Tests and build reliability | Baseline green | Re-run required CI checks on any resulting PR. |
| 14 | Security / privacy | Audit in progress | Review JNI, secrets/logs, crypto and input limits. |
| 15 | Independent change review | Pending | Review the final diff and CI output before merge. |
| 16 | README and changelog | Pending | Preserve the existing banner; record only verified changes and results. |

## Updates

- Initial scoped audits started for network transport, CPU/media, storage/state, GitHub Actions/release, and security. Audits are read-only; implementation candidates are gated on source evidence and benchmarks.