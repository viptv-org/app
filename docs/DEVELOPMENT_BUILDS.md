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
