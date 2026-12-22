#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"

if [[ "$(uname -s)" != Darwin ]]; then
  echo "The iOS simulator app builds on macOS." >&2
  exit 2
fi

scripts/ci/gradle-retry.sh ./gradlew --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process :composeApp:iosSimulatorXcframework

sdk=$(xcrun --sdk iphonesimulator --show-sdk-path)
triple=arm64-apple-ios16.0-simulator
swift build --package-path iosApp --triple "$triple" --sdk "$sdk" -c debug
bin=$(swift build --package-path iosApp --triple "$triple" --sdk "$sdk" -c debug --show-bin-path)

app="$root/iosApp/build/VIPTVApp.app"
resources="$root/composeApp/build/generated/compose/resourceGenerator/assembledResources/iosSimulatorArm64Main"
test -d "$resources/composeResources"
rm -rf "$app"
mkdir -p "$app/compose-resources"
cp "$root/iosApp/Info.plist" "$app/Info.plist"
cp "$bin/VIPTVApp" "$app/VIPTVApp"
shopt -s nullglob
for bundle in "$bin"/*.bundle; do
  cp -R "$bundle" "$app/"
done
shopt -u nullglob
cp -R "$resources/." "$app/compose-resources/"
codesign --force --sign - --timestamp=none "$app"
printf '%s\n' "$app"
