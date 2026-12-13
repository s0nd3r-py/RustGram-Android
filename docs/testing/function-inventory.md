# RustGram function inventory and verification map

## Scope and evidence

Inspected on 2026-12-13 at base commit `d9a026ef6320fce6bcb1bc9a5a61887e14f5643f`, with existing uncommitted implementation, test, workflow, and documentation changes. This describes the inspected working tree; the base SHA alone does not identify those changes. Capabilities are grouped by user workflow instead of counting every inherited Telegram setting.

| Evidence level | What it establishes | Status of this inventory pass |
| --- | --- | --- |
| Static inspection | A manifest entry, navigation route, persisted preference, or implementation hook exists. Route-only and preference-only evidence is identified below. | Performed; no claim of successful execution. |
| Host / CI execution | A named harness or build ran against an identified revision/artifact with a recorded result. Doubles establish only the behavior they model. | Existing harnesses and workflow definitions inspected; no local builds/tests run and no current CI result retrieved. |
| Actual device | Observed behavior on a named device, installed package/artifact, account state, and settings. | Deferred by the user's later instruction to finish software first. Earlier absence of an ADB device is historical; no reconnection or new device pass is authorized in this phase. |

Use [AGENTS.md](../../AGENTS.md) and the [Android device-testing skill](../../.opencode/skills/android-device-testing/SKILL.md). The requested ECC `kotlin-testing` and `android-clean-architecture` guidance informs behavior-focused cases and checks across UI, controller, storage, JNI, and service boundaries; it is not evidence that the app follows a new architecture or passes tests.

## Capability groups

Linked symbols point to repository paths. Settings visibility can depend on account activation, server flags, subscription, permissions, ABI, Android version, and downloaded modules. A hidden or gated entry is not automatically a defect.

