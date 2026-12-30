#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
if [[ ${1:-} == --help ]]; then
    echo "Usage: GRAALVM_HOME=/path/to/graalvm-25 $0 [--trace | --prepared] [Gradle options]"
    echo "Build the Linux x64 native app, or use --trace to record reachability metadata on the JVM."
    exit 0
fi
[[ $(uname -sm) == "Linux x86_64" ]] || { echo "Native Image requires Linux x64." >&2; exit 1; }
graal=$(realpath "${GRAALVM_HOME:?Set GRAALVM_HOME to a GraalVM 25 JDK}")
[[ -x "$graal/bin/native-image" && -f "$graal/lib/libjawt.so" ]] && grep -q '^JAVA_VERSION="25\.' "$graal/release" ||
    { echo "GRAALVM_HOME must point to a GraalVM 25 JDK with native-image and AWT." >&2; exit 1; }

trace=false
if [[ ${1:-} == --trace ]]; then trace=true; shift; fi
if [[ ${1:-} != --prepared ]]; then
    ./gradlew :composeApp:prepareDesktopNativeImage --no-daemon --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process "$@"
fi

input=$PWD/composeApp/build/native-image-input
[[ -s "$input/viptv.jar" && -s "$input/VIPTV.cfg" ]] ||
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

python3 tools/stage_linux_engine.py "$input/viptv.jar" "$graal/bin/jar"
output=$PWD/composeApp/build/native-image
stage=$(mktemp -d "$output.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
mkdir "$stage/bin"
compiler=("$graal/bin/native-image")
if [[ -n ${VIPTV_NATIVE_IMAGE_CONTAINER:-} ]]; then
    engine=(docker)
    docker info >/dev/null 2>&1 || engine=(sudo -n docker)
    image=$VIPTV_NATIVE_IMAGE_CONTAINER
    if [[ $image == baseline ]]; then image=$("${engine[@]}" build --quiet tools/linux-native); fi
    compiler=("${engine[@]}" run --rm --network=none --read-only --cap-drop=ALL --security-opt=no-new-privileges
        --user "$(id -u):$(id -g)" --tmpfs /tmp:exec,size=2g -e HOME=/tmp
        -v "$graal:$graal:ro" -v "$input:$input:ro" -v "$stage/bin:$stage/bin" -w "$stage/bin"
        --entrypoint "$graal/bin/native-image" "$image")
fi
(
    cd "$stage/bin"
    "${compiler[@]}" --no-fallback -Os -march=compatibility \
        "-J-Xmx${VIPTV_NATIVE_IMAGE_HEAP:-5600m}" "--parallelism=${VIPTV_NATIVE_IMAGE_THREADS:-4}" \
        -Djava.awt.headless=false --enable-native-access=ALL-UNNAMED --add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED \
        -cp "$classpath" -o VIPTV "$main"
    strip --strip-unneeded VIPTV
    install -Dm755 "$graal/lib/libjawt.so" lib/libjawt.so
)
install -Dm644 "$input/VIPTV.cfg" "$stage/lib/app/VIPTV.cfg"
install -Dm755 packaging/linux/legacy-launcher.sh "$stage/bin/VIPTV-Experiment"
install -Dm644 composeApp/src/desktopMain/resources/viptv-app-icon-256.png "$stage/lib/VIPTV.png"
ln "$stage/lib/VIPTV.png" "$stage/lib/VIPTV-Experiment.png"
chmod 755 "$stage"
rm -rf -- "$output"
mv -- "$stage" "$output"
echo "$output/bin/VIPTV"
