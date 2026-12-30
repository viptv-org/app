#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
if [[ ${1:-} == --help ]]; then
    echo "Usage: GRAALVM_HOME=/path/to/graalvm-25 $0 [--trace] [Gradle options]"
    echo "Build the Linux x64 executable, or use --trace to record reachability metadata on the JVM."
    exit 0
fi
[[ $(uname -sm) == "Linux x86_64" ]] || { echo "Native Image requires Linux x64." >&2; exit 1; }
graal=$(realpath "${GRAALVM_HOME:?Set GRAALVM_HOME to a GraalVM 25 JDK}")
[[ -x "$graal/bin/native-image" && -f "$graal/lib/libjawt.so" ]] && grep -q '^JAVA_VERSION="25\.' "$graal/release" ||
    { echo "GRAALVM_HOME must point to a GraalVM 25 JDK with native-image and AWT." >&2; exit 1; }

trace=false
if [[ ${1:-} == --trace ]]; then trace=true; shift; fi
./gradlew :composeApp:prepareDesktopNativeImage --no-daemon --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process "$@"

input=$PWD/composeApp/build/native-image-input
[[ -s "$input/viptv.jar" && -s "$input/build-version.properties" ]] ||
    { echo "Incomplete desktop Native Image inputs in $input." >&2; exit 1; }
classpath=$input:$input/viptv.jar
main=org.viptv.app.MainKt
if $trace; then
    capture=$(mktemp -d "$PWD/composeApp/build/native-image-trace.XXXXXXXX")
    cp "$input/META-INF/native-image/org.viptv/agent/reachability-metadata.json" "$capture/"
    echo "Review the recorded metadata in $capture after the app closes."
    exec "$graal/bin/java" --enable-native-access=ALL-UNNAMED --add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED \
        "-agentlib:native-image-agent=config-merge-dir=$capture" -cp "$classpath" "$main"
fi

code=$(sed -n 's/^code=//p' "$input/build-version.properties")
version=$(sed -n 's/^name=//p' "$input/build-version.properties")
output=$PWD/composeApp/build/native-image
stage=$(mktemp -d "$output.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
(
    cd "$stage"
    "$graal/bin/native-image" --no-fallback -march=compatibility \
        "-J-Xmx${VIPTV_NATIVE_IMAGE_HEAP:-5600m}" "--parallelism=${VIPTV_NATIVE_IMAGE_THREADS:-4}" \
        -Djava.awt.headless=false --enable-native-access=ALL-UNNAMED --add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED \
        "-Dviptv.version.code=$code" "-Dviptv.version.name=$version" \
        -cp "$classpath" -o viptv "$main"
    install -Dm755 "$graal/lib/libjawt.so" lib/libjawt.so
)
rm -rf -- "$output"
mv -- "$stage" "$output"
echo "$output/viptv"
