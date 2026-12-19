# Network and MTProto codemap

Source review: 2026-12-13. Repository HEAD: `d9a026ef6320fce6bcb1bc9a5a61887e14f5643f`. References describe the working tree, including uncommitted changes, rather than HEAD alone. Prefer the named symbols when line numbers move.

This audit follows application RPCs from Java `ConnectionsManager` through Rust JNI and the per-account tgnet actor to sockets and back. It also follows the separate UniFFI event consumer and identifies which auxiliary networking APIs have application callers. Findings are established by source inspection; no local tests, builds, benchmarks, device operations, authentication flows, bot interactions, or external messages were performed. Only this codemap and the [network audit skill](../../.opencode/skills/rustgram-network-audit/SKILL.md) are owned by this task.

The ECC `rust-patterns`, `security-review`, and `team-agent-orchestration` skills were read before applying their ownership, concurrency, input-boundary, and collaboration guidance. They were installed under the sibling `setup-sources/everything-claude-code/skills/` directory. Collaboration guidance was applied through file ownership and preservation of other work; no subagents were started.

## Integration amendment

The sections below retain their original audit snapshot. Commit `e789e470`
replaces per-command overflow tasks with one FIFO drain, reserves cleanup/send
epochs under shared admission, and tracks pending sends for cancellation. Java
callbacks retain terminal ownership through decoding, queued delivery and response
release before cancellation waiters run. Commit `2ab099c0` carries authenticated
storage ownership through controller callbacks, ID remapping and queued update
replay. NET-INT-13 adds the Java inbound-update/session stage-hop guard. These
repairs do not establish a total backlog byte/count cap or device acceptance.
Current revision-specific execution evidence belongs to
[the stabilization record](../stabilization-2026-12-13.md); the original findings
and proposed tests below must not be read as current passing CI results.

## Main conclusions

The production RPC implementation is Rust **tgnet**, with direct JNI callbacks to Java. `MtprotoEngine` and `ParallelFileLoader` form a separate auxiliary path. Application network-change hooks do instantiate the auxiliary engine and emit events, but that does not move application RPCs onto it.

The strongest defects are missing end-to-end admission bounds, cancellation that leaves Java callbacks retained, cleanup that omits pre-login requests, and secondary-DC authorization retry after already completing the Java callback. Packet-count limits, active-request limits, and the opt-in download budget do not bound the total retained backlog in bytes. Current socket code already preserves partial writes, retries rejected RPC batches, and restores unsent ACKs; those protections must be preserved.

## Production reachability

