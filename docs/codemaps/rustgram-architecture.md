# RustGram architecture codemap

## Scope and evidence

Static source inspection on 2026-12-13, with repository HEAD `d9a026ef6320fce6bcb1bc9a5a61887e14f5643f` and an already modified working tree. This map describes the inspected working files, including owner changes; it does not describe a clean build of that SHA. Recheck affected symbols before an implementation wave because other work can change them.

The inventory covers **all 50 Rust files in `rustgram-core/src`, its `build.rs`, and five other tracked Rust files: 56 files total**. Third-party/submodule implementations, generated output, and build directories are outside that count. Responsibilities below come from implementations and call-site searches, not filenames or port-completeness comments.

- **Application path established** means an application Java/Kotlin call site, its bridge, and Rust implementation were traced statically. Readiness checks, preferences, fallback branches, and actual execution still matter.
- **Internal** identifies a Rust dependency of an established path; it is not an independent Android entry point.
- **Caller not established** means searches found an export, declaration, dispatcher wrapper, or harness without establishing the upstream application consumer. It does not mean the code is dead, unreachable, or safe to delete.
- **Historical verification** belongs to the revision and environment recorded in the linked document. No builds, tests, benchmarks, device actions, or live-service verification were performed to produce this map.

Read [integration and build](#integration-and-build), [transport](#transport-and-file-transfers), [storage](#sqlite-cache-and-update-state), or [media](#media-and-compute) first, then use the [complete inventory](#complete-rust-source-inventory). The reusable [architecture skill](../../.opencode/skills/rustgram-architecture/SKILL.md) describes how to refresh evidence and scope implementation waves.

## Architecture at a glance

RustGram keeps Android lifecycle, Telegram controllers, SQL orchestration, transfer operations, and rendering consumers in Java/Kotlin. Rust owns the registered Android MTProto transport, SQLite JNI implementation, and several compute kernels. A second request engine and additional cache APIs coexist with those paths; an exported API alone does not establish that it handles normal app traffic.

```mermaid
flowchart TD
    App[Java and Kotlin application]
    CM[Java ConnectionsManager and NativeByteBuffer]
    TGJNI[Registered JNI: tgnet/jni_bridge.rs]
    Actor[Per-account ConnectionsManagerActor]
    Socket[Per-socket Tokio task and transport codec]
    SQL[Java SQLite classes and MessagesStorage]
    SQLJNI[jni_sqlite.rs: bundled SQLite FFI]
    Dispatcher[RustEventDispatcher.kt]
    Uni[UniFFI Kotlin and JNA]
    Cache[AccountStorage: rust_cache.db and FTS]
    Extra[MtprotoEngine and ParallelFileLoader exports]
    Direct[Symbol JNI: Utilities and RustNativeBridge]
    Kernels[Pixels, DSP, crypto, pet and presence helpers]
    App --> CM --> TGJNI --> Actor --> Socket
    Socket --> Actor --> TGJNI --> CM
    App --> SQL --> SQLJNI
    SQL --> Dispatcher
    App --> Dispatcher --> Uni
    Uni --> Cache
    Uni --> Extra
    App --> Direct --> Kernels
    Dispatcher --> Direct
```

The diagram shows integration surfaces, not an assertion that every exported function has an application consumer. In particular, the `Extra` branch must not be substituted for the registered `tgnet` branch when reasoning about normal downloads or reconnects.

## Integration and build

### Native surfaces

| Surface | Declaration and entry | Rust implementation and contract |
| --- | --- | --- |
| Registered transport JNI | [ConnectionsManager.java](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java): `native_init`, `native_sendRequest`, cancellation/network methods; [NativeByteBuffer.java](../../TMessagesProj/src/main/java/org/telegram/tgnet/NativeByteBuffer.java) | [lib.rs](../../rustgram-core/src/lib.rs): `JNI_OnLoad` calls [tgnet/jni_bridge.rs](../../rustgram-core/src/tgnet/jni_bridge.rs): `register_tgnet_natives`. Two method tables register those classes; registration failure returns `JNI_ERR`. |
| Symbol-named JNI preserving Telegram APIs | Java native declarations in `org.telegram.SQLite`, [Utilities.java](../../TMessagesProj/src/main/java/org/telegram/messenger/Utilities.java), [Intro.java](../../TMessagesProj/src/main/java/org/telegram/messenger/Intro.java), [MrzRecognizer.java](../../TMessagesProj/src/main/java/org/telegram/messenger/MrzRecognizer.java), and `MediaController.getWaveform2` | `Java_org_telegram_*` exports in `jni_sqlite.rs`, `jni_utilities.rs`, `jni_image.rs`, `jni_intro.rs`, and `jni_ocr.rs`. These do not pass through the UniFFI dispatcher. Android-only exports and bitmap/GL/asset dependencies require Android verification. |
| Project direct JNI | [RustNativeBridge.java](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustNativeBridge.java) and `external` methods on [RustEventDispatcher.kt](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt) | `ndk_media.rs`, `jni_pet.rs`, `jni_storage.rs`; direct buffers, bitmap locks, native handles, and synchronous results. Some declarations lack established upstream callers. |
| UniFFI/JNA | `RustEventDispatcher.kt`, `RustPluginController.kt`, generated `me/s0nd3r/rustgram/core/rustgram_core.kt` | `uniffi::setup_scaffolding!()` and `#[uniffi::export]` functions in `lib.rs`; records/enums/callbacks in modules. Byte sequences can copy across this boundary. Generated declarations are ABI output, not application-usage evidence. |

### Crate, dependencies, and generated material

[Cargo.toml](../../rustgram-core/Cargo.toml) defines `rustgram-core` 0.3.0, Rust edition 2021, a `cdylib` named `rustgram_core`, and a `uniffi-bindgen` binary. There is **no crate-level `[features]` table**. Dependency features below must not be described as switchable project features. Exact resolutions belong to [Cargo.lock](../../rustgram-core/Cargo.lock).

| Dependency group | Architectural role and declared features |
| --- | --- |
| UniFFI 0.28 (`cli`, `tokio`), JNI 0.21 (`default-features = false`) | Generated Kotlin/JNA ABI, callback interface, and direct/registered JNI. [uniffi.toml](../../rustgram-core/uniffi.toml) fixes the Kotlin package and shared-library name. |
| Tokio 1 (`full`), Rayon 1.10 | Async sockets/tasks/timers; CPU pools and selected parallel loops. Synchronous wrappers can still wait for their work. |
| rusqlite 0.44 (`bundled`, `blob`, `backup`) | One bundled SQLite dependency supplies both raw Java JNI calls and the separate Rust cache/vault/plugin stores. Shared dependency does not imply shared database handles or orchestration. |
| DashMap 6, moka 0.12 (`sync`), bytes 1.7 | Account/handle registries, concurrent caches, and TL byte construction. |
| aes 0.8, sha1/sha2 0.10, num-bigint 0.4, rand 0.8 | MTProto/authentication and application crypto helpers. Cryptographic correctness is a separate verification obligation. |
| ureq 2.10 (`tls`, `gzip`), flate2 1 (`zlib-rs`, default features disabled) | Blocking HTTP for presence/download helpers; gzip/TGS/MTProto payloads. Kotlin owns the presence WebSocket. |
| thiserror 2, log 0.4, android_logger 0.15 | Rust errors, logging, and Android logger initialization. |

Release settings are `opt-level = "z"`, thin LTO, four codegen units, and `panic = "abort"`. Performance conclusions must use the actual artifact/profile. A panic across FFI is not a Java exception recovery path.

[build.rs](../../rustgram-core/build.rs): `main`, `parse_tl_file`, `parse_cpp_constructors`, and `parse_layer` generate `OUT_DIR/tl_generated.rs`. Inputs are `TMessagesProj/jni/tgnet/scheme.tl`, optional `jni/td/td/generate/scheme/{mtproto_api,telegram_api}.tl`, `tgnet/{MTProtoScheme,ApiScheme}.h`, and Java `TLRPC.java`. Missing/unparsed layer input falls back to 233. [tl.rs](../../rustgram-core/src/tl.rs) includes the output. Constructor metadata generation does not generate all request/response implementations. Android targets link `jnigraphics`, `android`, and `GLESv2`.

[TMessagesProj/build.gradle](../../TMessagesProj/build.gradle): `buildRustCore` builds Android shared libraries with cargo-ndk, then runs `uniffi-bindgen generate --library` against a produced `.so`; `preBuild` depends on it. Default Rust ABIs are ARM64, ARMv7, and x86_64; validation also accepts x86. The inspected [workflow](../../.github/workflows/build_rustgram.yml) explicitly builds ARM64/ARMv7. Check current inputs, `RUST_ABIS`, Android ABI filters, generated binding, and `.so` together before changing ABI-facing code.

The locally present generated Kotlin contains `plugin_install_extera`/`pluginInstallExtera`; current Rust exports `plugin_install_script`, and `RustPluginController.kt` calls `pluginInstallScript`. This is evidence of generated-output drift. The Gradle task is the generation route; no regeneration, compilation, or current ABI match was established here.

[TMessagesProj/jni/CMakeLists.txt](../../TMessagesProj/jni/CMakeLists.txt) still builds `tmessages.49` from C/C++ audio, video, FFmpeg, lottie, utilities, wallet bridges, calls, and other native components. `jni/utilities.cpp::JNI_OnLoad` initializes video/FFmpeg/VoIP separately. Legacy tgnet/SQLite/image/intro source presence is not evidence those replacements are compiled: inspect target sources and linkage. An `intro` include directory alone does not compile an intro implementation. Rust has not replaced the whole native library.

## Initialization, threads, and ownership

### Startup and teardown

1. [NativeLoader.java](../../TMessagesProj/src/main/java/org/telegram/messenger/NativeLoader.java) invokes `RustEventDispatcher.ensureInitialized()` from native-library load paths. `ensureInitialized` serializes setup, loads `rustgram_core`, configures the JNA event callback's daemon-thread initializer with `detach = false`, calls `initRustCore`, and registers itself as `RustCoreEventCallback`.
2. Loading Rust runs `JNI_OnLoad` and transport registration before successful initialization. `init_rust_core` initializes Android logging, a four-worker Tokio runtime, and a Rayon pool sized from available parallelism, clamped to 2–6 threads. `tgnet::connection::tgnet_runtime` can initialize a separate fallback runtime if the core runtime cannot be obtained.
3. Java `ConnectionsManager` passes account/config/device/session settings to `native_init`; `cm_init` installs the Android delegate and sends `InitParams` to a per-account actor. Java `MessagesStorage.openDatabase` independently opens primary storage and calls `openStorage(account, .../rust_cache.db)`.
4. `openStorage` opens `AccountStorage`, derives `rust_cache_vault.db`, opens the vault, and initializes the plugin controller. These operations have separate state/connection lifetimes. [ApplicationLoader.java](../../TMessagesProj/src/main/java/org/telegram/messenger/ApplicationLoader.java) also triggers `prewarmColdStart`; consumption of `getPrewarmedDialogs` by the normal startup flow was not established.
5. Java `ConnectionsManager.cleanup` reaches the actor's `clean_up`: it fails selected requests, preserves `WITHOUT_LOGIN` requests and requests outside a targeted DC, optionally clears keys, recreates sessions, clears account login state for full cleanup, and saves config. This is account/session cleanup, not destruction of the process-wide runtime or manager registry.
6. `close_account_storage` removes the account from `STORAGES` and attempts `flush`, discarding its result. `AccountStorage::drop` tries to enqueue `Shutdown`; its writer thread has no retained join handle. `RustEventDispatcher.flushStorage` closes and reopens the remembered path. [GeneralPreferencesEntry.kt](../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/GeneralPreferencesEntry.kt) calls that wrapper.

Java `MessagesStorage.cleanup` runs `cleanupInternal(true)` and reopens the database on its storage queue. The inspected cleanup deletes primary `cache4.db` files; an explicit Rust cache/vault reset or close there was not established. Reopening can replace a registered `AccountStorage`; other `Arc` holders and previously started work can outlive registry removal. Review account switching/logout, queued writes, and auxiliary-store lifetime together before promising teardown or data reset. No application caller of `unregisterRustEventCallback` or global shutdown of all auxiliary registries was established.

### Scheduling and callback paths

| Owner | Work and limits | Boundary to preserve |
| --- | --- | --- |
| Java stage/storage/UI queues | `ConnectionsManager.sendRequest` posts serialization to `Utilities.stageQueue`; `MessagesStorage.storageQueue` owns primary SQL orchestration; Android UI owns views | Do not move object/view lifecycle based on file size. JNI entry points run synchronously on their caller unless they explicitly enqueue work. |
| `ConnectionsManagerActor` | One actor per account, command and socket-event channels each capacity 1024; command batches bounded at 64, plus socket events and a one-second periodic tick | Mutate transport state inside the actor. Atomic snapshots serve synchronous getters. `send_cmd` spawns a waiting sender on a full queue: capacity alone does not prove bounded total pending tasks or strict cross-sender order. |
| `connection.rs` | Per-socket Tokio task; outbound packet channel capacity 256, cancellation watch, generation-tagged events | Preserve partial writes, simultaneous reads, backpressure, cancellation, and stale-event rejection. `drop_socket` signals cancellation and drops the outbound sender. |
| `runtime.rs` events | Queue batches after an approximately 4 ms delay; invokes UniFFI callback from async work | Kotlin `onEventBatch` forwards to `AndroidUtilities.runOnUIThread`. The batching delay is not an end-to-end latency guarantee. Callback invocation holds the callback mutex. |
| `AccountStorage` | Four mutex-protected reader connections and one writer OS thread; bounded 4096-operation synchronous channel | Enqueue can block; L1 updates can precede disk writes. Scrolling adds a small writer delay. Review errors and close barriers. |
| CPU and blocking helpers | Rayon jobs, direct DSP/pixel calls, synchronous ureq, and `block_on` wrappers | `pool.install` and synchronous FFI do not make the Android caller nonblocking. Inspect the actual call queue before increasing work. |

The direct `tgnet` delegate callbacks and the UniFFI event callback are separate return paths. Event IDs 1001 (FTS), 1002 (the separate engine's network state), 1003/1004 (envelope-resolver difference requests), and 1005–1007 (additional file-loader events) are mapped in `RustEventDispatcher.onEventBatch`. Their mapping does not prove every producer is reached by normal traffic.

### Memory contracts

| Boundary | Ownership observed in source | Evidence / review rule |
| --- | --- | --- |
| Java request → transport | Java creates a pooled `NativeByteBuffer` and passes its address. `cm_send_request` adopts it as `PooledBuffer`, copies `as_bytes()` into a `Vec`, and returns the original buffer through RAII before enqueueing the owned bytes | `ConnectionsManager.sendRequestInternal`, `jni_bridge.rs::cm_send_request`, `buffers.rs::PooledBuffer`. Do not reuse the transferred allocation again in Java. This path is not zero-copy. |
| Transport response/update/config → Java | Rust exposes an address during the synchronous JNI call, then explicitly returns the allocation to `BuffersStorage` | `AndroidConnectionsManagerDelegate::{on_request_complete,on_unparsed_message_received,on_update_config}`. Java wraps with `reused = true`, deserializes before returning, then posts Java objects to `stageQueue`. Never defer raw-buffer parsing past the callback. |
| Direct user/chat cache write | Rust borrows the incoming address only for the call and copies bytes into a `Vec`; Java retains and reuses its input buffer | `jni_storage.rs::{nativeCacheUserBuffer,nativeCacheChatBuffer}`. The file comment's “zero-copy” wording does not describe cache persistence. |
| Direct cache read / SQLite blob read | Rust allocates a pooled buffer and transfers its raw address; Java wraps, deserializes, and calls `reuse()` | `jni_storage.rs::{nativeGetCachedUserBuffer,nativeGetCachedChatBuffer}`, `jni_sqlite.rs::columnByteBufferValue`, `MessagesStorage.getUserInternal` cache branch, `SQLiteCursor.byteBufferValue`. Different ownership from borrowed transport callbacks. |
| Java direct buffers | Caller owns live allocation. Rust borrows bounded slices synchronously; writing requires writable memory, valid alignment/capacity and non-overlapping simultaneous mutable regions | `jni_buffers.rs::{writable_direct_buffer,disjoint_regions}`, `ndk_media.rs`, `jni_pet.rs`. Distinct sliced `ByteBuffer` objects can alias; object identity does not establish disjoint memory. Audit each export's actual checks. |
| Android bitmaps / GL | Locked bitmap memory is borrowed until unlock; stride, pixel format, overflow and final-row extent matter. GL calls depend on the current context/thread | `jni_image.rs::LockedBitmap`, `ndk_media.rs::with_locked_bitmap`, `jni_intro.rs::IntroEngine`. Do not retain pixel pointers or GL assumptions across calls. |
| Pet state | JNI returns an integer ID into `PET_WORLDS: DashMap<i64, Mutex<PetWorldState>>`, not a Java-owned raw Rust object pointer | `jni_pet.rs::{nativePetCreate,nativePetDestroy,nativePetStep}` and view detach cleanup. Validate handle absence and output metadata layout. |

## Transport and file transfers

### Established request and response flow

1. Application controllers and transfer operations call Java [ConnectionsManager.java](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java): `sendRequest` → `sendRequestInternal`. Java serializes the API `TLObject`, installs request/quick-ack/write callbacks, and invokes registered `native_sendRequest` with the buffer address and request metadata.
2. [tgnet/jni_bridge.rs](../../rustgram-core/src/tgnet/jni_bridge.rs): `cm_send_request` transfers the serialized bytes to `ConnectionsManagerHandle::send_java_request` → `ManagerCmd::SendJavaRequest`. JNI also bridges cancellation, GUID binding, network state, proxy settings, DNS resolution and Java callbacks.
3. [tgnet/manager.rs](../../rustgram-core/src/tgnet/manager.rs): `handle_cmd` and `process_request_queue` maintain queued/running requests, authorization/init wrappers, request limits, retry/deadline state, and routing to DC/connection slots. [request.rs](../../rustgram-core/src/tgnet/request.rs): `RpcPayload` models raw API bytes and internal RPCs, including layered/gzip wrappers; `RequestCallback` distinguishes Java and internal completion.
4. [datacenter.rs](../../rustgram-core/src/tgnet/datacenter.rs) owns address choices, keys/salts, media/generic/upload/download/push connection slots, packet encryption/decryption, and session recreation. [handshake.rs](../../rustgram-core/src/tgnet/handshake.rs): `HandshakeStateMachine` performs RSA/DH/auth-key steps; [session.rs](../../rustgram-core/src/tgnet/session.rs): `ConnectionSession` owns sequence numbers, duplicate tracking and pending acknowledgements. Configuration is persisted through `Config`'s length-prefixed buffer and backup/write/sync path.
5. `send_batch_to_connection` → `Connection::send_packet` → `run_connection_task` performs async socket work. [transport.rs](../../rustgram-core/src/tgnet/transport.rs): `ObfuscatedTransport` frames and decodes packets; [tls_hello.rs](../../rustgram-core/src/tgnet/tls_hello.rs): `TlsHello` constructs the fake-TLS hello used by applicable proxy transport. This is not a general TLS client or a new application crypto API.
6. Incoming generation-tagged events reach `handle_socket_event` → `on_connection_data_received` → packet decryption and [mtproto_scheme.rs](../../rustgram-core/src/tgnet/mtproto_scheme.rs): `deserialize_server_message`. The actor dispatches service messages, containers, RPC results, errors, acknowledgements and unsolicited updates through `process_parsed_server_object`/`handle_rpc_result`.
7. The Android delegate synchronously calls Java `onRequestComplete`, `onUnparsedMessageReceived`, or `onUpdateConfig`, honoring the borrowed-buffer contract above. Java's existing object deserialization/controller queues continue the application work.

This is a statically established replacement for the Java transport natives. Successful authentication, live reconnect, proxy behavior, server compatibility, and complete protocol parity are not established by this map. “Complete port” source comments do not replace that evidence.

### Normal transfers versus the additional loader

[FileLoader.java](../../TMessagesProj/src/main/java/org/telegram/messenger/FileLoader.java) schedules Java [FileLoadOperation.java](../../TMessagesProj/src/main/java/org/telegram/messenger/FileLoadOperation.java) and [FileUploadOperation.java](../../TMessagesProj/src/main/java/org/telegram/messenger/FileUploadOperation.java). Normal file RPCs use Java `ConnectionsManager.sendRequest` and the registered `tgnet` path. `FileLoadOperation` has an established `RustEventDispatcher.recommendFilePolicy` → `file_recommend_policy` → `ParallelFileLoader::recommend_policy` hook for chunk/request/connection policy. The request download-byte-budget flag is opted into by `FileLoadOperation`; Java computes the requested `limit` and passes it to Rust. Other callers, including live-call segments, must be evaluated separately.

`FileLoader.{planRustParallelChunks,writeRustChunkResume,finalizeRustDownload}` are wrappers over additional exports; upstream Java/Kotlin consumers were not established. [file_loader.rs](../../rustgram-core/src/file_loader.rs) implements chunk planning, per-DC concurrency limits, resumable `.rmeta` metadata, source/account/file identity, range checks, partial-path ownership and finalization. Its `start_parallel_dc_download` calls the **separate** [mtproto.rs](../../rustgram-core/src/mtproto.rs): `MtprotoEngine`, builds `upload.getFile`, and decodes file results. The inspected working copy includes owner changes to this scheduler; its test functions have not been run for this map.

`MtprotoEngine` maintains its own endpoints, auth keys, sessions, request lifetimes and reconnect generation. Its `execute_mtproto_tcp` opens an abridged TCP request, reads/decrypts a response, and checks session/replay state. It does not implement the actor's full container/service-frame dispatch. Application callers for `setDcEndpoint`, `setDcAuthKey`, `sendMtprotoRequest`, `probeDcLatencyMs`, and `startParallelDcDownload` were not established. Java `ConnectionsManager` and `FileLoader` **do** call `notifyNetworkChanged`, reaching this separate engine. That event link does not provide it with the primary actor's authorization or route normal requests through it.

`MtprotoCrypto` in the same file has concrete crypto consumers through UniFFI/direct bridges and transport helpers. Classify individual functions; do not label the whole module unused because the second engine lacks an established request caller.

## SQLite, cache, and update state

### Java-owned primary database

[MessagesStorage.java](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java) retains primary `cache4.db` schema, migrations, queries, transactions, account paths, and queue orchestration. [SQLiteDatabase.java](../../TMessagesProj/src/main/java/org/telegram/SQLite/SQLiteDatabase.java), [SQLitePreparedStatement.java](../../TMessagesProj/src/main/java/org/telegram/SQLite/SQLitePreparedStatement.java), and [SQLiteCursor.java](../../TMessagesProj/src/main/java/org/telegram/SQLite/SQLiteCursor.java) declare native database/statement/cursor operations.

[jni_sqlite.rs](../../rustgram-core/src/jni_sqlite.rs) implements those natives using `rusqlite::ffi`, exposing SQLite handles as `jlong`. It prepares/steps/resets/finalizes statements, binds scalar/string/blob values, reads columns, and opens/closes database handles. Blob binding uses SQLite's transient-copy contract after direct-buffer length/capacity/read-only checks; returned blob buffers use the shared `tgnet::buffers` pool. Java still controls handle disposal and transaction ordering. Review actual error propagation per operation; replacing the native implementation does not move SQL business logic into `AccountStorage`.

### Additional `rust_cache.db`, FTS, and vault

`lib.rs::STORAGES` maps account IDs to `Arc<AccountStorage>`. [storage.rs](../../rustgram-core/src/storage.rs) opens WAL/NORMAL-mode SQLite, preloads up to 500 dialogs, maintains dialog/user/chat/message L1 caches, and gives readers four read-only connections while the writer thread consumes `WriteOp`. Cache capacities and the 4096-operation channel are implementation limits, not measured memory/latency guarantees. FTS5 uses the trigram tokenizer, with quoted MATCH queries and a LIKE path for short searches.

Established application writes/reads are more specific than the public cache API:

- `MessagesStorage` caches serialized users/chats with the direct JNI bridge, reads them back into Java objects, and updates L1 user status. Native cache inputs are copied; returned pooled buffers are explicitly reused in Java.
- Dialog persistence batches call `RustEventDispatcher.cacheDialogsBatch`. Application consumers of `getDialogsFromCache`, `cacheMessages`, and `getMessagesFromCache` were not established by the searches.
- Message persistence calls `indexMessageFts`. `index_message_text` delegates to `put_messages` using a text-only `CachedMessage` with an empty `raw_tl`. Review interactions with full-message cache writes before treating this as a second authoritative message store.
- `MessagesStorage.searchMessagesFts` → dispatcher `searchFts` → Rust FTS is exposed. An upstream UI/application caller of that Java method was not established; active indexing does not establish that normal Telegram search uses Rust FTS.
- Deleted-message recording, [MessageObject.java](../../TMessagesProj/src/main/java/org/telegram/messenger/MessageObject.java) deletion checks, `MessagesController` edit recording, and [ChatActivity.java](../../TMessagesProj/src/main/java/org/telegram/ui/ChatActivity.java) edit-history access reach [vault.rs](../../rustgram-core/src/vault.rs). The vault has its own per-account SQLite connection/mutex and deleted-ID index.

Persistence hotspot: `apply_write_op` discards many SQL execution/transaction/commit errors. `WriteOp::Flush` acknowledges `Ok(())` when dequeued; it neither reports earlier discarded failures nor performs a WAL checkpoint/fsync barrier. `put_*` can update L1 before a queued write fails. `close_account_storage` discards the flush result, and writer shutdown is not joined. These are observed contracts to review, not a tested corruption diagnosis.

### Updates and dialog ordering

[MessagesController.java](../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java) calls `validateUpdateState` → [jni_storage.rs](../../rustgram-core/src/jni_storage.rs) → [updates.rs](../../rustgram-core/src/updates.rs): `UpdateGapResolver::validate_update_state`. It returns apply/gap/old classifications. `MessagesStorage.syncUpdateState` and controller channel-PTS synchronization update the Rust snapshot. Java continues to own its update queues, network difference requests, and persistence.

The separate `processUpdateEnvelope`/dispatcher `checkUpdateGap` path can buffer envelopes and emit events 1003/1004. An application caller of `checkUpdateGap` was not established. Do not claim its Rust envelope buffers replace the normal Java update queues.

Dialog ordering uses a real direct-buffer path: `MessagesController` packs **24-byte little-endian records** into dispatcher scratch memory; [controller.rs](../../rustgram-core/src/controller.rs): `sort_dialogs_in_buffer` writes the sorted original indices into the leading `count * 4` bytes. Java [RustDialogOrder.java](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustDialogOrder.java) applies the permutation. Preserve both comparator modes, stable tie behavior, scratch reuse, bounds and the input/output overlap protocol. Username-index JNI helpers and the standalone transliteration helper have no established application consumer.

## Media and compute

| Established consumer | Bridge / implementation | Ownership, scheduling, or limit to inspect |
| --- | --- | --- |
| [ImageLoader.java](../../TMessagesProj/src/main/java/org/telegram/messenger/ImageLoader.java): TGS decompression and stripped thumbnail reconstruction | Dispatcher → UniFFI → [media.rs](../../rustgram-core/src/media.rs): `decompress_tgs_file`, `decode_stripped_thumb_jpeg` | Bounded gzip output and JPEG envelope/header bytes; Java decode/fallback still matters. `rayon_pool().install` waits synchronously. Historical JPEG/thumbnail defects and current fixes require artifact-specific checks. |
| `Utilities` bitmap consumers throughout Telegram rendering/media | Direct symbol JNI → [jni_image.rs](../../rustgram-core/src/jni_image.rs); [image_fx.rs](../../rustgram-core/src/image_fx.rs) → [bitmap_blur.rs](../../rustgram-core/src/bitmap_blur.rs) | Pixel format versus stride, padded rows, bitmap lock lifetime, integer overflow, scratch limits, alpha/padding behavior. Shared blur retains at most its configured 1 MiB of scratch per calling thread after the call. Rust compute alone does not establish frame/power improvement. |
| [MediaController.java](../../TMessagesProj/src/main/java/org/telegram/messenger/MediaController.java) recording → [AudioEnhance.kt](../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/chats/AudioEnhance.kt) | `nativeMixStereoPcm16Direct` in [ndk_media.rs](../../rustgram-core/src/ndk_media.rs) → [dsp.rs](../../rustgram-core/src/dsp.rs); UniFFI mixer/enhancement fallback | Reused direct input/output/state, non-aliasing, PCM16 byte order, cursors and state continuity. A fast path is conditional on readiness/profile and must preserve fallback behavior. |
| `MediaController.getWaveform2(short[], length)` | Direct symbol JNI → [jni_utilities.rs](../../rustgram-core/src/jni_utilities.rs): `get_waveform2_impl` | Packed Telegram waveform semantics and array bounds. Path-based `getWaveform(String)` remains in C audio; `RustEventDispatcher.encodeVoiceWaveform` has no established upstream caller. |
| [CGProfileMusicBeat.kt](../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/profile/CGProfileMusicBeat.kt) | Dispatcher → `dsp_analyze_pcm_beat` → `dsp.rs::analyze_pcm_beat` | Float/int sample format and previous EMA state; Kotlin still owns playback/listeners. |
| `Utilities` crypto methods and conditional Rust acceleration | `jni_utilities.rs` in-place AES/PBKDF2; dispatcher UniFFI `MtprotoCrypto`; `RustNativeBridge.nativeSha256Direct` | Key/IV size, IV mutation, offsets/lengths and fallback contracts. The legacy `Utilities.aesIgeEncryption` path differs from the extra `nativeAesIgeDirect` declaration. |
| [SpoilerEffect.java](../../TMessagesProj/src/main/java/org/telegram/ui/Components/spoilers/SpoilerEffect.java) | `nativeStepSpoilerParticles` → `ndk_media.rs` → [ui_math.rs](../../rustgram-core/src/ui_math.rs) | Writable/disjoint packed buffers, particle limits, deterministic state and Java drawing lifecycle. `nativeSolveBubbleMetrics` has no established application caller. |
| [IntroActivity.java](../../TMessagesProj/src/main/java/org/telegram/ui/IntroActivity.java) | `Intro` natives → [jni_intro.rs](../../rustgram-core/src/jni_intro.rs): `IntroEngine`, surface and frame entry points | GL renderer state behind a process-wide mutex; Java supplies textures/surface lifecycle. Host compilation cannot exercise Android GL context loss or texture ownership. |
| `MrzRecognizer` image recognition routines | Direct symbol JNI → [jni_ocr.rs](../../rustgram-core/src/jni_ocr.rs): Canny/Hough corner detection, binarization/character segmentation, `MrzAnn`, NV12 conversion | Android bitmap locks/assets; ANN weights loaded from `secureid_ocr_nn.dat`. This is the inspected MRZ implementation, not evidence of a general OCR service. |

The dispatcher also contains heap-copy blur/palette/downscale/motion-blur wrappers. Search beyond those wrappers before declaring them active. `RustNativeBridge.nativeAverageBitmapColor`, `nativeAesIgeDirect`, `nativeAesCbcDirect`, `nativeAesCtrDirect`, and `nativeSolveBubbleMetrics` declarations alone do not establish consumers. Separately, `Utilities.averageBitmapColor` and other legacy symbol exports can have their own call chains.

## Themes, plugins, presence, and pet

- **Themes:** [RustThemeController.kt](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustThemeController.kt) consumes dispatcher preset/style-sheet APIs from [theme_engine.rs](../../rustgram-core/src/theme_engine.rs). Java `Theme`, theme picking, and appearance preferences consume that controller. Rust returns palette/style records; Android owns application of colors, navigation and rendering. Preserve selected themes and intentional glass.
- **Plugins:** [RustPluginController.kt](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustPluginController.kt), [PluginsPreferencesEntry.kt](../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/PluginsPreferencesEntry.kt), and `SendMessagesHelper` reach [plugin_vm.rs](../../rustgram-core/src/plugin_vm.rs): `compile_plugin_source`, SQLite-backed settings/install state, and `run_send_message_hooks`. The implementation parses a constrained script/settings/send-action format. It does not establish arbitrary Python execution or ownership of the separate bot/CPython runtime. Keep the generated-binding drift in mind when assessing build readiness.
- **Presence/network helpers:** [RustPresenceSync.kt](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/presence/RustPresenceSync.kt) calls `RustNativeBridge` → [jni_pet.rs](../../rustgram-core/src/jni_pet.rs) → [presence_sync.rs](../../rustgram-core/src/presence_sync.rs) for worker URL/session/HTTP, profile cache, deduplication, banner upload/download and pet packets. Kotlin creates and disconnects `WebSocketFactory` sockets and owns listeners/reconnect scheduling. Rust's `build_pet_room_ws_url` does not create a WebSocket. [profile_presence.rs](../../rustgram-core/src/profile_presence.rs) computes banner gradients/fit/resize using pixel helpers; Kotlin/Java decode and display media.
- **Pet simulation:** [ChatPetOverlayView.kt](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/pet/ChatPetOverlayView.kt) owns `Choreographer`, visibility, input, Canvas drawing, and reusable direct buffers. JNI IDs own mutex-protected [pet_engine.rs](../../rustgram-core/src/pet_engine.rs): `PetWorldState`, actor/companion physics, bubble collision/placement, remote input and sprite rectangle emission. [pet_sprites.rs](../../rustgram-core/src/pet_sprites.rs) supplies span/frame/animation data. `nativePetStep` copies at most 64 input bubbles, validates disjoint output regions, and writes rectangles/colors/meta synchronously. View detach stops the ticker and destroys the handle; verify reattach and room cleanup on the target artifact.
- **Network utilities:** [Browser.java](../../TMessagesProj/src/main/java/org/telegram/messenger/browser/Browser.java) and [BotWebViewContainer.java](../../TMessagesProj/src/main/java/org/telegram/ui/web/BotWebViewContainer.java) call `inspectUrlSafe` → [net_engine.rs](../../rustgram-core/src/net_engine.rs): `sanitize_and_inspect_url`. Engine preferences call TCP latency probes. `download_file_verified` implements HTTP streaming to a sibling staging file, optional SHA-256 comparison and rename, but its upstream application caller was not established. This is separate from Telegram media downloads.

Presence HTTP is synchronous ureq work. Inspect the Kotlin queue at each call site; a JNI or `Rust` name does not establish background execution. Caches keyed by user ID, process-wide state, account switching, token handling and hidden-view work are lifecycle review points, not a claim that every feature has been audited.

## Complete Rust source inventory

Each row supplies implementation symbols, primary dependencies/callers, and a review focus. File links are relative to this map; symbol names are the durable locator when line numbers move. “Via lib exports” requires the caller classification in the flow sections above.

### Core entry, runtime, storage, and protocol helpers (13 files)

| File | Implementation responsibility / evidence | Dependencies and callers | Hotspot / status |
| --- | --- | --- | --- |
| [lib.rs](../../rustgram-core/src/lib.rs) | Module graph, `STORAGES`/engine/resolver/loader registries, UniFFI API, `init_rust_core`, `JNI_OnLoad` | Dispatches to the core modules; Kotlin/JNA and JVM loader enter here | Public API is broader than established app use; ABI, registry teardown, embedded tests |
| [error.rs](../../rustgram-core/src/error.rs) | `RustGramError`, `RustResult`, IO/SQLite conversions | thiserror/UniFFI; shared by storage, crypto, media, HTTP and exports | Preserve exception/result compatibility |
| [runtime.rs](../../rustgram-core/src/runtime.rs) | `tokio_runtime`, `rayon_pool`, `emit_event`, scrolling throttle, callback registration | Tokio/Rayon; lib init, storage/updates/additional-loader events | Process lifetimes, callback lock/reentrancy, event backlog; established startup |
| [storage.rs](../../rustgram-core/src/storage.rs) | `AccountStorage`, `WriteOp`, schema, L1/L2, FTS, `flush`/`Drop` | rusqlite, moka, DashMap, OS thread; lib/direct storage JNI/cold-start | Main Java SQL is separate; write errors, text-only rows, backpressure and close |
| [jni_sqlite.rs](../../rustgram-core/src/jni_sqlite.rs) | `Java_org_telegram_SQLite_*` database/statement/cursor natives | JNI + rusqlite FFI + buffer pool; Java SQLite classes | Established primary database JNI; raw handles, blob bounds, disposal/errors |
| [jni_storage.rs](../../rustgram-core/src/jni_storage.rs) | `nativeCache*Buffer`, `nativeGetCached*Buffer`, `nativeSortDialogsBuffer`, `nativeValidateUpdateState`, username JNI | storage/controller/resolver/buffer pool; dispatcher → MessagesStorage/Controller | Copies on cache write, transferred pool ownership on read; username caller not established |
| [controller.rs](../../rustgram-core/src/controller.rs) | `sort_dialogs_in_buffer`, comparator modes, `ControllerState`, `transliterate_query` | DashMap, thread-local scratch; direct storage JNI and tests | Established sorting/permutation; username/transliteration application callers not established |
| [updates.rs](../../rustgram-core/src/updates.rs) | `UpdateGapResolver`, state snapshots, validation and buffered envelope processing | atomics, DashMap/mutexes, runtime events; lib/direct JNI | Established validation/state sync; full envelope consumer not established |
| [cold_start.rs](../../rustgram-core/src/cold_start.rs) | `prewarm_account_sync`, `trigger_cold_start_prewarm`, `WARM_DIALOGS` | AccountStorage, Tokio, DashMap; ApplicationLoader → dispatcher/lib | Opens its own storage; warm-result consumer and invalidation need tracing |
| [vault.rs](../../rustgram-core/src/vault.rs) | `open_vault`, deletion/edit records, deleted index, retrieval/stats | rusqlite + per-account mutex/map; lib → storage/controller/MessageObject/ChatActivity | Established recording/read hooks; account reset/close and privacy retention |
| [tl.rs](../../rustgram-core/src/tl.rs) | Generated metadata include, `TlReader`/`TlWriter`, ping/difference/upload.getFile builders | bytes/errors/build.rs output; lib helpers and additional loader | Handwritten helpers differ from tgnet schema; exported builders need consumer evidence |
| [tl_codec.rs](../../rustgram-core/src/tl_codec.rs) | Independent `TlWriter`/`TlReader` | bytes/errors; public module, roundtrip test in lib.rs | Production application caller not established; do not conflate the two TL codecs |
| [bin/uniffi_bindgen.rs](../../rustgram-core/src/bin/uniffi_bindgen.rs) | `main` delegates to `uniffi_bindgen_main` | UniFFI CLI; Gradle/CI generator task | Build tool, not application entry point |

### Transport implementation (15 files)

| File | Implementation responsibility / evidence | Dependencies and callers | Hotspot / status |
| --- | --- | --- | --- |
| [tgnet/mod.rs](../../rustgram-core/src/tgnet/mod.rs) | Transport module exports and `TgNetError` | Rust module root for transport/JNI | Error/visibility compatibility; not a second transport driver |
| [tgnet/defines.rs](../../rustgram-core/src/tgnet/defines.rs) | Connection/protocol/request flags, `TcpAddress`, `DownloadRequestBudget`, limits | manager/datacenter/request/connection/transport | Match Java flags and premium/download limits; byte-budget accounting |
| [tgnet/buffers.rs](../../rustgram-core/src/tgnet/buffers.rs) | `NativeByteBuffer`, `PooledBuffer`, `BuffersStorage`, `ByteStream`, `TlObject` | JNI global refs, mutexed pool; all transport and SQLite/storage blob paths | Raw-pointer transfers, RAII/pool reuse, TL bounds and allocation limits |
| [tgnet/jni_bridge.rs](../../rustgram-core/src/tgnet/jni_bridge.rs) | `register_tgnet_natives`, `cm_*`/buffer natives, `AndroidConnectionsManagerDelegate` | JNI VM/method cache, global refs, manager/buffers | Established registration/callback path; descriptors, daemon attach/detach and borrowed buffers |
| [tgnet/manager.rs](../../rustgram-core/src/tgnet/manager.rs) | `ConnectionsManagerHandle`/`ConnectionsManagerActor`, request queue, server dispatch, retry/config/cleanup | Tokio channels; all transport state and JNI delegate | Largest control hotspot: queue fairness, callback completion, retry/cancel, auth/config/account state |
| [tgnet/connection.rs](../../rustgram-core/src/tgnet/connection.rs) | `Connection`, `run_connection_task`, TCP/DNS/SOCKS, cancelable events and write queue | Tokio IO/watch/channels, transport/session; actor/datacenter | Active owner changes; partial write integrity, backpressure/read progress, cancellation/generation |
| [tgnet/datacenter.rs](../../rustgram-core/src/tgnet/datacenter.rs) | `Datacenter`, `ConnectionSlots`, auth keys/salts, config serialization, packet crypto and simple config | handshake, connection, session, schemas, crypto/JNI utilities; actor | Key/session/media slot selection, persisted compatibility, packet validation |
| [tgnet/session.rs](../../rustgram-core/src/tgnet/session.rs) | `ConnectionSession`: IDs, sequence numbers, processed-message/session history and acknowledgements | rand/collections; connection/datacenter/manager | Replay/dedup bounds and session recreation semantics |
| [tgnet/request.rs](../../rustgram-core/src/tgnet/request.rs) | `Request`, `RpcPayload`, `RequestCallback`, internal RPC kinds and wrapping | schemas/buffers/flags; manager | One completion, token/GUID lifecycle, wrapping lengths, retries |
| [tgnet/config.rs](../../rustgram-core/src/tgnet/config.rs) | `Config::read_config`/`write_config`, length prefix, `.bak` recovery | filesystem + pool; manager/DC/handshake config | Path concatenation contract, backup recovery, flush/sync and error results |
| [tgnet/api_scheme.rs](../../rustgram-core/src/tgnet/api_scheme.rs) | Concrete API config/auth/upload types, vector count/header checks | NativeByteBuffer/TlObject; actor/handshake/request/datacenter | Bounds and constructor parity; source comment does not prove full Java API coverage |
| [tgnet/mtproto_scheme.rs](../../rustgram-core/src/tgnet/mtproto_scheme.rs) | Service/container/RPC types, `ParsedMtprotoObject`, `deserialize_server_message`, gzip helpers | pool, flate2, API schema, depth limit; actor/request/handshake | Nested lengths, decompression/depth bounds, unknown API-body handling |
| [tgnet/handshake.rs](../../rustgram-core/src/tgnet/handshake.rs) | `HandshakeStateMachine`, RSA parsing/fingerprints, pq factorization, DH validation, CDN key store | num-bigint, hashes/AES, schemas/config/buffers; actor/datacenter | Authentication state machine, randomness, key validation, retries and persistence |
| [tgnet/transport.rs](../../rustgram-core/src/tgnet/transport.rs) | `ObfuscatedTransport`, AES-CTR stream, packet encoder/assembler and quick-ack frames | AES, rand, flags, buffers; socket task | Fragmentation, framing/padding, stream state and size bounds |
| [tgnet/tls_hello.rs](../../rustgram-core/src/tgnet/tls_hello.rs) | `HelloOp`, `TlsHello`, `build_signed_client_hello`, HMAC and hello-byte generation | hashes, rand, num-bigint; applicable fake-TLS socket path and JNI test helper | Byte compatibility with proxy transport; helper naming does not establish a general KEM/TLS implementation |

### Media, crypto, text, and utility compute (13 files)

| File | Implementation responsibility / evidence | Dependencies and callers | Hotspot / status |
| --- | --- | --- | --- |
| [mtproto.rs](../../rustgram-core/src/mtproto.rs) | `MtprotoCrypto`; separate `MtprotoEngine`, `RequestLifetime`, `execute_mtproto_tcp` | AES/hashes/big integers, Tokio, runtime, maps; crypto bridges/lib/additional loader | Split active crypto from unestablished request-engine usage; auth setup/service dispatch gaps |
| [file_loader.rs](../../rustgram-core/src/file_loader.rs) | `ParallelFileLoader::recommend_policy`, chunk/resume/source identity/path/commit/finalize and extra DC scheduler | separate MtprotoEngine, TL helpers, filesystem, SHA-256, semaphores; lib | Established policy only in normal transfers; upstream scheduler/wrapper callers not established |
| [media.rs](../../rustgram-core/src/media.rs) | TGS gzip decoding/batch and `decode_stripped_thumb_jpeg` | flate2, Rayon; lib → ImageLoader | Bounded decoding, exact JPEG headers/fallback; current runtime result unverified |
| [dsp.rs](../../rustgram-core/src/dsp.rs) | Direct stereo mixer/enhancer, heap mixer, beat EMA, voice shaping, waveform packing | Pure sample loops; ndk_media/lib → AudioEnhance/beat consumer | Sample format/bounds and stream state; separate implementations need parity |
| [jni_utilities.rs](../../rustgram-core/src/jni_utilities.rs) | In-place AES IGE/CBC/CTR, PBKDF2 fill, filesystem helpers, `get_waveform2_impl`, Java exports | AES/SHA-512, Rayon, JNI, filesystem; Utilities/MediaController and transport crypto | Mutation/IV/length contracts, directory operations and synchronous IO |
| [jni_buffers.rs](../../rustgram-core/src/jni_buffers.rs) | `writable_direct_buffer`, `disjoint_regions` | JNI direct-memory APIs; ndk_media/jni_pet | Writable/capacity/alignment/overflow checks and sliced-buffer aliasing |
| [ndk_media.rs](../../rustgram-core/src/ndk_media.rs) | RustNativeBridge bitmap/crypto/waveform/PCM/spoiler/bubble exports | JNI/NDK, image_fx, dsp, MtprotoCrypto, ui_math, jni_buffers | Established PCM/spoiler/SHA paths coexist with declarations lacking upstream callers |
| [image_fx.rs](../../rustgram-core/src/image_fx.rs) | Strided blur/average, palette extraction, bilinear resize, directional blur | bitmap_blur/errors; lib/NDK/image JNI/profile presence | Overflow/stride/alpha semantics; export consumers differ by function |
| [bitmap_blur.rs](../../rustgram-core/src/bitmap_blur.rs) | `blur_rgba_in_place`, separable filter, reciprocal normalization, thread-local bounded scratch | image_fx callers and host benchmark source imports | Active shared kernel; preserve integer rounding, edge pixels, alpha, padding and scratch retention |
| [jni_image.rs](../../rustgram-core/src/jni_image.rs) | `LockedBitmap`, blur, CDT, gradient/QR, compositing, scaling, alpha, reply-pattern JNI | JNI/NDK, Rayon, image_fx; Utilities rendering/media calls; OCR reuses bitmap support | Active owner changes; bitmap formats, padded rows, alias/lifetime and JNI output checks |
| [jni_ocr.rs](../../rustgram-core/src/jni_ocr.rs) | MRZ edge/corner/character pipeline, `MrzAnn`, NV12 conversion and recognizer JNI | bitmap support, Rayon, Android assets; MrzRecognizer | Weight loading and image dimensions; Android pipeline not host-verified here |
| [text_engine.rs](../../rustgram-core/src/text_engine.rs) | UTF-16-aware `scan_text_entities`, `normalize_search_query`, `crc32_bytes` | lib UniFFI wrappers/tests | Entity/query dispatcher upstream callers not established; offsets/Unicode parity |
| [net_engine.rs](../../rustgram-core/src/net_engine.rs) | TCP latency probes, staged optional-hash HTTP download, URL inspection | Tokio, shared ureq agent, filesystem/hashes/runtime; browser/webview/preferences/lib | Established URL/probe consumers; file-download consumer not established; synchronous waits |

### Feature engines and Android renderer (9 files)

| File | Implementation responsibility / evidence | Dependencies and callers | Hotspot / status |
| --- | --- | --- | --- |
| [jni_intro.rs](../../rustgram-core/src/jni_intro.rs) | `IntroEngine`, animation/geometry/shaders, `Java_org_telegram_messenger_Intro_*` | GLESv2, mutexed renderer; IntroActivity via Intro | Established Android surface/frame calls; GL resource/context lifecycle |
| [ui_math.rs](../../rustgram-core/src/ui_math.rs) | `step_spoiler_particles`, `solve_bubble_metrics` | ndk_media exports | Established spoiler compute; bubble-metrics caller not established |
| [theme_engine.rs](../../rustgram-core/src/theme_engine.rs) | Preset records/list/lookup and `compile_style_sheet` | lib → dispatcher → RustThemeController | Established color/style data; preserve theme fallback and user selections |
| [plugin_vm.rs](../../rustgram-core/src/plugin_vm.rs) | `compile_plugin_source`, `PluginState`, SQLite install/settings, send actions/hooks | rusqlite, mutex; lib → RustPluginController/settings/send hook | Constrained parser semantics, global state and generated API drift; separate from Python runtime |
| [jni_pet.rs](../../rustgram-core/src/jni_pet.rs) | Pet ID registry/step/input plus presence/profile/banner native bridges | JNI, DashMap/mutexes, pet/presence/profile modules, direct-buffer checks | Established view/presence consumers; packed output, bounded input and handle lifetime |
| [pet_engine.rs](../../rustgram-core/src/pet_engine.rs) | `PetActor`/`PetWorldState`, simulation, companion sync, collision, sprite emission | pet_sprites; jni_pet | Frame dt/physics bounds, visibility and remote/local state transitions |
| [pet_sprites.rs](../../rustgram-core/src/pet_sprites.rs) | `PixelSpan`, `SpriteFrame`, palette indices and animation sequences | Static data consumed by pet_engine | Span/frame indices, rectangle output budgets; does not own a view |
| [presence_sync.rs](../../rustgram-core/src/presence_sync.rs) | Shared HTTP agent, token/profile caches, dedup/banner sync, URLs, JSON fields and 16-byte pet packets | ureq/moka/time; jni_pet and net_engine | Blocking HTTP, caps/retries, cache/account lifetime and packet compatibility; Kotlin owns WebSocket |
| [profile_presence.rs](../../rustgram-core/src/profile_presence.rs) | Banner gradient, fitted dimensions and resize | image_fx::downscale_rgba_bilinear; jni_pet → presence/profile callers | Strided bitmap extraction happens at bridge; dimensions/colors/bytes compatibility |

### Build script and Rust outside the core (6 files)

| File | Implementation responsibility / evidence | Dependencies and callers | Hotspot / status |
| --- | --- | --- | --- |
| [rustgram-core/build.rs](../../rustgram-core/build.rs) | TL/schema/header metadata parsing and generated Rust; Android link directives | Cargo build, optional schema inputs, TLRPC layer | Build-time only; missing-input fallback and source/output provenance |
| [gram-wallet/src/lib.rs](../../TMessagesProj/jni/gram-wallet/src/lib.rs) | Reexports wallet UniFFI scaffolding, `is_valid_cell_boc`, `message_body_hash` | Own [Cargo.toml](../../TMessagesProj/jni/gram-wallet/Cargo.toml): edition 2024, UniFFI 0.32, wallet-engine/TON; C++ GramWalletAdapter | Separate ABI/library from rustgram_core; source/archive/binding provenance |
| [gram-wallet/src/ton_connect.rs](../../TMessagesProj/jni/gram-wallet/src/ton_connect.rs) | `gram_ton_connect_crypto`, strict parameter parsing and wallet-account/proof/encryption adaptation | wallet-engine public APIs, serde/json, base64, zeroize; lib reexport → C++ adapter | Sensitive wallet boundary; inspect actual public API use, preserve validation, never use real secrets as fixtures |
| [bitmap_blur_baseline.rs](../../Tools/benchmarks/bitmap_blur_baseline.rs) | `baseline`, frozen allocating/column-strided blur from `dfa9435` | `Tools/benchmarks/bitmap_blur.ps1` host harness | Deliberately historical comparison kernel; not application code |
| [bitmap_blur_division.rs](../../Tools/benchmarks/bitmap_blur_division.rs) | Standalone `main`/equivalence checks importing production and frozen kernels | Rust standard library, bitmap_blur.rs and division baseline; CI benchmark route | Host timing/pixels only; excludes JNI, bitmap locks, capture, GPU, frames and power |
| [bitmap_blur_division_baseline.rs](../../Tools/benchmarks/bitmap_blur_division_baseline.rs) | Frozen pre-reciprocal filter/scratch implementation for comparison | Imported by bitmap_blur_division.rs | Preserve frozen baseline semantics; not another production implementation |

The tracked-file count can be refreshed with `git ls-files '*.rs'`; core source count with `rg --files rustgram-core/src -g '*.rs'`. Imported/submodule Rust such as wallet-engine/tlottie is a dependency boundary, not covered by enumerating the app-owned adapter. CMake imports prebuilt `libwallet_engine.a`/`libtlottie.a`; a nearby Cargo lockfile alone does not prove their contents. [WalletEngineBridge.cpp](../../TMessagesProj/jni/wallet/WalletEngineBridge.cpp) → [GramWalletAdapter.cpp](../../TMessagesProj/jni/wallet/GramWalletAdapter.cpp) → generated C++ bindings establish the separate adapter route.

## Caller evidence and open gaps

Search scope was application `TMessagesProj/src/main/java` Java/Kotlin plus Rust/internal/native build sources, excluding generated `rustgram_core.kt` when looking for real consumers. Definitions, generated declarations, registrations and tests were distinguished from upstream calls. Reflection/dynamically loaded code and all possible runtime states were not exhaustively resolved.

| Capability | Static conclusion | What remains to establish |
| --- | --- | --- |
| Java transport/NativeByteBuffer | Registered JNI and complete request/callback ownership trace established | Current artifact linkage, login/session/proxy/reconnect/download behavior on Android |
| Primary SQLite | Java classes → symbol JNI → bundled SQLite established | Current JNI/ART behavior, migration/handle/error cases and device persistence |
| User/chat cache, dialog writes, FTS indexing, vault | Concrete MessagesStorage/controller/feature call sites established | Durability/error propagation, reset/account teardown, upstream Rust FTS search UI consumer |
| Parallel downloads / second engine requests | Exports implemented; FileLoader resume wrappers exist; normal transfers use tgnet | Upstream wrapper/scheduler calls, second-engine auth setup and full protocol result dispatch |
| Full envelope update queue | Export and dispatcher wrapper exist; normal direct state validator established | Application caller of `checkUpdateGap`/`processUpdateEnvelope` beyond wrapper |
| Cold-start warm results | ApplicationLoader triggers prewarming | Application caller consuming `getPrewarmedDialogs` and observable startup benefit |
| Text/extra image helpers | `scanEntities`, `normalizeQuery`, `motionBlurBitmap`, extra native average/bubble/AES methods are exposed | Upstream application consumers; preserve distinction from established Utilities natives |
| Other cache/utility exports | `getDialogsFromCache`, `cacheMessages`, `getMessagesFromCache`, `encodeVoiceWaveform`, `downloadFileVerified`, username-index helpers exposed | Upstream consumers and intended lifecycle; tests/exports alone are insufficient |
| UniFFI compatibility | Current source and generated Kotlin contain different plugin-install names | Regeneration from matching library, checksum compatibility and Android compilation |
| Performance and protocol completeness | Algorithms/queues/limits inspected; historical records available | Artifact-specific latency/frame/power, live server behavior, and controlled before/after measurements |

## Hotspots and implementation-wave routing

Use a concrete behavior and one owned boundary per wave. These are routing suggestions, not authorization to edit or execute anything beyond the current task.

| Wave target | Start with | Invariants / useful evidence |
| --- | --- | --- |
| JNI/ABI compatibility | `lib.rs`, `tgnet/jni_bridge.rs`, Java declarations, `jni_buffers.rs`, Gradle generation | Exact names/descriptors, matching `.so`/generated code, raw-buffer transfer, writable/alias/bounds handling; direct JNI harnesses |
| Normal network/transfer behavior | `ConnectionsManager.java`, `FileLoadOperation.java`, `FileUploadOperation.java`, `tgnet/{manager,connection,request,datacenter}.rs` | One completion/cancel, fair read/write progress, retry/account isolation, bounded queued work, preserved pending sends and files; actual tgnet tests plus Android/live fixture when authorized |
| Auxiliary cache durability/lifecycle | `MessagesStorage.java`, dispatcher, `lib.rs`, `storage.rs`, `vault.rs` | Error acknowledgement, text/full-row interaction, flush semantics, readers/writer termination, logout/account reset; distinguish main database |
| Pixel/DSP work | Actual Java/Kotlin consumer, `jni_image.rs`/`ndk_media.rs`, `image_fx.rs`/`bitmap_blur.rs`/`dsp.rs` | Stride/format/alpha/rounding, short/read-only/aliased buffers, PCM stream continuity, allocations; device metrics separate from host loops |
| Presence/pet features | `RustPresenceSync.kt`, `ChatPetOverlayView.kt`, `jni_pet.rs`, presence/pet engines | Hidden/resumed/ticker/socket/handle cleanup, packet schema and output capacities, blocking call queues; preserve Android ownership |
| Additional exports | Upstream consumer search first, then `file_loader.rs`, `mtproto.rs`, text/utility helpers | Define who will call the API and why before optimizing it or claiming an application fix |

Do not mix a scheduler-only export change with a claim that normal Telegram media recovery was fixed. Do not migrate view/controller state merely because it is large. Keep current owner edits isolated and re-read the changed function before applying a patch. For UI-affecting future work follow [AGENTS.md](../../AGENTS.md), preserving Telegram components, intentional glass and selected themes.

## Verification routes and provenance

The following routes were found in source/documentation; **none were executed for this mapping task**. Select checks only for a future authorized change, using the owner's CI preference and current scope. No CI workflow was dispatched or deployment performed here.

| Evidence level | Existing route | What it can establish / limit |
| --- | --- | --- |
| Static documentation checks | File inventory, symbol/caller searches, local Markdown links/front matter, `git diff --check` scoped to owned files | Structure and source evidence only; no compilation/runtime conclusion |
| Rust host checks | [development.md](../development.md), [build_rustgram.yml](../../.github/workflows/build_rustgram.yml): `cargo test --locked --lib`, `cargo check --locked --all-targets` in rustgram-core | Host code/tests at a stated revision; cannot execute Android-only bitmap/GL/asset paths |
| Actual exported JNI on a host JVM | [buffer_jni.ps1](../../Tools/tests/buffer_jni.ps1), [pcm_direct_jni.ps1](../../Tools/tests/pcm_direct_jni.ps1), [sqlite_jni.ps1](../../Tools/tests/sqlite_jni.ps1), associated Java harnesses | Actual export/buffer/SQLite behavior with host JVM/toolchain; not ART/device rendering |
| Java integration/source regressions | [RustDialogOrderTest.java](../../Tools/tests/RustDialogOrderTest.java), [dialog_reset.py](../../Tools/tests/dialog_reset.py), [pending_messages.py](../../Tools/tests/pending_messages.py), [stripped_jpeg.py](../../Tools/tests/stripped_jpeg.py), [file_loader_upload.ps1](../../Tools/tests/file_loader_upload.ps1) | Scoped order, persistence, reconstructed image and transfer-cleanup contracts; inspect current scripts before use |
| Host microbenchmarks | [bitmap_blur.ps1](../../Tools/benchmarks/bitmap_blur.ps1), division benchmark source, [dialog_sort.ps1](../../Tools/benchmarks/dialog_sort.ps1), [pcm_mixer.ps1](../../Tools/benchmarks/pcm_mixer.ps1) | Kernel CPU/allocation comparisons at matched flags; no JNI/network/GPU/frame/power claim |
| Android cross-build/APK | Gradle `buildRustCore`, documented release build/CI for selected Android ABIs | Compilation, generated binding and packaging at a precise run/head SHA; not successful live usage |
| Device/live observations | [android_smoke.ps1](../../Tools/tests/android_smoke.ps1), feature-specific scenarios and authorized service fixtures | Installed artifact/ART/lifecycle/rendering or live protocol behavior only for observed cases; settings/data/side effects require task-specific scope |

[verification.md](../verification.md) keeps earlier host/JNI/build/device results tied to their revisions and explicitly separates them from current work. The working [stabilization-2026-12-13.md](../stabilization-2026-12-13.md) was updated during this mapping task: it now reports all seven required checks passed for initial CI run [49037193625](https://github.com/s0nd3r-py/RustGram-Android/actions/runs/49037193625), revision `d9a026ef`, and PR [#5](https://github.com/s0nd3r-py/RustGram-Android/pull/5), including both native ABIs and the Android release build. That revision excludes the network and effect review follow-ups. This is documentary provenance; live run status was not checked. These reported results do not validate subsequent dirty-tree changes or this entire map.

## Research references

The requested ECC `search-first` and `codebase-onboarding` skills informed repository-first research, entry/caller tracing, reuse of existing harnesses and explicit unknowns. They were read from the sibling `setup-sources/everything-claude-code/skills/` checkout in the originating workspace. No researcher subagent, new dependency, generic onboarding file, or third output was needed within the assigned two-file scope.

- [Cargo features reference](https://doc.rust-lang.org/cargo/reference/features.html): distinguish dependency feature selection from crate-level features.
- [Android JNI guidance](https://developer.android.com/training/articles/perf-jni): thread attachment, reference lifetimes and boundary costs; repository implementations still determine the specific ownership contract.
- [UniFFI 0.28 Kotlin/Gradle guidance](https://mozilla.github.io/uniffi-rs/0.28/kotlin/gradle.html): binding generation and shared-library integration.
- [OpenCode skills documentation](https://opencode.ai/docs/skills/): `.opencode/skills/<name>/SKILL.md`, YAML front matter and directory-relative supporting resources.
