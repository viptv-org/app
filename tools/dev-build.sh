#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "$0")/.." && pwd)
options=(--configuration-cache)
case "${1:-}" in
  android) task=:androidApp:assembleDebug; options=(--no-configuration-cache -Pviptv.abis=x86_64) ;;
  web) task=:composeApp:compileKotlinWasmJs ;;
  desktop) task=:composeApp:compileKotlinDesktop ;;
  test) task=:composeApp:desktopTest ;;
  *) echo "usage: $0 {android|web|desktop|test} [Gradle options]" >&2; exit 2 ;;
esac
shift
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-$HOME/.gradle}
export KONAN_DATA_DIR=${KONAN_DATA_DIR:-$HOME/.konan}
export VIPTV_CARGO_TARGET_DIR=${VIPTV_CARGO_TARGET_DIR:-$root/build/rust}
common=$(git -C "$root" rev-parse --path-format=absolute --git-common-dir)
gateway=$(dirname "$(dirname "$common")")/playback-gateway
if [[ -z "${VIPTV_PLAYBACK_GATEWAY:-}" && -d "$gateway/.git" ]]; then
  export VIPTV_PLAYBACK_GATEWAY="$gateway"
fi
if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" && ! -f "$root/local.properties" && -d "$HOME/Android/Sdk" ]]; then
  export ANDROID_HOME="$HOME/Android/Sdk"
fi
export RUSTUP_TOOLCHAIN=${RUSTUP_TOOLCHAIN:-1.98.0}
export LC_ALL=C
cd "$root"
lock=(flock /tmp/viptv-heavy-build.lock)
[[ -n "${VIPTV_HEAVY_SLOT:-}" ]] && lock=()
exec "${lock[@]}" ./gradlew "$task" \
  --build-cache "${options[@]}" \
  -Pkotlin.compiler.execution.strategy=in-process \
  -Pkotlin.internal.incremental.enableUnsafeOptimizationsForMultiplatform=true "$@"
