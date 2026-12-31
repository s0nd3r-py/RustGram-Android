# Changelog

All notable project maintenance is recorded here. App version 0.1.0, Rust core
version 0.3.0 and CI build numbers are separate identifiers; an Unreleased entry
is not a claim that a binary has already been published or tested on a device.

## [Unreleased]

### RustGram 0.2.8 — Notifications, upstream 11.8.0 fixes & media hardening — 2026-12-31

- **Push notifications & FCM reliability**:
  - Replaced shared static `CountDownLatch` in `PushListenerController` with a per-call latch bounded to 8 seconds off the main/stage threads.
  - Parsed 64-bit string `user_id` values with `Long.parseLong` (guarded against `NumberFormatException`) instead of truncating via `Utilities.parseInt`.
  - Fixed inverted `unregistedPush()` guard in `MessagesController` (`!TextUtils.isEmpty(SharedConfig.pushString)`).
  - Hardened `registerForPush` with generation checks, current `pushType`/`pushString` validation, `SharedConfig` persistence, exponential FCM token retry backoff, and non-permanent caching of transient Google Play Services failures.
  - Validated 256-byte `pushAuthKey` (and 8-byte `pushAuthKeyId`) in `SharedConfig`, `MessagesController`, and `PushListenerController`; malformed/corrupt persisted keys are cleared and regenerated.
  - Aligned `pushService`/`pushConnection` preferences across `ApplicationLoader`, `NotificationsService`, `ConnectionsManager`, and `NotificationsSettingsActivity` (`getNotificationsSettings(currentAccount)` and `keepAliveService` fallback).
  - Fixed background notification suppression (`isChatVisible` checks `mainInterfacePaused` and `openedTopicId`) and prevented forum topic mute overrides from poisoning the whole-dialog cache.
  - Removed tokens, auth keys, raw payloads, and dialog/topic IDs from logs; added non-secret diagnostic status logs guarded by `BuildVars.LOGS_ENABLED`.
- **Upstream sync (CherryGram 11.8.0 & Telegram Android 13.5.0 audit)**:
  - Verified bases: `TelegramMessenger/Telegram-Android` `13.4.6` (`4a0740dc`) → latest `13.5.0` (`6121048f`); `arsLan4k1390/Cherrygram` `11.7.0` (`254241cf`) → latest `11.8.0` (`04f3fb59`).
  - Ported compatible non-visual fixes: `ItemOptions` only hides status bar when `blur` is enabled, `NativeLoader` records zip extraction/load errors, `VideoEditedInfo.canAutoPlaySourceVideo()` respects `cropState == null`.
  - Updated `com.google.zxing:core` from `3.5.4` to `3.6.0` (matching Telegram Android `13.5.0`); retained pinned AGP `8.13.2`, `miuix-android:0.8.7`, `material-color-utilities:4.1.1`, `okhttp:5.4.0`, and `rhino:1.7.15` for `compileSdk 36` / `minSdk 24` compatibility.
  - Excluded CherryGram monetization (`donates/*`, `MessageMenuPro*`, Boosty), proprietary `vmprotect.cmake`, and visual layout changes to preserve RustGram's UI.
- **Media, Rust core & stability**:
  - Added bounded (16 MiB) streaming widget inflation (`inflate_widget_bytes`) and streaming `decompress_tgs_file` in `rustgram-core/src/media.rs` (tightening plain-JSON `File::take` by 1 byte so at most `MAX` additional bytes are read after the leading `{`), with bounded fallbacks in `ImageLoader` and `WidgetMedia`.
  - Added null/bounds guards in `MediaActionDrawable` and `LoginActivity`.
  - Updated plugin confirmation/reload flow, settings search, and localization (EN/RU/UK).

### Synchronization, Python startup and selected icons — 2026-12-12

- Preserve queued/failed sends, edits awaiting acknowledgement, media and random
  IDs when a full dialog snapshot replaces cached history. Keep local dialog
  previews and restore their database anchors so sending can recover after restart.
- Merge locally pending sends back into initial/reloaded visible history when a
  history response races message sending; deduplicate IDs and retain date order.
- Release synchronization flags when either dialog-reset request or database
  processing fails; reject late callbacks from an abandoned reset. Keep local
  drafts during reset and ignore older server drafts.
- Fix Python startup: Chaquopy requires an Application context, but the downloaded
  runtime supplied a ContextWrapper. Supply module assets, APK information and
  class loader through a host-attached Application facade. Version the runtime
  contract so an old installed module is offered a download of the repaired one;
  reject obsolete payloads and include startup errors in the bot log.
