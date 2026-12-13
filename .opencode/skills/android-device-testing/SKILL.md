---
name: android-device-testing
description: Inspect and test RustGram on an authorized Android device over ADB, preserve user settings, trace UI to runtime code, and report static, host/CI, and actual-device evidence separately.
---

# Android device testing

## Prepare the scope

1. Read repository [AGENTS.md](../../../AGENTS.md), applicable nested instructions, and the [function inventory](../../../docs/testing/function-inventory.md). Resolve these links from this skill's directory. Read `git status --short`; preserve unrelated changes and honor assigned file ownership.
2. Before applying Kotlin/architecture testing guidance, locate and read the installed ECC `kotlin-testing` and `android-clean-architecture` skills. In the originating workspace they are under the sibling `setup-sources/everything-claude-code/skills/`; locate them afresh elsewhere. Use behavior and boundary guidance with this repository's existing Java/Kotlin/controller patterns.
3. Load `mobile-use` if available for phone tool mechanics. User and project settings-preservation constraints take precedence over generic advice to disable animations, disable Doze, increase timeout or force keep-awake. Such setup is unnecessary by default.
4. State the target capability, allowed actions, data/account and intended evidence. Use prior task authorization; do not introduce repeated approval gates for already-authorized work. A navigation smoke test does not authorize service mutations, account changes or running imported code.
5. For the inventory task that introduced this skill: own only `docs/testing/function-inventory.md` and this file; do not run local builds/tests, change other files, commit, push, or spawn subagents. Reuse identified CI artifacts/results when available, recording provenance. Future tasks may explicitly define a different scope.

## Connect without bypasses

- Start with `phone_devices`. If none are online, request `/phone-connect` using the phone's **current wireless-debugging IP, fresh pairing port/code, and connection port**. Pairing and connection ports may differ and change. Continue independent source/documentation work while waiting; mark device checks blocked.
- Use the supported connection flow or `phone_adb` for host pairing/connection. Never guess stale addresses/codes, use root/`su`, read protected app databases or bypass the lock screen or app authentication. Do not record pairing codes in source, logs or the result report.
- Verify the device is online and select its explicit serial for subsequent calls, especially when more than one target exists. Reconnect and re-observe after a disconnect; do not send actions to an assumed device.
- Read the installed package/version and device OS/ABI using scoped `phone_shell` queries such as `dumpsys package <package>`, `getprop ro.build.version.sdk` and `getprop ro.product.cpu.abilist`. Release package is configured as `me.s0nd3r.rustgram`; debug/other variants can differ. Verify the target rather than assuming.
- Record the artifact SHA-256 and producing CI run/head SHA when available. Version name/code alone does not prove the installed app matches the checkout or its dirty changes. Installation/replacement is permitted only within the task's authorized scope and must preserve app data; do not uninstall or clear data to make a case pass.

## Preserve settings and user data

Observe in the user's existing theme and configuration. Capture only relevant baseline values/screens before interaction, keep private evidence outside Git, and maintain an exact restoration ledger for any temporary change.

| State that a scenario might affect | Capture / restoration rule |
| --- | --- |
| App theme, palette, font, main tabs, banner/layout, pet, effects and privacy settings | Read visible values/screens first. Do not reset presets or import settings as setup. Restore each deliberately changed value through the same supported UI and verify persistence. |
| System animations | If relevant, read `settings get global window_animation_scale`, `transition_animation_scale` and `animator_duration_scale`. Keep their values; do not set all to zero for convenience. |
| Timeout / keep-awake | If relevant, read `settings get system screen_off_timeout` and `settings get global stay_on_while_plugged_in`. Avoid blanket `svc power stayon` or timeout changes. |
| Battery saver / Doze / display / network | Observe relevant state with scoped settings reads, `dumpsys power`, `dumpsys deviceidle` or display queries. Do not disable idle, force battery state, change refresh rate, or switch connectivity as generic setup. Never disrupt wireless ADB for an offline case; use controlled fault fixtures instead. |
| IME, clipboard, permissions and special access | Use tool-supported text entry; preserve the original IME if a fallback changes it. Never dump clipboard contents or reveal credentials. Do not overwrite an unrelated draft or clipboard; avoid clipboard-based entry without a safe restoration plan. Do not grant notification-listener/usage, microphone, camera or location access merely to dismiss a prompt. |

When a specific, already-authorized scenario requires a change, record its exact original value and whether a settings key originally existed. Restore in cleanup even after failure/cancellation; delete a newly introduced key instead of replacing an absent key with the literal string `null`. Verify restored values and UI after reconnect/relaunch as relevant. An unreadable baseline means restoration cannot be assured: leave that state alone. Report any cleanup/restoration still blocked.

Current inventory/device scope excludes actual authentication (phone numbers, codes, passwords, QR/session approval), sending/editing/forwarding messages, reactions/votes, calls, purchases, bot creation/token verification/start/stop/AI/package operations, and plugin installation/execution. Do not reveal or export secrets. Independent future authorization must name the intended account/destination and actions before running those scenarios.

RustGram has side effects behind apparently ordinary UI actions:

