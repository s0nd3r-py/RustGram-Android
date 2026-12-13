---
name: rustgram-code-review
description: Review RustGram Rust, JNI/FFI ownership, storage, media and Android integration using traced callers, concrete defects, focused regressions and CI evidence while preserving Telegram UX, auth and binary compatibility.
---

# RustGram code review

Review the requested change as an evidence-based Rust and Android engineer.
For JNI/FFI work, also apply the `rust-unsafe-auditor` and `jni-engineer`
perspectives: prove memory ownership and foreign-call contracts at the actual
caller, not just inside a Rust helper. These perspectives do not require spawning
agents. Respect the user's file ownership, execution, and delegation constraints.

## Establish scope and sources

1. Locate the repository root and read its `AGENTS.md`, applicable nested
   instructions, the full diff, and status before proposing changes. Preserve
   unrelated working-tree work. Identify the reviewed revision and any dirty
   files whose contents affect the conclusion.
2. Read the actual ECC `rust-patterns`, `rust-testing`, and `security-review`
   `SKILL.md` sources when provided or available. In this workspace their source
   checkout is `../setup-sources/everything-claude-code/skills/`, relative to the
   repository root. Discover relocated sources rather than inventing their
   contents. State when a requested source is unavailable; obey an explicit
   requirement to read it before proceeding. Read relevant project sources too,
   including `docs/audits/jni-ffi-boundaries.md` for native boundary work.
3. Treat prior audits as leads to revalidate against current code. Confirm
   whether a defect is introduced, pre-existing, already fixed, or conditional
   on an exported API not used by the app. Never label a dormant helper as the
   production path without tracing a caller.
4. Separate review from implementation according to the user's request. An
   audit-only assignment produces findings and regression designs. It does not
   authorize runtime edits, local builds/tests/benchmarks, commits, pushes, or
   additional agents. Existing authorization takes precedence over generic
   workflow examples; do not add a confirmation loop for ordinary authorized
   work.

Paths in this skill's prose are relative to the repository root unless stated
otherwise. For links from this directory, see
[AGENTS.md](../../../AGENTS.md) and the
[JNI/FFI audit](../../../docs/audits/jni-ffi-boundaries.md).

## Require a concrete finding

For every reported defect, provide the exact symbol and source location, the
caller chain, relevant input values and how they originate, the violated
contract, and observable impact. Explain ownership and lifetime for any raw
address, slice, native handle, callback, bitmap, or copied payload involved.
State severity separately from reachability and confidence.

A useful report has these fields:

| Field | Required evidence |
| --- | --- |
| Trigger | Smallest concrete input or operation sequence, with target ABI/profile when relevant |
| Reachability | Actual Java/Kotlin/native caller, or an explicit statement that only the exported API is established |
| Ownership | Allocator, owner, borrowers, transfer point, lifetime end, and failure cleanup |
| Failure | Proven branch, invalid borrow, panic, stale handle, incorrect bytes, or visible behavior |
| Correction | Smallest compatible change addressing the violated contract |
| Regression | Real boundary exercised, independent expected result, rejection/no-mutation checks, and host/device limits |
| Verification | Exact-revision results and artifacts, or clearly pending/unrun checks |

Do not report a clone, mutable pixel buffer, `unsafe`, `unwrap`, or unchecked
operator as a defect merely because it exists. Prove the bad input or lifetime.
Distinguish arbitrary forged/stale native addresses, invalid caller sequences,
and ordinary app behavior. Do not claim remote code execution from a local API
misuse without a demonstrated trust-boundary chain. Keep unsupported concerns
as questions or explicit review limits rather than confirmed findings.

## Trace JNI and FFI contracts

- Match Java declarations, registered JNI signatures, exported symbol names,
  native types, generated UniFFI bindings, and the library actually loaded.
  Preserve externally used names and existing signature spelling unless the
  task includes a coordinated migration.