| ID / capability | Entry and source evidence | Runtime hook or verification boundary |
| --- | --- | --- |
| F01 · Launch, links, Android sharing, widgets | [Main manifest][manifest]; [`LaunchActivity.handleIntent` / `runLinkRequest`][launch] | Routes `SEND` / `SEND_MULTIPLE`, Telegram links/settings, `tonsite`, `ton`, `tc`, and related entry points. Manifest also declares Passport, widget, notification, media, location, and call components; declarations alone do not verify their lifecycle. |
| F02 · Login and account access | [`LoginActivity.PhoneView`, `LoginActivitySmsView`, password/QR/passkey branches][login]; [`LaunchActivity`][launch] | Code requests authentication and routes activated versus logged-out users. Actual sign-in, codes, session creation, logout, and account removal are outside this pass. |
| F03 · Main tabs, contacts, folders, and search entry | [`MainTabsManager.TabType`, `getEnabledTabTypes`, `saveTabs`][tabs]; [`MainTabsActivity` fragment mapping][main-tabs]; [`ContactsController.loadContacts`][contacts] | Chats, Contacts, Calls, Settings, and Profile map to fragments. SEARCH is excluded from pager pages and represented separately in tab UI. Contact loading and dialog-list entry points exist; search quality and all folder branches need execution. |
| F04 · Dialog/history loading, unread state, cache and reconnect | [`DialogsActivity`][dialogs] / [`ChatActivity`][chat]; [`MessagesController.loadDialogs`, `loadMessages`, `resetDialogs`, `markDialogAsRead`, `processUpdates`][messages] | Controller-to-[`MessagesStorage.putMessages`][storage] paths cover cached/server state and updates. Pending sends, drafts, ordering, and account/dialog isolation are critical during reload and restart. Opening a chat may send a read receipt. |
| F05 · Compose, drafts, messaging, reactions/polls and translation | [`ChatActivityEnterView`][composer]; [`SendMessagesHelper.sendMessage`, `editMessage`, `cancelSendingMessage`, `retrySendMessage`, `sendReaction`, `sendVote`][send]; [`MediaDataController.saveDraft`][media-data]; [`TranslateController.toggleTranslatingDialog` / `checkTranslation`][translate] | UI/controller/RPC/storage boundaries include forwarding, scheduled/silent sends, and chat translation. Sending, editing, forwarding, voting and reacting affect other users; translation can make service requests. All remain unexecuted. |
| F06 · Attachments and file transfer | [`SendMessagesHelper.prepareSendingDocuments` / `prepareSendingVideo`][send]; [`FileLoader.uploadFile`, `cancelFileUpload`, `loadFile`, `cancelLoadFile`][files] | Media preparation feeds queued uploads/downloads. Cancellation, failure cleanup, replacement accounting, progress, integrity, and reconnect need separate checks; no transfer was performed. |
| F07 · Media playback, recording and audio processing | [`MediaController.playMessage`, `pauseMessage`, `startRecording`, `stopRecording`][media]; [`AudioEnhance`][audio]; [camera preferences][camera-prefs] | Audio enhancement reads `voiceEnhanceProfile` and calls [`RustNativeBridge.nativeMixStereoPcm16Direct`][native], implemented in [`ndk_media.rs`][native-audio]. Camera options are exposed; recording quality, dual-camera support, codecs and audio focus require Android hardware/permission checks. |
| F08 · Groups/channels, peer profiles and secret chats | [`MessagesController.createChat`][messages]; [`ProfileActivity`][profile]; [`SecretChatHelper.startSecretChat` / `declineSecretChat`][secret] | Creation/profile and encrypted-chat hooks exist. Detailed moderation, topic, membership and permission branches are not individually traced here. No group, membership, or secret-chat operation was performed. |
| F09 · Stories and live-location views | [`StoriesController.loadStories`, `uploadStory`, `deleteStory`, `markStoryAsRead`][stories]; [`LocationController.loadLiveLocations`][location]; [manifest][manifest] | Story operations and live-location loading are implemented. Story reads can change server state; publishing, location sharing, GPS/background delivery and expiry require isolated service/device scenarios. |
| F10 · Voice/video and group calls | [`VoIPHelper.startCall` overloads][voip]; [manifest call activities/services][manifest] | User/chat call entry points exist. Connection, permission denial, audio routing, interruption and cleanup require device/peer evidence; no calls were placed. |
| F11 · Account privacy, passcode and sessions | [`PrivacySettingsActivity`][privacy]; [`SettingsActivity.onClick`][settings] | Routes privacy-rule controls, blocked users, two-step/passcode, device/web sessions and auto-delete screens. Reading an entry does not verify enforcement; changing rules, credentials or sessions is outside this pass. |
| F12 · Notifications and liquid-glass in-app banners | [`NotificationsController.processNewMessages`, `processReadMessages`][notifications] → [`LaunchActivity.showInAppNotificationBanner`][launch] → [`RustInAppNotificationOverlay`][overlay] | A local preview is exposed by [`RustDiagnosticsEntry.onClick`][diagnostics]. Delivery, channel permissions, tap routing, clipping, blur/fallback and hidden-view work need device evidence. Preview success would not establish push delivery. |
| F13 · Settings, appearance, backup and purchase/wallet routes | [`SettingsActivity.onClick`][settings]; [`CGPreferencesEntry.fillItems` / `onClick`][cg-prefs]; [`BackupHelper.backupSettings`, `importSettings`, `resetSettings`][backup] | Routes include theme, notifications, data, folders, devices, power, language, Premium/Business, Stars, TON, wallet and gifts; transactions are unverified. Backup/import/reset handles selected preference keys and can request restart; it is not a complete account/settings snapshot. |
| F14 · RustGram control center, macros, snippets and per-chat rules | [`RustControlCenterEntry.fillItems` / `onClick`][control-ui]; [`RustControlCenterConfig.applyPreset`, `exportCoreConfigJson`, `importCoreConfigJson`, `resetCategory`][control-config]; [`RustChatOverrideDialog`][overrides] | Config persists catalog switches, presets, overrides and change history. [`ChatActivityEnterView`][composer] consumes macro/counter, input-lock and send-confirmation options. These actions can change many settings; catalog descriptions alone do not prove every consumer. |
| F15 · Local Premium presentation, typing and outgoing text effects | [`RustChatEffectsEntry`][effects-ui]; [`RustChatEffectsConfig`][effects-config]; [`RustTypingEffect`][typing]; [`RustSendTextEffect`][send-effect] | Local Premium/status changes presentation, not subscription rights; [profile][profile] and [settings][settings] render it. Typing attaches to [composer][composer]. Outgoing effects use message edits and recovery hooks in [send helper][send] / [launch lifecycle][launch]; these have live side effects. |
| F16 · Ghost controls, deleted/edit history vault, URL privacy | [Privacy preferences][privacy-prefs] / [catalog][catalog] → [`MessagesController`][messages], [`MessagesStorage`][storage], [`Browser.openUrl`][browser]; [`RustEnginePreferencesEntry.showVaultViewer`][engine-ui] | Read/typing/online guards and remote-delete/edit-history consumers were located; browser reads tracker-stripping settings. This establishes hooks, not universal invisibility or retention guarantees. Enforcement needs controlled peers/storage fixtures, not merely a switch check. |
| F17 · Profile banner and live activity | [`BannerAndActivityPreferencesEntry.onClick`, layout editor][banner-ui] → [`RustPresenceManager.detectAndSyncNow`][presence-manager] / [`RustPresenceSync.pushCurrentBannerConfigAsync`, `uploadPreparedBannerFile`][presence-sync]; [`RustBannerPlayback`][banner-playback] | Banner edits and presence toggles can publish immediately. Includes media selection/layout, game/music exclusions, permission-dependent activity, Worker health/config and remote profile fetches. Permission grants and publishing are outside this pass. |
| F18 · Clawd pet and realtime companion | [`ChatActivity` pet binding][chat] → [`ChatPetOverlayView` touch/ticker/attach-detach][pet] → [`RustNativeBridge` pet exports][native] / [`jni_pet.rs`][native-pet]; [`RustPresenceSync.connectPetRoom` / `disconnectPetRoom`][presence-sync] | Local simulation and WebSocket companion hooks exist. Check gestures, scroll/keyboard bounds, cancellation and resource release; peer sync needs two controlled clients. Opening an eligible chat may connect a room automatically. |
| F19 · Engine, native compute, diagnostics and automation | [`RustEnginePreferencesEntry`][engine-ui], [`RustDiagnosticsEntry`][diagnostics], [`RustAutomationManager.evaluate`][automation], [`RustLifecyclePowerObserver`][power-observer], [`RustNativeBridge`][native] | Stats, vault, DC/Worker probes, refresh-rate settings, audio profiles and JNI compute are exposed. Lifecycle hooks pause presence/rooms in background; automation reads battery/network/time. Performance labels are not measurements. Cache-cleaner rows delete files directly. |
| F20 · Script plugins and outgoing-message hooks | [`PluginsPreferencesEntry`][plugins-ui] → [`RustPluginController.installFromFile`, `installFromSource`, `togglePlugin`, `getSettings`, `saveSetting`, `deletePlugin`][plugins]; [`SendMessagesHelper.sendMessage`][send] | Send path invokes `onSendMessageHook`; Rust [`plugin_install_script` / `plugin_run_send_hooks`][rust-exports] forward to the plugin engine. Import, enabled state and settings have controller/native calls; compatibility and behavior are unverified. Installing/enabling code or invoking hooks is not a navigation-only check. |
| F21 · Bot Studio and optional Python runtime | [`BotStudioListActivity`][bots-ui], [`BotDetailActivity`][bot-detail], [`BotCreatorSheet`][bot-create] → [`BotStorageManager`][bot-storage], [`BotFatherClient`][botfather], [`BotForegroundService`][bot-service], [`BotModuleManager`][python-module] | Project/token import, creation, editor/AI routes, dependency installation and start/pause/resume/stop hooks exist. Service selects [`PythonBotRuntimeProviderImpl.initialize` / `runScript`][python-runtime] or [`JsBotRuntime`][js-runtime]; [`BotSecretVault`][secrets] stores/redacts secrets. Creation sends BotFather messages; verification/AI/runtime actions use services. No bot operation or credential entry is allowed in this pass. |
| F22 · Browser/Mini Apps and optional Gecko module | [`RustEnginePreferencesEntry`][engine-ui] → [`GeckoModuleManager.startDownload`, `cancelDownload`, `createEngine`][gecko] → [`GeckoEngineProviderImpl.createEngine`][gecko-runtime]; [`BotWebViewContainer.checkCreateWebView` / `setupGeckoEngine`][webview]; [module declarations][modules] | Ready, selected Gecko is attempted for bot content; normal missing/unready/setup-false paths select WebView, while thrown setup errors show an unavailable state. Bridge callbacks check origin/context/size. Python/Gecko managers expose download/extraction/readiness/unsupported states; installed-payload loading requires Android verification. |

