# RustGram stability and storage audit

Date: 2026-12-13. Inspected HEAD:
`d9a026ef6320fce6bcb1bc9a5a61887e14f5643f`, plus the concurrent working tree.
This is a source audit, not a runtime verification record. The findings below
describe existing behavior; they do not establish which revision introduced it.

## Integration disposition

The sections below preserve the audited snapshot and reproducer rationale.
SS-04 and SS-06 have source repairs and focused regressions integrated in
`3cf0141f`; execution remains pending. SS-01/02/05 recovery and transaction
patches include migration/fixtures in `ed3ffcf8` and the storage-owner lifecycle
integration. Independent review found
two additional blockers: obsolete recovery table names do not match
`createTables()`, and the seeded default `params` row suppresses preservation
of sync/secret parameters. The source now uses current table names, replaces
the seeded params row, reloads persisted values after reset, and asserts those
outcomes in the production-extraction fixture. Runtime acceptance remains pending.

SS-07 callback cleanup and the follow-up cleanup/admission and overflow/cancel
ordering repairs are integrated in `e789e470`; RV-NET-10 returned zero blockers
in the inspected source and focused regressions. SS-03/08 identity and persistence
remain owned integration work. RV-IDENTITY-11 confirmed the remap/difference and
pre-open token repairs by static inspection, but found unbound admin-role and
typed reaction callbacks plus incomplete fixture assembly in the observed working
snapshot. Those paths and the fixture are integrated in `2ab099c0`;
RV-IDENTITY-12 returned zero unresolved blockers in the narrow static follow-up.
The inbound MTProto update stage hop remains separately assigned to NET-INT-13.
RV-RECOVERY-09
returned zero new confirmed recovery findings. The authoritative exact-revision CI record lives in
[stabilization](../stabilization-2026-12-13.md). Source changes and configured
CI targets do not establish a passing run. Coverage is **not measured** and
device acceptance remains deferred by the user.

## Evidence and scope

Only this document and
[the stability skill](../../.opencode/skills/rustgram-stability/SKILL.md) are
outputs of this audit. Runtime sources, tests, workflows and other documentation
belong to concurrent work and were inspected without modification. No local
tests, builds, device operations, commits or pushes were performed. Every
reproducer and new regression gate below is **proposed and unexecuted**. Device
acceptance remains **unknown**, as requested by the owner.

The method follows the previously read Superpowers `systematic-debugging` and
ECC `error-handling`, `security-review` and `verification-loop` guidance: trace a
production caller, state its invariant, identify the first broken boundary, and
define a discriminating failure case. The maintenance workspace provides these
under `../setup-sources/superpowers/skills/systematic-debugging/SKILL.md` and
`../setup-sources/everything-claude-code/skills/{error-handling,security-review,verification-loop}/SKILL.md`.
An ECC skill named `systematic-debugging` was not found in that canonical skills
directory; the Superpowers source supplies that method.

Concurrent changes affect the event dispatcher, send/effect/upload paths, Rust
transfers/networking, image JNI, CI and test harnesses. Line anchors below refer
to the inspected snapshot; symbols and caller paths should be rechecked after
integration. This audit is not a blanket `unwrap`/panic inventory. A panic,
exception, stale cache or exported API is not an app defect without a reachable
caller and a broken contract.

During final review, concurrent untracked drafts also appeared at
`Tools/tests/sqlite_lifecycle.py` and `Tools/tests/native_buffer_ownership.py`,
with companion Java fixtures. Their source describes production-wrapper/buffer
lifecycle checks; they were inspected without execution. They are additional
test infrastructure to consider after integration, not passing evidence for the
transaction, recovery or cancellation reproducers here.

### Baseline already under stabilization

[stabilization-2026-12-13.md](../stabilization-2026-12-13.md),
[verification.md](../verification.md) and
[development.md](../development.md) establish these existing repairs:

- SQLite blob length/capacity rejection and copying-bind ownership.
- Dialog reset preservation of local pending/failed sends, edit data and drafts;
  reset RPC generation checks and failure cleanup.
- History reload preservation of local sends, and outgoing-effect recovery,
  account separation and server flood-wait handling.
- Upload cancellation/replacement accounting and exported Rust download work in
  the current integration. These are separate from Android download cancellation
  and primary message-database recovery.

These are baseline protections, not new findings here. In particular,
`DatabaseMigrationHelper.recoverDatabase` is a different path from the repaired
dialog-reset SQL. The stabilization record reports CI run
[49037193625](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/49037193625)
passing for `d9a026ef`; that is historical, repository-reported evidence for that
commit. It does not verify the subsequent working tree or the cases proposed
below. No current CI result was independently established during this audit.

