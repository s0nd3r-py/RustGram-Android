#!/usr/bin/env bash
set -euo pipefail
# Called after SDK installation, only for the disposable hosted diagnostic AVD.
launcher="${ANDROID_HOME:?}/emulator/emulator"
[[ -f "$launcher" && ! -e "$launcher.real" ]]
mv "$launcher" "$launcher.real"
mkdir -p "${GITHUB_WORKSPACE:?}/device-results"
"$launcher.real" -help-gpu > "$GITHUB_WORKSPACE/device-results/emulator-gpu-help.txt" 2>&1
grep -q 'swangle' "$GITHUB_WORKSPACE/device-results/emulator-gpu-help.txt"
cat > "$launcher" <<'WRAPPER'
#!/usr/bin/env bash
if [[ " $* " != *' -avd '* ]]; then
    exec "$0.real" "$@"
fi
mkdir -p "${GITHUB_WORKSPACE:?}/device-results"
set +e
"$0.real" "$@" > >(tee "$GITHUB_WORKSPACE/device-results/emulator-host.txt") 2>&1 &
emulator_child=$!
printf 'emulator_pid=%s\n' "$emulator_child" > "$GITHUB_WORKSPACE/device-results/emulator-process.txt"
wait "$emulator_child"
emulator_result=$?
printf 'emulator_exit_code=%s\n' "$emulator_result" >> "$GITHUB_WORKSPACE/device-results/emulator-process.txt"
if (( emulator_result > 128 )); then
    printf 'possible_signal=%s\n' "$((emulator_result - 128))" >> "$GITHUB_WORKSPACE/device-results/emulator-process.txt"
fi
exit "$emulator_result"
WRAPPER
chmod +x "$launcher"
