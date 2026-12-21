#!/usr/bin/env bash
set -euo pipefail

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
if [[ "${1:-}" == boot ]]; then
  xcrun simctl boot "$udid"
  exit
fi

app=${1:?usage: ios-simulator-screenshot.sh boot | <app> <png>}
out=${2:?usage: ios-simulator-screenshot.sh boot | <app> <png>}
bundle_id=org.viptv.iosapp
base=${out%.png}
log="$base.log"
unified="$base-unified.log"
diagnostics="$base-diagnostics.txt"

xcrun simctl boot "$udid" 2>/dev/null || true
trap 'xcrun simctl terminate "$udid" "$bundle_id" 2>/dev/null || true; xcrun simctl shutdown "$udid" 2>/dev/null || true; kill "$launch" 2>/dev/null || true; wait "$launch" 2>/dev/null || true' EXIT
xcrun simctl bootstatus "$udid" -b
xcrun simctl install "$udid" "$app"
mkdir -p "$(dirname "$out")"
xcrun simctl launch --console "$udid" "$bundle_id" > "$log" 2>&1 &
launch=$!
sleep 25
xcrun simctl io "$udid" screenshot "$out"
xcrun simctl spawn "$udid" log show --last 3m --style compact --predicate 'process == "VIPTVApp" OR process == "ReportCrash" OR ((process == "SpringBoard" OR process == "RunningBoard") AND eventMessage CONTAINS "VIPTVApp")' > "$unified" 2>&1 || true
find "$HOME/Library/Logs/DiagnosticReports" -maxdepth 1 -type f -mmin -10 -print 2>/dev/null > "$diagnostics" || true
find "$HOME/Library/Logs/DiagnosticReports" -maxdepth 1 -type f -mmin -10 -name 'VIPTVApp*' -exec cp {} "$(dirname "$out")/" \; 2>/dev/null || true
pid=$(sed -n 's/.*iosapp: *\([0-9][0-9]*\).*/\1/p' "$log" | head -1)
if [[ -n "$pid" ]]; then
  ps -p "$pid" >/dev/null 2>&1 && echo "alive pid $pid" >> "$unified"
fi
xcrun simctl spawn "$udid" launchctl list 2>/dev/null | grep "$bundle_id" >> "$unified" || true
if grep -q "Error was captured in composition" "$log"; then
  echo "The VIPTVApp composition failed" >&2
  cat "$log" >&2
  exit 1
fi
if ! kill -0 "$launch" 2>/dev/null; then
  echo "VIPTVApp exited after launch" >&2
  cat "$log" >&2
  exit 1
fi
printf '%s\n' "$out"
