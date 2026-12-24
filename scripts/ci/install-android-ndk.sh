#!/usr/bin/env bash
set -uo pipefail

if [[ $# -ne 1 || -z $1 ]]; then
  echo "usage: $0 <ndk-version>" >&2
  exit 2
fi

version=$1
sdk_root=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
package_dir="$sdk_root/ndk/$version"
user_android=${ANDROID_USER_HOME:-$HOME/.android}

installed() {
  local properties="$package_dir/source.properties"
  [[ -f $properties ]] || return 1
  awk -F= -v version="$version" '
    $1 ~ /^Pkg\.Revision/ {
      gsub(/[[:space:]]/, "", $2)
      found = ($2 == version)
    }
    END { exit !found }
  ' "$properties"
}

if installed; then
  echo "Android NDK $version is already installed at $package_dir"
  exit 0
fi

if ! command -v sdkmanager >/dev/null 2>&1; then
  echo "sdkmanager is not on PATH; cannot install Android NDK $version." >&2
  exit 1
fi

script_dir=$(cd -- "$(dirname -- "$0")" && pwd)
"$script_dir/retry.sh" \
  --label "Android NDK $version installation" \
  --clean "$package_dir" \
  --clean "$sdk_root/.temp" \
  --clean "$user_android/.temp" \
  -- sdkmanager "ndk;$version"
status=$?
if (( status == 0 )); then
  if ! installed; then
    echo "sdkmanager completed but Android NDK $version is missing from $package_dir." >&2
    exit 1
  fi
  echo "Android NDK $version installed at $package_dir"
fi
exit "$status"
