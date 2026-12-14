#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
package=me.s0nd3r.rustgram.stylepreview
screens=(chats conversation profile contacts search settings)
mkdir -p captures
trap 'adb logcat -b crash -d > captures/crashes.txt' EXIT
adb install -r build/outputs/apk/debug/style-preview-debug.apk
adb shell wm dismiss-keyguard
# Let the launcher finish booting before starting the first fixture.
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME
adb shell setprop debug.hwui.profile true

for style in 1 3; do
    for mode in light dark; do
        dark=false
        if [[ $mode == dark ]]; then dark=true; fi
        for index in "${!screens[@]}"; do
            prefix="captures/style-$style-$mode-${screens[index]}"
            # A fresh process keeps frame and memory samples local to this screen.
            adb shell am start -S -W -n "$package/.PreviewActivity" \
                --ei style "$style" --ez dark "$dark" --ei screen "$index"
            sleep 1
            resumed=$(adb shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' || true)
            if [[ -n "$resumed" && "$resumed" != *"$package/.PreviewActivity"* ]]; then
                echo "Unexpected activity for $prefix: $resumed" >&2
                exit 1
            fi
            for attempt in {1..10}; do
                focus=$(adb shell dumpsys window | grep 'mCurrentFocus=' || true)
                if [[ $focus == *"$package/"* ]]; then break; fi
                if [[ $focus == *"Not Responding: com.android.launcher3"* ]]; then
                    adb shell am force-stop com.android.launcher3
                fi
                sleep 1
            done
            [[ $focus == *"$package/"* ]] || { echo "Unexpected focus: $focus"; exit 1; }
            adb exec-out screencap -p > "$prefix.png"
            file "$prefix.png" | grep 'PNG image data'
            adb shell dumpsys gfxinfo "$package" framestats > "$prefix-gfxinfo.txt"
            adb shell dumpsys meminfo "$package" > "$prefix-meminfo.txt"
        done
    done
done
