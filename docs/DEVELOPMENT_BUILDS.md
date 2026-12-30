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

## Native desktop releases

The `KMP platform builds` workflow builds GraalVM Native Image for Linux x64
and Windows x64. A manual run with `desktop=release` verifies both, including
upgrades from the previous Debian package and Windows MSI, without publishing. Select `linux` or
`windows` to build one. Choose `macos-tests` to check the title band and View menu on
the JVM, or `macos-probe` to check a native AWT window on Apple Silicon.
Neither Mac check produces an installer.

Use JDK 21 to run Gradle, a full git checkout, Rust 1.98.0 and the
[portable mpv runtime](DESKTOP_MPV_RUNTIME.md) in `VIPTV_MPV_RUNTIME_DIR`.
Use [GraalVM 25](https://www.graalvm.org/downloads/) for Native Image.
Keep `./gradlew :composeApp:run` and `:composeApp:desktopTest` on the JVM.

On Linux set `GRAALVM_HOME`, install GCC, zlib development headers and
`dpkg-deb`, and run the following from the repository root.

```sh
VIPTV_NATIVE_IMAGE_CONTAINER=baseline RUSTUP_TOOLCHAIN=1.98.0 flock /tmp/viptv-heavy-build.lock bash tools/build_desktop_native_image.sh \
    '-Pviptv.updateFallback=https://github.com/viptv-org/app/releases/download/update-feed/update-{slug}.json'
python3 tools/verify_desktop.py
python3 tools/package_desktop_installer.py
python3 tools/check_packaged_version.py composeApp/build/desktop-release
```

Gradle stages the jar and exits before Native Image runs. On Linux only the
copy of the Rust engine in that jar is stripped. Its exported symbols must
match the original library. Allow about 8 GiB
for the compiler and linker. `VIPTV_NATIVE_IMAGE_HEAP` defaults to `5600m`
and `VIPTV_NATIVE_IMAGE_THREADS` to `4`. The `baseline` option builds the
Ubuntu 22.04 compiler image in `tools/linux-native` and runs the compiler in
it without network access. Omit it for local builds on hosts with baseline
x86-64 startup objects.

The Linux executable is `composeApp/build/native-image/bin/VIPTV`. Keep the
image together. The adjacent libraries include the AWT shims and
`bin/lib/libjawt.so`. The updater detects the installed archive or Debian
package from the executable path.

On Windows run `:composeApp:prepareDesktopNativeImage` with the same fallback
property. In a Visual Studio x64 developer PowerShell with GraalVM as
`JAVA_HOME` and WiX 3 in `WIX`, run `tools/windows-native.ps1`, then the
same three Python checks. The installer uses the existing per-user MSI
upgrade code. Only the files in `composeApp/build/desktop-release` are
uploaded as the desktop artifact. `VIPTV.cfg` is for the update publisher.

After changing native dependencies or reflective calls, run the build script
with `--trace`, exercise the affected screens, then close the window normally.
The tracing agent merges its findings into a private copy of
`reachability-metadata.json` under `composeApp/build/native-image-trace.*`.
Review it for machine-specific paths and private data before copying it into
`composeApp/graalvm/agent`. Keep native library and Compose
resource globs in `composeApp/graalvm/payload` so builds work from an empty
cache. Rebuild and check the native executable with a fresh profile, artwork,
search and direct playback.
