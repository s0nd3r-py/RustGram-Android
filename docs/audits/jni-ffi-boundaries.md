# JNI and FFI boundary audit

Static review dated 2026-12-13, based on HEAD
`d9a026ef6320fce6bcb1bc9a5a61887e14f5643f` and the working tree present during
review. Line references describe that snapshot. Existing edits, including the
thumbnail-layout comments in `jni_image.rs`, were treated as work under review.
This audit changes no runtime code.

The review covers raw `NativeByteBuffer` ownership, direct-memory borrowing,
SQLite JNI, bitmap exports, and the DSP/image UniFFI entry points traced below.
It does not certify every native export, the transport/authentication stack,
OCR, OpenGL intro rendering, or arbitrary concurrent Java access to native memory.
No tests, builds, benchmarks, device checks, commits, or pushes were performed.
Regression cases below are designs for the integrating session and CI.

## Integration status

The findings describe the audited snapshot; they are not a claim that the
current source still contains each defect. The parent integrated JNI-03/04/05/06
in `f4b09aab` and JNI-01/02/07/08 in `3cf0141f`. Native-buffer ownership and
SQLite lifecycle use the production Java wrappers and native implementations;
the dedicated image and writability harnesses exercise their selected exports.
The transaction follow-up also adds real file-backed busy-COMMIT cases.

The latest run for `f4b09aab` failed in the earlier Rust-core step, so it did not
execute the new image boundary harness. The follow-up harnesses and Android
integration remain **NOT RUN** at this recording point. No source-only repair
is labeled runtime-verified, and coverage is **not measured**. See
[stabilization](../stabilization-2026-12-13.md) for exact revision/run evidence.

The actual ECC `rust-patterns`, `rust-testing`, and `security-review` skills were
read from `../setup-sources/everything-claude-code/skills/<name>/SKILL.md`, relative
to the repository root. Their ownership, input-validation, and testing guidance
informed this review; their example execution commands were not run because the
task explicitly prohibits local execution. Repository requirements remain in
[AGENTS.md](../../AGENTS.md).

## Findings and reachability

“High” denotes a demonstrated ownership violation, undefined-behavior
precondition, or process-aborting input at the described API. “Medium” denotes
data corruption or an observable mutability-contract violation. Severity does
not imply a remotely exploitable chain: unusual or invalid caller sequences are
identified explicitly. All findings are established by source tracing, without
a runtime reproduction in this review.

| ID | Severity | Defect | Reachability established |
| --- | --- | --- | --- |
| JNI-01 | High | Repeated buffer reuse reconstructs duplicate native owners | Public Java API; requires repeated release or use after ownership transfer |
| JNI-02 | High | SQLite methods pass disposed handles back to SQLite | Public wrappers; requires calls after disposal/close |
| JNI-03 | High | `calcCDT` borrows overlapping or misaligned direct memory | Public JNI API; current `FilterShaders` allocations avoid these inputs |
| JNI-04 | High | `calcCDT` dimension multiplication wraps on ARMv7 and reaches a panic | Public JNI API with explicit dimensions; ordinary renderer sizes do not establish this trigger |
| JNI-05 | High | Two bitmap exports borrow the same pixels incompatibly | Public APIs with the same bitmap in both roles; traced production callers use distinct bitmaps |
| JNI-06 | High | Downscale output allocation can panic despite successful size arithmetic | Generated UniFFI API; no production `fxDownscaleRgba` caller found |
| JNI-07 | Medium | SQLite text reads corrupt modified UTF-8 written by the binder | Normal emoji-bearing stored text, including unread push messages |
| JNI-08 | Medium | Crypto and dialog-sort mutators accept read-only direct views | Callable boundary contract; traced production callers supply writable storage |

## Ownership and lifetime ledger

