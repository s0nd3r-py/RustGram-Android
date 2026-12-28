#!/usr/bin/env bash
set -euo pipefail
[[ $GITHUB_ACTIONS == true && $RUNNER_ENVIRONMENT == github-hosted ]]
mapfile -t apps < <(find device-app -type f -name 'RustGram-*-arm64-v8a.apk')
[[ ${#apps[@]} == 1 ]]
mkdir -p TMessagesProj/config device-probe
store=TMessagesProj/config/release.keystore
[[ ! -e $store ]] || exit 1
export RELEASE_STORE_PASSWORD RELEASE_KEY_ALIAS=avd_probe RELEASE_KEY_PASSWORD
RELEASE_STORE_PASSWORD=$(openssl rand -hex 24)
RELEASE_KEY_PASSWORD=$(openssl rand -hex 24)
trap 'rm -f "$store"' EXIT
keytool -genkeypair -storetype JKS -keystore "$store" -alias "$RELEASE_KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 2 \
  -storepass:env RELEASE_STORE_PASSWORD -keypass:env RELEASE_KEY_PASSWORD -dname 'CN=Temporary Android Test'
signer=$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n 1)
"$signer" verify "${apps[0]}"
"$signer" sign --ks "$store" --ks-pass env:RELEASE_STORE_PASSWORD --key-pass env:RELEASE_KEY_PASSWORD \
  --out device-probe/app.apk "${apps[0]}"
if [[ -d device-base ]]; then
  mapfile -t bases < <(find device-base -type f -name 'RustGram-*-arm64-v8a.apk')
  [[ ${#bases[@]} == 1 ]]
  "$signer" verify "${bases[0]}"
  "$signer" sign --ks "$store" --ks-pass env:RELEASE_STORE_PASSWORD --key-pass env:RELEASE_KEY_PASSWORD --out device-probe/base.apk "${bases[0]}"
  sha256sum "${bases[0]}" device-probe/base.apk > device-results/baseline/apk-sha256.txt
fi
bash gradlew -p Tools/style-device assembleRelease --no-daemon --max-workers=2
cp Tools/style-device/build/outputs/apk/release/*.apk device-probe/probe.apk
for a in device-probe/*.apk; do
  # The app and the probe can use different v2/v3 schemes. Compare the actual certificates.
  digest=$("$signer" verify --print-certs "$a" | awk '/certificate SHA-256 digest:/ {print $NF}' | sort -u)
  [[ $digest =~ ^[a-fA-F0-9]{64}$ ]] || { echo "Expected one signing certificate for $a"; exit 1; }
  printf '%s %s
' "$digest" "$a" >> device-results/test-certificates.txt
done
[[ $(cut -d' ' -f1 device-results/test-certificates.txt | sort -u | wc -l) == 1 ]]
sha256sum "${apps[0]}" device-probe/{app,probe}.apk > device-results/apk-sha256.txt