- For each raw handle, identify allocator/destructor pairs and every
  `into_raw`/`from_raw` transition. Exactly one owner must reclaim an allocation.
  A nonzero integer does not establish liveness, provenance, alignment, or
  exclusive ownership. Check repeated release, consuming calls, wrapper reuse,
  finalizers, reset/dispose, exceptions, and cancellation.
- For direct memory, establish read versus write access before constructing a
  reference. Check null/direct status, writability for outputs, typed alignment,
  checked lengths, `isize::MAX`, address-end overflow, and the owner's lifetime.
  Follow the API's actual base/capacity or position/limit contract; do not
  silently substitute one for the other.
- Prove native-region disjointness for simultaneous mutable/shared borrows.
  Distinct Java objects may be overlapping views of one allocation. Narrow
  borrows to used regions when that is the declared contract. A sequential
  stack copy can end an input borrow before output mutation; account for it
  before alleging aliasing.
- Bitmap locks pin memory but do not establish exclusive access. Check same
  objects, shared pixel storage where relevant, format, dimensions, row bytes,
  stride, padding, hardware/recycled/unsupported inputs, and balanced unlocks.
  Preserve intended alpha, premultiplication, quantization, rounding, and valid
  in-place behavior. Keep substantial decoding off the UI thread and stop
  capture/animation work when hidden.
- Follow asynchronous callbacks through actual Java deserialization and queue
  posts. Decide whether a raw buffer escapes or an owned value/copy is queued.
  Check failure cleanup and pending JNI exceptions. Do not assume every callback
  retains a native pointer or that a global Java reference owns native bytes.
- For SQLite, validate handle lifecycle and column row state, bind indices and
  lengths, source ownership (`SQLITE_TRANSIENT` versus retained storage),
  NULL/empty distinctions, and encoding in both directions. Modified UTF-8,
  standard UTF-8, UTF-16, and C-string terminators are different contracts.
  Include compatibility with persisted rows before recommending an encoding
  change. Preserve the single bundled SQLite arrangement.

## Check panic, arithmetic, and resource behavior

Trace signed-to-unsigned conversions and dimension/count/stride arithmetic for
both ARM64 and ARMv7. A host `usize` result is insufficient evidence for a
32-bit release. Validate before borrowing, indexing, allocating, or mutating;
an inner helper's later bounds check cannot repair an invalid reference already
constructed by JNI.

Review vector layout limits and fallible reservation as well as integer
overflow. Distinguish deterministic capacity overflow from speculative resource
exhaustion. Confirm `Cargo.toml` panic behavior; with `panic = "abort"`, Java
catches and `catch_unwind` cannot provide recovery. Do not propose a blanket
unwind wrapper as a substitute for input checks.

For DSP, preserve byte order, incomplete-frame behavior, signed integer
rounding, profile-off semantics, gain/energy progression, and output bounds.
Bound accumulators against actual accepted byte/frame counts. Trace finite and
non-finite float handling to a real consumer before escalating a robustness
concern. Use synthetic samples and independent expected values.

Optimize measured work and allocations. Explain why a copy exists before
removing it: queued requests, SQLite binds, cached TL bytes, and JNI lifetimes
may require independent ownership. Conversely, an exclusive writable bitmap
hot path does not need an extra frame copy to satisfy generic immutability
advice. Compare actual allocation counts/bytes and CPU work when performance is
in scope; distinguish retained scratch from per-call peaks.

## Preserve product and compatibility constraints

- Keep Telegram's iOS visual language, typography, icon family, spacing,
  grouped settings, navigation, and interactions. Prefer existing Telegram
  components. Preserve themes and user customizations.
- Keep intentional liquid glass, especially in-app notifications. Use the
  existing accessible fallback when blur is disabled/unsupported. Do not remove
  glass to simplify a native optimization or introduce unrelated visual styles.
- Preserve account separation, auth/session keys, encrypted storage, protocol
  and TL binary semantics, file-transfer integrity, and persisted user data.
  A performance or boundary fix does not authorize resets, logout, weakened
  authentication, certificate bypasses, or replacement credentials.
