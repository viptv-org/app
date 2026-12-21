#!/usr/bin/env bash
set -euo pipefail

app=${1:?usage: ios-simulator-screenshot.sh <app> <png>}
out=${2:?usage: ios-simulator-screenshot.sh <app> <png>}
bundle_id=org.viptv.iosapp

udid=$(xcrun simctl list devices available -j | python3 -c '
import json, sys
devices = json.load(sys.stdin)["devices"]
for runtime in sorted(devices, reverse=True):
    for device in devices[runtime]:
        if device.get("isAvailable") and "iPhone" in device["name"]:
            print(device["udid"])
            raise SystemExit
raise SystemExit("no available iPhone simulator")
')
xcrun simctl boot "$udid" 2>/dev/null || true
trap 'xcrun simctl terminate "$udid" "$bundle_id" 2>/dev/null || true; xcrun simctl shutdown "$udid" 2>/dev/null || true' EXIT
xcrun simctl bootstatus "$udid" -b
xcrun simctl install "$udid" "$app"
launched=$(xcrun simctl launch "$udid" "$bundle_id")
pid=${launched##*: }
sleep 15
if ! ps -p "$pid" >/dev/null; then
  xcrun simctl spawn "$udid" log show --last 2m --style compact --predicate 'process == "VIPTVApp"' >&2 || true
  exit 1
fi
mkdir -p "$(dirname "$out")"
xcrun simctl io "$udid" screenshot "$out"
printf '%s\n' "$out"