| Boundary | Allocation, borrow, or transfer | End of lifetime / current evidence |
| --- | --- | --- |
| `NativeByteBuffer(size)` / `wrap(address)` | The pool supplies a boxed Rust buffer object owning byte storage. Java's `address` names the object; its direct view borrows the storage. Handles also arrive from cursors, cache getters, and callbacks. | `reuse()` transfers ownership to the pool; Java references do not extend the storage's lifetime. Pool overflow and allocations larger than 160,000 bytes can free it. JNI-01 concerns repeated transfer. |
| `ConnectionsManager.sendRequestInternal` → `cm_send_request` | Java serializes into a native buffer; Rust reconstructs one `PooledBuffer`, copies the payload into an owned `Vec`, and drops the pooled owner before queueing. | The queue owns the `Vec`; the old Java handle/view must no longer be used. The copy has an asynchronous lifetime purpose. |
| Rust request/update/config callbacks → Java | Rust temporarily exposes a pooled raw address and reclaims it after the synchronous Java callback. | `onRequestComplete`, `onUnparsedMessageReceived`, and `onUpdateConfig` deserialize synchronously and mark wrappers `reused = true`. Nested Java `readByteBuffer` allocates and copies its own buffer. No blanket callback use-after-free is established by these callers. |
| SQLite blob bind | Native code reads a direct-buffer prefix and binds it with `SQLITE_TRANSIENT`. | SQLite copies before return. Java `bindTlObject` releases its serialization buffer in `finally`, making the copy necessary under the current contract. |
| SQLite blob column → Java | `columnByteBufferValue` copies SQLite-owned column bytes into a pooled native buffer and transfers the raw owner to Java. | Cursor reset/finalize invalidates SQLite's source, but the returned copy survives until its own `reuse()`. Cache getters likewise return owned pooled copies. |
| Cache setters | `nativeCacheUserBuffer` / `nativeCacheChatBuffer` synchronously copy a live native buffer into storage-owned bytes. | `MessagesStorage` calls these before `data.reuse()`. Removing the copy would require an ownership change. |
| Direct PCM / rendering JNI | Java owns memory during the synchronous call. PCM uses byte slices; spoiler/pet outputs use aligned typed slices. | PCM rejects overlapping used regions. Spoiler/pet outputs use `writable_direct_buffer` and address-range disjointness; pet inputs are copied onto the stack before output borrows. These protections do not automatically apply to other exports. |
| Bitmap JNI | Android pixel locks pin storage for a call; `LockedBitmap::drop` unlocks. | Pinning does not establish exclusive Rust access. Same-object and concurrent access require separate reasoning; JNI-05 gives concrete same-object cases. |

