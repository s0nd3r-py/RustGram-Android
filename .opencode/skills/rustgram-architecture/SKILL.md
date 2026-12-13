---
name: rustgram-architecture
description: Trace RustGram Java/Kotlin callers through registered JNI, direct JNI, or UniFFI into Rust; use the complete architecture codemap to scope implementation waves, preserve ownership and lifecycle contracts, and report static, CI, and device evidence separately.
---

# RustGram architecture

Use this skill when investigating or changing RustGram transport, SQLite/cache, media/DSP, JNI/UniFFI, or Rust-backed feature engines. It supports architecture research and concrete implementation waves; it does not authorize unrelated edits, device actions, builds, publication, or service mutations.

## Prepare the scope

1. Read repository [AGENTS.md](../../../AGENTS.md), applicable nested instructions, and `git status --short`. Resolve links from this skill's directory. Preserve existing owner changes and record the task's owned files, allowed actions and verification constraints.
2. Read the [codemap scope and evidence](../../../docs/codemaps/rustgram-architecture.md#scope-and-evidence). It was produced from a modified working tree; recheck current implementations and callers before relying on a claim. Record HEAD and relevant dirty-file state.
3. For research/onboarding work, locate and read the installed ECC `search-first` and `codebase-onboarding` skills if not already loaded. In the originating workspace they are in the sibling `setup-sources/everything-claude-code/skills/` checkout. Use their repository-first discovery and architecture-tracing procedures within the current task's scope; do not add generic onboarding artifacts or spawn agents unless authorized.
4. Search existing implementations, tests and verification records before adding abstractions or dependencies. For an ABI/tooling question, use official Cargo, Android JNI, UniFFI or OpenCode documentation linked in the codemap. Check the repository's actual versions and configuration.
5. Apply the current task's file ownership and execution limits before selecting checks. Keep mapping-only work within its assigned documentation; implementation, builds, device actions and publication require authorization from the current task or session.

## Load only the relevant map sections

| Task | Read first | Application and Rust starting points |
| --- | --- | --- |
| Library load, generated ABI, missing native method | [Integration/build](../../../docs/codemaps/rustgram-architecture.md#integration-and-build), [ownership](../../../docs/codemaps/rustgram-architecture.md#initialization-threads-and-ownership) | `TMessagesProj/build.gradle`, `rustgram-core/{Cargo.toml,uniffi.toml,build.rs}`, `NativeLoader.java`, `RustEventDispatcher.kt`, `lib.rs`, `tgnet/jni_bridge.rs` |
| Request, reconnect, upload/download | [Transport/transfers](../../../docs/codemaps/rustgram-architecture.md#transport-and-file-transfers) | `org/telegram/tgnet/ConnectionsManager.java`, `org/telegram/messenger/{FileLoader,FileLoadOperation,FileUploadOperation}.java`, `rustgram-core/src/tgnet/` |
| Primary SQLite, Rust cache, search, update validation | [Storage/update state](../../../docs/codemaps/rustgram-architecture.md#sqlite-cache-and-update-state) | Java `org/telegram/SQLite/`, `MessagesStorage.java`, `MessagesController.java`; Rust `jni_sqlite.rs`, `jni_storage.rs`, `storage.rs`, `controller.rs`, `updates.rs`, `vault.rs` |
| Images, blur, audio, crypto, OCR/intro | [Media/compute](../../../docs/codemaps/rustgram-architecture.md#media-and-compute) | Actual `Utilities`/`ImageLoader`/`AudioEnhance` consumer; `jni_image.rs`, `ndk_media.rs`, `bitmap_blur.rs`, `dsp.rs`, `jni_utilities.rs`, `jni_ocr.rs`, `jni_intro.rs` |
| Pet, presence, theme or plugin | [Feature boundaries](../../../docs/codemaps/rustgram-architecture.md#themes-plugins-presence-and-pet) | `me/s0nd3r/rustgram/{core,presence,pet}/`; Rust `jni_pet.rs`, pet/presence/profile/theme/plugin engines |
| Unknown module or exported helper | [Full source inventory](../../../docs/codemaps/rustgram-architecture.md#complete-rust-source-inventory), [caller gaps](../../../docs/codemaps/rustgram-architecture.md#caller-evidence-and-open-gaps) | Follow the row's symbols/dependencies; do not infer use from an export or filename |

Java/Kotlin paths in the table are under `TMessagesProj/src/main/java`; Rust module names are under `rustgram-core/src` unless shown otherwise. The independent wallet adapter is under `TMessagesProj/jni/gram-wallet/src` and has a separate Cargo/UniFFI boundary.

## Establish an execution path before editing

Run focused read-only searches from the repository root, adapting symbols to the task:

```sh
git status --short
git rev-parse HEAD
rg --files rustgram-core/src -g '*.rs'
git ls-files '*.rs'
rg -n 'native_sendRequest|sendRequestInternal|onRequestComplete' TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java
rg -n 'register_tgnet_natives|cm_send_request|on_request_complete' rustgram-core/src/tgnet/jni_bridge.rs
rg -n 'recommendFilePolicy|planRustParallelChunks|writeRustChunkResume|finalizeRustDownload' TMessagesProj/src/main/java --glob '*.{java,kt}' --glob '!rustgram_core.kt'
rg -n 'RustEventDispatcher\.|RustNativeBridge\.' TMessagesProj/src/main/java --glob '*.{java,kt}' --glob '!rustgram_core.kt'
```

1. Start at a concrete application caller/trigger and follow each transition: Java/Kotlin method → registered JNI, symbol-named JNI, or generated UniFFI call → Rust implementation → storage/socket/compute → callback or return → application consumer.
2. Record path **and symbol** for each edge, plus any preference/readiness gate, fallback, thread/queue and error path. Read function bodies around search hits. A declaration or wrapper is not the upstream application caller.
3. Classify evidence as `application path established`, `internal`, or `caller not established`. Exclude generated `rustgram_core.kt` from consumer searches, then inspect it separately for ABI compatibility. Distinguish host test calls and export checks from production consumers.
4. For a missing caller, search both wrapper and Rust/UniFFI names, Java native declarations, C++ registration/adapters and relevant tests. State search scope and limitations; never promote a negative search into a dead-code deletion decision.
5. If refreshing the complete inventory, compare all `rustgram-core/src/**/*.rs`, `build.rs`, and tracked Rust outside the core with the map. Its initial count is 50 core source files + build script + 5 outside = 56. Investigate count changes and update responsibilities from implementations.

## Preserve the boundary contract

- **Transport:** normal Android requests enter registered `tgnet/jni_bridge.rs` and the per-account actor. `mtproto.rs::MtprotoEngine` is an additional engine; auth setup/request callers were not established. `file_loader.rs` supplies an established chunk-policy hook, while separate resume/scheduler exports need upstream evidence. Verify the actual path before claiming a transfer fix.
- **Buffers:** `cm_send_request` consumes the pooled request address and copies bytes to owned Rust memory. Transport callbacks lend response/update/config buffers only during synchronous Java deserialization. Cache/SQLite reads transfer pooled buffers that Java must reuse. Do not confuse these lifetimes or call them all zero-copy.
- **Direct memory:** inspect each export's writable/capacity/alignment/overflow/alias checks; sliced Java buffers can overlap. Preserve byte order, offsets, cursor behavior, packed record layout and reusable state. Never retain bitmap/direct-buffer pointers past the call.
- **Storage:** Java owns primary `cache4.db` queries/migrations through `jni_sqlite.rs`. `AccountStorage` owns additional `rust_cache.db`/FTS. Its queued writes can update L1 before disk, and the inspected flush acknowledgement does not propagate earlier SQL errors. Trace writer/readers, close/reopen, vault and account reset explicitly.
- **Scheduling:** JNI functions, ureq and Rayon `install` can block their callers. Check actual Java/Kotlin queues. Preserve actor/socket progress, cancellation/generation checks, one completion per request and bounded work; channel capacity alone does not bound spawned waiting tasks.
- **Feature lifecycle:** Kotlin owns the presence WebSocket and pet view ticker/Canvas. Rust owns helper caches/HTTP and pet simulation IDs. Trace visibility, detach/reattach, disconnect, cancellation and registry cleanup. Rust themes return data; the plugin parser is not a general Python runtime.
- **Generated ABI:** inspect exact JNI descriptors and UniFFI names/checksums. Source `plugin_install_script` versus locally generated `plugin_install_extera` was an observed drift example. Regenerate from the matching library through the existing build route only when the task authorizes it; never hand-edit generated bindings.
- **UI/product state:** preserve Telegram components, selected themes/customizations and intentional liquid glass. A compute improvement does not authorize redesign or moving Android view lifecycle into Rust.

## Scope one implementation wave

Write a short, reviewable wave description before changing code:

1. **Outcome and entry:** identify the user-visible behavior and statically established caller chain. For a new consumer, define explicitly how it will reach the API and receive the result.
2. **Ownership:** list exact files/functions to edit, adjacent owner changes to preserve, and the smallest shared contracts affected. Resolve routine implementation choices within existing authorization.
3. **Invariants:** name data ownership, queue/thread, account isolation, lifetime/cancellation, fallback/error and format constraints. Select only those relevant to the change.
4. **Checks:** choose existing [verification routes](../../../docs/codemaps/rustgram-architecture.md#verification-routes-and-provenance) before inventing a harness. Follow current owner/CI preferences and allowed actions. Documentation-only/static tasks do not require launching builds or tests.
5. **Evidence:** distinguish source findings, intended behavior, historical results, current executed checks, and remaining Android/live-service observations. Update the map only where the final implementation changes its claims.

Keep waves around a concrete boundary: ABI/ownership, normal transport, cache durability, media/DSP, or presence/pet. Read the [hotspot routing table](../../../docs/codemaps/rustgram-architecture.md#hotspots-and-implementation-wave-routing) for starting files and invariants. Do not combine an additional-export optimization with an unsupported claim about normal application behavior.

## Verify according to the task

For mapping/documentation: validate YAML `name`/`description`, skill directory/name agreement, relative links/anchors, file/symbol evidence, inventory coverage, whitespace and exact owned-file scope. Use read-only inline checks; avoid creating caches or extra output files outside the assigned scope.

For a future authorized implementation, inspect the existing checks before selecting them:

- Rust host unit/all-target checks are documented in `docs/development.md` and `.github/workflows/build_rustgram.yml`.
- Direct JNI regressions live in `Tools/tests/{buffer_jni,pcm_direct_jni,sqlite_jni}.ps1` and their Java harnesses. Dialog permutation, reset/pending messages, reconstructed JPEG and transfer cleanup have existing Java/Python/PowerShell checks.
- `Tools/benchmarks/` measures host kernels under explicit optimization flags. Report those as host CPU/allocation results; they do not establish JNI/ART overhead, frame time, network latency or battery consumption.
- Android build generation links the selected ABIs and regenerates Kotlin from the built shared library. Record CI run/head SHA and artifact identity. Build success does not prove successful Android lifecycle, live MTProto or visual behavior.
- Use device/live checks only within explicit task scope. Preserve user data/settings and avoid incidental service mutations. Record the installed artifact relationship, observed inputs/results and unverified cases.

Historical results in `docs/verification.md` and `docs/stabilization-2026-12-13.md` do not validate a changed working tree. Do not start a test/build/deployment, commit/push, or request broad new permission merely because a generic workflow mentions it.

## Completion criteria

- The target behavior has an evidence-backed caller/bridge/implementation/return chain, or the missing edge is explicitly recorded with the search scope.
- Every touched memory/ABI/state boundary has a stated ownership and lifecycle contract. Primary SQLite, additional cache, registered tgnet and separate exported engines remain distinguishable.
- Only task-owned files changed; unrelated work and user settings were preserved. Use the editing tool and workflow required by the task.
- All authorized documentation checks or selected implementation checks are completed and reported accurately. Unrun/blocked checks are explicit; host, CI, device and live-service evidence stay separate.
- The final report links produced/changed files, states the concrete result and material gaps, and makes no performance/protocol-completeness claim beyond the available evidence.
