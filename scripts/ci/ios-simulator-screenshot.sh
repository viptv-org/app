#!/usr/bin/env bash
set -euo pipefail

app=${1:?usage: ios-simulator-screenshot.sh <app> <png>}
out=${2:?usage: ios-simulator-screenshot.sh <app> <png>}
bundle_id=org.viptv.iosapp
base=${out%.png}
log="$base.log"
unified="$base-unified.log"
diagnostics="$base-diagnostics.txt"

udid=$(xcrun simctl list devices available -j | VIPTV_SIMULATOR_FAMILY="${VIPTV_SIMULATOR_FAMILY:-iPhone}" python3 -c '
import json, os, re, sys
devices = json.load(sys.stdin)["devices"]
family = os.environ["VIPTV_SIMULATOR_FAMILY"]
available = [d for runtime in sorted(devices, reverse=True) for d in devices[runtime]
             if d.get("isAvailable") and d["name"].startswith(family)]
if not available:
    raise SystemExit(f"no available {family} simulator")
if family == "iPad":
    big = [d for d in available if re.search(r"13-inch|12.9-inch", d["name"])]
    device = (big or available)[0]
else:
    island = [d for d in available if re.fullmatch(r"iPhone 1[4-9] Pro|iPhone (1[5-9]|[2-9][0-9])( Pro)?", d["name"])]
    device = (island or available)[0]
print(device["name"], file=sys.stderr)
print(device["udid"])
')
defaults write com.apple.iphonesimulator ConnectHardwareKeyboard -bool NO 2>/dev/null || true
xcrun simctl boot "$udid" 2>/dev/null || true
trap 'xcrun simctl terminate "$udid" "$bundle_id" 2>/dev/null || true; xcrun simctl shutdown "$udid" 2>/dev/null || true; kill "$launch" 2>/dev/null || true; wait "$launch" 2>/dev/null || true' EXIT
xcrun simctl bootstatus "$udid" -b
xcrun simctl spawn "$udid" defaults write com.apple.keyboard.preferences DidShowContinuousPathIntroduction -bool true 2>/dev/null || true
xcrun simctl install "$udid" "$app"
mkdir -p "$(dirname "$out")"
sleep 3
xcrun simctl io "$udid" screenshot "$base-home.png"
xcrun simctl launch --wait-for-debugger "$udid" "$bundle_id" >/dev/null 2>&1 || true
sleep 3
xcrun simctl io "$udid" screenshot "$base-launch-screen.png"
xcrun simctl terminate "$udid" "$bundle_id" 2>/dev/null || true
sleep 1
xcrun simctl launch --console "$udid" "$bundle_id" > "$log" 2>&1 &
launch=$!
frame=0
capture() {
  frame=$((frame + 1))
  xcrun simctl io "$udid" screenshot "$(printf '%s-launch-%02d.png' "$base" "$frame")" 2>/dev/null || true
}
for _ in $(seq 1 16); do capture; done
for _ in $(seq 1 6); do sleep 3; capture; done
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
xcrun simctl terminate "$udid" "$bundle_id" 2>/dev/null || true
sleep 1
SIMCTL_CHILD_VIPTV_IOS_SCREENSHOT=keyboard xcrun simctl launch --console "$udid" "$bundle_id" > "$base-keyboard.log" 2>&1 &
launch=$!
sleep 30
xcrun simctl io "$udid" screenshot "$base-keyboard.png"
if grep -q "Error was captured in composition" "$base-keyboard.log"; then
  echo "The VIPTVApp composition failed for the keyboard capture" >&2
  cat "$base-keyboard.log" >&2
  exit 1
fi
if ! kill -0 "$launch" 2>/dev/null; then
  echo "VIPTVApp exited after the keyboard launch" >&2
  cat "$base-keyboard.log" >&2
  exit 1
fi
printf '%s\n' "$out"
