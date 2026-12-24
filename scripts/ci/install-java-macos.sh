#!/usr/bin/env bash
set -euo pipefail

version=21.0.13.1+2
sha256=48067f2b7c958ed104a9d8a5749be7d25220b0a356b4d2d1bcfaab3e16ad0b14
archive=OpenJDK21U-jdk_aarch64_mac_hotspot_${version/+/_}.tar.gz
url=https://github.com/adoptium/temurin21-binaries/releases/download/jdk-${version/+/%2B}/$archive

if [[ $(uname -m) != arm64 ]]; then
  echo "The pinned Java $version is for Apple silicon, not $(uname -m)." >&2
  exit 1
fi

script_dir=$(cd -- "$(dirname -- "$0")" && pwd)
install_dir=$RUNNER_TEMP/java-$version
download=$RUNNER_TEMP/$archive

"$script_dir/retry.sh" --label "Java $version download" --clean "$download" \
  -- curl --fail --silent --show-error --location --output "$download" "$url"

if ! printf '%s  %s\n' "$sha256" "$download" | shasum -a 256 -c - >/dev/null; then
  echo "Java $version has the wrong SHA-256: $(shasum -a 256 "$download" | cut -d ' ' -f 1)" >&2
  rm -f -- "$download"
  exit 1
fi

rm -rf -- "$install_dir"
mkdir -p "$install_dir"
tar -xzf "$download" -C "$install_dir" --strip-components 1
rm -f -- "$download"

java_home=$install_dir/Contents/Home
"$java_home/bin/java" -version
echo "JAVA_HOME=$java_home" >> "$GITHUB_ENV"
echo "$java_home/bin" >> "$GITHUB_PATH"
