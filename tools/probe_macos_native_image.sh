#!/usr/bin/env bash
set -euo pipefail
stage=$(mktemp -d "${RUNNER_TEMP:-/tmp}/viptv-mac.XXXXXXXX")
cp "$(dirname "$0")/MacWindowProbe.java" "$stage"
cd "$stage"
curl --fail --location --retry 3 -o graalvm.tar.gz \
    https://github.com/graalvm/graalvm-ce-builds/releases/download/graal-25.6.5.1/graalvm-community-jdk-25i6-25.0.5.1_macos-aarch64_bin.tar.gz
echo '19ef5175f18fe2a957a5ec4cc3dd263a164e88ae621cf80ee1c715ede72469f0  graalvm.tar.gz' | shasum -a 256 -c -
mkdir jdk
tar -xzf graalvm.tar.gz -C jdk --strip-components=1
export JAVA_HOME=$stage/jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
javac MacWindowProbe.java
java -Djava.awt.headless=false -agentlib:native-image-agent=config-output-dir=metadata MacWindowProbe
native-image --no-fallback -Ob -Djava.awt.headless=false -H:Preserve=module=java.desktop \
    -H:ConfigurationFileDirectories=metadata -o window MacWindowProbe
python3 -c 'import subprocess; subprocess.run(["./window", "-Djava.home=."], check=True, timeout=60)'