The [feature catalog][catalog] has eight categories and a “140+” comment. It is a searchable settings catalog, not a verified feature count. For example, `rememberVoiceSpeed`, `autoPauseMusicOnCall` and `confirmLargeMediaDownload` have catalog/config entries, but their runtime consumers were not established in this pass. Do not promote preference-only entries to verified capabilities without tracing them.

## Scenario matrix

These are planned cases, not recorded passes. Apply relevant rows to each capability; record a reason for cases that do not apply. Use controlled host/CI doubles for faults and service operations outside the current device scope. Future live scenarios require an explicitly authorized test account, destination and data set; they do not authorize real authentication, messages or bot operations now.

| Case | Concrete examples | Expected observable outcome and evidence |
| --- | --- | --- |
| S01 · Normal | Open available tabs/settings (F03/F13); show local notification/effect previews (F12/F15); with a future fixture, load history or transfer a small known file (F04/F06). | Correct destination/content, resolved labels, responsive back navigation, no new crash/ANR. For transfers, verify bytes/checksum and terminal state separately from displayed progress. Capture artifact/settings and before/after UI. |
| S02 · Empty | No search match, empty folder/history/vault, no plugins/bot projects, missing optional module (F03/F04/F16/F20–F22). | Explicit empty/not-installed state; no stale previous-account content, endless spinner or unintended create/download action. Use fixture data; do not empty the user's account. |
| S03 · Malformed | Invalid link; bad backup/control-center JSON; unreadable `.plugin`; truncated/wrong-ABI/runtime-API payload; combining/ZWJ/RTL text (F01/F14–F16/F20–F22). | Clear rejection or documented fallback; preserved prior valid state; no partial activation, crash or damaged text. Check storage/controller/JNI boundaries as applicable. Do not assume imports are atomic without evidence. |
| S04 · Slow / offline | Delayed history, queued upload, timed-out DC/Worker probe, disconnected pet room/module download (F04/F06/F17–F19/F22). | Bounded wait/error state, responsive navigation, retained local data, recoverable retry/reconnect and no duplicate work. Inject faults in a controlled environment; preserve phone connectivity, especially wireless ADB. |
| S05 · Repeat / boundaries | Reopen screens, rapid duplicate taps, repeated retry/cancel, three complete banner loops, repeated preview, 49/50/51 participants and 22:59/23:00/06:59/07:00 fixture times (F06/F14/F15/F17/F19). | No duplicate jobs/sends/listeners or growing resource use. `needsLargeChatConfirmation` uses `count >= largeChatThreshold` (default 50); night-send guard uses 23:00–07:00 and offers Send / Send silently / Cancel. Test clock/count inputs in a fixture, not by changing the phone clock. |
| S06 · Cancel / deny / navigate away | Dismiss picker/editor/import confirmation; deny permission; cancel queued/active transfer or module download; dismiss preview/back gesture (F01/F06/F07/F12/F14–F22). | No committed action when cancelled before commit; clear terminal state and released work. Late callbacks must not overwrite replacement/current state. For outgoing effects, cancellation after edits may require restoration; it is not equivalent to no remote change. |
| S07 · Restart / resume | Background/foreground, detach/reattach banner/pet, screen lock/unlock, restart fixture process during reload/download/effect (F04/F06/F15/F17–F22). | Restore documented persisted state; isolate accounts; no stale callback, lost pending message/draft, duplicate timer or hidden animation/room work. Use current-artifact evidence; app relaunch does not by itself prove process-death recovery. |
| S08 · Large / constrained | Long mixed-script text, many dialogs/history rows, large attachment/banner, large archive/module and low-space fixture (F03–F07/F14–F22). | Defined limit/error or bounded processing; no UI-thread decode stall, OOM or silent truncation. Measure device frame times/memory for UI claims and byte integrity for transfer claims; host timings cannot establish battery or Android smoothness. |
| S09 · Server / RPC failure | Auth expiry, forbidden peer, flood wait, stale history reply, Worker 401/429/5xx, malformed reply or download integrity mismatch (F02/F04–F06/F15/F17/F18/F20–F22). | Actionable failure, correct retry/backoff/cancel policy and preserved authoritative/local state. No success acknowledgement before commit, cross-account leakage, token exposure or retry storm. Use doubles/staging; do not provoke failures on real accounts. |

