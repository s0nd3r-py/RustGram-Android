#!/usr/bin/env bash
# Configure the physical scanout too. A wm override leaves SurfaceFlinger scaling to 1080p.
set -euo pipefail
config="${ANDROID_AVD_HOME:-${ANDROID_USER_HOME:-$HOME/.android}/avd}/rustgram.avd/config.ini"
[[ -f "$config" ]]
sed -i -E '/^(hw\.lcd\.(width|height|density)|skin\.(name|path|dynamic))[[:space:]]*=/d' "$config"
cat >> "$config" <<'INI'

hw.lcd.width=540
hw.lcd.height=1140
hw.lcd.density=220
skin.name=540x1140
skin.path=540x1140
skin.dynamic=yes
INI