- Keep native libraries and generated Kotlin bindings matched to the same
  revision. Preserve ARM64/ARMv7 packaging, required symbols, dynamic module
  linkage and shrinking constraints. Compare release artifacts when a change
  affects APK size or binary contents; source size is not packaged size.
- Use synthetic fixtures and sanitized diagnostics. Never put private messages,
  screenshots, identifiers, auth keys, tokens, or signing secrets into tests,
  logs, review reports, or artifacts.

## Design focused regressions and require CI evidence

Read `.github/workflows/build_rustgram.yml` and the actual harness sources before
claiming coverage. Prefer a test that reproduces the failure and verifies a
contract or independent reference result. Avoid tests that merely mirror
implementation expressions or source spelling. Existing protections need
positive controls as well as invalid-input cases.

For native changes, account for these verification layers:

| Layer | Evidence to request or inspect |
| --- | --- |
| Pure Rust | Relevant existing/unit/property cases, layout/overflow rejection, boundary values, independent pixel/PCM results |
| Real host JNI | Actual exports under JVM calls, slices/duplicates/aliasing, writability, sentinels, unchanged state/IV/bindings on rejection |
| Wrapper lifecycle | Production Java/Kotlin wrappers rather than declaration-only stubs; disposal, repeated release, exceptions, cancellation |
| Native build/linkage | Locked core tests/checks, both Android release ABIs, matching UniFFI generation, symbols and production JNI registration |
| APK/device | Release assembly and packaged-library checks; ART bitmap, media/storage and lifecycle cases; changed UI inspected on a connected device when available |

At the reviewed snapshot, CI declares `cargo test --locked --lib`,
`cargo check --locked --all-targets`, the host PCM/rendering/SQLite JNI scripts,
Android Rust/UniFFI builds, and release APK assembly. Re-read the workflow for
current commands and prerequisites. These are CI requirements to verify, not
an instruction to run locally when the user has restricted execution to CI.
Do not create commits, dispatch workflows, push, or publish solely because this
skill mentions CI; use the authorization and scope of the current task.

Run or inspect the relevant checks when authorized, and record their exact
revision, job/run link, outcome, and artifacts. If implementation is complete
but CI/device results are unavailable, report the pending checks and their
impact on confidence. Workflow declarations are not passing results. A host
harness extracting an export bypasses `JNI_OnLoad` and cannot prove production
library registration. `-Xcheck:jni` cannot prove Rust memory safety.

For cases that can invoke undefined behavior or abort before a fix, use an
isolated child process in CI. The corrected test must require normal exit plus
the expected error/no-mutation behavior. Do not rely on nondeterministic crashes
as the only oracle. Use supported sanitizer/Miri checks for relevant validators
where useful; do not promise they execute Android JNI or unsupported foreign
calls. Add checks proportionate to the change and unresolved risks.

For coverage, record the measured file/function/branch scope, revision, target,
report artifact, denominator, and exclusions. Separate pure compute coverage
from foreign-boundary, wrapper, and Android-only branches. Without measurement,
say “coverage not measured”; a list of tests or passing builds does not prove
80% coverage. If a user requires 80%, obtain the relevant measured report or
identify the unmet requirement without inventing a percentage.

For UI changes, inspect scrolling, keyboard/system insets, light/dark appearance,
clipping, gestures, and preserved custom themes on the connected device when
available. For performance claims, distinguish host microbenchmarks from device
latency, frame-time, and power results. Successful compilation does not establish
visual correctness, media recovery, or battery improvement.

## Deliver the review

Lead with actionable defects ordered by impact, with short linked evidence,
explicit trigger/reachability, and a regression design. Summarize existing
protections so later work does not undo them. State what changed, what was
actually verified, pending CI/device/coverage evidence, and material remaining
risks. If no concrete defect is established, say so and name the inspected scope
and verification limits. Keep improvements outside the requested scope as
separate recommendations, without broad rewrites or unsupported safety claims.
