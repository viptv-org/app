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
sleep 20
mkdir -p "$(dirname "$out")"
xcrun simctl io "$udid" screenshot "$out"
alive=0
ps -p "$pid" >/dev/null 2>&1 && alive=1
xcrun simctl spawn "$udid" launchctl list 2>/dev/null | grep -q "$bundle_id" && alive=1
if [[ "$alive" -ne 1 ]]; then
  echo "VIPTVApp is not running after launch (pid $pid)" >&2
  xcrun simctl spawn "$udid" log show --last 3m --style compact --predicate 'process == "VIPTVApp"' >&2 || true
  find "$HOME/Library/Logs/DiagnosticReports" -maxdepth 1 -name 'VIPTVApp*' -mmin -10 -exec head -c 8000 {} \; >&2 2>/dev/null || true
  exit 1
fi
printf '%s\n' "$out"