| Boundary | Source evidence | Interpretation |
| --- | --- | --- |
| Application startup | [`NativeLoader.initNativeLibs`](../../TMessagesProj/src/main/java/org/telegram/messenger/NativeLoader.java#L87) calls [`RustEventDispatcher.ensureInitialized`](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt#L28), which loads `rustgram_core` | The Rust shared library is part of application startup. |
| Native registration | Rust [`JNI_OnLoad`](../../rustgram-core/src/lib.rs#L740) calls [`register_tgnet_natives`](../../rustgram-core/src/tgnet/jni_bridge.rs#L1382); the registration table binds `org/telegram/tgnet/ConnectionsManager` and `NativeByteBuffer` natives | Java tgnet natives enter `rustgram-core/src/tgnet`, not the standalone auxiliary engine. Registration failure makes library initialization fail. |
| Legacy exclusion | [`TMessagesProj/jni/CMakeLists.txt`](../../TMessagesProj/jni/CMakeLists.txt#L172) builds `utilities.cpp` and omits `jni.c`, `TgNetWrapper.cpp`, and legacy tgnet sources. [`utilities.cpp::JNI_OnLoad`](../../TMessagesProj/jni/utilities.cpp#L22) registers video, FFmpeg, and VoIP | The presence of C++ tgnet source files does not establish an active legacy RPC bridge. |
| Download caller | [`FileLoadOperation`](../../TMessagesProj/src/main/java/org/telegram/messenger/FileLoadOperation.java#L2541) sends via Java `ConnectionsManager`; it also uses [`recommendFilePolicy`](../../TMessagesProj/src/main/java/org/telegram/messenger/FileLoadOperation.java#L898) and explicitly opts into the download budget near line 2461 | The live Java download path uses tgnet. A Rust policy helper is not the Rust parallel downloader. |
| Upload caller | [`FileUploadOperation`](../../TMessagesProj/src/main/java/org/telegram/messenger/FileUploadOperation.java#L618) sends through Java `ConnectionsManager` | Upload requests use the same JNI/actor/socket route. Preserve concurrent upload work. |
| Auxiliary engine reachability | [`ConnectionsManager.checkConnection`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L667) and [`FileLoader.onNetworkChanged`](../../TMessagesProj/src/main/java/org/telegram/messenger/FileLoader.java#L416) call dispatcher `notifyNetworkChanged`; Rust [`on_network_changed`](../../rustgram-core/src/lib.rs#L282) uses lazy [`get_mtproto`](../../rustgram-core/src/lib.rs#L116) | Auxiliary connection-state notifications are reachable even without auxiliary RPC use. |
| Optional RPC/download exports | Rust [`send_mtproto_request`](../../rustgram-core/src/lib.rs#L287), `set_dc_auth_key`, and [`start_parallel_dc_download`](../../rustgram-core/src/lib.rs#L395) have generated Kotlin bindings, but no application call sites were found for those networking exports | Treat their request transport as optional/exported. Generated bindings alone are not evidence of a live caller. Recheck callers after changes. |

```mermaid
flowchart TD
    A[Java ConnectionsManager / stageQueue] --> B[NativeByteBuffer serialization]
    B --> C[JNI cm_send_request: owned bytes]
    C --> D[Per-account tgnet actor]
    D --> E[Connection send_packet / bounded packet queue]
    E --> F[Tokio socket task / transport / TCP]
    F --> G[Tagged socket events / actor]
    G --> H[Decrypt / session / TL / RPC matching]
    H --> I[Direct JNI ConnectionsManager callbacks]
    I --> J[Java stageQueue / controllers]
    N[Java network-change hooks] --> O[Auxiliary MtprotoEngine]
    X[Optional UniFFI RPC and downloader exports] -.-> O
    O --> Q[runtime emit_event]
    Q --> R[RustEventDispatcher onEventBatch]
    R --> S[Android UI queue / NotificationCenter]
```

The lower event route also serves other Rust features. It is not the return path for production tgnet RPC completion. The auxiliary engine has separate endpoint, authorization-key, pending-request, and generation state; this review found no automatic transfer of tgnet authorization keys into it.

## Request, buffer, and callback ownership

1. [`ConnectionsManager.sendRequest`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L419) allocates a token and posts a runnable to `Utilities.stageQueue`. `sendRequestSync` skips that post but still uses `sendRequestInternal`. A token returned to a caller does not prove Rust admission or socket acceptance.
2. [`sendRequestInternal`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L427) allocates a native buffer from `object.getObjectSize()`, serializes TL, frees the object's resources, and stores closures/delegates in [`requestCallbacks`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L529) before calling JNI. There is no admission budget before those allocations. The callback closure still captures the request for response deserialization.
3. [`jni_bridge::cm_send_request`](../../rustgram-core/src/tgnet/jni_bridge.rs#L262) reconstructs `PooledBuffer` ownership with `from_raw`, copies its bytes into a `Vec`, and returns the pooled request buffer on scope exit. The actor command owns the copied bytes. A null address becomes an empty payload; non-null addresses are trusted native handles, not validated arbitrary pointers. This is an in-process ownership boundary.
4. [`ConnectionsManagerHandle::send_cmd`](../../rustgram-core/src/tgnet/manager.rs#L302) tries the bounded channel, then spawns a waiting task for each full-channel result. The per-account [`ConnectionsManagerActor`](../../rustgram-core/src/tgnet/manager.rs#L609) owns the mutable DCs, requests, sessions, GUID indexes, and pending DNS replies. [`handle_cmd`](../../rustgram-core/src/tgnet/manager.rs#L881) converts raw Java bytes into a `RequestCallback::Java` request.
5. [`enqueue_request`](../../rustgram-core/src/tgnet/manager.rs#L3576) checks a cancellation tombstone, wraps the payload, then appends it to `waiting_login_requests` or `requests_queue`. [`Request`](../../rustgram-core/src/tgnet/request.rs#L287) owns the payload and metadata. Wrapper/compression paths can retain original bytes alongside serialized or compressed copies; account for all retained copies when designing a budget.
6. [`process_request_queue`](../../rustgram-core/src/tgnet/manager.rs#L3745) gates dispatch on network, DC authorization, connection state, class concurrency, flood waits, and download budget. [`send_batch_to_connection`](../../rustgram-core/src/tgnet/manager.rs#L4451) creates encrypted packets and treats the boolean from [`Connection::send_packet`](../../rustgram-core/src/tgnet/connection.rs#L371) as queue acceptance. On rejection it resets only unsent RPCs' dispatch state and restores pending ACKs. Accepted packets remain bound to their connection token.
7. [`run_connection_task`](../../rustgram-core/src/tgnet/connection.rs#L431) owns the socket, transport decoder, outbound receiver, cancellation receiver, and partially written bytes. It multiplexes reads, writes, and cancellation. Events are tagged by DC, connection class/number, and, for lifecycle/packet/QuickAck/DNS events, generation. [`handle_socket_event`](../../rustgram-core/src/tgnet/manager.rs#L1735) rejects stale generations before applying those events.
8. The inbound actor path validates encryption and session identity, parses TL, matches `rpc_result.req_msg_id` through `responds_to_message_id`, and applies RPC retry/error policy in [`handle_rpc_result`](../../rustgram-core/src/tgnet/manager.rs#L2990). Java completion uses [`AndroidConnectionsManagerDelegate::on_request_complete`](../../rustgram-core/src/tgnet/jni_bridge.rs#L1029): it exposes a response pointer only during the synchronous Java callback and reuses that buffer afterward, including when JNI delivery fails. Java marks the wrapper `reused = true`, deserializes synchronously, then posts the resulting Java object to the stage queue. Do not retain the native pointer or direct buffer across that callback.
9. Java [`onRequestComplete`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L577) removes the token entry before invoking the stored delegate; [`onRequestClear`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L557) removes it on native clear/cancellation notification. QuickAck and write callbacks look up an existing entry without removing it. Rust removal of a `Request` does not by itself remove the Java entry.

Unparsed update delivery has the same synchronous buffer boundary: Rust calls the delegate directly; Java [`onUnparsedMessageReceived`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L841) deserializes and posts `MessagesController.processUpdates` to the stage queue. Java [`onConnectionStateChanged`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L873) is a separate tgnet state callback.

## Bounds and backpressure inventory

| Retention point | Existing limit or behavior | Remaining gap / consequence |
| --- | --- | --- |
| Java stage queue and callback registry | [`DispatchQueue.postRunnable`](../../TMessagesProj/src/main/java/org/telegram/messenger/DispatchQueue.java) posts to an Android Handler; callbacks use `ConcurrentHashMap` | No network-specific count/byte admission cap was found before posted work, serialization, or callback retention. |
| Actor command channel | [`ACTOR_CMD_CAPACITY = 1024`](../../rustgram-core/src/tgnet/manager.rs#L254) | A full channel spawns uncapped waiting tasks, each retaining its command and payload. Closed-channel errors are discarded. |
| Actor socket-event channel | [`ACTOR_SOCK_CAPACITY = 1024`](../../rustgram-core/src/tgnet/manager.rs#L255) | Count bounded, not a shared byte budget; packet events retain buffers. Socket tasks can wait while holding their current event. |
| Actor request storage | [`waiting_login_requests`, `requests_queue`, `running_requests`](../../rustgram-core/src/tgnet/manager.rs#L614) | No total admitted-request count or byte ceiling. Offline, pre-login, unauthorized-DC, flood-wait, and challenge gates can retain work. |
| Active requests | [`Class constants`](../../rustgram-core/src/tgnet/manager.rs#L51): 480 general, 48 download cancellations, 64 premium downloads, 32 ordinary downloads, and 30 uploads; `process_request_queue` applies them alongside budget/gate rules | Scheduling limits only. They do not reject or bound the waiting queues or overflow tasks. |
| Opt-in download budget | [`DownloadRequestBudget`](../../rustgram-core/src/tgnet/defines.rs#L135) uses 2 MiB ordinary / 16 MiB premium per `(dc, small)` bucket. Java supplies a nonzero size only for flagged file download requests | Limits scheduled expected response bytes for participating downloads. It is not a total heap, upload, serialized-request, or generic-RPC budget; live call segments do not opt in. |
| Socket outbound queue | [`OUTBOUND_QUEUE_CAPACITY = 256`](../../rustgram-core/src/tgnet/connection.rs#L136); `send_packet` returns false on full/closed | Bounded packet count, with no byte admission bound or universal outgoing-payload ceiling at this boundary. RPC batching handles rejection; some control sends do not. |
| Socket write coalescing | At most 16 packets, with a [`256 KiB threshold`](../../rustgram-core/src/tgnet/connection.rs#L630) checked before appending another packet | This is a batching threshold, not a strict maximum: the first packet or final appended packet can exceed it. Partial write bytes remain owned until consumed. |
| Inbound transport | [`TransportState` frame-length checks](../../rustgram-core/src/tgnet/transport.rs#L374) reject zero/oversized frames above 2 MiB | Per-frame bound, not total event/request/decoded-object retention. |
| TL / gzip | [`MAX_DESERIALIZE_DEPTH = 16`](../../rustgram-core/src/tgnet/defines.rs#L8); vector/body bounds; [`TlGzipPacked::decompress`](../../rustgram-core/src/tgnet/mtproto_scheme.rs#L1081) reads at most `max_bytes + 1`, then rejects over-limit output; manager call sites use 16 MiB | Bounds individual parsing/decompression. Expanded buffers and downstream Java objects still need aggregate accounting. |
| Buffer pool | [`BuffersStorage`](../../rustgram-core/src/tgnet/buffers.rs#L513) has finite per-size bucket limits and discards non-poolable/large buffers on reuse | Limits cached free buffers, not live outstanding allocations or retained request copies. |
| Side indexes | GUID maps, QuickAck map, ACK IDs, processed-session IDs, proxy-check queue, pending DNS maps | Not all have independent count/byte bounds or terminal cleanup on every path. Include them in lifecycle accounting; do not assume the bounded transport channels cover them. |
| UniFFI event delivery | [`runtime::emit_event`](../../rustgram-core/src/runtime.rs#L153) spawns per event, appends to a `Vec`, waits 4 ms, then delivers a whole batch | No task, queue, batch-count, payload-byte, or UI-backlog bound. `Vec::with_capacity(64)` is an initial allocation, not a cap. |

An explicit Rust-source search for `unbounded_channel`, `unbounded(`, crossbeam, standard-library mpsc, and futures channels found no matches. That result does **not** establish bounded memory: the overflow tasks, request vectors, maps, and Android queues above retain work outside bounded channels.

## Cancellation, cleanup, retries, and reconnects

[`cancelRequest`](../../TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java#L624) posts cancellation, optionally installing an `onCancelled` runnable, then calls native cancellation. [`cancel_request_internal`](../../rustgram-core/src/tgnet/manager.rs#L4988) removes queued/pre-login requests; marks running requests cancelled; removes ordinary running requests; and optionally queues `rpc_drop_answer`. With `LISTEN_AFTER_CANCEL`, it retains the running request to accept a late result. These branches do not call the native clear delegate.

Cancellation before actor admission is handled only partially. Unknown tokens receive tombstones only while the actor is `WaitingForNetwork`. A later cancellation clears all tombstones when connected, or when the set already exceeds 5000 entries. Admission consumes a tombstone by returning without callback cleanup. Since full-channel commands are handed to independently scheduled tasks, enqueue order is not a guaranteed send/cancel ordering boundary.

[`clean_up`](../../rustgram-core/src/tgnet/manager.rs#L5081) drains queued/running requests for the target DC, preserving `WITHOUT_LOGIN` work, completes affected Java requests with an error, clears QuickAck state, recreates sessions, optionally clears keys, and resets user state for full cleanup. It omits `waiting_login_requests`. [`set_user_id`](../../rustgram-core/src/tgnet/manager.rs#L5145) later moves all of that vector into the dispatch queue when a nonzero user is installed.

Retry policy is stateful, rather than one universal lifetime deadline. Generic dispatch timeout checks use 8 seconds and other classes 30 seconds; a request still bound to the same live connection token is skipped rather than immediately resent. Download retries count dispatched attempts, with limits of 12, or 20 for `FORCE_DOWNLOAD`, subject to flood-wait exceptions. Server errors, flood waits, migration, temporary-key binding, captcha, and integrity checks can retain a request for later processing. General requests have no common absolute deadline spanning queueing, offline time, authorization, challenges, and reconnects. See [`handle_rpc_result`](../../rustgram-core/src/tgnet/manager.rs#L3091) and [`process_request_queue`](../../rustgram-core/src/tgnet/manager.rs#L3919).

[`on_connection_closed`](../../rustgram-core/src/tgnet/manager.rs#L1996) marks an active handshake for restart after reconnect. [`on_connection_connected`](../../rustgram-core/src/tgnet/manager.rs#L1823) restarts it when `need_resend_on_connect` is set. Reconnect logic rotates addresses/ports and uses delays capped at 400 ms on some failures and 1 second for generic connections; periodic processing uses the actor's one-second tick. These are reconnect scheduling delays, not a measured recovery guarantee or a request lifetime bound. New connections/suspension advance generations, and stale tagged lifecycle/packet events are rejected.

The current actor loop services commands, socket replies, and timers with bounded drain batches. Current socket code uses `emit_cancelable` for important delivery, including an already-observed cancellation check; disconnect emission waits through actor congestion. Byte counters use lossy `try_emit`, so congestion can lose telemetry without losing the corresponding packet/lifecycle event. Preserve this distinction.

## Authentication and serialization boundaries

| Boundary | Guards observed in source | Review limit |
| --- | --- | --- |
| RSA / DH exchange | [`HandshakeStateMachine`](../../rustgram-core/src/tgnet/handshake.rs#L481) selects known RSA fingerprints, checks nonces and encrypted-answer hashes, and validates the 2048-bit safe prime, generator, and `g_a` | Source review, not a cryptographic proof or live handshake test. CDN keys have their own configured key path. |
| DH completion | [`on_server_dh_answer`](../../rustgram-core/src/tgnet/handshake.rs#L745) checks both nonces and the appropriate new-nonce hash for Ok/Retry/Fail; non-Ok answers restart | Retry/Fail are not accepted as successful key installation. |
| Key selection / binding | [`Datacenter::get_auth_key`](../../rustgram-core/src/tgnet/datacenter.rs#L619) distinguishes permanent, temporary, media, and pending temporary keys; pending keys support binding; `on_handshake_complete` installs completion state | Do not conflate a DC's transport key with user authorization or with the auxiliary engine's key map. |
| Encrypted packet | [`decrypt_server_response`](../../rustgram-core/src/tgnet/datacenter.rs#L742) checks 256-byte auth-key length, packet key ID, AES structure, declared payload length, padding in `12..=1024`, and the MTProto message hash | A failed decrypt reconnects; the manager then separately checks the session ID before TL dispatch. This does not establish every MTProto freshness/replay invariant. |
| Session and duplicates | [`on_connection_data_received`](../../rustgram-core/src/tgnet/manager.rs#L2266) checks session ID and duplicate status; [`ConnectionSession`](../../rustgram-core/src/tgnet/session.rs#L68) rejects even IDs, tracks a sliding processed-ID window, and clears it on session recreation | Top-level unparsed delivery misses the processed-ID insertion; see N5. Salt/time/sequence consistency deserves a separate specification review. |
| TL structure | [`read_vector_count`](../../rustgram-core/src/tgnet/api_scheme.rs#L8) validates vector magic, nonnegative counts, and minimum item bytes against remaining input; TL readers check bounds/depth/body sizes and trailing bytes | Raw API RPC payloads are ultimately decoded by Java. Native frame/depth guards do not prove every Java TL deserializer is safe. |
| Handshake body | The manager sets the buffer limit to the declared unencrypted body end before parsing, excluding transport padding | Preserve `unencrypted_handshake_cannot_consume_transport_padding`. |
| gzip | Manager call sites bound expansion to 16 MiB; `decompress` detects an extra output byte before accepting | Per-call bound. Reject malformed/truncated data without losing terminal request ownership. |
| JNI callback | [`with_jni_env`](../../rustgram-core/src/tgnet/jni_bridge.rs#L133) obtains cached IDs and a daemon-thread environment; callback code uses local frames where needed | Many errors are discarded. Response buffers are still reclaimed after completion delivery attempts; callback success and Java token removal are separate concerns. |

No auth keys, proxy credentials, message bodies, or user data were extracted as audit evidence.

## Actual event consumers and auxiliary behavior

[`runtime.rs`](../../rustgram-core/src/runtime.rs#L153) is the event implementation; there is no `events.rs` in this path. `emit_event` creates a task per event, appends to the global queue, schedules a 4 ms flush, takes the entire vector, and calls `on_event_batch` while holding the callback mutex. A slow callback can leave subsequent batches waiting with their contents retained. Callback absence or runtime initialization failure can also discard notifications; there is no terminal-event acknowledgement protocol here.

The actual consumer is [`RustEventDispatcher.onEventBatch`](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt#L77). It posts each batch to the Android UI queue and processes all its events in one runnable:

| ID | Consumer action |
| --- | --- |
| 1001 | `NotificationCenter.chatSearchResultsAvailable` |
| 1002 | Map auxiliary engine status to a `didUpdateConnectionState` notification |
| 1003 | Trigger Rust get-difference handling and `dialogsNeedReload` |
| 1004 | Trigger channel-difference handling |
| 1005 | `fileLoaded` |
| 1006 | `fileLoadProgressChanged` |
| 1007 | `fileLoadFailed` |
| Other positive IDs | Forward to `NotificationCenter` with numeric args and payload |

ID 1002 does not update Java `ConnectionsManager.connectionState`; its direct tgnet callback does that separately. Check observer behavior before treating overlapping auxiliary and tgnet state notifications as a confirmed UI defect.

The auxiliary [`MtprotoEngine`](../../rustgram-core/src/mtproto.rs#L520) has its own pending vector and spawns work for exported requests. Current working-tree code includes a 15-second `RequestLifetime`, cancellation, and generation-aware reconnect handling. A deadline limits individual lifetime; it does not impose count/byte admission on simultaneous callers. Do not report the earlier, already-changed lifetime/reconnect behavior as a current defect.

[`ParallelFileLoader::start_parallel_dc_download`](../../rustgram-core/src/file_loader.rs#L270) limits concurrent chunks within a transfer. That does not imply a global limit across transfers or establish application use of the export. Java policy and chunk/resume helper wrappers are present, while the production `FileLoadOperation` network requests still use tgnet. Reinspect helper callers and current file-loader edits before expanding this audit into file persistence or transfer correctness.

## Prioritized source findings

Priorities are remediation order: **P1** means a production lifetime, memory, or identity-boundary defect; **P2** means a narrower reliability or resource-pressure defect. They are not CVSS ratings. All entries are source findings, not reproduced incidents.

### N1 — P1: bounded channels do not bound admission or command order

**Evidence:** [`send_cmd`](../../rustgram-core/src/tgnet/manager.rs#L302) spawns one `tx.send(cmd).await` task per full channel; [`enqueue_request`](../../rustgram-core/src/tgnet/manager.rs#L3588) unconditionally appends to waiting vectors. Java allocates and retains callbacks before JNI admission. There is no shared count/byte permit covering these owners.

**Effect:** prolonged offline/pre-login/authorization waits or producers faster than the actor can grow retained tasks, request bytes, and Java closures without a fixed ceiling. Independently scheduled overflow tasks also weaken send/cancel ordering. An unknown cancellation while connected leaves no tombstone; a later request can therefore outlive that cancellation. The source establishes a possible ordering failure, not a measured race frequency.

**Direction:** reserve per-account and process-wide count/byte capacity before expensive copies, carry the permit through the full request lifetime, and make saturation return a defined outcome. Preserve logical command ordering or make cancellation/admission ordering explicit with tokens and account epochs. Cover V01 and V02.

### N2 — P1: cancellation does not release Java callback ownership

**Evidence:** [`cancel_request_internal`](../../rustgram-core/src/tgnet/manager.rs#L4988) removes native requests without invoking `on_request_clear`. Source search finds that delegate method only in its trait declaration and JNI implementation, with no actor call. `Request` has no `Drop` implementation that delivers it; `on_cancel_done` is not invoked. Java only removes entries through `onRequestComplete`/`onRequestClear`.

**Effect:** ordinary cancellation can leave request closures and `onCancelled` handlers retained indefinitely, and the cancellation completion runnable is not delivered. Consuming a pre-admission tombstone also returns without Java cleanup. `LISTEN_AFTER_CANCEL` additionally retains native payloads: the running scan skips cancelled requests unless `do_not_clear_on_drop` has been set and its timer has expired. That flag/timer is set only for a matching `rpc_answer_dropped_running` response near [`handle_rpc_result`](../../rustgram-core/src/tgnet/manager.rs#L3288); cancellation without server notification or without that response has no general expiry.

**Direction:** centralize terminal request handling so every owner and index is released once. Define the late-listener contract explicitly, including a bounded grace period independent of remote cooperation. Cover V02 and V03.

### N3 — P1: cleanup omits pre-login requests

**Evidence:** [`clean_up`](../../rustgram-core/src/tgnet/manager.rs#L5084) drains only `requests_queue` and `running_requests`; [`set_user_id`](../../rustgram-core/src/tgnet/manager.rs#L5164) moves all retained `waiting_login_requests` into the queue on a later nonzero login.

**Effect:** full cleanup does not terminate all pre-login request/callback ownership. Work submitted before cleanup can become eligible under a later authenticated identity in the same account slot. The stale-work path is confirmed; cross-user data disclosure or a specific harmful RPC was not demonstrated.

**Direction:** apply cleanup policy to every lifetime owner, including delayed commands and pre-login work. Bind admission and callbacks to an account epoch so late work from a prior identity cannot re-enter. Preserve intentionally allowed `WITHOUT_LOGIN` operations under an explicit policy. Cover V04.

### N4 — P1: secondary-DC 401 completes Java before deciding to retry

**Evidence:** [`handle_rpc_result`](../../rustgram-core/src/tgnet/manager.rs#L3203) delivers a terminal Java error and sets `completed_sent`; only afterward, near line 3261, the secondary-DC 401 branch sets `discard_response = true`, resets retry state, and clears that DC's authorization. The discard path near line 3367 retains the request for retry. Java `onRequestComplete` already removed its callback entry.

**Effect:** native retry can proceed after the caller has observed failure. A later successful response has no registered Java completion delegate. The native and Java sides disagree about whether the request is terminal.

**Direction:** classify authorization recovery before terminal callback delivery. Either retry while retaining the callback or finish and release the request; do not do both. Cover V05.

### N5 — P2: top-level unparsed updates bypass duplicate-window insertion

**Evidence:** after the duplicate check, [`on_connection_data_received`](../../rustgram-core/src/tgnet/manager.rs#L2308) forwards `ParsedMtprotoObject::Unparsed` to Java without calling `add_processed_message_id`. The parsed-object branch inserts it. Container processing inserts each inner ID after either raw or parsed handling near line 2682.

**Effect:** repeated delivery of a valid authenticated top-level update with an ID absent from the processed window can reach Java repeatedly, causing duplicate parsing/dispatch. Downstream controller deduplication may reduce semantic effects; this is not an authentication bypass, and container-inner handling already has the insertion.

**Direction:** record accepted top-level updates consistently with parsed/container messages, with an explicit rule for parse or delegate failures. Cover V06.

### N6 — P2: per-account DNS tokens collide in a global routing map

**Evidence:** every actor initializes `next_host_resolve_token = 1` and increments it in [`handle_socket_event`](../../rustgram-core/src/tgnet/manager.rs#L1777). [`get_host_by_name`](../../rustgram-core/src/tgnet/jni_bridge.rs#L908) stores `(token -> account)` in one global map. [`cm_on_host_name_resolved`](../../rustgram-core/src/tgnet/jni_bridge.rs#L647) removes by token alone and routes missing entries to account 0.

**Effect:** concurrent accounts can overwrite routing entries or route late replies to the wrong actor. The actor checks the expected hostname, but removes the pending entry before that check; this does not repair the namespace collision. Socket DNS waits/fallbacks do not by themselves remove actor/JNI pending-map entries when a Java result never arrives; the actor map is removed on the resolution command path.

**Direction:** use a globally unique opaque token associated with account and generation, reject unknown replies, and release routing state on timeout, cancellation, failed callback delivery, and account cleanup. Cover V07. No DNS manipulation or live proxy test was performed.

### N7 — P2: event batching leaves task, payload, and UI backlog uncapped

**Evidence:** [`emit_event`](../../rustgram-core/src/runtime.rs#L153) has a task-per-event overflow surface, uncapped vector, uncapped flush size, and callback-mutex retention during delivery. [`onEventBatch`](../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt#L77) posts whole batches without UI admission/coalescing. Application network hooks reach ID 1002; other IDs have separate feature/export reachability.

**Effect:** a burst or slow callback/UI consumer can retain large event backlogs and create long UI runnables. A 4 ms flush delay and initial capacity of 64 do not impose bounds.

**Direction:** budget pending events and bytes through UI consumption; cap batch size/work; coalesce replaceable state/progress events while preserving required order and terminal events. Avoid holding registration state across external callback execution. Cover V08.

### N8 — P2: control/handshake sends ignore queue rejection

**Evidence:** [`begin_handshake`](../../rustgram-core/src/tgnet/manager.rs#L1709) advances handshake state and ignores `send_packet`'s result. [`send_raw_single_control_message`](../../rustgram-core/src/tgnet/manager.rs#L4593) also ignores rejection. This differs from the current RPC/ACK batch rollback. An active handshake suppresses a fresh begin in [`on_periodic_tick`](../../rustgram-core/src/tgnet/manager.rs#L1443); reconnect marks it for restart, but no general handshake-progress deadline was found.

**Effect:** a full/closed queue can discard a control packet without recording a retry obligation. A stalled handshake on a socket that stays connected is a source-supported liveness candidate; its duration/recovery has not been reproduced. Existing reconnect restart handling means it is incorrect to claim handshakes are never resent.

**Direction:** make control-send acceptance explicit and retain/retry the required protocol action, or restart within a bounded progress deadline. Preserve current RPC/ACK acceptance behavior. Cover V09.

## Questions requiring further verification

- **JNI failure outcomes:** completion JNI/local-frame errors are discarded, and no `exception_clear` path was found in the bridge. Determine whether an injected Java exception leaves a worker thread with a pending exception, and what terminal cleanup/recovery should follow failed delivery. Do not report a response-buffer leak: `on_request_complete` unconditionally returns a non-null raw response buffer after the attempt.
- **Deadline policy:** define whether offline queueing, flood waits, integrity/captcha callbacks, authorization export/import, and retained late listeners have maximum lifetimes. The lack of a universal deadline is established; acceptable deadlines and caller semantics need product decisions.
- **MTProto receive invariants:** separately review message freshness, sequence-number rules, salt validity, and old-window recovery against the supported protocol. Existing key/hash/session checks and N5 do not settle all replay requirements.
- **Event semantics:** confirm which observers use auxiliary ID 1002's supplied state versus querying Java `getConnectionState`; review IDs 1005–1007 against actual file-operation identifiers before treating optional loader events as production completion events.
- **Side-state retention:** quantify QuickAck entries after missing ACKs, processed-session IDs, pending confirmations, proxy-check queue growth, and abandoned DNS entries. Their containers have no general admission budget, but each needs its own production trigger and cleanup trace before another prioritized finding is added.

## Required invariants for follow-up implementation

| ID | Invariant |
| --- | --- |
| I1 | Admission bounds both request count and retained bytes per account and process, including Java queued work/callbacks, command overflow, pre-login/waiting/running requests, payload copies, packets, and events. Every owner carries/releases its share of the budget; allocation cannot bypass it through a task spawn. |
| I2 | Every accepted token has one defined terminal outcome and releases native payloads, Java callbacks, GUID/QuickAck indexes, DNS state, and permits exactly once. Late-listener behavior is explicit and expires without needing a server response. |
| I3 | Cancellation cannot be undone by delayed admission, queue overflow, reconnect, or cleanup. Tombstones/ordering state remain bounded without silently reviving live tokens. |
| I4 | Account/DC cleanup examines all request owners and invalidates the prior identity epoch. Delayed commands and responses cannot attach old work to a new login. |
| I5 | Retry decisions precede terminal callbacks. A request marked terminal is neither resent nor allowed to deliver another terminal result. |
| I6 | Socket queue acceptance is transactional for RPCs, ACKs, handshake actions, and controls. Rejected work retains a retry/terminal obligation; accepted bytes are not duplicated when later packets are rejected. |
| I7 | Partial writes retain the exact unwritten suffix while reads/cancellation remain serviceable. Reconnect generations isolate old tasks/events from current sessions. |
| I8 | Key, hash, nonce, session, frame/body, depth, vector, and decompression checks precede dispatch. Accepted message IDs enter the appropriate duplicate window consistently. Borrowed JNI pointers never escape synchronous callbacks. |
| I9 | Event task/queue/batch/UI retention has explicit count/byte/work bounds. Coalescing preserves terminal delivery and account/generation order; slow consumers cannot create uncapped waiting tasks. |
| I10 | DNS routing tokens are globally unambiguous, tied to account/generation, and cleaned on every resolution or abandonment path. Unknown tokens never default to another account. |

## Existing regression coverage inspected, not executed

| Area | Source tests observed |
| --- | --- |
| Socket cancellation/lifecycle | [`connection.rs`](../../rustgram-core/src/tgnet/connection.rs#L971): `already_observed_cancellation_prevents_more_events`, `disconnected_event_survives_actor_queue_congestion_and_remains_cancelable` |
| Partial writes and backpressure | [`connection.rs`](../../rustgram-core/src/tgnet/connection.rs#L1035): `queued_upload_bytes_survive_interleaved_reads`, `reply_is_received_while_large_upload_is_backpressured`; SOCKS timeout/version cases are also present |
| RPC queue acceptance | [`manager.rs`](../../rustgram-core/src/tgnet/manager.rs#L5648): `saturated_rpc_batches_retry_without_reconnecting_or_repeating_accepted_packets` |
| ACK ownership | [`manager.rs`](../../rustgram-core/src/tgnet/manager.rs#L5729): `saturated_outbound_queue_preserves_acks_until_the_retry_is_accepted`, `closed_outbound_queue_preserves_acks_for_a_new_writer`, `a_missing_auth_key_does_not_drop_pending_acks` |
| Handshake framing | [`manager.rs`](../../rustgram-core/src/tgnet/manager.rs#L5695): `unencrypted_handshake_cannot_consume_transport_padding` |
| Transport framing | [`transport.rs`](../../rustgram-core/src/tgnet/transport.rs#L645): malformed TLS hello, every TLS fragmentation boundary, ordered fragmented packets/QuickAcks, zero/oversized frame rejection |
| Session reset | [`session.rs`](../../rustgram-core/src/tgnet/session.rs#L126): `new_session_clears_the_previous_duplicate_window` |
| Persisted/incoming keys | [`datacenter.rs`](../../rustgram-core/src/tgnet/datacenter.rs#L1008): malformed persisted keys, truncated temporary keys, and invalid keys that must not panic/mutate incoming packets |
| Broader components | [`tgnet/mod.rs`](../../rustgram-core/src/tgnet/mod.rs#L72) contains buffer/pool, download-budget, serialization, transport/session, loopback socket, handshake/DC persistence, and manager lifecycle tests |

The presence of these tests is evidence of intended coverage only. This audit makes no pass/fail claim and does not replace integration coverage across Java/JNI/native lifetimes.

## Proposed verification, pending authorization

Use deterministic actor/socket/JNI fixtures and synthetic keys/data. Local execution and live account/bot activity were outside this task's authorization.

| ID | Scenario and observable assertion | Findings / invariants |
| --- | --- | --- |
| V01 | Hold an account offline/pre-login, saturate commands, and submit varying payload sizes through an admission fixture. Assert fixed maxima for retained commands/tasks/requests/bytes and an explicit saturation result before extra serialization/callback retention. After drain/cleanup, permits and payloads return to baseline. | N1; I1 |
| V02 | Cancel before admission, in queued/pre-login/running states, by GUID, and during forced command overflow/reordering. Observe real Java callback-map size and `onCancelled`, not only Rust vector length. Assert one defined terminal outcome, no later send, and released indexes/budget. | N1/N2; I2/I3 |
| V03 | Cancel `LISTEN_AFTER_CANCEL` with `notifyServer` both false/true; cover no answer, each drop-answer variant, late success/error, repeated cancellation, and grace-period expiry using a controlled clock. Assert bounded retention and the documented callback contract. | N2; I2/I3 |
| V04 | Queue login-required work before login, perform full/targeted cleanup, then install a different synthetic identity in the same slot. Include delayed overflow commands and stale responses. Assert forbidden prior-epoch work is never dispatched and Java callbacks are released. | N3; I2/I4 |
| V05 | Feed a matched secondary-DC 401, complete authorization recovery, then feed success. Assert the chosen policy: one final callback after retry, or one terminal error with no retry. Include primary-DC logout and password-needed branches. | N4; I5 |
| V06 | Deliver the same authenticated top-level raw update twice, then repeat with parsed/container/gzip forms and session recreation. Count Java update calls and buffer releases; assert accepted IDs are consistently deduplicated without blocking legitimate new-session traffic. | N5; I8 |
| V07 | Start same/different-host DNS resolution in two nonzero accounts whose local token counters match. Complete in both orders; add timeout, cancellation, missing/duplicate callback, and stale generation. Assert exact account/host routing, no account-0 fallback, and empty pending maps. | N6; I10 |
| V08 | Hold a callback and the UI consumer while emitting large event bursts/payloads. Assert task/byte/queue/batch maxima, bounded UI work, coalesced state/progress, and ordered terminal events; cover callback removal/replacement. | N7; I1/I9 |
| V09 | Saturate or close the outbound queue at each handshake/control step, then drain it without forcing an unrelated disconnect. Assert the action is retried or the handshake terminates/restarts within its progress deadline. Keep existing RPC/ACK rollback assertions. | N8; I6 |
| V10 | Combine partial writes, replies, cancellation, congested lifecycle delivery, and reconnect generation changes. Assert exact accepted-byte order, no duplicated accepted packets, prompt task cancellation, and rejection of stale events. | Existing regression protection; I6/I7 |
| V11 | Feed malformed key lengths/IDs, hashes, nonces, DH outcomes, sessions, frame/body lengths, vector counts, TL nesting, truncated gzip, and expansion beyond the cap. Assert rejection without callbacks for unauthenticated data, panic, excess allocation, or leaked request ownership. | I8 |
| V12 | Inject JNI attach/local-reference/Java-callback failures and indefinitely delayed authorization/challenge responses. Assert the defined terminal/deadline policy, exception handling, Java token cleanup, response-buffer return, and released budget. | Open questions; I2/I5/I8 |

Implementation follow-up should begin with admission and terminal ownership, then account cleanup and retry ordering, while retaining existing socket/ACK fixes. Recheck the working tree and application callers before using this document as a current defect list.
