#!/usr/bin/env bash
set -euo pipefail
stage=$(mktemp -d "${RUNNER_TEMP:-/tmp}/viptv-mac.XXXXXXXX")
cp "$(dirname "$0")/MacWindowProbe.java" "$stage"
cd "$stage"
curl --fail --location --retry 3 -o graalvm.tar.gz \
    https://github.com/bell-sw/LibericaNIK/releases/download/25.0.5.1%2B1-25.0.5.1%2B6/bellsoft-liberica-vm-full-openjdk25.0.5.1%2B6-25.0.5.1%2B1-macos-aarch64.tar.gz
echo '6bf6090b167deef3cd5af7c6e729941932f111a04c55e3e84fe76fde5456fc7b  graalvm.tar.gz' | shasum -a 256 -c -
mkdir jdk
tar -xzf graalvm.tar.gz -C jdk --strip-components=1
export JAVA_HOME=$stage/jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
javac MacWindowProbe.java
java -Djava.awt.headless=false -agentlib:native-image-agent=config-output-dir=metadata MacWindowProbe
native-image --no-fallback -Ob -Djava.awt.headless=false -H:Preserve=module=java.desktop \
    -H:ConfigurationFileDirectories=metadata -o window MacWindowProbe
python3 -c 'import subprocess; subprocess.run(["./window", "-Djava.home=."], check=True, timeout=60)'