## Storage and execution boundaries

| Boundary | Production path and contract |
| --- | --- |
| Primary message store | `MessagesStorage.openDatabase` opens per-slot `cache4.db` and its WAL/SHM. Java messages, send state, random IDs and `pending_tasks` use `org.telegram.SQLite` through `rustgram-core/src/jni_sqlite.rs`. Local pending work must survive supported restart/recovery paths. |
| Auxiliary Rust cache | `MessagesStorage` calls `RustEventDispatcher` cache wrappers, then `lib.rs`/`jni_storage.rs` and `AccountStorage` in `storage.rs`. Per-slot `rust_cache.db` uses L1 caches, reader connections and an asynchronous writer. Its flush is not a commit acknowledgment for `cache4.db`. |
| Deleted-message/edit vault | `RustEventDispatcher.openStorage` derives `rust_cache_vault.db`; `vault.rs` stores deleted content and edits. `VAULTS`, `DELETED_INDEX` and Kotlin `deletedVaultCache` are keyed by account slot, not authenticated identity. |
| Startup and lifecycle | `ApplicationLoader`, `RustEventDispatcher.ensureInitialized`, `lib.rs`, `runtime.rs` and `cold_start.rs` initialize process resources and per-slot snapshots. `RustLifecyclePowerObserver` handles activity/screen power transitions; it does not supply a database durability acknowledgment. |
| Active Android transfers | `FileLoader`/`FileLoadOperation` and `FileUploadOperation` send requests through `ConnectionsManager` into `tgnet/manager.rs`. The dispatcher supplies download chunk policy. |
| Exported transfer APIs | `ParallelFileLoader`, `startParallelDcDownload` and the separate `MtprotoEngine` are not the traced normal Android download path. No production caller of that start API or separate-engine auth-key setup was found. |

Account 0 stores its files in the application files directory; other slots use
`accountN/`. Reusing a slot therefore reuses its paths unless teardown or identity
namespacing changes them. Server-refetchable history, local-only pending work,
auxiliary cache content and retained vault content have different recovery
requirements.

## Prioritized findings

P1 means persistent local-data loss, an account-privacy boundary failure,
replay of an external action with a changed identity, or a core operation that
can remain stuck on a normal reachable path. P2 means an observable correctness
or recovery contract fails with a narrower, reconstructible-cache impact.
Priorities describe impact and reachability, not measured incident frequency.
No P0 outage was established.

| ID | Priority | Finding | Trigger |
| --- | --- | --- | --- |
| SS-01 | P1 | Recovery omits local ordinary/scheduled messages | Recovery of a readable current-schema database containing non-anchor local sends |
| SS-02 | P1 | Recovery destroys the original before checking replacement | Main replacement copy fails or the process stops during replacement |
| SS-03 | P1 | Reused account slots retain readable prior-identity vault content | Logout followed by another identity using the same slot |
| SS-04 | P1 | SQLite BEGIN/COMMIT failures do not reach Java transaction state | Native transaction failure, such as a busy COMMIT |
| SS-05 | P1 | Ordinary message writes leave failed transactions open | A statement fails after BEGIN in the normal message branch |
| SS-06 | P1 | Game-send replay changes the request random ID | Restart after initial acceptance but before pending-task removal |
| SS-07 | P1 | Native cancellation never clears Java request registrations | Cancel a request whose response does not arrive |
| SS-08 | P2 | Auxiliary cache flush acknowledges discarded write errors | Writer statement/transaction failure followed by flush/reopen |

### SS-01 — Recovery drops local messages outside dialog anchors

