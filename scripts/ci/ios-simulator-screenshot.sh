#!/usr/bin/env bash
set -euo pipefail

app=${1:?usage: ios-simulator-screenshot.sh <app> <png>}
out=${2:?usage: ios-simulator-screenshot.sh <app> <png>}
bundle_id=org.viptv.iosapp
base=${out%.png}
log="$base.log"
unified="$base-unified.log"
diagnostics="$base-diagnostics.txt"

udid=$(xcrun simctl list devices available -j | python3 -c '
import json, re, sys
devices = json.load(sys.stdin)["devices"]
phones = [d for runtime in sorted(devices, reverse=True) for d in devices[runtime]
          if d.get("isAvailable") and d["name"].startswith("iPhone")]
island = [d for d in phones if re.fullmatch(r"iPhone 1[4-9] Pro|iPhone (1[5-9]|[2-9][0-9])( Pro)?", d["name"])]
if not phones:
    raise SystemExit("no available iPhone simulator")
device = (island or phones)[0]
print(device["name"], file=sys.stderr)
print(device["udid"])
')
xcrun simctl boot "$udid" 2>/dev/null || true
trap 'xcrun simctl terminate "$udid" "$bundle_id" 2>/dev/null || true; xcrun simctl shutdown "$udid" 2>/dev/null || true; kill "$launch" 2>/dev/null || true; wait "$launch" 2>/dev/null || true' EXIT
xcrun simctl bootstatus "$udid" -b
xcrun simctl install "$udid" "$app"
mkdir -p "$(dirname "$out")"
xcrun simctl launch --console "$udid" "$bundle_id" > "$log" 2>&1 &
launch=$!
for _ in $(seq 1 120); do
  xcrun simctl spawn "$udid" launchctl list 2>/dev/null | grep "^[0-9].*UIKitApplication:$bundle_id" >/dev/null && break
  sleep 1
done
sleep 45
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
bash "$(dirname -- "$0")/ios-caption-fixture.sh" "$udid" "$(dirname -- "$out")"
printf '%s\n' "$out"
