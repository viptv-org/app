#!/usr/bin/env bash
# Reruns a failed Gradle invocation when the failure names a transient repository error.
set -uo pipefail

retryable() {
  local log=$1 section
  section=$(awk '/^[[:space:]]*\* What went wrong:/{found=1} found' "$log")
  if [[ -z $section ]]; then
    section=$(tail -n 100 "$log")
  fi
  if grep -qE 'There were failing tests|tests completed, [1-9][0-9]* failed' <<<"$section"; then
    return 1
  fi
  grep -qiE 'Too Many Requests|HTTP 408|HTTP 429|HTTP 5[0-9][0-9]|status code (408|429|5[0-9][0-9])|Could not (GET|HEAD)|Read timed out|Connect timed out|Connection reset|Remote host terminated|NoHttpResponseException|Received fatal alert|is disabled due to earlier error' <<<"$section"
}

if [[ ${1:-} == --classify ]]; then
  retryable "${2:?}"
  exit
fi

attempts=${CI_GRADLE_ATTEMPTS:-3}
backoff=${CI_GRADLE_BACKOFF:-20}
log=${CI_GRADLE_LOG:-$(mktemp)}
status=0

for (( attempt = 1; attempt <= attempts; attempt++ )); do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if (( status == 0 )) || (( attempt >= attempts )); then
    break
  fi
  retryable "$log" || break
  delay=$(( backoff * attempt ))
  printf 'Gradle failed on a transient repository error; retrying in %ss (attempt %d of %d).\n' \
    "$delay" "$(( attempt + 1 ))" "$attempts" >&2
  sleep "$delay"
done
exit "$status"
