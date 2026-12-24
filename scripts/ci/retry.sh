#!/usr/bin/env bash
set -uo pipefail

attempts=${CI_RETRY_ATTEMPTS:-3}
pause=${CI_RETRY_PAUSE:-5}
label=
cleans=()

while (( $# > 0 )); do
  case $1 in
    --attempts) attempts=${2:?}; shift 2 ;;
    --pause) pause=${2:?}; shift 2 ;;
    --label) label=${2:?}; shift 2 ;;
    --clean) cleans+=("${2:?}"); shift 2 ;;
    --) shift; break ;;
    -*) echo "unknown option: $1" >&2; exit 2 ;;
    *) break ;;
  esac
done

if (( $# == 0 )); then
  echo "usage: $0 [--attempts N] [--pause SECONDS] [--label TEXT] [--clean PATH]... command [args...]" >&2
  exit 2
fi

label=${label:-$1}

for (( attempt = 1; attempt <= attempts; attempt++ )); do
  if (( ${#cleans[@]} > 0 )); then
    rm -rf -- "${cleans[@]}"
  fi
  "$@"
  status=$?
  if (( status == 0 )); then
    exit 0
  fi
  if (( attempt == attempts )); then
    printf '%s failed after %d attempts.\n' "$label" "$attempts" >&2
    exit "$status"
  fi
  printf '%s failed; retrying in %ss (attempt %d of %d).\n' \
    "$label" "$pause" "$((attempt + 1))" "$attempts" >&2
  sleep "$pause"
done
