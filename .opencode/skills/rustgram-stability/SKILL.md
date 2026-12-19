---
name: rustgram-stability
description: Audit and repair RustGram lifecycle, SQLite recovery, pending sends, cancellation and file durability using production caller traces, explicit ownership and persistence invariants, disposable fault fixtures and revision-specific CI evidence.
---

# RustGram stability and storage

Use for RustGram reliability work involving restart/reconnect, missing pending
work, transaction failures, account teardown, native callbacks, cancellation or
transfer recovery. Trace a symptom to an invariant before proposing a fix.
Respect the user's file ownership, execution and delegation restrictions.
This skill does not authorize account actions, publication or live-data repair.

## Establish scope and evidence

1. Read the repository `AGENTS.md`, applicable nested instructions, status and
   relevant diff. Record HEAD and dirty sources that affect the investigation.
   Preserve all unrelated work. Do not revert another worker's changes or claim
   an existing stabilization repair as your own finding.
2. Read `docs/audits/stability-storage.md`, `docs/stabilization-2026-12-13.md`,
   `docs/verification.md` and `docs/development.md`. Treat their claims as scoped
   evidence, not proof that the current tree passed. Revalidate old findings at
   their production callers before carrying them forward.
3. Apply the actual debugging and ECC guidance when available. In the maintenance
   workspace the sources are:

   - `../setup-sources/superpowers/skills/systematic-debugging/SKILL.md`
   - `../setup-sources/everything-claude-code/skills/error-handling/SKILL.md`
   - `../setup-sources/everything-claude-code/skills/security-review/SKILL.md`
   - `../setup-sources/everything-claude-code/skills/verification-loop/SKILL.md`

   Discover relocated sources rather than inventing their contents. ECC did not
   provide a canonical `systematic-debugging` skill in the audited checkout;
   Superpowers provides that method. State a missing required source explicitly.
   Do not install or copy these external guidance trees into the repository.
4. For a docs-only audit or a session forbidding local execution, inspect code and
   configured tests, then label reproducers and gates unexecuted. User constraints
   override generic build/test instructions. Do not use a verification checklist
   as authority to run builds, create commits, push, or operate a device.

Use [the code-review skill](../rustgram-code-review/SKILL.md) for its ownership
and review framework when relevant. Apply
[the device-testing skill](../android-device-testing/SKILL.md) only when device
work is actually in scope; a postponed device pass remains unknown.

## Trace the first broken contract

For each candidate record the symptom, production entry point, cross-language
call chain, task/queue owner, invariant, first violating operation and observable
result. Use `rg` and focused reads. A search hit, ignored `Result`, exported API
or possible panic is a lead, not a finding.

Map RustGram's actual boundaries before selecting a reproducer:

| Concern | Sources to trace |
| --- | --- |
| Initialization and runtime | `TMessagesProj/src/main/java/org/telegram/messenger/ApplicationLoader.java`; `TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt`; `rustgram-core/src/lib.rs`, `runtime.rs`, `cold_start.rs` |
| Activity/screen power ownership | `TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustLifecyclePowerObserver.kt` and the polling/socket/animation owners it invokes |
| Primary SQLite | `TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java`; `DatabaseMigrationHelper.java` in the same directory; `TMessagesProj/src/main/java/org/telegram/SQLite/`; `rustgram-core/src/jni_sqlite.rs` |
| Auxiliary cache | `RustEventDispatcher.kt`, `rustgram-core/src/jni_storage.rs`, `lib.rs`, `storage.rs`, `cold_start.rs` |
| Vault/privacy | `rustgram-core/src/vault.rs`; dispatcher vault wrappers; `MessagesController.performLogout`; `MessagesStorage.cleanup/openDatabase`; `TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/RustEnginePreferencesEntry.kt` |
| Sends and replay | `MessagesStorage.createPendingTask/loadPendingTasks/getUnsentMessages/putMessagesInternal`; `SendMessagesHelper.java`; `ApplicationLoader.java`; `LaunchActivity.java` for the game-share entry point |
| Request cancellation and JNI | `TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java`, `NativeByteBuffer.java`; `rustgram-core/src/tgnet/{manager,request,jni_bridge,buffers}.rs` |
| Active Android transfers | `TMessagesProj/src/main/java/org/telegram/messenger/{FileLoader,FileLoadOperation,FileUploadOperation}.java`, `ConnectionsManager`, and `rustgram-core/src/tgnet/` |
| Exported transfers/config | `rustgram-core/src/file_loader.rs`, `mtproto.rs`, `net_engine.rs`, `tgnet/config.rs`; verify actual callers before applying their results to Android downloads |
| Event adaptation | `runtime.rs` producer → `RustEventDispatcher.onEventBatch` → `NotificationCenter` observer, including `ChatActivity.didReceivedNotification` |