- Opening a chat/story can send read state; composing can send typing; eligible chats can connect pet rooms. Stay on authorized screens and avoid unapproved conversations.
- Banner edits and activity toggles can publish immediately. Presence/automation changes can trigger a sync. Do not toggle them as an exploratory preview.
- Outgoing text effects use message edits and restoration logic. Use the dedicated local preview; do not send a sample message to test appearance.
- Diagnostic cache rows delete files directly. Backup/reset/import, module removal and account/session controls also change persistent state. Read their handlers before touching them; omit them from an observation-only pass.
- Do not clear logs/counters as routine setup. A selected evidence harness may reset gfx counters; disclose that measurement effect and retain existing relevant evidence first.

## Observe, act, verify

1. Capture `phone_screenshot` and/or `phone_dump_ui` before choosing an action. Confirm package, focus, screen and account state. Prefer UI bounds/content descriptions; compute center coordinates from current bounds. Scale downsampled screenshot coordinates back to device pixels.
2. Perform one authorized action with the dedicated phone tool: tap, key, swipe, launch, text or media action. Verify the resulting screenshot/UI hierarchy before the next action. Do not run blind tap/swipe sequences.
3. If unchanged, do not repeat the same action. Get a fresh dump/screenshot or scoped logs, check focus/loading/coordinates, and reconsider the target. For asynchronous work, use bounded observation and distinguish loading, timeout and error; avoid arbitrary long sleeps.
4. Before typing, focus the field from a fresh observation. If replacing test-owned text, clear it and verify it is empty first; after typing, verify exact text/cursor/composition. Do not replace a user's existing draft. For media actions, verify the active session or UI result.
5. Watch back/gesture navigation, scroll, keyboard and system insets, clipping, large/RTL/emoji text, permission cancellation, hidden/resumed views and unresolved localization. Inspect light/dark variants only when authorized, capturing/restoring the original. Preserve Telegram-style spacing/icons and intentional liquid glass; assess the blur-disabled/unsupported accessible fallback without changing the design to hide a defect.
6. On a failure, save minimal before/after evidence and timestamped, app-scoped logcat/crash information outside the repository. Separate a new crash from historical output. Redact message text, account identifiers, tokens and endpoints containing secrets before sharing findings.
7. End each scenario at a known screen, clean up only test-owned artifacts and verify the restoration ledger. If connection drops, record the last confirmed action and pending cleanup; never claim an unobserved action succeeded.

## Choose meaningful scenarios and boundaries

Use S01–S09 from the inventory: normal, empty, malformed, slow/offline, repeat/boundaries, cancel/deny, restart/resume, large/constrained and server/RPC failure. Select cases relevant to the feature; write observable expected results before execution. Do not manufacture empty accounts, low storage, server failures or clock/battery changes on the user's phone.

Trace manifest/navigation → UI handler → controller/config consumer → storage/JNI/network/service. A label or persisted toggle proves neither downstream use nor remote enforcement. Keep deterministic malformed-data, time, callback-order, JNI bounds and fault cases in the existing host/CI harnesses when authorized. Device checks establish Android behavior within observed inputs; live service checks require their own authorized fixture.

For this client, prioritize pending sends/drafts during dialog reload, queued/active file-transfer cancellation, account/dialog isolation, emoji/composition preservation, banner loop/attach-detach, pet room/ticker cleanup, module readiness/failure, and background/resume. Do not infer a power saving from stopped timers or a native performance gain from the feature name.

[`Tools/tests/android_smoke.ps1`](../../../Tools/tests/android_smoke.ps1) can collect scroll evidence when the task allows it and PowerShell/ADB are available. Inspect its current contents before running. It expects an already-open list and the release package, verifies foreground, makes eight swipes, resets gfx counters and collects screenshots/version/frame/memory/new-crash data outside the repository. It does not install, launch, stop, clear logs, send messages or change settings. Its automated sequence is a specific reviewed collector, not permission for unrelated blind UI scripts. It is not a network/power benchmark or a full functional pass.

Compare the same device, artifact, screen/content, theme, animation and refresh-rate settings. Assess raw frame percentiles plus both modern/legacy jank counters; a zero counter alone is insufficient. Record thermal/charging state and workload for performance comparisons. Host CPU timings, screen recordings and a brief smooth scroll do not establish battery consumption or end-to-end network latency.

## Report evidence honestly

Use three separate evidence levels: **static inspection**, **executed host/CI**, and **actual-device observation**. For each executed case record:

- Capability/scenario ID; source SHA plus relevant dirty-tree state; artifact checksum/CI run and installed package/version relationship.
- Host/toolchain or device serial/model/Android/ABI; initial account/permission/settings state without secrets.
- Inputs/actions, expected result, observed result and status: `passed`, `failed`, `blocked`, or `not run`.
- Private screenshot/log/measurement location, minimal reproduction, affected path/symbol and scope limits.
- Cleanup/restored values and any unresolved restoration task.

Only mark a case passed when its stated expected outcome was observed at the stated level. Configured workflows, historical runs, compile success, local previews and source comments cannot stand in for current device or live-service results. Identify checks omitted by authorization, unavailable connection or missing fixtures, and finish all independent authorized work before requesting the missing prerequisite.
