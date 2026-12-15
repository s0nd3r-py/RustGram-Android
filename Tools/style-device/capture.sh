#!/usr/bin/env bash
set -euo pipefail
mkdir -p device-results
[[ $(adb shell getprop ro.kernel.qemu) == 1 || $(adb shell getprop ro.boot.qemu) == 1 ]]
adb shell getprop ro.build.version.sdk > device-results/api.txt
abis=$(adb shell getprop ro.product.cpu.abilist)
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
for firewall in iptables ip6tables; do
    adb shell "$firewall -I OUTPUT 1 ! -o lo -j REJECT"
done
if [[ ${1:-default} == compact ]]; then
    adb shell wm size 900x1800
    adb shell wm density 400
fi
adb shell wm size > device-results/viewport.txt
adb shell wm density >> device-results/viewport.txt
mapfile -t apps < <(find device-app -name 'RustGram-*-arm64-v8a.apk')
[[ ${#apps[@]} == 1 ]]
adb install --abi arm64-v8a "${apps[0]}"
adb install device-probe/*.apk
adb shell pm grant me.s0nd3r.rustgram android.permission.READ_CONTACTS
collect_failure() {
    if [[ -d device-checkpoint ]]; then mv device-checkpoint device-results/checkpoint; fi
    timeout 10s adb exec-out screencap -p > device-results/failure.png || true
    timeout 15s adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-results/ || true
}
trap collect_failure EXIT
# Read only numeric summaries while instrumentation is still running.
collect_metrics() {
    timeout 10s adb shell dumpsys gfxinfo me.s0nd3r.rustgram </dev/null | awk -F: '
        /^(Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile):/ {
            if ($2 ~ /^[[:space:]]*[0-9]+/) print $1, $2 + 0
        }
    ' > device-results/gfxinfo-aggregate.txt || true
    timeout 10s adb shell dumpsys meminfo me.s0nd3r.rustgram </dev/null | awk '
        { for (i=1; i<=NF-2; i++) if ($i == "TOTAL" && $(i+1) ~ /^(PSS|RSS):$/ && $(i+2) ~ /^[0-9]+$/)
            print "TOTAL", $(i+1), $(i+2) + 0 }
    ' > device-results/meminfo-aggregate.txt || true
}
# Only expose the probe's fixed status fields, never application logs.
viewport=${1:-default}
last_checkpoint=''
timeout 15m adb shell am instrument -w -r --abi arm64-v8a me.s0nd3r.rustgram.styledevice/.StyleProbe |
    grep --line-buffered -E '^INSTRUMENTATION_(STATUS: stage=|RESULT: probe=|CODE: )' | tee device-results/status.txt |
    while IFS= read -r line; do
        printf '%s\n' "$line"
        if [[ $viewport == android16 && $line != "$last_checkpoint" && $line =~ ^INSTRUMENTATION_STATUS:\ stage=(dark-)?[123]-(contacts|profile|apply-palette|material-variants|return-appearance|return-chat)$ ]]; then
            # Preserve completed frames separately if the AVD disconnects. Only the final pull counts for validation.
            last_checkpoint=$line
            mkdir -p device-checkpoint
            timeout 15s adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-checkpoint/ </dev/null >/dev/null 2>&1 || true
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
        grep -E '^INSTRUMENTATION_(STATUS: stage=|RESULT: probe=|CODE: )' | tee "device-results/restart-$phase.txt"
    grep -qx "INSTRUMENTATION_RESULT: probe=restart-$phase-passed" "device-results/restart-$phase.txt"
    grep -qx 'INSTRUMENTATION_CODE: -1' "device-results/restart-$phase.txt"
done
trap - EXIT
adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-results/
for shot in {1,3,2}-{cells-draft,settings,appearance,contacts,search,profile,dialog,bottom-sheet,dialogs,chat} {1,3}-compose-picker {3,2}-cells-draft-return \
    {1,3,2}-palettes 1-dialogs-blur blur-evidence-{0,1} dark-{1,3,2}-{settings,profile,dialog,bottom-sheet,dialogs,chat,palettes} \
    {,dark-}3-{appearance-nested,appearance-tabs,appearance-messages,chat-overflow,chat-attachment} \
    {,dark-}3-{rust_auto,material_monochrome,material_mint}-{settings,chat}; do
    test -s "device-results/$shot.png"
done