**Caller and evidence.** `MessagesStorage.checkSQLException` can enter
[`recoverDatabase`](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java#L448).
[`DatabaseMigrationHelper.recoverDatabase`](../../TMessagesProj/src/main/java/org/telegram/messenger/DatabaseMigrationHelper.java#L1748)
excludes `messages_v2` and `scheduled_messages_v2` from whole-table copying.
Encrypted dialogs receive all ordinary message rows, but an ordinary dialog
receives only the rows matching `last_mid_i`/`last_mid`. There is no independent
selection for local pending/failed sends, pending edits or scheduled local rows.

**Broken invariant and impact.** A recoverable local outbox must not be treated
as disposable server history. A local row that is neither dialog anchor is lost
even when the source table is readable. Copying `randoms_v2` or `pending_tasks`
does not recreate the omitted serialized message. The startup chain
`ApplicationLoader` → `checkUnsentMessages` →
[`MessagesStorage.getUnsentMessages`](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java#L8852)
→ `processUnsentMessages` → `retrySendMessage` cannot retry a missing row.
Its ordinary/scheduled queries select queued negative IDs with `send_state=1`
and positive IDs with `send_state=3`; failed-send retention is a separate local
data requirement, not a claim that all failed rows are automatically retried.

**Proposed reproducer.**

1. Create a disposable database using the production schema and matching
   `LAST_DB_VERSION`; a version mismatch exits before the relevant selection.
2. Seed an ordinary dialog with distinct positive anchors, a non-anchor negative
   queued send, a failed local send, a positive pending-edit row and local
   scheduled work. Use valid serialized TL payloads and distinct random IDs;
   include a pending-media attachment path. Add an encrypted-dialog control.
3. Run the production recovery helper against this fixture. Compare primary
   keys, payloads, send state, random-ID joins and attachment paths before and
   after, then run the actual startup unsent-message selection.
4. Expected failure from source: ordinary non-anchor local rows and scheduled
   rows are absent; ordinary anchors and encrypted ordinary rows take different
   copy paths. This failure needs no corruption of those source rows.

**Repair gate.** Preserve recoverable local work independently of history
anchors, including scheduled work and required joins. Exercise the production
recovery selection, not just the existing reset harness. Verify stable IDs,
payloads, edit/media metadata and retry visibility after reopening. Include
duplicate IDs across dialogs, encrypted controls and individually unreadable
source data; report unrecoverable rows instead of declaring all history intact.

### SS-02 — Recovery replacement can delete both usable generations

**Caller and evidence.** After constructing the replacement,
[`DatabaseMigrationHelper`](../../TMessagesProj/src/main/java/org/telegram/messenger/DatabaseMigrationHelper.java#L1868)
deletes the original DB/WAL/SHM, calls `AndroidUtilities.copyFile` three times
without checking the booleans, deletes the staged files and returns `true`.
[`AndroidUtilities.copyFile(File, File)`](../../TMessagesProj/src/main/java/org/telegram/messenger/AndroidUtilities.java#L4376)
catches copy errors and returns `false`. If recovery or reopening fails,
`MessagesStorage.recoverDatabase` additionally calls `cleanupInternal(true)`
and `openDatabase(1)`, which can replace the failure with a new empty database.

**Broken invariant and impact.** Recovery must keep a recoverable generation
until a coherent replacement has been installed and validated. A main-file copy
failure or interruption after deletion can lose the remaining source and the
staged result. A `true` return or successful empty database creation is not proof
that user data survived. This is independent of SS-01's row-selection defect.

**Proposed reproducer.**

1. Use only disposable directories with a valid source DB, a marker row and
   recorded source/staged hashes. First demonstrate staging succeeds.
2. Inject a short write/I/O failure specifically during the staged **main DB**
   copy after original deletion, causing the copy helper to return `false`.
   Assert the recovery return value, retained files and marker visibility.
3. Repeat with process interruption immediately after original deletion and
   during the main copy; restart against the fixture. Separately fail reopening
   to observe the outer delete/recreate fallback.
4. Expected failure from source: unchecked `false` can still be reported as
   recovered and the stage is removed; the outer path can produce an empty DB.
   Missing WAL/SHM after a clean checkpoint is not, by itself, the failing case.

**Repair gate.** Quiesce users of the primary DB, produce and validate a coherent
staged generation, check every required filesystem result, and retain a
recoverable original/backup until installation and reopening succeed. Test the
actual replacement protocol at each interruption point. Independently copying
three SQLite files is not an atomic database replacement. A checkpointed staged
DB, an atomic same-filesystem install and explicit backup recovery need a clear
ordering and, where power-loss durability is promised, file/directory syncs.
Preserve a failed fixture for diagnosis; never exercise this against live data.

### SS-03 — Logout does not isolate vault data from the next account identity

**Caller and evidence.**
[`MessagesController.performLogout`](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java#L16379)
calls storage cleanup. `MessagesStorage.cleanup(false)` posts
`cleanupInternal(true)` followed by `openDatabase(1)`. Cleanup deletes only
`cache4.db` and its sidecars, while reopening calls
[`RustEventDispatcher.openStorage`](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt#L129)
with the same `rust_cache.db` path and derived vault path.
[`vault.rs::open_vault`](../../rustgram-core/src/vault.rs#L57) opens the existing
file and adds its deleted IDs to the process index. Vault rows and in-memory
keys lack an authenticated-identity discriminator or logout cleanup.

This has a reachable content reader:
[`RustEnginePreferencesEntry.showVaultViewer`](../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/RustEnginePreferencesEntry.kt#L253)
requests `getDeletedMessages(UserConfig.selectedAccount, 0L, 40)`.
`vault.rs::get_deleted_messages` treats dialog 0 as a request for all dialogs and
returns text. The deletion-recording path is
`MessagesStorage.markMessagesAsDeletedInternal` →
`RustEventDispatcher.recordDeletedMessage` → `vault_record_deleted`.

**Broken invariant and impact.** An authenticated identity taking over an
account slot must not see the previous identity's deleted-message content or
edit/deletion state. Disk retention, `VAULTS`, `DELETED_INDEX` and Kotlin
`deletedVaultCache` require identity-aware ownership. This is a local privacy
boundary failure, not merely a stale count.

**Proposed reproducer.** Seed a synthetic deleted-message marker and edit for
identity A in a disposable slot. Exercise the production logout/reopen sequence,
assign synthetic identity B to that slot and invoke the viewer's exact list
query. Repeat after a process restart to separate persistent retention from
in-memory index/cache retention. Expected failure from source: A's marker remains
readable through the same vault file. No real account logout was performed.

**Repair gate.** Bind retained content to authenticated identity and implement
consistent teardown/namespacing across disk, Rust maps/indexes and Kotlin caches.
Specify the vault retention policy explicitly. Test two identities reusing one
slot, two simultaneous slots, logout/relogin to the same identity, process
restart and late old-generation callbacks. An old `Arc` or queued write must not
repopulate B's storage. Do not implement the test by wiping user data.

`rust_cache.db` also survives this cleanup, but disk retention alone does not
prove arbitrary cross-account entity reads: the traced production JNI user/chat
reads use `get_user_with_status`/`get_chat_l1`, and opening storage replaces L1.
Cold-start snapshots and other cache readers still need the lifecycle gates
below. Their broader privacy impact is not asserted as a separate finding.

### SS-04 — Native transaction errors and Java transaction state disagree

**Caller and evidence.** Primary message operations call
[`SQLiteDatabase.beginTransaction/commitTransaction`](../../TMessagesProj/src/main/java/org/telegram/SQLite/SQLiteDatabase.java#L98).
Java sets `inTransaction=true` before native BEGIN and clears it before native
COMMIT. Both exports in
[`jni_sqlite.rs`](../../rustgram-core/src/jni_sqlite.rs#L315) ignore the result of
`sqlite3_exec`; neither translates a transaction failure into `SQLiteException`.
The wrapper has no rollback API.

**Broken invariant and impact.** A caller must distinguish an applied commit
from a failed commit and must know whether SQLite still holds a transaction.
For example, a busy COMMIT can leave SQLite in a transaction while Java reports
none; a subsequent Java `commitTransaction()` then returns without retrying it.
An accepted server send is a separate fact from its durable local state.
`SendMessagesHelper`'s send-success path calls `updateMessageStateAndId` and void
`putMessages`, then posts `messageReceivedByServer` notifications without a
persistence result. The quick-ack path is also not a durable commit signal.

**Proposed reproducer.** Extend the actual host SQLite JNI harness with the
production Java transaction wrapper and file-backed fixtures. Use rollback-journal
mode and zero busy timeout. Hold a read transaction/cursor on connection B;
BEGIN and insert on A, then COMMIT A while B retains its shared lock. Observe
the native busy result using a test-only diagnostic seam. Compare Java's flag,
`sqlite3_get_autocommit(A)` and visibility from another connection. Expected
failure: Java returns normally and clears its flag although A has not committed.
Release B and show that the Java commit method cannot retry the hidden open
transaction. Add independently injected BEGIN and COMMIT I/O/authorization
failures; do not use invalid native pointers as failure injection.

**Repair gate.** Propagate native errors, update wrapper state only after the
corresponding native transition, and define rollback/failed-commit recovery.
Assert actual SQLite state and reopened row visibility, rather than checking
only a Java boolean. Include failure followed by retry, close/reopen and a
send-success handoff with failed local persistence. Preserve the server result
while exposing/reconciling local persistence failure.

### SS-05 — The normal message branch loses transaction cleanup ownership

**Caller and evidence.** Ordinary incoming messages and send-success persistence
reach
[`MessagesStorage.putMessagesInternal`](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java#L12233).
In its normal-message branch, `withTransaction` executes BEGIN and immediately
sets `databaseInTransaction=false` at lines 12511–12513. The catch logs/checks the
exception; the finally block at line 13619 only closes the transaction when that
flag is true. Java's later non-private-build BEGIN commits an already-open
transaction, while private debug builds throw for that state.

**Broken invariant and impact.** A batch must either complete its intended
transaction or abort it, and its owner must retain cleanup responsibility until
then. An exception after a successful write can leave the transaction and partial
batch live. A later unrelated write can commit that partial batch. Merely changing
the flag to true would still run the existing commit-on-error cleanup; it would
not provide atomic failure semantics.

**Proposed reproducer.** Use valid ordinary TL messages, mode 0 and
`withTransaction=true` in a disposable production-schema DB. Arrange a two-message
batch so one insertion succeeds, then a fixture trigger on the next
`messages_v2` insertion raises SQLite `ABORT`. Observe state after the catch and
before another task runs: transaction still open, first write visible only on
the writer connection, and no failure delivered to a void caller. Start a later
normal transaction using the non-private wrapper and check whether the partial
first batch becomes durable. Repeat with the debug-private wrapper to catch the
different failure. Use deterministic queue barriers instead of timing sleeps.

**Repair gate.** Model transaction ownership and success explicitly, roll back
the failed batch and release resources on every exit. Verify no partial messages,
random-ID joins, media or dialog counters survive the failed batch; the next
independent batch must succeed without committing earlier partial work. Cover
statement preparation, bind, step and commit failures separately. Test SS-04
independently so a wrapper fix cannot hide the branch-ownership bug.

### SS-06 — Game-send replay persists zero instead of the transmitted random ID

**Caller and evidence.** The game-share delegate in
[`LaunchActivity`](../../TMessagesProj/src/main/java/org/telegram/ui/LaunchActivity.java#L4850)
calls `sendGame(peer, game, 0, 0)`.
[`SendMessagesHelper.sendGame`](../../TMessagesProj/src/main/java/org/telegram/messenger/SendMessagesHelper.java#L4414)
sets `request.random_id` to a newly generated ID for input zero, but serializes
the original `random_id` argument into the type-3 pending task.
[`MessagesStorage.loadPendingTasks`](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java#L1065)
reads that zero and calls `sendGame` again, generating another request ID.

**Broken invariant and impact.** The same logical send must retain its nonzero
deduplication identity across retries and process death. If the first send is
accepted and the process stops before its pending task is removed, replay uses a
different ID and can become a second server action. The persisted payload does
not represent the request actually sent.

**Proposed reproducer.** Use production send/task serialization and replay code
with fake storage/transport, deterministic distinct RNG outputs A and B, and no
network. Call the same entry point with `(random_id=0, taskId=0)`, wait for the
pending row to persist, and record the emitted ID A. Have the fake server accept
A while withholding the completion callback, simulate restart, then replay the
stored type-3 task. Expected failure: stored ID is zero and replay emits B. A
fake server deduplicating by random ID records two distinct accepted actions.
This is an unrun idempotence reproducer, not an observation of duplicate live
Telegram messages.

**Repair gate.** Persist the exact nonzero request identity and reuse it after
every interruption. Verify generated-ID and caller-supplied-ID cases, multiple
tasks, repeated restarts, acceptance-before-callback and delayed task removal.
Exercise the production serialization/replay path, not a second implementation
of its format.

There is also a persistence handoff to verify:
[`createPendingTask`](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java#L980)
returns an allocated ID before queued SQL executes. SQL errors have no caller
acknowledgment; `data.reuse()` in `finally` guarantees buffer release, not task
creation. Gate queue/insert failure before transport dispatch separately from
SS-06. The existing ordinary-message/effect harnesses do not establish this
generic task contract.

### SS-07 — Cancellation lacks the terminal Java clear callback

**Caller and evidence.**
[`FileLoadOperation.cancelOnStage/cancelRequests`](../../TMessagesProj/src/main/java/org/telegram/messenger/FileLoadOperation.java#L1414)
registers per-request cancellation continuations and waits before `onFail` closes
resources and informs its delegate. `ConnectionsManager.cancelRequest` installs
`onCancelled`, then invokes native cancellation. Java
[`onRequestClear`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L557)
runs that continuation and removes the registration.

Rust's
[`cancel_request_internal`](../../rustgram-core/src/tgnet/manager.rs#L4988)
removes queued/login-waiting requests or marks/removes running ones without
calling the delegate's `on_request_clear`. Its JNI implementation exists in
`tgnet/jni_bridge.rs`, but no manager invocation was found. `Request::clear`
resets wire fields; it is not the Java terminal callback, and there is no request
drop hook that supplies it.

**Broken invariant and impact.** Request disposal must release its Java callback
registration, and download cancellation must finish even if no response ever
arrives. Otherwise cancelled closures remain retained and a download can remain
in `stateCancelling`, awaiting continuations that Rust never invokes. A later
response can take a completion path, which does not repair the no-response case.

| Cancellation point | Inspected behavior / required distinction |
| --- | --- |
| Queued or waiting for login | Request removed without Java clear; registration and cancel waiter remain. |
| Running, no `LISTEN_AFTER_CANCEL` | Request removed without Java clear. |
| Running with `LISTEN_AFTER_CANCEL` | Request marked cancelled. Conditional drop-answer expiry/removal still lacks Java clear; an absent original response must not leave the waiter dependent on network progress. |
| Cancel before enqueue while waiting for network | Remembered token can cause enqueue to return early without clear. |
| Response already completed | Java `onRequestComplete` removes the registration; later `listenCancel` finds none. Test the actual stage-queue race and the download response continuation before claiming a hang in this case. |
| Cancel by GUID | Uses the same internal cancellation path; removing the GUID mapping does not release Java callbacks. |

**Proposed reproducer.** Register a real Java request callback and cancellation
continuation, place the corresponding request in each native state, cancel and
drain deterministic queues while withholding transport responses. Count Java
registrations, clear/completion events and cancellation continuations. Add an
actual `FileLoadOperation` case with an outstanding chunk, then cancel while
offline. Expected failure: no clear callback and no terminal download delegate
for the no-response case. Race a response before/after cancellation and repeat
cancellation to test ownership rather than only queue length.

**Repair gate.** Define terminal disposal across normal completion, cancellation,
GUID disposal, enqueue suppression and account cleanup. Remove each registration
and discharge each download cancellation waiter exactly once, including late
registration/completion races. Preserve the intentional late-response semantics
of `LISTEN_AFTER_CANCEL`; do not indiscriminately destroy chunk buffers while
Java can still process them. Verify file handles, delayed responses and request
byte/accounting budgets return to their expected state.

### SS-08 — Auxiliary cache flush reports success after write failure

**Caller and evidence.** Production `MessagesStorage` entity/message/dialog cache
writes enter `RustEventDispatcher`, then
[`storage.rs::AccountStorage`](../../rustgram-core/src/storage.rs#L353).
L1 is updated before queueing. `apply_write_op` discards statement errors, skips
failed transaction creation and ignores commit results; `WriteOp::Flush` always
sends `Ok(())`. `lib.rs::close_account_storage` also discards `flush()`'s result.
The settings path calls `RustEventDispatcher.flushStorage`, which closes and
reopens storage, dropping the old L1 view.

**Broken invariant and impact.** A flush acknowledgment cannot certify prior
writes if errors were discarded. A process can read new L1 values, apparently
flush, then reopen to old/missing L2 data. This concerns `rust_cache.db` cache
correctness, warm startup and derived indexes; it is not evidence that the
primary message outbox or an acknowledged Telegram send was lost.

**Proposed reproducer.** Open an `AccountStorage` fixture with an independent
connection and a trigger that aborts a selected `dialogs_cache` write. Queue a
distinguishable dialog update and call `flush()`. Compare L1 with raw persisted
SQL and with a new `AccountStorage` instance. Expected failure: flush returns
success despite the rejected row. Repeat for a batch transaction failure, writer
channel closure and a failure followed by a successful write, to distinguish
processing-order acknowledgment from successful persistence.

**Repair gate.** Carry write/transaction failures to an observable result, define
whether flush is a persistence or queue-drain contract, and make its callers
honor that contract. Reconcile/invalidate L1 after failed persistence. Verify
batch atomicity, error retention/reporting, close/reopen and channel failure.
Do not imply cache flush synchronizes `cache4.db`, the vault or all account tasks.

## Ownership and remaining coverage gaps

### JNI and response-buffer ownership

The normal request-response trace does **not** establish a use-after-free:
`jni_bridge.rs::on_request_complete` lends a pooled response pointer to the
synchronous Java callback, then returns it to `BuffersStorage`. Java
`ConnectionsManager.onRequestComplete` invokes its internal parser synchronously;
`sendRequestInternal` marks the outer `NativeByteBuffer` wrapper reused and
deserializes before posting a parsed `TLObject` to `Utilities.stageQueue`.
`NativeByteBuffer.readByteBuffer` allocates and copies a separate native buffer
for nested bytes. `FileLoadOperation`'s delayed chunk path uses `disableFree` and
later cleanup for those separately owned responses.

Keep separate gates for malformed TL parsing, callback exceptions, missing Java
registrations, stage-queue delay, delayed chunks, cancellation and exactly-once
buffer return. A missing callback must still release the outer native buffer;
a Java parser must not retain that borrowed pointer. No runtime buffer stress
or ART exception-propagation test was executed. Existing direct-buffer/SQLite
blob tests do not prove this asynchronous request lifecycle.

### Lifecycle, pending work and file durability

| Gap | Concrete trace and proposed acceptance |
| --- | --- |
| Initialization/reinitialization | `RustEventDispatcher.ensureInitialized` loads the library, installs callbacks and initializes Rust resources. `runtime.rs` owns process-lifetime Tokio/Rayon state; `lib.rs` owns per-slot registries. Inject partial initialization failures and concurrent calls, then retry. Verify native-loaded/initialized state, callback registration, usable storage and the absence of duplicate account owners. Allocation sites alone do not establish a production panic. |
| Account teardown and prewarm | `cold_start.rs` opens the same auxiliary cache and retains `WARM_DIALOGS` by slot. Test prewarm overlapping logout/reopen and old queued writers/callbacks. Prove a consumer actually displays stale data before classifying another account-content leak. Cover this alongside the proven vault reader in SS-03. |
| Foreground/background | `RustLifecyclePowerObserver` counts started activities and reacts to screen state. Test activity overlap, rotation, screen off/on and process recreation; assert polling/socket/animation ownership and bounded resume work. It is not a substitute for account cleanup or durable shutdown, and Android may kill a process without a final lifecycle callback. |
| Pending-task creation/removal | `createPendingTask`, `loadPendingTasks` and the send-game caller expose allocation, queued persistence, transport acceptance and queued removal as distinct steps. Inject failure/interruption at each step; assert task bytes and stable deduplication IDs. Buffer reuse alone proves neither persistence nor retryability. |
| Send acknowledgment/local commit | `SendMessagesHelper` sends server-success notifications after void storage calls. Inject storage failure independently of server success and quick ack; restart and inspect send state, random-ID mapping, payload and attachment metadata. A network-success notification cannot be used as the persistence assertion. |
| Active download resume | `FileLoadOperation.start`, `processRequestResult`, `clearOperation` and `cleanup` own temporary content, ranges, IV/preload files and late chunks. Parts use `RandomAccessFile(..., "rws")`; absence of a visible `fsync` alone is not proof of unsynced writes. Interrupt a synthetic transfer after content/range/IV writes, truncate sidecars, reopen and compare a full final hash with a known source. Check offsets/ranges, encryption state and bounded redownload. |
| Active download finalization | `FileLoadOperation.onFinishLoadingFile` closes streams, handles rename/retries and can return a temp-file fallback with `cacheFileFinalReady=false`. Inject rename/copy failure and restart between close, rename and path-database update. Assert the delegate's returned path exists and contains all bytes, readiness is accurate and path metadata is restart-consistent. Source review of fallback code alone does not establish a reachable missing-file incident. |
| Network configuration | `tgnet/config.rs::write_config` uses a backup, length prefix, flush and `sync_all`, while `manager.rs::save_config` ignores the returned boolean. Use disposable auth/config fixtures to fail open/write/sync/rename and interrupt backup replacement; assert a valid recoverable generation and observable failure. Do not assert that this explains a live authentication problem without a reproduction. |

Process death and power loss are different experiments. The primary/vault WAL
paths use `synchronous=NORMAL`; a graceful close, a killed process, and a device
losing power do not provide equivalent durability evidence. The audit does not
promise power-loss durability from successful enqueue, UI ack, file close or
configured WAL alone.

### Notification contracts and production reachability

`RustEventDispatcher.onEventBatch` posts on the UI thread, but its argument shape
still has to match each observer. Event 1001 maps to
`chatSearchResultsAvailable` with two integers; the matching `ChatActivity`
search branch expects seven arguments when its GUID matches. The Rust FTS
producer supplies hit count as argument 0, not the chat search GUID. A synthetic
matching-GUID observer dispatch can expose the contract mismatch, but no
production FTS search caller beyond the wrapper was found. Therefore this is a
latent integration/coverage gap, not a demonstrated normal-search app crash.

Events 1005/1006/1007 likewise adapt exported Rust transfer results to legacy
file notifications using numeric IDs converted to strings and reduced payloads.
The active Android transfer pipeline emits its own notifications. Before enabling
the exported pipeline, verify file-location identity, observer argument count,
types and units, account selection and terminal ordering against the actual
`FileLoader` producers and UI consumers. A contract test should dispatch the
production adapter to representative observers, with unrelated GUID/account
negative controls. Do not infer active-download correctness from exported API
unit tests or report an app crash solely from an incompatible dormant adapter.

## Verification gates and evidence ledger

The configured workflow is
[`.github/workflows/build_rustgram.yml`](../../.github/workflows/build_rustgram.yml).
It is concurrently modified; configured steps are requirements, not executed
results. Follow the owner's CI-only test/build preference. These commands and
extensions are listed for future CI integration, not as work executed here.

| Gate | Existing repository entry point | What it establishes / still missing |
| --- | --- | --- |
| Locked Rust | `cargo test --manifest-path rustgram-core/Cargo.toml --locked --lib`; `cargo check --manifest-path rustgram-core/Cargo.toml --locked --all-targets`; configured Clippy | Rust tests/type checks for the run's revision. Add writer-error, cancellation-terminal and lifecycle cases against production code; ordinary success tests do not cover these faults. |
| Real host SQLite JNI | `pwsh -File Tools/tests/sqlite_jni.ps1`, `Tools/tests/RustSqliteDirectTest.java` | Actual JNI/bundled-SQLite blob/string/binding contracts under `-Xcheck:jni`. Its host DB declaration currently has only open/close, so it does not cover the production transaction wrapper, failed COMMIT or recovery. Extend with SS-04/05 file-backed tests. |
| Concurrent lifecycle harness drafts | `python3 Tools/tests/sqlite_lifecycle.py`; `python3 Tools/tests/native_buffer_ownership.py` | New untracked production-wrapper/buffer harnesses seen during final review, including closed/disposed handle, row/blob/text and request-buffer cases. No execution result or workflow gate was established here; recheck their final scope before extending them for fault cases. |
| Reset and pending history | `python3 Tools/tests/dialog_reset.py`; `python3 Tools/tests/pending_messages.py` | Production reset SQL and the visible history merge. Keep these protections, and add separate production recovery fixtures for SS-01/02 and send/task handoff tests for SS-06. |
| Effects/typing | `python3 Tools/tests/chat_effects.py`; `python3 Tools/tests/typing_effect.py` | Existing fake-scheduler/transport effect and lifecycle contracts. They do not certify generic pending-task creation, real reconnects, SQLite commits or device drawing. |
| Upload accounting | `pwsh -File Tools/tests/file_loader_upload.ps1` | Current upload cancellation/failure/replacement harness. Its presence does not establish native cancellation callbacks or `FileLoadOperation` download finalization. |
| Native Android packaging | Workflow Rust builds for `aarch64-linux-android` and `armv7-linux-androideabi`, matching UniFFI bindings, both native ABI artifacts | ABI compilation and generated declarations. Preserve both ABIs and required locked builds; host JNI passing does not establish ART behavior. |
| APK integration | Workflow `:TMessagesProj_App:assembleAfatRelease` and configured APK inspections | Android compilation, packaging and applicable artifact checks for the exact revision. Release compilation does not run device/instrumentation tests. |
| Device acceptance | Existing `Tools/tests/android_smoke.ps1`, extended with controlled synthetic-account scenarios | Deferred/unknown. Read parameters and the device-testing skill before use. Scrolling/memory/crash smoke does not itself prove send/recovery/account-isolation correctness. |

New regression cases need deterministic barriers, disposable fixture databases
and a failing-before/fixed-after assertion against production behavior. Fault
injection must distinguish queue acceptance, actual SQL execution, commit,
callback delivery and restart visibility. Keep primary outbox, auxiliary cache
and vault assertions separate. Do not replace these gates with source-text
assertions or tests of a rewritten recovery algorithm.

For each future result record the exact SHA (and any uncommitted inputs), command,
CI run/job URL, outcome and artifact scope. A planned harness, configured job,
old green run or successful compilation is not an executed reproduction or
device result. This audit's ledger is:

- Source/caller/invariant review: completed for the paths identified above.
- Assigned documentation: written; static reference/diff review recorded by the
  authoring session, without executing application tests or builds.
- All proposed failure reproductions and new regressions: not run.
- Current working-tree CI, Android instrumentation and device behavior: unknown.

Eventual device acceptance should cover cold/warm restart, activity recreation,
screen/background transitions, controlled offline/reconnect sends and downloads,
cancellation, and synthetic identities reusing a slot. Confirm pending IDs,
drafts, attachment paths, file hashes and vault isolation after restart, while
also checking normal navigation and light/dark UI. Destructive recovery belongs
in disposable test app data. Logs and screenshots must stay private; no real
messages, game shares, logout or data deletion are authorized by this audit.
