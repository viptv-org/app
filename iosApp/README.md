# VIPTV iOS App

Swift package shell hosting the Compose Multiplatform `MainViewController()`
from `app/composeApp` (framework `VIPTVShared`).

## Build the simulator app (macOS)

```sh
bash tools/build_ios_app.sh
```

The script links `VIPTVShared` into `iosApp/Frameworks/VIPTVShared.xcframework`,
builds `iosApp/build/VIPTVApp.app` unsigned and copies the Compose resources.
Run the simulator tests with `./gradlew :composeApp:iosSimulatorArm64Test`.

## Notes

- v1 is remote-only (browser-parity): no local engine on iOS from Kotlin;
  the Rust `LocalEngine` Swift bindings (`app/native/adapters/ios/`) are
  available for the shell to wire as a follow-up.
- `Info.plist` carries the QA ATS exception (`viptv.local.test`) for
  simulator/QA builds only.
- The xcframework holds the iOS simulator slice only; device builds and
  signing are not wired.
