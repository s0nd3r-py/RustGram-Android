Run these in host CI after the locked core checks populate Cargo's cache, using
Python 3, JDK 17 and the host Rust toolchain:

```sh
python3 Tools/tests/native_buffer_ownership.py
python3 Tools/tests/sqlite_lifecycle.py
```

Both scripts build a temporary cdylib from the complete production
`jni_sqlite.rs` and `tgnet/buffers.rs`, and the actual buffer JNI functions and
registration table extracted from `tgnet/jni_bridge.rs`. All four SQLite Java
classes, `NativeByteBuffer`, and its serialized-data interfaces come from
production. Android service dependencies and unused TL models have host doubles.
The buffer harness additionally extracts the consuming `cm_send_request`
function, uses a queued request sink double, and checks the production
`ConnectionsManager` Java consuming callsite without compiling its Android,
network and UI dependencies. The SQLite harness reuses the shared host helpers
and stubs, and adds `transaction_faults.rs` only to its own temporary cdylib.

Each lifecycle case runs in a separate JVM with `-Xcheck:jni`. An exception with
the documented message and normal process exit is required; a native abort is a
test failure. The buffer cases cover repeated releases in pooled and unpooled
allocations, concurrent releases, distinct subsequent live addresses/wrappers,
independent memory, actual native consumption and its surviving copied payload,
and the existing callback/finalizer and size-calculator policies. SQLite cases
cover all public step/bind/cursor/database lifecycle operations, metadata before
stepping, row invalidation on reset/end/dispose, a busy-close/retry, valid bindings
and transient copies, and an owned blob surviving statement/database disposal.

The transaction cases execute the production Java wrappers and JNI against
disposable file databases with rollback journaling and zero busy timeout. They
run separately with `DEBUG_PRIVATE_VERSION` true and false. The host-only
authorizer can deny BEGIN, COMMIT or ROLLBACK with `SQLITE_AUTH` (23); an
independent diagnostic calls `sqlite3_get_autocommit` on the same bundled SQLite
instance. No fault hook is compiled into the Android library. A second file
connection holds a real reader lock to force `SQLITE_BUSY` (5) on COMMIT.

Assertions cover rejected BEGIN without acquired transaction ownership, failed
COMMIT followed by explicit retry or rollback, rollback failure retaining the
live handle, and close refusing to commit failed partial work even after the
reader lock disappears. Preparation, binding and step failures must remain
remembered across successful later queries. A trigger using `RAISE(ROLLBACK)`
checks reconciliation when SQLite ends the transaction itself. Each case checks
Java ownership against actual SQLite state, reopened row visibility and a later
independent successful transaction. A successful transaction still commits on
close, preserving the wrapper's existing contract.

`commitTransaction()` keeps its existing signature without checked `throws`.
Transaction JNI errors propagate as the existing `SQLiteException(int, String)`
with the native result code. `rollbackTransaction()` follows the same exception
convention; `isInTransaction()` reports wrapper ownership while the database is
open. Failed COMMIT/ROLLBACK retain ownership if SQLite is still active; explicit
commit retries remain available. Statement failures mark an active transaction
as failed and reconcile SQLite-triggered automatic rollback. A later BEGIN
refuses an active failed transaction; close rolls it back instead of retrying
COMMIT. Close retains its existing log-and-retain policy if cleanup fails.

SS-05 integration belongs to the `MessagesStorage` owner. After BEGIN returns,
that owner must keep cleanup responsibility until explicit COMMIT or ROLLBACK
returns normally, or `isInTransaction()` confirms SQLite already ended it.
Exceptions and early returns must select rollback rather than commit; failed
rollback must retain responsibility and preserve the original failure. This
wrapper's deliberate explicit commit retry means it cannot prevent a caller
from explicitly committing failed work in a catch/finally path. Server acceptance
and durable local persistence remain separate results. No `MessagesStorage` or
`DatabaseMigrationHelper` behavior is exercised by these wrapper fixtures.

The text contract preserves existing GetStringUTFChars binding bytes. Read
decoding accepts standard UTF-8 plus modified UTF-8's encoded NUL and surrogate
code units, including within one value. These extra sequences are disjoint from
valid standard UTF-8, so no heuristic chooses one whole-row encoding. Reads use
SQLite byte lengths, keep literal NUL and unpaired UTF-16 surrogates, and replace
each other malformed byte with U+FFFD. A synthetic file database is closed and
reopened; exact Java UTF-16 values and frozen stored bytes are asserted for new
bindings, former C++ modified UTF-8 rows, standard UTF-8, mixed text, empty/NULL,
and malformed/truncated sequences. Reads never migrate stored data.

These are serialized wrapper-lifecycle tests, not a registry validating arbitrary
raw pointers or a concurrency guarantee for SQLite operations. Old retained Java
direct-buffer views cannot be revoked by detaching the wrapper. Full Android JNI
registration, APK compilation and ART checks on both release ABIs remain separate
CI/device work. No local build, test fixture, or benchmark was executed when these
regressions were introduced; only Python AST syntax and static diff checks ran.
Baseline RED and repaired GREEN are unobserved; coverage not measured. The
parent must integrate both scripts into CI and record the exact source revision,
run/job URLs and resulting artifacts. Also retain the locked core checks,
`pwsh -File Tools/tests/sqlite_jni.ps1`, both Android ABI builds and the APK gate.
