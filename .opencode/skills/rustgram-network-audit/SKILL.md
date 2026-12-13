---
name: rustgram-network-audit
description: Audit RustGram's Java ConnectionsManager to JNI to Rust tgnet request path, memory admission, cancellation, retries, reconnects, authentication, serialization, and actual event consumers; distinguish production RPCs from auxiliary UniFFI engines and document source-backed findings.
---

# RustGram network audit

Use this skill for a source audit or codemap of RustGram networking, especially request ownership across Java/JNI/Rust, offline memory growth, cancellation, authorization recovery, socket congestion, and event delivery.

## Establish scope and evidence

1. Read repository [AGENTS.md](../../../AGENTS.md) and any applicable nested instructions. Inspect `git status --short`; record HEAD and whether findings describe the working tree. Treat unfamiliar edits as other work and preserve them.
2. Read the existing [network/MTProto codemap](../../../docs/codemaps/network-mtproto.md). Its findings are a dated source snapshot, not proof that a current bug still exists. Recheck relevant symbols and current callers.
3. Before applying ECC guidance, locate and read `rust-patterns/SKILL.md`, `security-review/SKILL.md`, and `team-agent-orchestration/SKILL.md`. In the originating workspace they are under the sibling `setup-sources/everything-claude-code/skills/`; discover the installed location afresh elsewhere. Apply Rust ownership/concurrency, trust-boundary review, and file-ownership coordination to this repository's architecture.
4. Carry the current user's constraints throughout the audit. A research-only assignment authorizes source inspection and assigned documentation, not runtime fixes, local tests/builds/benchmarks, commits, pushes, device operations, authentication, bot interactions, or messages to others. If execution is prohibited, inspect existing tests and propose verification without running it. Do not start subagents unless explicitly authorized by the current user or applicable instructions, and never override a user prohibition.
5. Record assigned file ownership. For a docs-only network audit, the usual artifacts are `docs/codemaps/network-mtproto.md` and this skill. Preserve runtime and other documentation edits, including file-loader, MTProto, connection, dispatcher, and Java upload changes. Do not add runtime patches just to demonstrate a finding.

## Prove the live path first

- Trace `NativeLoader` to `RustEventDispatcher.ensureInitialized`, Rust `JNI_OnLoad`, `register_tgnet_natives`, and the Java native signatures.
- Inspect `TMessagesProj/jni/CMakeLists.txt` and active C++ `JNI_OnLoad` implementations before assigning production responsibility to legacy `jni.c`, `TgNetWrapper.cpp`, or C++ tgnet sources.
- Follow a real Java caller such as `FileLoadOperation` or `FileUploadOperation` through `ConnectionsManager.sendRequestInternal` to `jni_bridge::cm_send_request`, `ConnectionsManagerHandle`, the actor, and the socket task.
- Separately inspect application callers of UniFFI `sendMtprotoRequest`, `setDcAuthKey`, and `startParallelDcDownload`. Generated bindings or exported functions alone do not establish application use.
- Check the overlapping auxiliary path: Java `notifyNetworkChanged` can instantiate `MtprotoEngine` and emit events even when RPCs use tgnet. Active policy/chunk helpers do not prove use of the Rust parallel network downloader.

## Trace ownership across every boundary

Build a source-linked map of:

1. Java token allocation, stage-queue posting, TL sizing/serialization, callback registration, and native-buffer allocation.
2. JNI `PooledBuffer::from_raw` / `into_raw`, byte copies, local/global references, environment attachment, callback failures, and which side frees or reuses each buffer.
3. Actor command ownership; pre-login, queued, and running requests; wrapper/compression copies; GUID, QuickAck, DNS, and cancellation indexes.
4. Socket queue acceptance, encryption/batching, partial write ownership, packet/lifecycle event delivery, and reconnect generation checks.
5. Response matching, error classification, retry state, terminal callbacks, Java deserialization, controller/UI posting, and final release of all retained owners.

Treat response pointers/direct buffers as borrowed for the synchronous JNI callback unless source proves another lifetime. Distinguish buffer reclamation from successful Java callback delivery. Do not infer an automatic Java callback from Rust `Request` removal or a `Drop` implementation that does not exist.

## Audit memory admission and backpressure

Use `rg` to search Rust sources for `unbounded_channel`, `unbounded(`, crossbeam, standard-library mpsc, and futures channels. A negative search is only one observation. Also inspect:

- Full/closed-channel branches, especially task-per-command or task-per-event fallbacks that retain payloads outside a bounded channel.
- Count and byte limits before Java serialization/JNI copies and across pre-login, offline, authorization, flood-wait, and challenge queues.
- The difference between active-request concurrency, expected download response budgets, socket packet capacity, actual payload bytes, and aggregate process memory.
- Socket batch thresholds: a check before appending a packet does not make that threshold a strict byte maximum.
- Event payload copies, decoded/gzip expansion, outstanding buffers, and free-buffer pool limits as separate owners.
- GUID/QuickAck maps, pending ACKs, processed-session IDs, proxy queues, and DNS maps, including cleanup when callbacks never arrive.

For each boundary record capacity, unit, owner, saturation behavior, terminal behavior, and where memory moves next. Require an observable count/byte invariant rather than calling a system bounded because it uses Tokio bounded channels.

## Audit cancellation, cleanup, retry, and reconnect state

- Follow ordinary, queued, pre-login, running, GUID, and pre-admission cancellation through Java `onCancelled`, native clear/complete callbacks, and actual Java map removal.
- Search all callers of `on_request_clear`, `on_cancel_done`, and relevant destructors. Check `LISTEN_AFTER_CANCEL`, every `rpc_drop_answer` outcome, no remote response, and cancellation without server notification. Require a defined grace-period expiry.
- Inspect overflow command ordering and cancellation tombstones. Check whether a delayed send can revive cancelled work and whether bounded tombstone cleanup loses a live cancellation.
- Trace full and targeted cleanup through every vector/map and delayed command. Check later `set_user_id` behavior and account-epoch isolation; distinguish a stale-work path from demonstrated cross-user data disclosure.
- Classify migration, primary/secondary DC 401, temporary-key recovery, server errors, flood waits, captcha, and integrity gates before terminal callback delivery. A callback already removed by Java cannot serve a later native retry.
- Distinguish a per-attempt timeout/reconnect timer from an absolute request lifetime. Verify retry counters advance only for dispatched attempts where intended.
- Inspect the current socket code before reporting historical bugs. Preserve partial write suffixes, responsive reads/cancellation, cancelable lifecycle delivery under congestion, rejected RPC rollback, ACK restoration, and generation isolation.
- Check queue acceptance for raw control/handshake sends separately from RPC batches. Identify progress deadlines and restart paths; do not claim no handshake resend if reconnect explicitly restarts it.

## Audit authentication and serialization defensively

Follow RSA fingerprint selection, nonce/hash checks, DH prime/generator/public-value validation, temporary-key binding, key installation, and user authorization as separate states. Then trace incoming key ID, auth-key length, AES structure, message hash, payload/padding lengths, session, duplicate window, and TL dispatch.

Check frame and nested-body bounds, vector-count feasibility, nesting depth, trailing-byte policy, handshake transport-padding exclusion, and gzip expansion caps. Follow both parsed and unparsed top-level/container/gzip update paths to Java. An authenticated duplicate-delivery defect does not establish an authentication bypass.

Use synthetic fixtures in proposed verification. Do not extract or log real authorization keys, credentials, message bodies, or user data as audit evidence. Do not interact with live accounts, bots, or third parties to reproduce a source finding.

## Follow the actual event consumer

Inspect `rustgram-core/src/runtime.rs::emit_event` and the registered `RustEventDispatcher.onEventBatch`; do not invent an `events.rs` path. Record all producers, reachable notification IDs, task/queue/batch limits, callback-mutex lifetime, UI posting, and actual `NotificationCenter` or controller actions.

Distinguish direct tgnet JNI callbacks from UniFFI batches. For auxiliary connection-state events, inspect whether observers consume the supplied state or query Java state before reporting a UI bug. For loader events, verify operation identifiers and application callers. Require budgets through UI consumption and explicit treatment of coalescible state/progress versus ordered terminal delivery.

## Produce a reviewable handoff

Update the owned codemap with:

- Date, HEAD/working-tree basis, audit scope, restrictions, and verification limits.
- A compact live-path diagram and source-linked ownership/bounds inventory.
- Confirmed findings ranked by impact/reachability, each with symbol/line evidence, trigger, consequence, remediation direction, and proposed verification.
- Separate candidates/open questions, including evidence needed to resolve each; no speculative exploitability claims.
- Explicit bounded-memory, terminal-cancellation, account-cleanup, retry-before-callback, acceptance, generation, authentication/parser, event, and DNS invariants.
- Existing regression test names inspected, clearly marked unexecuted when appropriate, and meaningful proposed tests for saturation/offline cancellation, cleanup/login, secondary-DC recovery, replay/deduplication, multi-account DNS, slow consumers, control sends, and JNI failure paths.

Review only assigned files and their diff. Check source references against the current tree, preserve concurrent changes, and make no test/pass, benchmark, device, or production-success claim without actual authorized evidence. Finish with artifact links, the highest-priority findings, and the limits of verification.
