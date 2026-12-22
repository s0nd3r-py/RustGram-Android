---
name: rustgram-device-qa
description: Validate a RustGram Android change on a physical phone and compare frame pacing, media, network and UI behavior.
---

1. Confirm the target with adb devices -l, getprop ro.product.model and getprop ro.product.cpu.abi. If wireless debugging changed ports, confirm the same model and WLAN address via adb mdns services. Direct each command to this device.
2. Record the installed version, active display mode from dumpsys display, window focus, power state, theme, starting tab and any preexisting failures. Store evidence outside the repository. Record timestamps for scoped logcat. Do not clear device logs.
3. Warm the screen. Reset only the app counters with dumpsys gfxinfo me.s0nd3r.rustgram reset. Repeat the same timed scrolling gestures three times. Collect dumpsys gfxinfo me.s0nd3r.rustgram framestats and active mode after each pass. Include a static control. Report percentiles, missed deadlines, slow UI/GPU work and presentation intervals when available. Check for duplicate timestamps and multiple windows. Render counts alone do not establish FPS.
4. Check the tested commit and CI artifact identity. Use adb install -r only with compatible signing and version. Never uninstall, clear data or change global display settings to improve a score.
5. Verify both appearance modes, navigation, visible and hidden animation, avatar loading, account isolation, reconnection, round video to Saved Messages only, iOS file and link imports, profile gifts and customization. Protect unrelated conversations and avoid real payments. Restore previous selections.
6. Capture screenshots with adb exec-out screencap -p. Inspect app-scoped logcat for crashes, ANRs and media/network failures. Keep private evidence local. Repeat step 3 with identical input. Separate host tests, CI, observations and unverified cases.
