#!/usr/bin/env bash
set -euo pipefail

udid=${1:?usage: ios-caption-fixture.sh <booted-simulator-udid> <output-dir>}
dir=${2:?usage: ios-caption-fixture.sh <booted-simulator-udid> <output-dir>}
[[ "${VIPTV_SIMULATOR_FAMILY:-iPhone}" == "iPad" ]] && exit 0
root=$(cd -- "$(dirname -- "$0")/../.." && pwd)
fixture="$root/tools/ios-caption-fixture"
mkdir -p "$dir"

work=$(mktemp -d)
port_file="$work/port"
server=""
cleanup() {
  [[ -n "$server" ]] && kill "$server" 2>/dev/null || true
  rm -rf "$work"
}
trap cleanup EXIT

python3 "$fixture/serve.py" --root "$fixture" > "$port_file" 2>&1 &
server=$!
for _ in $(seq 1 50); do
  [[ -s "$port_file" ]] && break
  sleep 0.1
done
port=$(head -1 "$port_file")
[[ "$port" =~ ^[0-9]+$ ]] || { cat "$port_file" >&2; exit 1; }

xcrun simctl terminate "$udid" org.viptv.iosapp 2>/dev/null || true
sleep 1

capture() {
  local name=$1 path=$2 background=$3 dark=$4
  SIMCTL_CHILD_VIPTV_CAPTION_FIXTURE_URL="http://127.0.0.1:$port/$path" \
  SIMCTL_CHILD_VIPTV_CAPTION_FIXTURE_BACKGROUND="$background" \
  SIMCTL_CHILD_VIPTV_CAPTION_FIXTURE_TEXT="#FFFFFF" \
  SIMCTL_CHILD_VIPTV_CAPTION_FIXTURE_SCALE="1.25" \
  SIMCTL_CHILD_VIPTV_CAPTION_FIXTURE_DARK="$dark" \
    xcrun simctl launch "$udid" org.viptv.iosapp >/dev/null
  sleep 10
  xcrun simctl io "$udid" screenshot "$dir/$name.png" >/dev/null
  xcrun simctl terminate "$udid" org.viptv.iosapp 2>/dev/null || true
  sleep 0.5
}

capture caption-white-none white/index.m3u8 '#00000000' 0
capture caption-white-box white/index.m3u8 '#B3000000' 0
capture caption-dark-none dark/index.m3u8 '#00000000' 1
capture caption-dark-box dark/index.m3u8 '#B3000000' 1

xcrun simctl spawn "$udid" log show --last 3m --style compact --predicate 'process == "VIPTVApp"' \
  > "$dir/caption-fixture.log" 2>&1 || true
printf '%s\n' "$dir/caption-white-none.png" "$dir/caption-white-box.png" "$dir/caption-dark-none.png" "$dir/caption-dark-box.png"
