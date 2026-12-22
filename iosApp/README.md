# VIPTV iOS App

Swift package shell hosting the Compose Multiplatform `MainViewController()`
from `app/composeApp` (framework `VIPTVShared`).

## Build the simulator app (macOS)

```sh
bash tools/build_ios_app.sh          # release keys, default ATS
bash tools/build_ios_app.sh --qa     # adds the viptv.local.test ATS exception
```

The script links `VIPTVShared` into `iosApp/Frameworks/VIPTVShared.xcframework`,
builds `iosApp/build/VIPTVApp.app` unsigned, compiles `iosApp/Assets.xcassets`
with `actool`, writes the bundle's `Info.plist` and copies the Compose resources.
`--qa` merges `iosApp/Info-QA.plist`, which holds the QA-only self-signed origin
exception; a release build keeps default ATS. Run the simulator tests with
`./gradlew :composeApp:iosSimulatorArm64Test`.

## Bundle metadata

`iosApp/Info.plist` is the release plist; iOS reads the built copy. It declares
`UILaunchScreen` as the `LaunchBackground` colour from `Assets.xcassets` (the app
background, so nothing flashes white before the first Compose frame), the
`AppIcon`, ProMotion, the orientations the responsive UI already lays out, and a
dark appearance. `UIBackgroundModes` is not here: app#1672 owns the audio session.

`CFBundleShortVersionString` and `CFBundleVersion` in the checked-in plist are
placeholders. `:composeApp:writeBuildVersion` records the git version the desktop
and Android builds use in `composeApp/build/version/build-version.properties`, and
`tools/build_ios_app.sh` writes `0.1.<commit count>` and the version code into the
built bundle. Apple accepts three dot-separated integers at most, so the commit
shorthand stays out. `tools/ios_plist.py check` asserts the built bundle's keys,
and its `--self-test` proves each one fails the check when missing.

`Assets.xcassets/AppIcon.appiconset` names the icon bitmap the build copies in:
`composeApp/src/desktopMain/resources/viptv-app-icon.png`, the 1024 px icon that
`tools/make_launcher_assets.py` generates for Android and desktop.

## Notes

- v1 is remote-only (browser-parity): no local engine on iOS from Kotlin;
  the Rust `LocalEngine` Swift bindings (`app/native/adapters/ios/`) are
  available for the shell to wire as a follow-up.
- The xcframework holds the iOS simulator slice only; device builds and
  signing are not wired.
