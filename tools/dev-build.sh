#!/usr/bin/env bash
# A Gradle lock timeout is retried once through the workspace's
# scripts/agents/lib/kotlin-cache.sh when that checkout is beside this one.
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
if [[ -z "${VIPTV_PLAYBACK_GATEWAY:-}" ]]; then
  gateway=$(python3 "$root/tools/playback_gateway.py" 2>/dev/null || true)
  [[ -z "$gateway" ]] || export VIPTV_PLAYBACK_GATEWAY="$gateway"
fi
if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" && ! -f "$root/local.properties" && -d "$HOME/Android/Sdk" ]]; then
  export ANDROID_HOME="$HOME/Android/Sdk"
fi
export RUSTUP_TOOLCHAIN=${RUSTUP_TOOLCHAIN:-1.98.0}
export LC_ALL=C
cd "$root"
lock=(flock /tmp/viptv-heavy-build.lock)
[[ -n "${VIPTV_HEAVY_SLOT:-}" ]] && lock=()
gradle=(./gradlew "$task" \
  --build-cache "${options[@]}" \
  -Pkotlin.compiler.execution.strategy=in-process \
  -Pkotlin.internal.incremental.enableUnsafeOptimizationsForMultiplatform=true "$@")
common=$(git -C "$root" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || true)
cache_lib=
[[ -z "$common" ]] || cache_lib=$(dirname -- "$(dirname -- "$common")")/scripts/agents/lib/kotlin-cache.sh
if [[ -f "$cache_lib" && -z "${VIPTV_GRADLE_LOCK_RETRY:-}" ]]; then
  # shellcheck source=/dev/null
  . "$cache_lib"
  if declare -F agent_gradle >/dev/null; then
    agent_log=$(mktemp "${TMPDIR:-/tmp}/viptv-agent-gradle-XXXXXX.log")
    code=0
    agent_gradle "$agent_log" "${lock[@]}" "${gradle[@]}" || code=$?
    [[ -e "${agent_log%.log}-lock-timeout.log" ]] || rm -f "$agent_log"
    exit "$code"
  fi
fi
exec "${lock[@]}" "${gradle[@]}"