Do not collapse per-slot `cache4.db`, `rust_cache.db` and
`rust_cache_vault.db` into one store. A cache flush is not an outbox commit.
Normal Android downloads use `FileLoadOperation`/`ConnectionsManager`; an
exported `ParallelFileLoader` test is not proof of that path's recovery.

## Check lifecycle and ownership

- Distinguish process-lifetime runtimes from account-lifetime registries, opened
  storage handles, activities and individual requests. Name the cleanup owner
  for each resource; static storage alone does not prove a leak.
- Follow partial initialization and retry, concurrent initialization, activity
  overlap/rotation, screen off/on, background/resume and process recreation.
  Android process death does not promise a final pause/stop/flush callback.
- For account reuse, distinguish numeric slot from authenticated user identity.
  Trace `STORAGES`, vault/index state, Kotlin deletion caches, warm snapshots,
  pending writers and callbacks. An old generation must not repopulate the new
  identity's state. Prove an actual reader before asserting private-content
  exposure from retained cache files.
- For a JNI buffer, write down allocator, owner, borrower, valid interval and
  exactly one release path. Check direct-buffer length/capacity, nullable results,
  parser exceptions, callback registration and Java retention across queues.
- Preserve the existing response contract: Rust lends the outer pooled buffer
  during the synchronous Java parser; nested `NativeByteBuffer.readByteBuffer`
  data is copied before parsed objects reach the stage queue. Revalidate this
  when changing deserialization. Do not claim a use-after-free merely because
  the parsed completion is asynchronous.
- Treat `dispose`, cursor/statement finalization, native buffer `reuse`, channel
  drain and successful commit as different contracts. Resource cleanup neither
  proves persistence nor substitutes for rollback.

## Check persistence and recovery

1. Classify rows as server-refetchable history, local pending/failed sends,
   pending edits, scheduled local work, drafts, random-ID joins, attachment
   metadata, derived cache or retained private vault content. Identify the store
   and restart consumer for each item.
2. Separate allocation/enqueue, SQL step, successful commit, server acceptance,
   UI acknowledgment and restart visibility. Inspect errors through every
   boundary, including void Java methods and ignored Rust `Result`/booleans.
3. In `org.telegram.SQLite` and `jni_sqlite.rs`, compare Java transaction flags
   with actual SQLite state after failed BEGIN/COMMIT. A failed COMMIT can leave
   a native transaction open. Define rollback and retry; do not commit partial
   work from a catch/finally block to make cleanup appear complete.
4. Inspect every branch owning a transaction in `putMessagesInternal`. Verify
   cleanup ownership survives exceptions and early returns. Ordinary, scheduled,
   quick-reply and other modes are separate paths; success in one does not
   cover another.
5. Trace `createPendingTask` through its production consumer and deletion path.
   A returned task ID is allocated before SQL persists it. Serialize the exact
   nonzero random ID actually transmitted; check `sendGame` with input zero
   and replay through `loadPendingTasks` type 3. Task bytes and original/replayed
   request identity must agree across acceptance-before-callback crashes.
6. Compare recovery's exclusions/anchor copies with startup retry queries and
   the dialog-reset protections. Use matching-schema fixtures, non-anchor local
   rows, scheduled/failed/edit/media work and encrypted controls. Copying a
   random-ID table does not restore a missing serialized message.
7. Follow the database replacement protocol through checkpoint/close, stage
   validation, original retention, rename/copy, reopen and fallback. Check helper
   return values. Deleting originals before unchecked copies and recreating an
   empty DB cannot certify recovery. Use disposable files and interruption
   barriers; never corrupt or recover the user's live database as a test.
8. In `storage.rs`, distinguish L1 visibility, writer processing and persisted
   L2 state. Inject statement/transaction/commit failure, then flush and reopen.
   Decide and document whether flush promises successful persistence or only
   queue drain, and make callers observe failures.

Use a focused, deterministic hypothesis: one fixture and one injected failure
that distinguish the suspected cause from alternatives. Do not begin with broad
refactoring, suppressing exceptions, increasing all timeouts or wrapping every
operation in a new transaction.

## Check cancellation, files and notifications

Cancellation is a terminal ownership protocol, not just request-vector removal.
Trace Java callback registration, `listenCancel`, native request state,
`on_request_clear`, GUID mappings and the caller's completion latch. Include:

- Cancellation before enqueue, while queued, waiting for login, and running.
- Running requests with and without `LISTEN_AFTER_CANCEL`, absent network
  replies, drop-answer handling and delayed expiry.
- Response-before-cancel and response-after-cancel, repeated cancellation,
  already-completed requests and account cleanup.
- `FileLoadOperation`'s `stateCancelling`, `whenCancelled`, late chunk buffers,
  delegate terminal event, file handles and byte/accounting budgets.

Assert one disposal of each Java registration and one discharge of each caller's
cancel waiter. Preserve intended late responses without freeing live buffers.
If completion already removed the registration, inspect the stage-queue
interleaving before claiming a cancellation hang.