- Keep the selected full-color app icon intact when About/settings theme binding
  reapplies icon colors. Use it in message notifications without a chat avatar;
  retain Android's monochrome small icon and the selected notification accent.
- Add executable SQLite and JVM regressions for pending-message preservation and
  the Python Application contract. Live reconnect/send and native Python startup
  still require device verification; no connected ADB device was available.

### Calmer chat effects — 2026-12-12

- Replaced clipped, translated copies of the input field with three gentle
  opacity-only insertion effects. The native editor draws once; letters keep
  their position and the cursor, selection and hint stay unchanged. Rapid input
  preserves each earlier character's fade progress. Temporary draw spans are
  excluded from text copies and removed after completion, pause or detachment.
- Skip replacements, composing text, cluster extensions, middle-of-text edits
  and large insertions. Disabled system animations and Vanilla Mode are respected.
  Existing enabled typing selections map to the new three-style range.
- Reworked all ten outgoing edit effects to retain the full original text at
  every step, changing only a small suffix. Removed truncation, scrambling and
  reversing. Settings now explain that edits are discrete changes and cannot
  provide smooth animation on the recipient's screen.
- Kept edit pacing, server-wait handling and durable restoration. Recovery also
  recognizes pending frames from Build 132 when updating the app. Added host
  checks for monotonic fades, rapid input, native single drawing and cleanup.

### Chat effects localization correction — 2026-12-12

- Fixed `LOC_ERR:null` throughout the local Premium and chat effects screen.
  Moved its 35 English/Russian labels into `cg_strings.xml`, which the Telegram
  localization generator includes in its binary assets and stable ID namespace.
- Added CI checks for all effect labels and their resource bindings inside each
  finished APK before upload/publication; XML parsing and compilation alone did
  not catch the missing localization assets in Build 132.

### Local appearance and chat effects — 2026-12-12

- Added a dedicated RustGram settings screen with a local Premium star and custom
  emoji status in the own profile/settings header and message author badge. This
  is device-only appearance: the account subscription and Telegram server rights
  are unchanged. The screen explains the limits in Russian and English.
- Added ten insertion animations: rise, fade, pop, slide, bounce, spark, wave,
  stretch, glitch and reveal. The editor keeps its actual text, spans and IME
  state; animations stop on pause/detachment and respect disabled system motion.
- Added ten opt-in recipient-visible message edit effects: typewriter, ellipsis,
  reverse reveal, terminal, heartbeat, sparkle, orbit, focus, glitch and spotlight.
  Full text is sent first; three intermediate edits run two seconds apart, then
  the original returns. A local preview sends no messages.
- Limit outgoing effects to plain text up to 512 UTF-16 units in private chats,
  one active sequence per account and one start per 15 seconds. Skip formatted,
  linked, scheduled, paid, bot and disappearing messages. Unicode combining marks,
  surrogate pairs, emoji modifiers, flags and ZWJ families remain together.
- Persist pending original text before edits, recover on foreground, respect
  server FLOOD_WAIT across restarts, finish on pause, show the original in the
  manual editor, and cancel when a manual edit is saved. Recovery checks the server message before overwriting it
  and leaves unrelated edits from another client alone. Network/server failures
  can delay restoration until the next foreground/reconnection.
- Restored Telegram colored icon backgrounds throughout the RustGram category
  screen, using the existing settings cell and its selected-theme/Monet behavior.
- Added deterministic host tests for frames, pacing, recovery, journal failure,
  cancellation, server waits and account isolation; run them before APK builds.
- All new effects default to off and honor RustGram Vanilla Mode. App/core
  versions and existing appearance preferences remain unchanged.

### Profile banner correction — 2026-12-12

- Prevented a positive saved vertical offset from exposing an empty band above
  profile/settings banners. Wide media stays aligned to the top and retains its
  bottom fade; tall media is constrained to cover the header. The same bounds
  apply in the banner editor and preview. Saved scale/offset preferences are not
  overwritten.
- Fixed animated GIF/video banners stopping after their first loop: their decoder
  parent now follows actual window attachment and explicitly allows unlimited
  repeats. Both the profile and settings header use the same lifecycle owner.
- Stop decoding and remove the decoder parent when the banner is hidden, paused
  or detached, including when a pending decode completes. Restore playback when
  the header returns, and unregister the attachment listener before recycling or
  replacing media.
