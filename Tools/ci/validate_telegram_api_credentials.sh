#!/usr/bin/env bash
set -euo pipefail

app_id="${TELEGRAM_APP_ID:-}"
app_hash="${TELEGRAM_APP_HASH:-}"

if [[ ! "$app_id" =~ ^[1-9][0-9]*$ || "$app_id" == "4" ]]; then
  echo "A valid, non-sample TELEGRAM_APP_ID secret is required for APK builds." >&2
  exit 1
fi

if [[ ! "$app_hash" =~ ^[[:xdigit:]]{32}$ ]]; then
  echo "A valid TELEGRAM_APP_HASH secret is required for APK builds." >&2
  exit 1
fi

{
  printf 'TELEGRAM_APP_ID=%s\n' "$app_id"
  printf 'TELEGRAM_APP_HASH=%s\n' "$app_hash"
} >> "$GITHUB_ENV"