## Existing host / CI coverage to consult

The inspected [build workflow][workflow] configures the following checks. Configuration is not an execution result, and the workflow/test files include other ongoing work. [Historical verification](../verification.md) records older results and limits; it cannot establish success for this working tree.

| Boundary | Existing check definitions | What still needs device/service evidence |
| --- | --- | --- |
| Rust/native and JNI | `cargo test --locked --lib`, `cargo check --locked --all-targets`; `Tools/tests/{pcm_direct_jni,buffer_jni,sqlite_jni}.ps1`; blur benchmark/correctness checks under `Tools/benchmarks/`. | ART/native loading, hardware codecs/rendering, real inputs, device latency, frame times and power. Host benchmarks are host measurements. |
| Dialogs, drafts, pending sends and transfers | `Tools/tests/RustDialogOrderTest.java`, `dialog_reset.py`, `pending_messages.py`, `file_loader_upload.ps1`; Rust storage/network/file-loader tests. | Reconnect with live MTProto, end-to-end ordering/integrity, Android cancellation UI and process recovery. SQL/Java extraction and transport doubles have narrower coverage. |
| Effects, banners, images and labels | `Tools/tests/{chat_effects,typing_effect,banner_header,avatar_shape,stripped_jpeg,chat_effects_localization}.py`; localization check also receives built APKs. | Keyboard composition/cursor/shaping, Canvas clipping, native animated decoding, light/dark appearance and live edit limits. |
| Optional runtimes and Worker | `Tools/tests/{bot_runtime_context,bot_runtime_linkage}.py`; Worker typecheck/audit/Wrangler dry-run; ARM64/ARMv7 native and main/Gecko/Python APK builds plus payload/APK checks. | Download/install/load on supported Android, permissions/background service lifecycle, runtime execution and actual remote availability. A dry-run is not deployment. |

