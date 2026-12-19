#!/usr/bin/env bash
set -euo pipefail
mkdir -p device-results
qa_lane=${QA_LANE:-0}
qa_style=${QA_STYLE:-2}
[[ $qa_lane =~ ^([0-9]|1[0-9]|20)$ && $qa_style =~ ^[123]$ ]] || {
    echo 'Expected QA_LANE=0..20 and QA_STYLE=1..3' >&2
    exit 2
}
collect_diagnostics() {
    local exit_code=$?
    local -a diagnostic_pids=()
    local pid
    printf 'capture_exit_code=%s\n' "$exit_code" > device-results/capture-exit.txt
    if [[ -d device-checkpoint ]]; then
        mkdir -p device-results/checkpoint && cp -a device-checkpoint/. device-results/checkpoint/ || true
    fi
    # A lost emulator must not serialize seven transport timeouts or hide the exit code.
    timeout -k 2s 10s adb devices -l </dev/null > device-results/adb-devices.txt 2>&1 &
    diagnostic_pids+=("$!")
    timeout -k 2s 15s adb logcat -b crash -d </dev/null > device-results/crash.txt 2>&1 &
    diagnostic_pids+=("$!")
    timeout -k 2s 15s adb logcat -d -s StyleProbe AndroidRuntime ActivityManager </dev/null > device-results/runtime.txt 2>&1 &
    diagnostic_pids+=("$!")
    timeout -k 2s 15s adb shell dumpsys activity lastanr </dev/null > device-results/last-anr.txt 2>&1 &
    diagnostic_pids+=("$!")
    timeout -k 2s 15s adb pull /data/anr device-results/anr </dev/null > device-results/anr-pull.txt 2>&1 &
    diagnostic_pids+=("$!")
    timeout -k 2s 10s adb exec-out screencap -p </dev/null > device-results/final-frame.png 2> device-results/final-frame-error.txt &
    diagnostic_pids+=("$!")
    timeout -k 2s 15s adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-results/ </dev/null > device-results/probe-pull.txt 2>&1 &
    diagnostic_pids+=("$!")
    for pid in "${diagnostic_pids[@]}"; do wait "$pid" || true; done
    return "$exit_code"
}
trap collect_diagnostics EXIT
printf 'tested_commit=%s\nharness_commit=%s\nviewport=%s\n' "${TESTED_SOURCE_SHA:-${GITHUB_SHA:-$(git rev-parse HEAD)}}" "${GITHUB_SHA:-$(git rev-parse HEAD)}" "${1:-default}" > device-results/capture-inputs.txt
[[ $(timeout 10s adb shell getprop ro.kernel.qemu) == 1 || $(timeout 10s adb shell getprop ro.boot.qemu) == 1 ]]
timeout 10s adb shell getprop ro.build.version.sdk > device-results/api.txt
if [[ $(cat device-results/api.txt | tr -d '\r\n') == 31 ]]; then
    printf '%s\n' 'anchor_scenario=cached-language' 'uncached_language_detection=known-CI255-ARM64-translator-FZ16-abort;not-covered-by-this-run' > device-results/language-scenario.txt
else
    printf '%s\n' 'anchor_scenario=uncached-language;selected-originalLanguage-must-be-null-before-menu' > device-results/language-scenario.txt
fi
abis=$(timeout 10s adb shell getprop ro.product.cpu.abilist)
printf '%s\n' "$abis" > device-results/abis.txt
[[ ,$abis, == *,arm64-v8a,* && ,$abis, == *,x86_64,* ]] || {
    echo 'Google APIs emulator lacks ARM64 translation' >&2
    exit 1
}

# This fresh Google APIs AVD has no accounts. Block external traffic before installation.
# A fresh AVD can close the transport while adbd restarts. Verify the new shell
# before setting up the offline environment, even if the root request returned 0.
for attempt in 1 2 3; do
    timeout 15s adb root || true
    timeout 30s adb wait-for-device || continue
    if [[ $(timeout 10s adb shell id -u) == 0 ]]; then break; fi
done
[[ $(timeout 10s adb shell id -u) == 0 ]]
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell settings put secure show_ime_with_hard_keyboard 1
for firewall in iptables ip6tables; do
    adb shell "$firewall -I OUTPUT 1 ! -o lo -j REJECT"
