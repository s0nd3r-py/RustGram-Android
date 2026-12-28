#!/usr/bin/env bash
# Only retry dependency transport failures. Keep Gradle's exit code for broken builds.
set -euo pipefail
log=$(mktemp)
trap 'rm -f -- "$log"' EXIT
for attempt in 1 2 3; do
  if bash ./gradlew "$@" 2>&1 | tee "$log"; then
    exit 0
  else
    rc=$?
  fi
  if (( attempt == 3 )) || ! grep -Eq 'Received status code (429|502|503|504) from server' "$log"; then
    exit "$rc"
  fi
  echo "::warning::Dependency server temporarily unavailable. Retrying Gradle after backoff ($attempt/2)."
  sleep "$((attempt * 35))"
done
