#!/usr/bin/env bash
# Runs ./gradlew with the given arguments, and runs it again if it failed
# because a Maven repository rate-limited us (HTTP 429). Gradle already
# retries each download itself (see gradle.properties); this covers a
# rate limit that outlasts those retries. Any other failure fails at once.
#
# GRADLE_RATE_LIMIT_ATTEMPTS (default 3) and GRADLE_RATE_LIMIT_WAIT
# (seconds before the first rerun, default 60, doubled each time) tune it.
set -uo pipefail

attempts="${GRADLE_RATE_LIMIT_ATTEMPTS:-3}"
wait_sec="${GRADLE_RATE_LIMIT_WAIT:-60}"
log="$(mktemp)"
trap 'rm -f "$log"' EXIT

for ((attempt = 1; ; attempt++)); do
  ./gradlew "$@" 2>&1 | tee "$log"
  status="${PIPESTATUS[0]}"
  if [[ "$status" -eq 0 ]]; then
    exit 0
  fi
  if ! grep -qE 'status code 429|Too Many Requests' "$log"; then
    exit "$status"
  fi
  if [[ "$attempt" -ge "$attempts" ]]; then
    echo "::error::Gradle was still rate-limited after $attempts attempts."
    exit "$status"
  fi
  echo "::warning::Gradle was rate-limited (HTTP 429); retrying in ${wait_sec}s (attempt $((attempt + 1)) of $attempts)."
  sleep "$wait_sec"
  wait_sec=$((wait_sec * 2))
done