done
if [[ ${1:-default} == compact ]]; then
    adb shell wm size 900x1800
    adb shell wm density 400
fi
adb shell wm size > device-results/viewport.txt
adb shell wm density >> device-results/viewport.txt
for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb shell settings put global "$setting" 1
    value=$(adb shell settings get global "$setting" | tr -d '\r')
    printf '%s=%s\n' "$setting" "$value" >> device-results/animation-scales.txt
    awk -v value="$value" 'BEGIN { exit !(value + 0 > 0) }'
done
mapfile -t apps < <(find device-app -name 'RustGram-*-arm64-v8a.apk')
[[ ${#apps[@]} == 1 ]]
adb install --abi arm64-v8a "${apps[0]}"
adb install device-probe/*.apk
adb shell pm grant me.s0nd3r.rustgram android.permission.READ_CONTACTS
if [[ $(tr -d '\r\n' < device-results/api.txt) -ge 33 ]]; then
    adb shell pm grant me.s0nd3r.rustgram android.permission.POST_NOTIFICATIONS
    adb shell dumpsys package me.s0nd3r.rustgram |
        grep -F 'android.permission.POST_NOTIFICATIONS: granted=true' > device-results/notification-permission.txt
fi
sha256sum "${apps[0]}" device-probe/*.apk > device-results/installed-apk-sha256.txt
# Read only numeric summaries while instrumentation is still running.
collect_metrics() {
    timeout 10s adb shell dumpsys gfxinfo me.s0nd3r.rustgram </dev/null | awk -F: '
        /^[[:space:]]*(Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile):/ {
            if ($2 ~ /^[[:space:]]*[0-9]+/) print $1, $2 + 0
        }
    ' > device-results/gfxinfo-aggregate.txt || true
    timeout 10s adb shell dumpsys meminfo me.s0nd3r.rustgram </dev/null | awk '
        { for (i=1; i<=NF-2; i++) if ($i == "TOTAL" && $(i+1) ~ /^(PSS|RSS):$/ && $(i+2) ~ /^[0-9]+$/)
            print "TOTAL", $(i+1), $(i+2) + 0 }
    ' > device-results/meminfo-aggregate.txt || true
}
if [[ $qa_lane != 0 ]]; then
    printf 'lane=%s\nstyle=%s\n' "$qa_lane" "$qa_style" >> device-results/capture-inputs.txt
    adb shell dumpsys gfxinfo me.s0nd3r.rustgram reset > device-results/gfxinfo-reset.txt
    # Each lane runs six fixed enter/scroll/back passes. A failed probe remains failed
    # even when diagnostics or screenshot extraction succeed afterwards.
    timeout -k 5s 8m adb shell am instrument -w -r --abi arm64-v8a \
        -e qaLane "$qa_lane" -e uiStyle "$qa_style" \
        me.s0nd3r.rustgram.styledevice/.StyleProbe 2>&1 |
        tee device-results/instrumentation.txt
    collect_metrics
    timeout 15s adb shell dumpsys gfxinfo me.s0nd3r.rustgram framestats > device-results/frame-stats.txt
    timeout 10s adb shell dumpsys display > device-results/display.txt
    adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-results/
    grep -qx "INSTRUMENTATION_RESULT: probe=qa-lane-$qa_lane-passed" device-results/instrumentation.txt
    grep -qx 'INSTRUMENTATION_CODE: -1' device-results/instrumentation.txt
    test -s "device-results/qa-lane-$qa_lane-style-$qa_style-pass-6-$qa_style-lane-complete-settings.png"
    printf 'probe=qa-lane-%s-passed\nstyle=%s\nresult_code=-1\n' "$qa_lane" "$qa_style" > device-results/validated.txt
    exit 0
fi
# This AVD is disposable, synthetic, and firewalled before either APK is installed.
# Preserve instrumentation failures verbatim so app crashes cannot disappear behind a status filter.
viewport=${1:-default}
last_checkpoint=''
# CI266 API36 reached dark-2 blur-on at 21m56s; API31 needed another 78-88s.
# Include the slower remaining stages and completed keyboard scenarios in one bound.
probe_timeout=22m
if [[ $viewport == android16 ]]; then probe_timeout=26m; fi
timeout "$probe_timeout" adb shell am instrument -w -r --abi arm64-v8a me.s0nd3r.rustgram.styledevice/.StyleProbe 2>&1 |
    tee device-results/instrumentation.txt |
    tee device-results/status.txt |
    while IFS= read -r line; do
        printf '%s\n' "$line"
        if [[ $viewport == android16 && $line != "$last_checkpoint" && $line =~ ^INSTRUMENTATION_STATUS:\ stage=(dark-)?[123]-(contacts|profile|apply-palette|material-variants|return-appearance|return-profile|return-chat)$ ]]; then
            # Preserve completed frames separately if the AVD disconnects. Only the final pull counts for validation.
            last_checkpoint=$line
            mkdir -p device-checkpoint
            printf '%s\n' "$line" > device-checkpoint/checkpoint-stage.txt
            timeout -k 2s 15s adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-checkpoint/ </dev/null > device-checkpoint/checkpoint-pull.txt 2>&1 || true
        fi
        if [[ $line == 'INSTRUMENTATION_STATUS: stage=1-dialogs-blur-miuix-capturing-'* ]]; then
            collect_metrics
        fi
    done
grep -qx 'INSTRUMENTATION_RESULT: probe=passed' device-results/status.txt
grep -qx 'INSTRUMENTATION_CODE: -1' device-results/status.txt
for phase in prepare verify; do
    adb shell am force-stop me.s0nd3r.rustgram
    timeout 2m adb shell am instrument -w -r --abi arm64-v8a -e restart "$phase" me.s0nd3r.rustgram.styledevice/.StyleProbe |
        tee "device-results/restart-$phase.txt"
    grep -qx "INSTRUMENTATION_RESULT: probe=restart-$phase-passed" "device-results/restart-$phase.txt"
    grep -qx 'INSTRUMENTATION_CODE: -1' "device-results/restart-$phase.txt"
done
adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-results/
for shot in {1,3,2}-{cells-draft,settings,appearance,contacts,search,profile,dialog,bottom-sheet,dialogs,chat} {1,3}-compose-picker {3,2}-cells-draft-return \
    {1,3,2}-palettes 1-dialogs-blur blur-evidence-{0,1} dark-{1,3,2}-{settings,profile,dialog,bottom-sheet,dialogs,chat,palettes} \
    {,dark-}3-{appearance-nested,appearance-tabs,appearance-messages,chat-overflow,chat-attachment} \
    {,dark-}3-{rust_auto,material_monochrome,material_mint}-{settings,chat}; do
    test -s "device-results/$shot.png"
done
for mode in '' dark-; do
    for style in 1 3 2; do
        for page in ThemeActivity PrivacySettingsActivity NotificationsSettingsActivity DataSettingsActivity FiltersSetupActivity SessionsActivity LiteModeSettingsActivity LanguageSelectActivity; do
            for state in '' -scrolled; do
                test -s "device-results/${mode}${style}-telegram-${page}${state}.png"
            done
        done
        for state in before during after dismissed pagedown follow manual-scroll pagedown-return; do
            test -s "device-results/${mode}${style}-message-menu-${state}.png"
        done
        if [[ $style == 1 || $style == 3 ]]; then
            test -s "device-results/${mode}${style}-keyboard-chat.png"
            for state in before during after dismissed; do
                test -s "device-results/${mode}${style}-keyboard-message-menu-${state}.png"
            done
        fi
        for design in 1 2; do
            for state in expanded collapsed-media-header; do
                test -s "device-results/${mode}${style}-colored-profile-design${design}-${state}.png"
            done
        done
        for blur in on off; do
            for state in expanded collapsed-media-header; do
                test -s "device-results/${mode}${style}-colored-profile-design1-blur-${blur}-${state}.png"
            done
        done
    done
    for state in off on off-return; do
        test -s "device-results/${mode}3-local-premium-${state}.png"
    done
done
printf 'probe=passed\nresult_code=-1\nrestart=prepare-and-verify-passed\nrequired_screenshots=passed\n' > device-results/validated.txt
