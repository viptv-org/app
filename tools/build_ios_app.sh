#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"

qa=0
for arg in "$@"; do
  case "$arg" in
    --qa) qa=1 ;;
    *) echo "usage: build_ios_app.sh [--qa]  (--qa adds the simulator's viptv.local.test ATS exception)" >&2; exit 2 ;;
  esac
done

if [[ "$(uname -s)" != Darwin ]]; then
  echo "The iOS simulator app builds on macOS." >&2
  exit 2
fi

scripts/ci/gradle-retry.sh ./gradlew --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process :composeApp:iosSimulatorXcframework :composeApp:writeBuildVersion

sdk=$(xcrun --sdk iphonesimulator --show-sdk-path)
triple=arm64-apple-ios16.0-simulator
swift build --package-path iosApp --triple "$triple" --sdk "$sdk" -c debug
bin=$(swift build --package-path iosApp --triple "$triple" --sdk "$sdk" -c debug --show-bin-path)

app="$root/iosApp/build/VIPTVApp.app"
resources="$root/composeApp/build/generated/compose/resourceGenerator/assembledResources/iosSimulatorArm64Main"
test -d "$resources/composeResources"
rm -rf "$app"
mkdir -p "$app/compose-resources"
cp "$bin/VIPTVApp" "$app/VIPTVApp"
shopt -s nullglob
for bundle in "$bin"/*.bundle; do
  cp -R "$bundle" "$app/"
done
shopt -u nullglob
cp -R "$resources/." "$app/compose-resources/"

assets="$root/iosApp/build/Assets.xcassets"
rm -rf "$assets"
cp -R "$root/iosApp/Assets.xcassets" "$assets"
cp "$root/composeApp/src/desktopMain/resources/viptv-app-icon.png" "$assets/AppIcon.appiconset/viptv-app-icon.png"
minimum=$(plutil -extract MinimumOSVersion raw "$root/iosApp/Info.plist")
xcrun actool "$assets" --compile "$app" --platform iphonesimulator --minimum-deployment-target "$minimum" \
  --target-device iphone --target-device ipad --app-icon AppIcon --accent-color AccentColor --include-all-app-icons \
  --output-partial-info-plist "$root/iosApp/build/actool-info.plist" \
  --output-format human-readable-text --warnings --notices
plutil -p "$root/iosApp/build/actool-info.plist"
test -f "$app/Assets.car"

version=(--version-file "$root/composeApp/build/version/build-version.properties" --out "$app/Info.plist")
if [[ "$qa" == 1 ]]; then version+=(--qa); fi
python3 tools/ios_plist.py write "${version[@]}"

codesign --force --sign - --timestamp=none "$app"
printf '%s\n' "$app"