[`Tools/tests/android_smoke.ps1`](../../Tools/tests/android_smoke.ps1) is an optional **device evidence collector**, not a host regression: it requires an already-open RustGram list, checks foreground before each of eight swipes, captures version/screenshots/frame/memory/new-crash data outside the repository, and resets gfx counters. It does not install, launch, stop, clear logs, send messages or change settings. It does not verify every function, network latency or power; inspect raw frame percentiles and both jank counters. Its hardcoded release package must match the installed target.

## Device handoff and result record

The user subsequently deferred ADB until software and artifacts are ready.
Do not initiate a connection or request pairing during this phase. When the user
resumes device acceptance, use the current connection details and the device
skill; pairing and connection ports can differ. Verify the selected serial and
never reuse historical addresses, guess codes, bypass authentication or retain
pairing codes in evidence.

After connection, identify the installed package/version, ABI, Android version and artifact provenance; a matching version label alone does not prove it contains this working tree. Limit this pass to authorized observation/navigation and local previews. No actual authentication, outgoing messages/edits/reactions, calls, purchases, presence/banner publication, plugin execution or bot operations. Avoid unapproved chats because reads, typing and pet/presence connections can happen automatically. Never clear data/cache, reset/import settings, or grant sensitive permissions as smoke-test setup.

Keep the user's theme, banner, customizations, animations, timeout, keep-awake, battery/Doze and connectivity settings. No global animation/power changes are needed by default. Capture exact originals before any necessary, already-authorized temporary change and restore/verify them afterwards, including interrupted runs. Report restoration failures explicitly.

Record each executed case as: **ID/capability · artifact/dirty-tree provenance · host or device/serial/OS/ABI · initial state/settings · input/actions · expected vs observed · passed/failed/blocked/not run · private evidence location · cleanup/restoration**. Keep screenshots, logs, account details and tokens outside Git; only add redacted findings. Current result: static inventory complete; see the revision-specific stabilization record for CI; all actual-device cases remain deferred by the user.

