# Android app updates

The Android app (phone, tablet, Android TV, Fire TV) updates itself from the
server it is signed in to (app#64). It checks quietly, downloads a newer build
in the background, verifies it and then shows **Update ready: Install**. One
tap opens Android's own install confirmation; sideloaded installs cannot be
silent. Desktop and web have no feed and no in-app delivery: the web reloads
the page when a server asks for a newer build.

## Versions

`androidApp/build.gradle.kts` derives the version from git, for debug and
release builds alike, so the same commit always builds the same version:

| Field | Value | Example |
|---|---|---|
| `versionCode` | `1000 + git rev-list --count HEAD` | `1312` |
| `versionName` | `0.1.<count>+<7-char sha>` | `0.1.312+a1b2c3d` |

A later commit on `main` always has a higher count, so every new `main` build
has a higher `versionCode`. A branch build has the count of its own history.
Merging the branch adds at least the merge commit, so `main` stays ahead of it.
Without git (a source archive) the build is `0.1.0+unknown` with
`versionCode` 1000. Builds from before this change are `versionCode` 1. Every
newer build upgrades over them, and none of them can be installed back over a
newer build without uninstalling.

Settings › About shows the version, the update state, the last check time and
**Check for updates** (**Install update** once a build is ready).

## Feed

```
GET <server origin>/updates/android/update.json
```

```json
{
  "version_code": 1312,
  "version_name": "0.1.312+a1b2c3d",
  "url": "https://server.example/updates/android/viptv-1312.apk",
  "sha256": "<64 hex characters>",
  "size": 104857600,
  "notes": "optional, shown in the prompt",
  "min_supported_version_code": 1200
}
```

- `version_code`, `version_name`, `url`, `sha256` and `size` are required.
  Unknown fields are ignored.
- `url` is the absolute address of the APK. It must be `https`; plain `http`
  is accepted only on `127.0.0.1`/`localhost`, for the local test feed. The
  host is checked with a URL parser, so userinfo cannot fake loopback. (A
  relative `url` is tolerated and resolves against `update.json`, but the
  publishing tool always writes an absolute one.)
- `min_supported_version_code` (optional): an installed build below it treats
  the update as required. The prompt says the version is no longer supported,
  and **Later** only hides it until the next return to the app.
- The origin is the server the app is signed in to (`<server origin>`; for
  now the KMP dev instance), so a future production server works unchanged.
  In local mode there is no feed.
- `-Pviptv.updateFeed=<url>` replaces the address at build time, e.g. a GitHub
  Releases `latest/download/update.json` if the repository goes public, or a
  loopback test feed. It must be `https`, or `http` on `127.0.0.1`/`localhost`.
- A 404, or an HTML page (the backend serves the web app for unknown paths),
  means the server publishes no updates. About then says so; nothing else
  happens.

## What the server must serve

Two static files under `/updates/android/`:

| Path | Content |
|---|---|
| `<server origin>/updates/android/update.json` | the feed above, `url` = `<server origin>/updates/android/viptv-<versionCode>.apk` |
| `<server origin>/updates/android/viptv-<versionCode>.apk` | the release APK it names |

`tools/publish_android_update.py` writes both from an APK:

```sh
python3 tools/publish_android_update.py androidApp/build/outputs/apk/release/androidApp-release.apk \
    <web root>/updates/android --base-url <server origin>/updates/android
```

It reads the version with `aapt2 dump badging` and refuses an APK for another
package. It copies the APK first and writes `update.json` last, each through a
rename, so the feed never names a missing file. It keeps the two newest APKs.
Publish only a full multi-ABI release build, never a `-Pviptv.abis` build.

On the dev instance the backend serves every unknown path from the web root
(`ServeDir` with an `index.html` fallback). The feed directory is therefore
`<web root>/updates/android/`. `ServeDir` answers `Range` requests, which the
app uses to resume a download, and sends `.apk` as
`application/vnd.android.package-archive`. A web redeploy that replaces the
web root must carry `updates/android/` over. The app sends
`Cache-Control: no-cache` for the feed, and APK names are unique per version,
so a cache in front of the server does no harm as long as it does not cache
`update.json` (Cloudflare does not cache `.json` by default).

## Signing

Release builds use a dedicated persistent keystore. Its certificate SHA-256 is
`FBD4A7625A283F84CA956DCE0F1E6EB8F6601AB305D087EBA57D083015662DB5`,
pinned in `tools/android_signing.py`. Android accepts an update over installations
signed with this key, preserving app data and sign-in. A different key
fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Installations signed with another
certificate require a one-time clean reinstall before receiving these updates.
A clean reinstall removes local app data and sign-in and needs authorization for
each device.

The Android release workflow requires these repository secrets, passed
explicitly by `platform-builds.yml`:

- `ANDROID_RELEASE_KEYSTORE_BASE64`: base64 of the persistent release keystore.
- `ANDROID_RELEASE_STORE_PASSWORD`: keystore password.
- `ANDROID_RELEASE_KEY_ALIAS`: release signing alias.
- `ANDROID_RELEASE_KEY_PASSWORD`: private key password.

The workflow decodes the key into a private runner temporary file and checks
its certificate and key password before building. Gradle reads that file through
`ANDROID_RELEASE_KEYSTORE_PATH` and the three credential environment variables.
Release signing has no debug-key fallback and release pre-build rejects missing
credentials. Debug, QA and shared compilation do not require release credentials.

After building, `tools/android_signing.py verify <apk>` checks the APK signature,
certificate, package and version against the full git checkout. Only a verified
APK is uploaded as `android-release-apk`; logs and reports are uploaded separately
as `android-release-evidence`. Release jobs run for manual dispatches or the
default branch. They remove the temporary keystore even after a failure, and
disable Gradle configuration caching and persistent daemons for the signing
invocation. The key is never stored under `~/.android` or in build caches.

Keep a private backup of the release keystore and retain it for future releases.
A replacement key cannot update installations signed with this key.

## Moving to GitHub Releases

The feed format and `-Pviptv.updateFeed` already allow a GitHub Releases feed
(`https://github.com/viptv-org/app/releases/latest/download/update.json`, whose
`url` is the release asset's absolute download address). Delivery requires:

1. **Signing secrets.** The four repository secrets above must contain the
   persistent release keystore and credentials. CI refuses missing credentials
   or a certificate that differs from the pinned release identity.
2. **Private build dependency.** Every Android build compiles the torrent
   runtime from `viptv-org/playback-gateway` (`TORRENT_RUNTIME_REF`,
   `tools/build_torrent_runtime.py`), which is private. CI needs read access
   to it (a deploy key or token secret) or a published prebuilt runtime. The
   alternative, `-Pviptv.torrentRuntime=false`, ships a build without native
   torrents.
3. **Private repositories.** While `viptv-org/app` is private, release assets
   need authentication to download, which the app cannot provide, and Actions
   minutes are capped. The repository has to be public (or the assets hosted
   elsewhere) before devices can use such a feed.

Once these are solved: build the multi-ABI release in CI, run
`tools/publish_android_update.py` with `--base-url` set to the release's
download address, attach the APK and `update.json` to the release, and build
the app with `-Pviptv.updateFeed` pointing at `latest/download/update.json`.

## When the app checks

- On launch and on every return to the app once 10 minutes have passed since
  the last check; while the app stays open, when the server changes and when
  the player closes, at most once an hour. Never while the player is open. **Check for updates** in
  Settings skips both limits.
- Only a check that reached the feed starts the limits; a failed or
  offline check is retried on the next return. The time is stored, so the
  limit holds across restarts.
- A quiet check that fails keeps an update that is already downloaded or
  downloading.
- The return-to-app check runs from the app's shared foreground hook
  (`ApplicationController.foregroundObserver`), which `MainActivity` installs
  on its own lifecycle: on each activity start, right after
  `appForeground(true)` (app#75).

## Download

- Into app-private storage (`filesDir/updates`), as
  `viptv-<versionCode>-<sha prefix>.apk`, with a `.part` file while it runs.
- An interrupted download resumes with a `Range` request. A failure is retried
  after 15 s, 1 min and 5 min; after that the next check starts again.
- The download pauses while the player is open and continues when it closes.
- Only a file whose size and SHA-256 match the feed is offered. A mismatch
  deletes it. The file is verified again right before installing.
- Other versions' files are deleted when a new version is found, and all
  files once the installed build is current.

## Prompt and install

- **Phone and tablet:** a banner at the bottom, **Install** · **Later**. It
  does not block the page.
- **TV:** a small D-pad card in the top-right corner, **Install** (focused after a short delay, so a
  press meant for the page cannot start the install) · **Later**. Back is
  Later.
- An install that failed (`UpdateStatus.Failed` from an install attempt) comes
  back as the same banner or card: **Couldn't update VIPTV**, the failure line,
  **Try again** · **Later**. A failed *download* or *check* is only reported
  in Settings › About.
- Never over the player or the sign-in screens. **Later** hides the prompt
  for that version until the app restarts. A newer build asks again.
- **Install** checks Android's "Install unknown apps" permission for VIPTV.
  Without it the prompt explains it and **Open settings** opens that screen.
  Back in the app with the permission allowed, the install continues. Where
  the screen does not exist (some Fire TV models), the prompt gives the Fire TV
  path and **Try again**.
- The APK goes to a `PackageInstaller` session and Android shows its
  confirmation. Backing out of it acts as Later. Leaving it without an
  answer (Home) makes the update ready again on the next return, and a new
  Install starts a fresh session. Android itself refuses a
  lower `versionCode` and a different signing key. The app never offers the
  same or a lower `version_code`.

## Updating screen (app#139)

From the moment the viewer chooses Install until Android has replaced the
process, a full-screen Updating screen covers the app on phone, tablet and TV
(`updates/AppUpdatingScreen.kt`). It shows the V mark, **Updating VIPTV to
{versionName}…**, a progress bar over the bytes written into the installer
session and a line that the app will restart. Nothing behind it can be touched.

| State | Screen |
|---|---|
| The APK is written into the `PackageInstaller` session | Progress bar and percent, **Writing the update. Android asks you to confirm before it installs.** |
| Android needs "Install unknown apps" (`NeedsPermission`) | **Allow updates**, the permission steps, **Open settings** (or **Try again** on Fire TV) · **Later**; no progress bar |
| The session is committed and Android shows its confirmation | **Confirm the update in the dialog Android is showing.** |
| Install failed or the viewer cancelled | The screen goes away; a failure returns as the prompt with **Try again** · **Later**, a cancel acts as Later |

- On TV the screen takes focus, so the page behind cannot be operated. Back is ignored while
  the session is committing (`updatingBack` returns `Ignored`, wired into `MainActivity`'s
  Back): Android cannot cancel it at that point. On the permission step Back is Later
  (`Later`): it dismisses the pending install exactly as the **Later** button does, and the
  page behind never sees the press (app#146).
- The restart line depends on the platform: Android says **VIPTV restarts by
  itself when the update is installed.**; where a platform cannot reopen the
  app itself the screen says to open it again.
- A rebuild that finishes the install while the app is still running is Android
  replacing the process: the screen simply stays until the app returns.

## After the update

`UpdateRelaunchReceiver` (declared in `androidApp`'s manifest for
`MY_PACKAGE_REPLACED`) reopens VIPTV on the new build, clearing the old task.
`MainActivity` passes the version to the updater, which shows **Updated to
0.1.312+a1b2c3d** in a small bar at the bottom for six seconds
(`UPDATE_NOTICE_MILLIS`). A device that refuses to start the app falls back to
the Updating screen having said to open it again.

The first launch on the new build restores the saved connection like any other
launch. A launch can beat the device's network back, so a transport or server
failure is retried quietly three times (after 1 s, 2 s and 4 s) before the
sign-in screen shows the reason. That screen then offers **Try again**, and
returning to the app retries the saved connection by itself. Either way it
restores without a restart and without signing in again; an expired session
goes straight to a sign-in and is never retried.

## A server that refuses this build

A server answers `409 client_update_required` when the app is too old for its
catalog and playback APIs. That answer raises its own notice, separate from the
feed: **Update required**, **Update VIPTV to use this server's current catalog
and playback APIs.**, **Update** · **Not now**. It appears on every screen but
the player, sign-in included, because a stale client often cannot get past the
sign-in screen at all.

**Update** opens the in-app updater: `AppUpdater.updateNow()` installs the build
it already downloaded, or checks the feed when it has none. A platform with no
in-app delivery path offers **Not now** alone, and the web, which the server
itself serves, reloads the page instead (`updates/AppUpdateReload.kt`).
**Not now** hides the notice until the server refuses the build again.

The connection layer raises it: `RemoteConnection.onClientUpdateRequired` is
set by `ApplicationController.connection`, so a background call the caller
swallows still raises the notice (`ApplicationState.updateRequired`).

## Testing an upgrade locally

On the TV emulator, without the real server:

1. Build N with the feed pointed at a loopback port and install it:
   `-Pviptv.updateFeed=http://127.0.0.1:8765/updates/android/update.json`,
   then `adb -s <serial> install -r <apk>`.
2. Make a later commit and build N+1 the same way. Publish it into a scratch
   directory: `python3 tools/publish_android_update.py <apk N+1> <dir>/updates/android --base-url http://127.0.0.1:8765/updates/android`.
3. Serve the scratch directory: `python3 -m http.server 8765 --bind 127.0.0.1 --directory <dir>`.
   Then `adb -s <serial> reverse tcp:8765 tcp:8765`.
4. Open the app (or return to it). "Update ready" appears once the download is
   verified. Install, allow the permission if asked, confirm, and reopen.
   VIPTV is still signed in with the new `versionName` in Settings › About.

The code: `composeApp/src/commonMain/kotlin/org/viptv/app/updates` (feed,
policy, `AppUpdater` state machine, prompt) and
`composeApp/src/androidMain/kotlin/org/viptv/app/updates/AndroidAppUpdatePlatform.kt`.
The tests (desktopTest): `AppUpdateFeedTest` (the feed), `AppUpdatePolicyTest`
(check limits, retries, prompt rules), `AppUpdaterTest` (the state machine) and
`AppUpdateUiTest` (the real composition: banner, TV card, Updating screen,
About row). `ServerUpdateRequiredTest` covers the notice a
`client_update_required` answer raises. The Robolectric tests
(androidHostTest): `AndroidAppUpdateTest` (download, verification,
`PackageInstaller`) and `UpdateRelaunchReceiverTest`
(reopening the app on `MY_PACKAGE_REPLACED`). The desktop tests drive
`FakeUpdatePlatform` (desktopTest), their shared fake platform.
