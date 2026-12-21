# Desktop native image (Linux x64, experimental)

The release desktop packages stay jlink + jpackage. Two opt-in Gradle tasks build the
same app as a GraalVM native image. Both need GraalVM 25 (`GRAALVM_HOME` or
`-Pviptv.graalvmHome`).

```sh
./gradlew :composeApp:desktopNativeImage          # build/native-image/viptv (~6 GB RSS while building)
./gradlew :composeApp:desktopNativeImageAgent     # run the app under the tracing agent
```

Ship the whole `build/native-image` directory: AWT's libraries sit next to `viptv`,
and `lib/libjawt.so` is where Skiko looks for `${java.home}/lib/libjawt.so`.

Metadata lives in `composeApp/graalvm`:

- `agent/` is merged by `desktopNativeImageAgent`. Use the screens you changed, then
  close the window normally: the agent writes on a clean exit only.
- `payload/` is hand-written. It embeds the native payload (Skiko, the engine, the
  mpv runtime, the torrent worker, JNA) and every Compose resource. The agent misses
  them once a previous run has extracted them to the user cache.

A missing entry still builds and fails only when that code path runs.
`Res.getUri` gives `resource:` URIs that Coil can't open in the native image.