[manifest]: ../../TMessagesProj/src/main/AndroidManifest.xml
[launch]: ../../TMessagesProj/src/main/java/org/telegram/ui/LaunchActivity.java
[login]: ../../TMessagesProj/src/main/java/org/telegram/ui/LoginActivity.java
[tabs]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/core/ui/mainTabs/MainTabsManager.kt
[main-tabs]: ../../TMessagesProj/src/main/java/org/telegram/ui/MainTabsActivity.java
[contacts]: ../../TMessagesProj/src/main/java/org/telegram/messenger/ContactsController.java
[dialogs]: ../../TMessagesProj/src/main/java/org/telegram/ui/DialogsActivity.java
[chat]: ../../TMessagesProj/src/main/java/org/telegram/ui/ChatActivity.java
[messages]: ../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesController.java
[storage]: ../../TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java
[composer]: ../../TMessagesProj/src/main/java/org/telegram/ui/Components/ChatActivityEnterView.java
[send]: ../../TMessagesProj/src/main/java/org/telegram/messenger/SendMessagesHelper.java
[media-data]: ../../TMessagesProj/src/main/java/org/telegram/messenger/MediaDataController.java
[translate]: ../../TMessagesProj/src/main/java/org/telegram/messenger/TranslateController.java
[files]: ../../TMessagesProj/src/main/java/org/telegram/messenger/FileLoader.java
[media]: ../../TMessagesProj/src/main/java/org/telegram/messenger/MediaController.java
[audio]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/chats/AudioEnhance.kt
[native-audio]: ../../rustgram-core/src/ndk_media.rs
[camera-prefs]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/CameraPreferencesEntry.java
[profile]: ../../TMessagesProj/src/main/java/org/telegram/ui/ProfileActivity.java
[secret]: ../../TMessagesProj/src/main/java/org/telegram/messenger/SecretChatHelper.java
[stories]: ../../TMessagesProj/src/main/java/org/telegram/ui/Stories/StoriesController.java
[location]: ../../TMessagesProj/src/main/java/org/telegram/messenger/LocationController.java
[voip]: ../../TMessagesProj/src/main/java/org/telegram/ui/Components/voip/VoIPHelper.java
[privacy]: ../../TMessagesProj/src/main/java/org/telegram/ui/PrivacySettingsActivity.java
[settings]: ../../TMessagesProj/src/main/java/org/telegram/ui/SettingsActivity.java
[notifications]: ../../TMessagesProj/src/main/java/org/telegram/messenger/NotificationsController.java
[overlay]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/ui/RustInAppNotificationOverlay.kt
[diagnostics]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/RustDiagnosticsEntry.java
[cg-prefs]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/CGPreferencesEntry.java
[backup]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/core/configs/backup/BackupHelper.kt
[control-ui]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/RustControlCenterEntry.java
[control-config]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustControlCenterConfig.kt
[overrides]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustChatOverrideDialog.java
[effects-ui]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/RustChatEffectsEntry.java
[effects-config]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustChatEffectsConfig.java
[typing]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustTypingEffect.java
[send-effect]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustSendTextEffect.java
[privacy-prefs]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/PrivacyPreferencesEntry.java
[catalog]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustFeatureCatalog.kt
[browser]: ../../TMessagesProj/src/main/java/org/telegram/messenger/browser/Browser.java
[engine-ui]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/RustEnginePreferencesEntry.kt
[banner-ui]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/BannerAndActivityPreferencesEntry.java
[presence-manager]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/presence/RustPresenceManager.kt
[presence-sync]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/presence/RustPresenceSync.kt
[banner-playback]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/presence/RustBannerPlayback.java
[pet]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/pet/ChatPetOverlayView.kt
[native]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustNativeBridge.java
[native-pet]: ../../rustgram-core/src/jni_pet.rs
[rust-exports]: ../../rustgram-core/src/lib.rs
[automation]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/features/RustAutomationManager.kt
[power-observer]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustLifecyclePowerObserver.kt
[plugins-ui]: ../../TMessagesProj/src/main/java/uz/unnarsx/cherrygram/preferences/PluginsPreferencesEntry.kt
[plugins]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustPluginController.kt
[bots-ui]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/ui/BotStudioListActivity.kt
[bot-detail]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/ui/BotDetailActivity.kt
[bot-create]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/ui/BotCreatorSheet.kt
[bot-storage]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/BotStorageManager.kt
[botfather]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/BotFatherClient.kt
[bot-service]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/BotForegroundService.kt
[python-module]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/BotModuleManager.kt
[python-runtime]: ../../feature_bot_python/src/main/java/me/s0nd3r/rustgram/botpython/PythonBotRuntimeProviderImpl.kt
[js-runtime]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/JsBotRuntime.kt
[secrets]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/botstudio/BotSecretVault.kt
[gecko]: ../../TMessagesProj/src/main/java/me/s0nd3r/rustgram/web/GeckoModuleManager.kt
[gecko-runtime]: ../../feature_geckoview/src/main/java/me/s0nd3r/rustgram/gecko/GeckoEngineProviderImpl.kt
[webview]: ../../TMessagesProj/src/main/java/org/telegram/ui/web/BotWebViewContainer.java
[modules]: ../../settings.gradle
[workflow]: ../../.github/workflows/build_rustgram.yml