Sources: [buffer storage](../../rustgram-core/src/tgnet/buffers.rs#L481),
[buffer/request JNI](../../rustgram-core/src/tgnet/jni_bridge.rs#L153),
[Java buffer wrapper](../../TMessagesProj/src/main/java/org/telegram/tgnet/NativeByteBuffer.java#L30),
[request callers and callbacks](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L427),
[storage JNI](../../rustgram-core/src/jni_storage.rs#L17), and
[Java cache caller](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java#L11063).

## JNI-01 — repeated reuse duplicates ownership of a native allocation

**Evidence.** `NativeByteBuffer.reuse()` checks only `address != 0`, adds `this`
to `addressWrappers`, and calls `native_reuse(address)` every time. It leaves the
address and public `buffer` intact. Registered native `nb_reuse` forwards the
pointer to `BuffersStorage::reuse_free_buffer_raw`, which calls `Box::from_raw`.
The documented precondition there is that the pointer is uniquely owned and has
not already been reused.

**Caller and trigger.** Releasing the same allocated `NativeByteBuffer` twice
uses only the public Java wrapper. After the first release, the pool owns the box;
the second release creates another owner of the same allocation. If retained,
two future borrowers can receive the same address. If the first release frees
the allocation, the second release accesses freed memory. The Java wrapper can
also enter its queue twice, letting two later `wrap` operations return the same
wrapper object. The consuming `native_sendRequest` path is another ownership
transition after which the original handle cannot be released again. A normal
production double-release sequence was not established.

**Minimal correction direction.** Make Java ownership transfer occur once,
detach the handle/view before release, and enqueue the wrapper once. Define the
consuming request transition explicitly. Do not merely add `if (reused) return`:
the allocating constructor currently leaves that field at its default `true`,
while callback wrappers use it to suppress finalizer release. Decide separately
how raw native entry points reject stale ownership if they remain directly
callable. Clearing wrapper fields cannot revoke a previously retained direct
`ByteBuffer`; document that view's lifetime and remove escaping uses where found.

**Regression design.** In an isolated JVM/ART process, exercise repeated reuse
for an 8-byte pooled allocation and a 160,001-byte unpooled allocation. Require
one release, a normal process exit, distinct addresses for two subsequent live
allocations, independent sentinel writes, and distinct wrappers when wrapping
two live addresses. Add a consume-on-send test with a fake request sink, requiring
exactly one reclamation. Do not execute stale-pointer cases in the shared test
runner before the fix; an abort is a failing result, not the post-fix oracle.

Sources: [Java reuse/finalizer](../../TMessagesProj/src/main/java/org/telegram/tgnet/NativeByteBuffer.java#L654),
[native reuse](../../rustgram-core/src/tgnet/jni_bridge.rs#L176),
[pool reclamation](../../rustgram-core/src/tgnet/buffers.rs#L593), and
[consuming send](../../rustgram-core/src/tgnet/jni_bridge.rs#L262).

## JNI-02 — disposed SQLite wrappers retain callable native pointers

**Evidence.** `SQLitePreparedStatement.finalizeQuery()` sets `isFinalized` and
finalizes the statement but leaves `sqliteStatementHandle` nonzero. `step()`,
`stepThis()`, and the public bind methods omit `checkFinalized()`.
`SQLiteCursor.dispose()` does not clear `inRow`; `checkRow()` only checks that
flag, and `next()` directly invokes the native statement step. Rust `step`,
binders, and column accessors cast a nonzero `jlong` into a SQLite pointer;
non-nullness does not prove that SQLite still owns a live object.

**Caller and trigger.** `stmt = db.executeFast("SELECT ?1"); stmt.dispose();
stmt.bindInteger(1, 1);` reaches `sqlite3_bind_int` with a finalized statement.
Likewise `cursor.next(); cursor.dispose(); cursor.intValue(0);` retains the row
flag and calls `sqlite3_column_type`/`sqlite3_column_int` on freed storage.
There is a related database path: after successful `db.close()`,
`db.executeFast("SELECT 1")` omits `checkOpened()` and `prepare` passes the stale
database pointer to `sqlite3_prepare_v2`. These are lifecycle misuse sequences
through real public wrappers, not demonstrated normal storage-queue behavior.
The old C++ bridge has similar missing native lifetime validation; this is not
presented as a newly introduced Rust-only regression.

**Minimal correction direction.** Guard every wrapper operation that can use a
disposed statement/database, invalidate handles on successful disposal, and
invalidate cursor row state. Account for database close failure (`SQLITE_BUSY`)
without losing the still-live handle. If package/native callers may hold raw
handles independently, define their validation and synchronization contract too;
Java guards alone cannot validate arbitrary incoming integers.

**Regression design.** Use the production Java wrappers, with Android services
stubbed only as needed or in instrumentation. After disposal, test every step,
bind, cursor column/count/type, `next`, and database prepare/transaction method;
require a documented Java failure before native access. Repeated disposal must
remain harmless. Run each pre-fix stale-handle case in a child process; verify
post-fix normal exit and exception semantics. Include closing a database with an
outstanding statement and then recovering/retrying. Current SQLite host stubs
only declare JNI methods and cannot cover these wrapper guards.

Sources: [statement wrapper](../../TMessagesProj/src/main/java/org/telegram/SQLite/SQLitePreparedStatement.java#L78),
[cursor disposal/row check](../../TMessagesProj/src/main/java/org/telegram/SQLite/SQLiteCursor.java#L94),
[database wrapper](../../TMessagesProj/src/main/java/org/telegram/SQLite/SQLiteDatabase.java#L37), and
[SQLite JNI pointers](../../rustgram-core/src/jni_sqlite.rs#L49).

## JNI-03 — `calcCDT` creates invalid overlapping or misaligned borrows

**Evidence.** `Java_org_telegram_messenger_Utilities_calcCDT` obtains three
addresses/capacities, then constructs `&[u8]`, `&mut [u8]`, and `&mut [u32]`
over their full capacities. It checks neither address-range overlap nor
`align_of::<u32>()` for `calc_ptr`. It also accepts read-only output/scratch
views. `calc_cdt_buffers` checks lengths after those slices already exist.

**Caller and trigger.** The public declaration is `Utilities.calcCDT`.
`FilterShaders` currently allocates three separate writable direct buffers,
which avoids these bad inputs. Independently valid Java views can violate the
boundary: use overlapping slices of one direct allocation for HSV/output or
output/scratch, or a scratch slice starting at byte offset 1. For a 4×4 image,
the used regions are 64 HSV bytes, 16,384 output bytes, and 8,224 `u32` scratch
values (32,896 bytes). Overlapping Java views create incompatible Rust borrows; a
one-byte-offset scratch view violates typed-slice alignment even with sufficient
capacity. This is a synchronous borrowing defect, not an asynchronous lifetime
claim.

**Minimal correction direction.** Validate required byte sizes, output
writability, typed alignment, representable slice lengths/address ends, and
pairwise disjoint borrowed regions before constructing any slice. Narrow slices
to required spans if allowing disjoint portions of one allocation. Java object
identity does not detect overlapping `slice()`/`duplicate()` views. The existing
`jni_buffers` helpers demonstrate part of the required validation.

**Regression design.** Call the actual export with each overlapping pair,
identical views, aligned disjoint slices of one owner, and scratch offsets
1/2/3. Include read-only output and scratch, heap buffers, nulls, and capacities
one byte short. Invalid input must leave owner bytes unchanged and exit normally;
valid disjoint views must match an independent CDT fixture. Keep byte sentinels
outside used regions. Rust-only slice tests cannot establish JNI rejection;
exercise a host harness containing the real export and ART on both release ABIs.

Sources: [export](../../rustgram-core/src/jni_image.rs#L1590),
[compute routine](../../rustgram-core/src/jni_image.rs#L486),
[actual renderer allocations](../../TMessagesProj/src/main/java/org/telegram/ui/Components/FilterShaders.java#L1590), and
[direct-memory helpers](../../rustgram-core/src/jni_buffers.rs#L6).

## JNI-04 — unchecked CDT dimensions can abort the ARMv7 process

**Evidence and trigger.** `calc_cdt_buffers` computes
`required_hsv = width * height * 4` with unchecked `usize` arithmetic.
`Utilities.calcCDT` accepts positive `jint` dimensions without proving the
product. On 32-bit ARMv7, `width = 65_536`, `height = 16_384` produces
`required_hsv == 0` in a release build. With a one-byte HSV direct buffer and
sufficient output/scratch buffers, the length gate passes; `tile_area` is
nonzero, and the first `hsv_bytes[2]` access panics. An overflow-checking build
instead panics at the multiplication. The release profile has `panic = "abort"`.
No huge source allocation is needed to reach this case.

**Caller and reachability.** This is the same public JNI entry and
`FilterShaders` call chain as JNI-03. The production renderer obtains its
dimensions from rendering state; no supported GL-size path producing these
values was established. The directly callable boundary still accepts them.
On a 64-bit host the product is 4 GiB and the short-buffer gate returns, so a
passing x86_64 test would miss the ARMv7 defect.

**Minimal correction direction and regression.** Check both multiplications
and the slice-size bound before borrowing or indexing. Add a target-width-aware
pure layout-validation case and an ARMv7 JNI child-process case with the exact
dimensions above. Require rejection, unchanged output/scratch sentinels, and
normal exit; include 4×4 valid and zero/negative/short-buffer controls. Prevent
panics at the source: `catch_unwind` cannot recover a release abort.

Sources: [unchecked product/index](../../rustgram-core/src/jni_image.rs#L497),
[positive-only JNI dimensions](../../rustgram-core/src/jni_image.rs#L1599), and
[release panic profile](../../rustgram-core/Cargo.toml#L35).

## JNI-05 — same bitmap can be borrowed as two incompatible slices

**Evidence and trigger.**
`Java_org_telegram_messenger_Utilities_nLibyuvARGBSaleBitmap` locks both supplied
bitmaps, then passes an immutable input slice and mutable output slice to
`scale_rgba_bitmap_impl` without rejecting the same object. Passing a software
ARGB bitmap as both source and destination to `Utilities.libyuvARGBSaleBitmap`,
with `Utilities.libyuv_ScaleFilter.None`, therefore aliases those borrows when
both locks succeed. In
`Java_org_telegram_messenger_Utilities_generateQrBackdrop`, passing the same
bitmap as main and ring with `count = 2`, 14 geometry floats, 7 colors, and
15 wave floats similarly creates two mutable slices of the same pixels.

Android pixel locking keeps pixels resident; it does not grant two independent
exclusive allocations. The [AOSP implementation](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/native/graphics/jni/bitmap.cpp)
obtains the pixel pointer and acquires a bitmap reference. Its lock operation
does not establish Rust aliasing guarantees. These paths need an explicit
alias policy even if a platform/version happens to reject a second lock.

**Actual callers and lifetime.** `StoryEntry` creates a separate `scaledBitmap`
before calling the scaler. `QrShareView.drawBackdrop` creates separate backdrop
and ring bitmaps. Neither normal caller establishes the alias trigger. Both
exports remain callable with identical objects, and both borrows live through
the compute call. Other image exports already make explicit same-object choices:
`copyBitmaps` returns success and `applySoftLight` rejects it.

**Minimal correction direction and regression.** Check identity before acquiring
both locks; define scaler same-object no-op/rejection and QR same-object
rejection before mutation. If shared native pixel storage can enter via distinct
objects, also prove address-region disjointness. Add ART tests for the identical
object and independent-reference-to-identical-object cases, plus distinct valid
bitmaps. Verify the documented return/void behavior, untouched rejected pixels,
balanced locks, and unchanged valid scaling/QR output. A mock that refuses the
second lock cannot prove the production alias check.

Sources: [scaler JNI](../../rustgram-core/src/jni_image.rs#L2024),
[QR JNI](../../rustgram-core/src/jni_image.rs#L1738),
[StoryEntry caller](../../TMessagesProj/src/main/java/org/telegram/ui/Stories/recorder/StoryEntry.java#L514), and
[QR caller](../../TMessagesProj/src/main/java/org/telegram/ui/QrShare/QrShareView.java#L2307).

## JNI-06 — downscale checks `usize` overflow but can still panic allocating

**Evidence, input, and owner.** `image_fx::downscale_rgba_bilinear` validates the
owned input bytes and computes output length using `checked_mul`, but then uses
`vec![0u8; out_len]`. A vector allocation must fit `isize::MAX`, which is smaller
than `usize::MAX`. From a valid 1×1 four-byte source, use target dimensions
`(1 << 31, 1 << 30)` on a 64-bit target: output length is `1 << 63`, the
arithmetic checks succeed, and allocation reports capacity overflow. On a
32-bit target, `(1 << 29, 1)` similarly requests `1 << 31` bytes. These cases
fail the allocation layout before reserving the enormous buffer. They are
deterministic capacity panics, independent of ordinary memory exhaustion.

**Caller and effect.** `lib::fx_downscale_rgba` exposes this routine through
UniFFI, and generated Kotlin `fxDownscaleRgba` accepts unsigned dimensions and
a tiny `ByteArray`. No app caller beyond that generated export was found.
The input is owned for the call; this is an allocation/panic failure, not a
borrowed-buffer lifetime problem. A Kotlin `try/catch` or UniFFI unwind handling
cannot recover the configured release `panic = "abort"` process.

**Minimal correction direction and regression.** Validate a representable
allocation layout and an appropriate image/work budget, then reserve fallibly
and return `RustGramError::InvalidArgument` or the project's agreed allocation
error. Test the exact architecture-specific capacity-overflow case through a
release-mode child process and the generated binding, expecting a typed error
and normal exit after the fix. Add zero, multiplication overflow, short-source,
and small valid bilinear-reference cases. Do not test arbitrary multi-gigabyte
allocations to simulate this defect.

Sources: [allocation](../../rustgram-core/src/image_fx.rs#L167),
[UniFFI export](../../rustgram-core/src/lib.rs#L561), and
[generated Kotlin entry](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/rustgram_core.kt#L4426).

## JNI-07 — SQLite text encoding differs between writes and reads

**Evidence.** `jstring_to_cstring` takes `env.get_string(...).to_bytes()`, which
in `jni` 0.21 preserves `GetStringUTFChars` modified UTF-8/CESU-8 bytes.
`bindString` gives those bytes to `sqlite3_bind_text` with `SQLITE_TRANSIENT`.
`columnStringValue` later decodes the SQLite pointer as ordinary UTF-8 using
`CStr::to_string_lossy()` and calls `env.new_string`. Encoded NUL (`C0 80`) and
surrogate-pair encodings are invalid ordinary UTF-8 and become replacement
characters. Standard SQLite text containing a literal zero byte is also
truncated by the `CStr` conversion.

**Normal caller and input.** `MessagesStorage.putPushMessage` binds message text
and local names; its unread-push reload reads those columns with
`cursor.stringValue` and uses them to construct `MessageObject`. A name or
message containing `\uD83D\uDE00` therefore loses its emoji on that path.
`SELECT ?1` with `"A\u0000B\uD83D\uDE00"` is a minimal boundary round trip.
The temporary `CString` lifetime is sufficient because SQLite copies it;
the defect is the encoding mismatch, not a dangling string pointer.

The old C++ reader used `NewStringUTF`, consistent with the old writer's
modified UTF-8. The current host regression intentionally checks stored bytes
`41C08042EDA0BDEDB880`, then only checks a separate BMP text round trip. It
does not assert retrieval of the NUL/emoji value. Preserving those bytes in a
test does not establish that user-visible text survives the Rust replacement.

**Minimal correction direction.** Choose a documented round-trip encoding
contract and handle pre-existing rows. A switch to standard UTF-8 must explicitly
decode/migrate legacy modified UTF-8 and use SQLite lengths for embedded NUL;
do not silently rewrite stored bytes or account databases as part of a small
bounds fix. Keep SQL NULL distinct from an empty string and preserve statements'
parameter binding behavior.

**Regression design.** Extend the real SQLite JNI harness to assert exact Java
UTF-16 values for BMP, emoji, mixed text, encoded NUL, and empty/NULL values.
Read a frozen legacy modified-UTF-8 fixture and a standard UTF-8 emoji fixture
(`CAST(X'F09F9880' AS TEXT)`). Test literal-NUL SQLite text
(`CAST(X'410042' AS TEXT)`) against the agreed contract. Reopen a synthetic
file database to verify persisted compatibility. Retain byte-level assertions
only where the chosen compatibility contract actually requires those bytes.

Sources: [string conversion](../../rustgram-core/src/jni_sqlite.rs#L39),
[binder](../../rustgram-core/src/jni_sqlite.rs#L192),
[reader](../../rustgram-core/src/jni_sqlite.rs#L493),
[push write](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java#L1404),
[push read](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java#L4091),
[current encoding test](../../Tools/tests/RustSqliteDirectTest.java#L124), and
[legacy C++ reader](../../TMessagesProj/jni/SqliteWrapper.cpp#L210).

## JNI-08 — read-only direct views are accepted by mutating exports

**Evidence and trigger.** Direct address/capacity queries do not imply that a
Java buffer permits writes. `jni_utilities` exports
`Java_org_telegram_messenger_Utilities_aesIgeEncryption`,
`..._aesCtrDecryption`, and `..._aesCbcEncryption` construct mutable byte slices
and modify them without testing `isReadOnly`. The three
`RustNativeBridge_nativeAes{Ige,Cbc,Ctr}Direct` exports do likewise.
`RustEventDispatcher_nativeSortDialogsBuffer` constructs a full-capacity mutable
slice and overwrites its prefix without a writability check.

For crypto, pass a 32-byte direct read-only view, a 32-byte synthetic key, the
appropriate 16/32-byte IV, offset 0, and length 32. For sorting, pass a read-only
view containing two valid 24-byte records whose dates require reordering. Native
writes bypass Java's read-only contract. An actually read-only mapped region
can additionally fault; no such production mapping was established, so this
finding's severity rests on demonstrated contract bypass, not a claimed crash.

**Callers and lifetime.** `Utilities.aesIgeEncryption` forwards a direct view
after null/key/IV checks; it does not reject read-only views. Upload/download
callers use writable `NativeByteBuffer` storage. `MessagesController` obtains
a writable thread-local sort buffer and calls `RustEventDispatcher`.
The bridge declarations remain callable with read-only views. All these borrows
are synchronous; no retained pointer or normal-caller race is alleged.

**Minimal correction direction and regression.** Validate writability and used
byte ranges before constructing mutable slices or changing an IV. Preserve
existing success, failure, offset, and IV-update semantics for valid callers.
Call each actual JNI mutator with a read-only direct view and require the agreed
false/no-op/exception result, unchanged backing bytes, and unchanged IV/state.
Add writable, sliced, heap, null, and short-capacity controls. Verify a disjoint
read-only input remains accepted where a different API only reads memory, such
as PCM input or SQLite blob binding; mutability policy must follow access mode.

Sources: [Utilities crypto JNI](../../rustgram-core/src/jni_utilities.rs#L450),
[bridge crypto JNI](../../rustgram-core/src/ndk_media.rs#L130),
[sort JNI](../../rustgram-core/src/jni_storage.rs#L131),
[Java crypto forwarding](../../TMessagesProj/src/main/java/org/telegram/messenger/Utilities.java#L150), and
[actual sort caller](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java#L1461).

## Existing protections and verification limits

- SQLite `bindByteBuffer` already rejects negative/oversized lengths, validates
  direct capacity before SQLite copies, and uses `SQLITE_TRANSIENT`. Input
  position/limit intentionally do not redefine the JNI base/capacity contract.
  Read-only blob inputs are valid because binding only reads. No new bounds
  defect is claimed in this path.
- `jni_buffers::writable_direct_buffer` checks read-only status, typed alignment,
  `isize::MAX`, and address-end overflow. `disjoint_regions` compares native
  ranges. Spoiler/pet use these protections; identical Java-object checks alone
  would have been weaker for sliced direct buffers.
- Direct PCM validates frame/output lengths, output writability, state length,
  and address overlap before borrowing. Its bytewise PCM decoding permits
  unaligned views. `dsp::recording_tests` contains quantization equivalence,
  chunk/state progression, trailing-byte, and failure-without-mutation cases.
  The `i64` difference accumulators are bounded for Java byte/frame counts;
  finding a `+` or a float parameter alone did not establish an overflow panic.
- `image_fx::validate_rgba` uses checked dimension products. Shared bitmap blur
  validates row/stride arithmetic, reserves scratch fallibly, caps retained
  scratch, and has independent convolution/padding tests. These protections do
  not cover the separate CDT product or downscale output allocation.
- Cached TL bytes and queued request bytes have lifetimes beyond the source
  borrow. Their copies are justified under the current ownership model.
  In-place pixel mutation is also intentional when a caller supplies an
  exclusive writable image; generic immutability guidance is not a reason to
  clone a bitmap or allocate an extra full frame.

The inspected [CI workflow](../../.github/workflows/build_rustgram.yml#L43)
declares locked Rust unit tests/all-target checks, direct PCM/rendering/SQLite
host JNI harnesses, ARM64/ARMv7 Rust builds and generated bindings, and release
APK assembly. This audit inspected declarations and test sources, not run
results. In particular:

| Layer | Existing evidence in source | Remaining verification for integration |
| --- | --- | --- |
| Rust compute | `bitmap_blur`, `jni_image`, DSP and core unit cases | Add the pure layout/allocation regressions above; report actual CI outcomes |
| Host JNI | `pcm_direct_jni.ps1`, `buffer_jni.ps1`, `sqlite_jni.ps1` compile actual source or export sections | Add the missing exports/cases; SQLite's `-Xcheck:jni` does not prove Rust aliasing or wrapper lifetime safety |
| Java lifecycle | SQLite host harness uses JNI declaration stubs | Exercise production wrappers, ownership transitions, and exception behavior |
| Android linkage | Workflow builds release `.so` files and matching Kotlin bindings for both ARM ABIs | Check exact-revision artifacts, JNI registration/symbol resolution, APK contents and ART execution; extracted host exports bypass production `JNI_OnLoad` |
| Device behavior | No device results collected here | Exercise bitmap aliases/locks, ARMv7 dimensions, synthetic storage round trips, recording and rendering without private fixtures |
| Coverage | No coverage collector/report found in the inspected workflow | Measure named files and boundary branches, record denominator/exclusions and Android-only omissions; no percentage, including 80%, is established |

Release builds use `panic = "abort"`; neither Java catches nor a proposed
blanket `catch_unwind` makes the demonstrated panic inputs recoverable.
Input checks must precede reference construction, indexing, and allocation.
Tests that intentionally exercise the pre-fix UB/abort cases need process
isolation and a normal-exit/error oracle for the corrected implementation.

Integration should preserve JNI signatures (including existing public spelling),
the single bundled SQLite arrangement, matching generated bindings/native
libraries, account/auth data, themes, and Telegram rendering behavior. Retain
intentional liquid glass and writable pixel hot paths. Host timing or a green
APK build does not establish device frame latency, power use, or authentication
and media-transfer recovery.