For files, trace content writes, range/IV/preload sidecars, close, rename/copy,
path-database updates and notification delivery. Use synthetic known bytes and a
full final hash; a completed progress counter or existing pathname is not an
integrity assertion. Cover truncated metadata, interrupted writes, failed rename,
temporary-path fallback, cancellation/resume and restart at each boundary.
Account for `RandomAccessFile` modes such as `rws` before asserting missing sync.
Separate process-kill recovery from power-loss durability. For `tgnet.dat`,
inspect backup restoration and write/sync/rename results using disposable keys.

For notifications, map event identity, account, argument count, types, units,
GUID and ordering from producer to a real observer. Event 1001's FTS adaptation
and 1005/1006/1007's exported transfer adaptation need this check. An incompatible
dormant adapter is a coverage gap until production reachability is established.
Do not report a normal-search/download crash solely from a synthetic dispatch.

## Select meaningful verification

Read the current `.github/workflows/build_rustgram.yml` before choosing gates.
The maintenance owner's tests/builds run in CI. Honor any session restriction
against local execution and do not trigger external work without task authority.
The relevant existing entry points are:

| Gate | Repository command/path | Boundary |
| --- | --- | --- |
| Locked Rust | `cargo test --manifest-path rustgram-core/Cargo.toml --locked --lib`; `cargo check --manifest-path rustgram-core/Cargo.toml --locked --all-targets`; configured Clippy | Rust behavior and types, not Android acceptance |
| SQLite JNI | `pwsh -File Tools/tests/sqlite_jni.ps1`; `Tools/tests/RustSqliteDirectTest.java` | Actual bundled-SQLite JNI contracts; add the production Java transaction wrapper and file-backed failure fixtures for transaction work |
| Wrapper/buffer lifecycle drafts | `python3 Tools/tests/sqlite_lifecycle.py`; `python3 Tools/tests/native_buffer_ownership.py` | Concurrent untracked harnesses at audit completion; inspect their integrated scope and CI status before reuse, without inheriting a passing result |
| Other direct JNI | `pwsh -File Tools/tests/pcm_direct_jni.ps1`; `pwsh -File Tools/tests/buffer_jni.ps1` | Native/direct-buffer regressions when those boundaries change |
| Message preservation | `python3 Tools/tests/dialog_reset.py`; `python3 Tools/tests/pending_messages.py` | Existing reset SQL/history merge; separate tests are needed for recovery replacement and generic task replay |
| Effects/lifecycle | `python3 Tools/tests/chat_effects.py`; `python3 Tools/tests/typing_effect.py` | Fake-scheduler/transport effect invariants, not SQLite or ART |
| Upload ownership | `pwsh -File Tools/tests/file_loader_upload.ps1` | Upload accounting; does not establish download cancel/finalization correctness |
| Android | Workflow ARM64/ARMv7 Rust/native builds, matching UniFFI binding and `:TMessagesProj_App:assembleAfatRelease` | Compilation/package integration for the exact revision |
| Device | `Tools/tests/android_smoke.ps1`, its parameters and the device-testing skill | Explicitly scoped app/device observations; ordinary scrolling does not validate storage recovery |

For a repair, choose a regression that executes production behavior and fails on
the original defect. Reuse existing harness infrastructure where it reaches the
same path. Extend missing boundaries instead of testing a rewritten algorithm
or matching source strings. This is warranted for data loss, identity leakage,
transaction failure and cancellation races; do not add tests that merely mirror
a reversible documentation change.

Use deterministic queue barriers, fake transport, known synthetic messages and
disposable file-backed SQLite where the failure depends on locks or restart.
In-memory blob tests cannot prove failed COMMIT, multi-connection locking,
database replacement or filesystem durability. Verify the proposed fix at its
caller as well as at the helper, then run only the relevant required gates.
Broaden testing when changes/failures or unresolved risks justify it.

Preserve both production Android ABIs, generated binding compatibility, existing
pending/draft protections, user settings and themes. Generated outputs are not
hand-edited fixes. Never put auth keys, message content, account IDs, private
logs or screenshots in public fixtures or reports.

## Report concrete results

For each finding provide:

1. Priority and scope: existing, introduced, already repaired or conditional.
2. Production caller path and precise source references.
3. Broken invariant and user-visible consequence, including preconditions.
4. Minimal fixture, injected failure, observation and expected failure.
5. Repair acceptance criteria and the smallest meaningful verification gate.
6. Evidence status: static finding; proposed reproducer; executed test with exact
   SHA/dirty inputs, command, CI run/job and result; or device observation.

Keep configured gates, old CI passes, current execution and device acceptance
distinct. A historical run for `d9a026ef` does not verify later changes. State
unknowns and blocked checks plainly. For the initial 2026-12-13 audit, all new
failure reproducers and device checks were unexecuted; do not inherit a passing
status from that document.

End with changed files, what was verified, and the material remaining limits.
Do not claim reconnect reliability, end-to-end durability, visual smoothness or
account isolation from compilation, host timings or static review alone.
