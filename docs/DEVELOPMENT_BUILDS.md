# Local development builds

Set `JAVA_HOME` to JDK 21 and initialize `native/core` before testing.

```sh
bash tools/dev-build.sh android
bash tools/dev-build.sh web
bash tools/dev-build.sh desktop
bash tools/dev-build.sh test --tests 'org.viptv.app.ExampleTest'
```

`web` and `desktop` compile Kotlin without packaging a distribution. `test`
includes the native desktop prerequisites; use a real test class filter for
focused checks. The helper turns on multiplatform incremental compilation, which
Kotlin marks unsafe: if a build fails or behaves in a way the source can't
explain, delete `composeApp/build/kotlin` and rerun. Under the workspace
`heavy.sh` it uses the slot it was given. Browser interaction testing additionally needs an isolated
Wasm bundle and HTTPS server.

For a full desktop suite on a high-memory machine, run
`./gradlew :composeApp:desktopTest --max-workers=4 -Pviptv.desktopTestForks=4`.
Each fork runs UI tests in its own JVM. The default is one fork.

The Android task builds an x86_64 debug APK for the emulator. Run commands in
the worktree you are editing. Initialize its pinned engine once with
`git submodule update --init native/core`. The helper locates a playback-gateway
checkout next to the primary app checkout and honors `VIPTV_PLAYBACK_GATEWAY`.

On macOS the desktop tasks build libmpv, FFmpeg and their dependency closure from
the sources pinned in `tools/build_mpv_macos.py`. The first run needs
`brew install meson ninja pkgconf autoconf automake libtool gettext` and a few minutes;
later runs reuse `build/mpv-macos` until that script or
`tools/macos-deployment-target.txt` changes.

Set `VIPTV_MAC_NOW_PLAYING=0` (or `-Dviptv.macNowPlaying=0`) to disable the macOS Now Playing and media-key bridge.

Gradle and Kotlin/Native share their user caches. Each worktree keeps its own
`build/rust` and Gradle outputs. Keep them between edits. For cache diagnostics
append `--info --console=plain` and look for `FROM-CACHE`, `UP-TO-DATE`, and
`validated native cache hit`. Run without `clean` for an edit-loop measurement.

The Android release workflow builds every shipped ABI. Its job summary records
compiler, engine, and torrent cache results. Exact native outputs are verified
before packaging. Compare the `cold` scenario with a later `none` or `kotlin` run.

## GraalVM Native Image on Linux x64

For an opt-in desktop executable, keep Gradle on JDK 21 and point `GRAALVM_HOME`
at a [GraalVM 25 JDK](https://www.graalvm.org/downloads/) with Native Image.
Install GCC, zlib development headers and the usual desktop prerequisites,
including [libmpv](DESKTOP_MPV_RUNTIME.md). Use the pinned Rust toolchain.

```sh
RUSTUP_TOOLCHAIN=1.98.0 flock /tmp/viptv-heavy-build.lock bash tools/build_desktop_native_image.sh
composeApp/build/native-image/viptv
```

Gradle prepares the desktop jar and exits before Native Image runs.
`VIPTV_NATIVE_IMAGE_HEAP` defaults to `5600m` and `VIPTV_NATIVE_IMAGE_THREADS` to
`4`. Allow about 8 GiB for the compiler and linker. Keep the whole
`composeApp/build/native-image` directory together. AWT uses the adjacent
libraries and Skiko loads `lib/libjawt.so`. The executable shares the desktop
app's data and cache paths. It has no jpackage update channel.

After changing native dependencies or reflective calls, run the build script
with `--trace`, exercise the affected screens, then close the window normally.
The tracing agent merges its findings into a private copy of
`reachability-metadata.json` under `composeApp/build/native-image-trace.*`.
Review it for machine-specific paths and private data before copying it into
`composeApp/graalvm/agent`. Keep native library and Compose
resource globs in `composeApp/graalvm/payload` so builds work from an empty
cache. Rebuild and check the native executable with a fresh profile, artwork,
search and direct playback.