- Use light status-bar glyphs while custom profile media and its readability
  scrim are visible; collapsed/media-search/action-mode headers retain their
  existing status-bar appearance.
- Prepare the profile's legacy GIF fallback and frame bitmap on the background
  queue, bound both dimensions to 1080 pixels, and discard stale results after a
  banner change or profile destruction, matching the settings header behavior.
- Added host regression coverage for 400 loop boundaries, pause/resume,
  detach/reattach, hidden hosts, release and 80 layout combinations. The repeat
  test executes the production decoder's repeat policy and reproduces the old
  detached-parent failure. GitHub Actions runs these checks before building APKs.
- Verification limits: the supplied profile screenshot was inspected from local
  storage; no ADB device was connected for a final APK/Canvas/native-decoder check.
  CI results and APK provenance are recorded separately in docs/verification.md.

### Added

- Recovery branch/tag for pre-marathon main and a separate branch preserving the
  previous work, plus a checked-in execution/verification journal.
- Host JVM regression coverage for active pet/spoiler JNI direct-buffer exports;
  independent CI checks for Rust, JNI, Java ordering and Worker packaging.
- Worker package lockfile and developer documentation.

### Fixed

- RPCs rejected by a full outbound queue remain retryable on the same connection;
  accepted chunks are not requeued. Never-sent RPCs no longer wait for the first
  eight seconds of process uptime before becoming eligible.
- Terminal disconnect events are retained under actor queue congestion and remain
  cancelable on socket teardown.
- Unencrypted handshakes cannot consume fields from transport padding.
- Invalid persisted MTProto authentication keys are rejected before encryption
  or decryption can slice a truncated key.
- Banner download waiter ownership is synchronized across UI/background threads.
- Voice activity/avatar lookup uses the profile's account.
- A gesture on a replaced notification cannot open the replacement; detach resets
  its visibility and animations, and dimensions update after resize.
- Native output buffers reject read-only, overlapping, unaligned or undersized
  memory before mutable Rust slices are created.
- Rust Gradle/CI inputs include lockfile, TL schemas and their submodule revision.

### Performance

- Shared software bitmap blur processes contiguous rows and reuses at most 1 MiB
  of scratch per calling thread; oversized scratch is released after use.
  Pixel-equivalence, buffer/overflow, cache and concurrent-thread regressions
  plus a comparative allocation/timing benchmark run in GitHub Actions.
- Legacy GIF fallback decoding/allocation runs off the main thread with bounded
  frame dimensions and rejection of stale results.
- Settings banner animation stops when search covers it or its header is hidden.

### Security

- Versioned, hash-verified compatible wallet dependency patch and adapter lock
  updates; CI rebuilds both ARM archives and matching bindings from reviewed
  sources rather than silently retaining an old prebuilt binary.
- Updated rusqlite to 0.44 / bundled SQLite through libsqlite3-sys 0.41 and locked
  serde packages to resolve the audited core dependency findings.
- Updated Wrangler to 4.173.1; Worker tooling audit reports no known vulnerabilities
  at the recorded check. The Worker protocol and migrations did not change.

### Architecture

- Preserved Android module/vendor layout and existing features. UI stays in
  Java/Kotlin; bounded compute and network work stays in Rust.
- Host verification runs independently of native build cache hits.

## [0.1.0 — maintenance iterations before 2026-12-12]

These iterations retain the app version; commit IDs identify their source.

### Changed

- Native Telegram-style profile/activity integration, Cherrygram ProfileGiftsView
  restored from the cited upstream revision, readable light-theme header glyphs,
  missing-cache banner recovery and profile Back gestures.
- Liquid glass notifications and localized, native settings/diagnostics rows.

### Fixed

- MTProto parsing respects declared body bounds and rejects trailing typed data;
  ACK state is retained until outbound enqueue succeeds and session resets clear
  stale receive state. IO remains eligible alongside queued commands.
- Selected-tab pill follows the selected tab.

### Performance

- Reused Rust dialog-sort scratch storage and applied returned permutations in
  Java without copying the full object array.
- Added a direct PCM stereo mix/enhance JNI path with reusable state and buffers,
  preserving Kotlin fallback behavior and profile-zero integer rounding.
- Bounded profile media decode and paused inactive banner work; avoided redundant
  settings backdrop capture. Host microbenchmark details and device-test limits
  are recorded in docs/verification.md.
