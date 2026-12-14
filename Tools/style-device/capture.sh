#!/usr/bin/env bash
set -euo pipefail
mkdir -p device-results
[[ $(adb shell getprop ro.kernel.qemu) == 1 ]]
abis=$(adb shell getprop ro.product.cpu.abilist)
printf '%s\n' "$abis" > device-results/abis.txt
[[ ,$abis, == *,arm64-v8a,* && ,$abis, == *,x86_64,* ]] || {
    echo 'Google APIs emulator lacks ARM64 translation' >&2
    exit 1
}

# This fresh Google APIs AVD has no accounts. Block external traffic before installation.
adb root
adb wait-for-device
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
for firewall in iptables ip6tables; do
    adb shell "$firewall -I OUTPUT 1 ! -o lo -j REJECT"
done
mapfile -t apps < <(find device-app -name 'RustGram-*-arm64-v8a.apk')
[[ ${#apps[@]} == 1 ]]
adb install --abi arm64-v8a "${apps[0]}"
adb install device-probe/*.apk
adb shell pm grant me.s0nd3r.rustgram android.permission.READ_CONTACTS
collect_failure() {
    timeout 10s adb exec-out screencap -p > device-results/failure.png || true
    timeout 15s adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-results/ || true
}
trap collect_failure EXIT
# Only expose the probe's fixed status fields, never application logs.
timeout 7m adb shell am instrument -w -r --abi arm64-v8a me.s0nd3r.rustgram.styledevice/.StyleProbe |
    grep --line-buffered -E '^INSTRUMENTATION_(STATUS: stage=|RESULT: probe=|CODE: )' | tee device-results/status.txt
grep -qx 'INSTRUMENTATION_RESULT: probe=passed' device-results/status.txt
grep -qx 'INSTRUMENTATION_CODE: -1' device-results/status.txt
trap - EXIT
adb pull /data/user/0/me.s0nd3r.rustgram/files/style-device/. device-results/
for shot in {1,3,2}-{cells-draft,settings,appearance,contacts,search,profile,dialog,bottom-sheet,dialogs,chat} {1,3}-compose-picker {3,2}-cells-draft-return \
    dark-{1,3}-{settings,profile,dialog,bottom-sheet,dialogs,chat}; do
    test -s "device-results/$shot.png"
done
