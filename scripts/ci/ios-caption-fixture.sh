#!/usr/bin/env bash
set -euo pipefail

udid=${1:?usage: ios-caption-fixture.sh <booted-simulator-udid> <output-dir>}
dir=${2:?usage: ios-caption-fixture.sh <booted-simulator-udid> <output-dir>}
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

app="$work/CaptionFixture.app"
mkdir -p "$app"
sdk=$(xcrun --sdk iphonesimulator --show-sdk-path)
xcrun --sdk iphonesimulator swiftc -target arm64-apple-ios16.0-simulator -sdk "$sdk" \
  -o "$app/CaptionFixture" "$fixture/main.swift"
cat > "$app/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleExecutable</key>
    <string>CaptionFixture</string>
    <key>CFBundleIdentifier</key>
    <string>org.viptv.captionfixture</string>
    <key>CFBundleName</key>
    <string>CaptionFixture</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>1.0</string>
    <key>CFBundleVersion</key>
    <string>1</string>
    <key>LSRequiresIPhoneOS</key>
    <true/>
    <key>MinimumOSVersion</key>
    <string>16.0</string>
    <key>NSAppTransportSecurity</key>
    <dict>
        <key>NSAllowsArbitraryLoads</key>
        <true/>
    </dict>
    <key>UILaunchScreen</key>
    <dict/>
    <key>UIDeviceFamily</key>
    <array>
        <integer>1</integer>
    </array>
</dict>
</plist>
PLIST
codesign --force --sign - --timestamp=none "$app" >/dev/null

xcrun simctl terminate "$udid" org.viptv.iosapp 2>/dev/null || true
xcrun simctl install "$udid" "$app"

capture() {
  local name=$1 mode=$2 scale=$3 text=$4 background=$5
  SIMCTL_CHILD_CAPTION_FIXTURE_URL="http://127.0.0.1:$port/index.m3u8" \
  SIMCTL_CHILD_CAPTION_FIXTURE_MODE="$mode" \
  SIMCTL_CHILD_CAPTION_FIXTURE_SCALE="$scale" \
  SIMCTL_CHILD_CAPTION_FIXTURE_TEXT="$text" \
  SIMCTL_CHILD_CAPTION_FIXTURE_BACKGROUND="$background" \
    xcrun simctl launch "$udid" org.viptv.captionfixture >/dev/null
  sleep 5
  xcrun simctl io "$udid" screenshot "$dir/$name.png" >/dev/null
  xcrun simctl terminate "$udid" org.viptv.captionfixture 2>/dev/null || true
  sleep 0.5
}

capture caption-before none 1.0 '#FFFFFF' '#00000000'
capture caption-outline outline 1.5 '#FFFFFF' '#00000000'
capture caption-box box 1.25 '#FFD54A' '#B3000000'

xcrun simctl spawn "$udid" log show --last 2m --style compact --predicate 'process == "CaptionFixture"' \
  > "$dir/caption-fixture.log" 2>&1 || true
printf '%s\n' "$dir/caption-before.png" "$dir/caption-outline.png" "$dir/caption-box.png"
