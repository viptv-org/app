# App updates

The Android app (phone, tablet, Android TV, Fire TV) and the desktop app
(Linux, Windows, macOS) update themselves from their server, or from the address
built into the app when the server gives no feed ([Which feed](#which-feed)). A
check fetches only `update.json`. A newer build raises
**Update available** with its size; nothing downloads until the viewer chooses
**Update**. The download then shows its progress, is verified, and is handed to
the platform's installer. On Android 12 and newer, once VIPTV is its own
installer of record, Android installs the update without its own confirmation
dialog; older Android versions, Fire OS and updates where VIPTV is not the
installer of record still show the system confirmation. Desktop is covered in
[Desktop](#desktop). The web reloads the page when a server asks for a newer
build; iOS has no in-app delivery.

## Versions

`androidApp/build.gradle.kts` derives the version from git, for debug and
release builds alike, so the same commit always builds the same version. The
desktop build (`composeApp/build.gradle.kts`) derives the same code and name,
and `:composeApp:writeBuildVersion` hands them to the iOS bundle:

| Field | Value | Example |
|---|---|---|
| `versionCode` | `1000 + git rev-list --count HEAD` | `1312` |
| `versionName` | `0.1.<count>+<7-char sha>` | `0.1.312+a1b2c3d` |

iOS keeps only the numeric part Apple accepts: `CFBundleShortVersionString`
`0.1.<count>` and `CFBundleVersion` the version code.

A later commit on `main` always has a higher count, so every new `main` build
has a higher `versionCode`. A branch build has the count of its own history.
Merging the branch adds at least the merge commit, so `main` stays ahead of it.
Without git (a source archive) the build is `0.1.0+unknown` with
`versionCode` 1000. Builds from before this change are `versionCode` 1. Every
newer build upgrades over them, and none of them can be installed back over a
newer build without uninstalling.

A job that packages the app needs the full history: `fetch-depth: 0` on its
`actions/checkout`. In CI, `settings.gradle.kts` refuses to package from a
shallow clone. `platform-builds.yml` then runs `tools/check_packaged_version.py`,
which fails the job when the launcher options, the installer's file name, the
macOS bundle or the web page don't carry the version of the commit;
`tools/android_signing.py verify` does the same for the release APK.

Settings › About shows the version, the update state, the last check time and
one action: **Check for updates**, **Download update** when a build is offered,
**Cancel download** while it downloads (with a progress bar on phones) and
**Install update** once a build is ready. The version is one selectable line
under the title on phone, tablet, desktop, web and iOS, `Version {version}`, and
the TV layout's **Version** row; no layout repeats it in the update lines.

Every client sends its version to a server in `X-VIPTV-Client:
<platform>/<versionName>`, the same version About shows. Desktop reads the
`viptv.version.name` launcher option, the web build the `viptv-version` meta
tag `wasmJsBrowserDistribution` writes into `index.html`, iOS its bundle
version, and Android its package version. A build without a version (a
development run) sends `0.1.0+unknown`, and About shows **Development build**.
The server records the header in session activity and never compares it to
reject or upgrade a client.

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
  "apks": {
    "arm64-v8a": {
      "url": "https://server.example/updates/android/viptv-1312-arm64-v8a.apk",
      "sha256": "<64 hex characters>",
      "size": 38947014
    },
    "armeabi-v7a": {
      "url": "https://server.example/updates/android/viptv-1312-armeabi-v7a.apk",
      "sha256": "<64 hex characters>",
      "size": 37538446
    },
    "x86_64": {
      "url": "https://server.example/updates/android/viptv-1312-x86_64.apk",
      "sha256": "<64 hex characters>",
      "size": 40789070
    }
  },
  "notes": "optional, shown in the prompt",
  "min_supported_version_code": 1200
}
```

- `version_code`, `version_name`, `url`, `sha256` and `size` are required.
  Unknown fields are ignored. `url`, `sha256` and `size` name the universal
  APK with every ABI, which every client downloads; a client that predates
  `apks` ignores it and keeps updating from the universal file.
- `apks` is optional: per-ABI split APKs, keyed by ABI, each with the same
  `url`, `sha256` and `size` fields. The client walks its own
  `Build.SUPPORTED_ABIS` in order and downloads the first ABI the map has;
  every ABI it does not find (and an old feed without `apks`) downloads the
  universal file. A 32-bit Android userland on a 64-bit chip reports
  `armeabi-v7a` first, so it stays on the 32-bit APK. A malformed or partial
  `apks` map never fails the feed: broken entries are ignored and the rest of
  the map, or the universal file, is used. All APKs of a commit share one
  `version_code`, so a split and the universal APK replace each other freely.
- `url` is the absolute address of the APK. It must be `https`; plain `http`
  is accepted only on `127.0.0.1`/`localhost`, for the local test feed. The
  host is checked with a URL parser, so userinfo cannot fake loopback. (A
  relative `url` is tolerated and resolves against `update.json`, but the
  publishing tool always writes an absolute one.)
- `min_supported_version_code` (optional): an installed build below it treats
  the update as required. The prompt says the version is no longer supported,
  and **Later** only hides it until the next return to the app.
- A 404, or an HTML page (the backend serves the web app for unknown paths),
  means that address publishes no updates.

### Which feed

`BuildFeeds.withServer` is the one place that decides the order, on Android and
desktop:

1. **The server's feed.** `ApplicationController.updateServerOrigin()` is the
   server of the session, or without a session the one the viewer last tried:
   the saved server a start could not reach, an expired session's server, or the
   address of the last sign-in, pairing code included. **Change server** keeps the
   old server's until another one is tried, and going back restores it. Signing
   out, deleting the account and local mode forget it.
2. **The address built into the app**, `-Pviptv.updateFallback=<url>`. It is asked
   only when the server's feed is unreachable, missing or invalid, or there is no
   server. A build without the property has only the server's feed.

`-Pviptv.updateFeed=<url>` replaces the server's feed, e.g. with a loopback test
feed. Both must be `https`, or `http` on `127.0.0.1`/`localhost`. Neither address
is in this repository: whoever builds passes it.

The built-in address must serve builds signed with the key of the build it goes
into, or Android refuses them. Development builds and release builds use
different keys, so each needs its own address. Desktop builds carry no such key:
a desktop app installs what the feed of its server or its built-in address names.

- A failed download asks the feeds again before each retry, and goes on from
  another address that has the same or a newer version. When the retries run out,
  or the file is damaged, that address is given up for this download.
- An offered, downloading or downloaded update stays when another address
  answers. Only the address it came from can take it back; another one can only
  replace it with a newer build. It goes as soon as its address is no longer one
  of the two, so a server the viewer left never installs anything.
- `download.json` beside the file names the version and address of a finished
  download, so a restart without a network still offers it.
- While a start restores the session the feeds are unknown: nothing is checked and
  nothing is deleted. An offline start opens Downloads first and reads the saved
  server after that; learning it deletes nothing.

## What the server must serve

Under `/updates/android/`:

| Path | Content |
|---|---|
| `<server origin>/updates/android/update.json` | the feed above |
| `<server origin>/updates/android/viptv-<versionCode>.apk` | the universal release APK the feed's top-level `url` names |
| `<server origin>/updates/android/viptv-<versionCode>-<abi>.apk` | each split APK of that version, named by `apks[abi].url` |

`tools/publish_android_update.py` writes the feed from the universal APK and
any split APKs:

```sh
python3 tools/publish_android_update.py androidApp/build/outputs/apk/release/androidApp-universal-release.apk \
    <web root>/updates/android --base-url <server origin>/updates/android \
    --split androidApp/build/outputs/apk/release/androidApp-arm64-v8a-release.apk \
    --split androidApp/build/outputs/apk/release/androidApp-armeabi-v7a-release.apk \
    --split androidApp/build/outputs/apk/release/androidApp-x86_64-release.apk
```

It reads package, version and versionCode with `aapt2 dump badging` and the
ABIs from each APK, refusing another package, a universal APK that lacks a
shipped ABI, a split that is not one shipped ABI with its engine and audio
decoder, a split of another build, and two splits for one ABI. Splits may also
be listed in the `VIPTV_ANDROID_SPLIT_APKS` environment variable
(`os.pathsep`-separated), for callers that cannot add `--split` arguments.
Every file is copied first and `update.json` is written last, each through a
temporary file and a rename, so the feed never names a missing file. It keeps
the newest `--keep` version codes (default 2) with all their files, universal
and splits together, and removes older versions after writing the new feed.
Publish only a full universal build and its splits, never a `-Pviptv.abis`
build.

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

## GitHub Releases

`.github/workflows/release-feed.yml` runs when a release is published, a
pre-release included. `scripts/ci/publish-release-feeds.sh` writes one feed per
build in the release and uploads them to the release tagged `update-feed`, which
holds nothing else, so their addresses never change:

```
<repository>/releases/download/update-feed/update-android.json
<repository>/releases/download/update-feed/update-<slug>.json
```

`releases/latest/download/` skips pre-releases, so it can't be that address.

- `tools/release_update_feeds.py` checks every file before anything is
  published. An APK needs the pinned release key and the version of the
  release's tag. The deb carries that version in its launcher options, the msi
  and the dmg in their file names. A build that fails stops the run, and the
  published feeds stay as they were.
- The release needs a universal APK; single-ABI APKs next to it go into `apks`.
  Installers are named by system: `linux-amd64`, `windows-x64`, `macos-arm64`,
  `macos-x64`. Files of other clients are ignored.
- An older release never replaces a newer feed, and a build that is missing from
  a release keeps the feed it had.
- Assets added after publishing need a manual run of the workflow with the
  release's tag.
- Keep the release the feeds name: they point at its files.

`android-release.yml` and `platform-builds.yml` pass these addresses to their
builds as `-Pviptv.updateFallback`. They serve builds with the release key only,
so a build signed with another key needs another address.

## When the app checks

- With a feed, at every start, at once: that brings a downloaded build back
  after a restart.
- On every return to the running app once 10 minutes have passed since the last
  check; while it stays open and when the player closes, at most once an hour;
  when the server changes, at once. Never while the player is open. **Check for
  updates** skips both limits.
- Not while the Updating screen is up (`Installing`, `NeedsSetting`): that install
  keeps its file and its screen. `AppUpdater.maybeCheck` is the one place that
  decides it. A check that came due, a changed server and an answer that arrives
  meanwhile are owed (`checkOwed`) and run when the screen goes away; the stored
  check time is cleared, so the updated app checks at its first start.
- Only a check that reached the feed starts the limits; a failed or
  offline check is retried on the next return. The time is stored, but the
  next start clears it when it learns the server, so it holds no check back.
- A quiet check that fails keeps an update that is offered, downloading or
  downloaded.
- No check downloads an APK, the hourly and return checks included.
- A check that got no answer says **You're offline. Connect to the internet to
  check for updates.** when Android has no network, else that the check failed.
- The return-to-app check runs from the app's shared foreground hook
  (`ApplicationController.foregroundObserver`), which `MainActivity` installs
  on its own lifecycle: on each activity start, right after
  `appForeground(true)` (app#75).

## Download

Only after the viewer chooses **Update** (prompt, About, the sign-in or startup
screen, or the server's **Update required** notice).

- Into app-private storage (`filesDir/updates`), as
  `viptv-<versionCode>-<sha prefix>.apk`, with a `.part` file while it runs.
  Both names carry the chosen file's checksum, so a partial download of the
  universal APK is never resumed into a split (or the other way round), even
  for the same version code.
- An interrupted download resumes with a `Range` request. A failure is retried
  after 15 s, 1 min and 5 min; after that the prompt offers **Try again**.
- The download pauses while the player is open and continues when it closes.
- Only a file whose size and SHA-256 match the feed is installed. A mismatch
  deletes it. The file is verified again right before installing.
- Other versions' files are deleted when a new version is found, and all files
  once the installed build is current or their address is gone
  ([Which feed](#which-feed)).

## Prompt and install

| State | Title | Body | Buttons |
|---|---|---|---|
| A newer build is offered (`Available`) | **Update available** (**Update required** below `min_supported_version_code`) | `VIPTV {version} is available. The download is {size}.` | **Update** · **Later** |
| Downloading after **Update** | **Downloading update** | `VIPTV {version}`, a progress bar, `{done} of {size}` and the percent | **Cancel** · **Hide** |
| Download failed or damaged | **Couldn't download the update** | the failure line | **Try again** · **Later** |
| Downloaded while hidden or while the page was in use, or found already downloaded | **Update ready** | `VIPTV {version} is ready to install.` | **Install** · **Later** |
| Android rejected the install | **Couldn't update VIPTV** | `Android didn't install the update.` | **Try again** · **Later** |

- **Phone and tablet:** a banner at the bottom; it does not block the page.
  `AppWithUpdates` puts one `KeyboardFocusVisibilityRoot` around the page and the
  cards: without it a card's own `ViptvTheme` adds a full-screen one that takes
  every touch.
  **TV:** a D-pad card in the top-right corner; the primary button takes focus
  after a short delay the first time the card appears, so a press meant for the
  page cannot start anything. Back is **Later**, or **Hide** while downloading.
- **Update** shows the download in the same frame. When it finishes the install
  starts at once, unless the viewer chose **Hide**, the player is open, or the
  page is in use (`PageInUse`): a dialog, sheet, menu, focusable popup or
  full-screen cover is open, or a text field has the focus. Then the prompt comes
  back as **Update ready** and nothing installs until **Install**.
- **Hide** closes the prompt and the download continues; About shows its
  progress. **Cancel** stops it, keeps the partial file for a later resume and
  puts that version off like **Later**.
- **Later** downloads nothing and hides the prompt for that version until the
  app restarts. A newer build asks again; a required update asks again on
  every return.
- Never over the player. On the sign-in and startup screens only once the viewer
  asked for the update there.
- **Install** checks Android's "Install unknown apps" permission for VIPTV.
  Without it the Updating screen explains it and **Open settings** opens that
  screen. Where the screen does not exist (some Fire TV models), it gives the
  Fire TV path and **Try again**. See [Settings steps](#settings-steps).
- The APK goes to a `PackageInstaller` session. On Android 12 and newer the
  session asks for no user action and declares
  `UPDATE_PACKAGES_WITHOUT_USER_ACTION`; Android installs it silently when
  VIPTV is the installer of record. Once committed, a silent install stays
  **Installing the update.** across a return to the app until Android reports
  success, failure or cancellation. Where Android still wants confirmation
  (`STATUS_PENDING_USER_ACTION`), it shows its dialog: backing out of it acts
  as Later, and leaving it without an answer (Home) makes the update ready
  again on the next return, even if the confirmation request arrived while
  VIPTV was in the background; a new Install starts a fresh session. Android
  itself refuses a lower `versionCode` and a different signing key. The app
  never offers the same or a lower `version_code`.

## Sign-in and startup screens

The first sign-in step, and the startup screen once it shows why it is stuck,
have the same action as About: **Check for updates**, **Download update**,
**Cancel download** or **Install update** (`features/entry/EntryUpdate.kt`).
Phone, tablet and desktop show it under the other choices, TV in the row of
buttons, or beside the choices when **Change server** opened them. A line under it says what the check found. It stays empty until the
viewer checks or an update waits, and the prompt opens only after a press here.
**Update** on the server's **Update required** notice answers in the notice
alone. Without any feed address the action is hidden.

## Updating screen (app#139)

From the moment the viewer chooses Install until Android has replaced the
process, a full-screen Updating screen covers the app on phone, tablet and TV
(`updates/AppUpdatingScreen.kt`). It shows the V mark, **Updating VIPTV to
{versionName}…**, a progress bar over the bytes written into the installer
session and a line that the app will restart. Nothing behind it can be touched.

| State | Screen |
|---|---|
| The APK is written into the `PackageInstaller` session | Progress bar and percent, **Writing the update.** |
| Android needs "Install unknown apps" (`NeedsSetting`, `InstallApps`) | **Allow updates**, the permission steps, **Open settings** (or **Try again** on Fire TV) · **Later**; no progress bar |
| Once, on an Android 10+ TV that can't reopen VIPTV and has the overlay screen (`NeedsSetting`, `ReopenAfterUpdate`) | **Let VIPTV reopen after updates**, **Open settings** · **Skip**; either is remembered (`reopen_step_done`) and continues the install, Back is Later |
| The session is committed; Android installs silently or prepares to replace the process, and has not asked for confirmation | Indeterminate progress, no percent, **Installing the update.** |
| Android reported `STATUS_PENDING_USER_ACTION` and its confirmation dialog is up | Indeterminate progress, no percent, **Confirm the update in the dialog Android is showing.** |
| Install failed or the viewer cancelled | The screen goes away; a failure returns as the prompt with **Try again** · **Later**, a cancel acts as Later |

- On TV the screen takes focus, so the page behind cannot be operated. Back is ignored while
  the session is committing (`updatingBack` returns `Ignored`, wired into `MainActivity`'s
  Back): Android cannot cancel it at that point. On the permission step Back is Later
  (`Later`): it dismisses the pending install exactly as the **Later** button does, and the
  page behind never sees the press (app#146).
- The restart line says **VIPTV restarts by itself when the update is
  installed.** where the app can reopen itself (Android 9 and older, or VIPTV
  holds "Display over other apps"). Otherwise phones say **VIPTV closes when
  the update is installed. Open it again from the notification or your
  apps.** and TVs say **… Open it again from your apps.**
- The overlay panel lists every app rather than VIPTV's own page. The reopen step
  never shows on phones, over the player, or where
  `ACTION_MANAGE_OVERLAY_PERMISSION` doesn't resolve (reportedly Fire OS 8).
- A rebuild that finishes the install while the app is still running is Android
  replacing the process: the screen simply stays until the app returns.

### Settings steps

Both steps are one status, `NeedsSetting`, with one way to notice the answer:

| Signal | Source | Effect |
|---|---|---|
| The setting changed | `allowedChanges`, an `AppOpsManager` watch that runs only while the step shows | In front: continue. Behind Settings: **Turned on**, **Continue** · **Later** |
| VIPTV is in front again | `MainActivity.onWindowFocusChanged` | On: continue. Install setting still off: **Updates aren't allowed yet**. Reopen setting still off after **Open settings**: continue without it |

- Android TV opens both screens as a side panel. VIPTV pauses without stopping, and
  Android can recreate, start and resume it under the open panel, so neither
  `onStart` nor `onResume` alone means the viewer is back.
- Android 8.0 can't report the install setting, so only the return notices it there.
- An install never starts while Settings covers VIPTV: the update would reopen the
  app over the panel.
- Android 11 kills VIPTV when the install setting changes. `leftFront()` saves the
  waiting install (`left_install`, written with `commit()`) and `returnedToFront()`
  clears it. The next start takes the record once: with the setting on, its feed
  still one of the app's, no open player and at most 10 minutes gone, it puts the step back and
  continues from the file on disk; otherwise it checks and offers the update.

## After the update

`UpdateRelaunchReceiver` (declared in `androidApp`'s manifest for
`MY_PACKAGE_REPLACED`) reopens VIPTV on the new build, clearing the old task.
Android 10 and newer block that start from the background (the installer's
status callback is blocked the same way) unless VIPTV holds
`SYSTEM_ALERT_WINDOW` ("Display over other apps"), which the manifest declares
for that reason. If the app has not opened two seconds later the receiver
posts a heads-up notification, **VIPTV updated** · **Tap to open VIPTV
{version}.**, with a full-screen intent where Android allows one. It needs the
notification permission on Android 13 and newer. Opening the app clears it.

| Device | After the install |
|---|---|
| Android 9 and older (Fire OS 7) | VIPTV reopens |
| Android 10+ with "Display over other apps" allowed | VIPTV reopens (checked on the Android TV emulator, API 36) |
| Android 10+ phone or tablet | heads-up **VIPTV updated**; a tap opens VIPTV (checked on the phone emulator, API 36) |
| Android 10+ TV without it | the TV home screen. Google TV posts the notification but shows no heads-up and leaves it out of its notification panel, so the viewer opens VIPTV from their apps; the Updating screen says so |

`MainActivity` passes the version to the updater, which shows **Updated to
0.1.312+a1b2c3d** in a small bar at the bottom for six seconds
(`UPDATE_NOTICE_MILLIS`).

### Same screen

When the install starts, `AppUpdater` saves the current route with the new
`versionCode` (`reopen_route` in the `viptv.updates` preferences, from
`ApplicationController.reopenRoute()`). Only browsing routes are saved: a list
page, Search with its query, Details with the season the viewer picked, or a
settings section. The player and source picker save their title's Details on
the playing episode's season; live playback saves Live. Cancelling or failing
the install forgets the route.

`ApplicationModel` takes the route once on launch: the new version reopens it
for the same profile when the connection is restored, wherever the launch came
from (the relaunch, the notification or the launcher). A launch that opened
offline on Downloads reopens it once it connects, unless the viewer has moved on. The record is deleted on
that read, so later cold starts, and a launch of the old version, open Home.
`UpdateReopenRouteTest` covers it.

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
the player, startup and sign-in included, because a stale client often cannot
get past them at all.

**Update** opens the in-app updater: `AppUpdater.updateNow()` installs the build
it already downloaded, or checks the feeds when it has none, going on to the
built-in address when the server's own feed has nothing newer. The notice stays
open for that check: it says **Checking for updates…**, why the check failed, or
**No newer version of VIPTV is available yet. Try again later.**, with **Try
again**. It goes when the download or the install takes over
(`updates/ServerUpdateRequired.kt`). **Not now** during the check downloads
nothing. A platform with no in-app delivery path offers **Not now** alone, and the web, which the server
itself serves, reloads the page instead (`updates/AppUpdateReload.kt`).
**Not now** hides the notice until the server refuses the build again.

The connection layer raises it: `RemoteConnection.onClientUpdateRequired` is
set by `ApplicationController.connection`, so a background call the caller
swallows still raises the notice (`ApplicationState.updateRequired`).

## Testing an upgrade locally

On the TV emulator, without the real server:

1. Build N with the feed pointed at a loopback port and install it:
   `-Pviptv.updateFeed=http://localhost:8765/updates/android/update.json`,
   then `adb -s <serial> install -r <apk>`.
2. Make a later commit and build N+1 the same way (add
   `-Pviptv.abiSplits=true` to also build the per-ABI APKs). Publish it into a
   scratch directory: `python3 tools/publish_android_update.py <universal apk N+1>
   <dir>/updates/android --base-url http://localhost:8765/updates/android` with
   `--split` for each split APK. Use `localhost`: the qa and debug network
   config refuses cleartext to `127.0.0.1`.
3. Serve the scratch directory: `python3 -m http.server 8765 --bind 127.0.0.1 --directory <dir>`.
   Then `adb -s <serial> reverse tcp:8765 tcp:8765`.
4. Choose **Check for updates** in About. **Update available** appears and
   nothing downloads until **Update**. Allow the permission if asked, confirm,
   and VIPTV reopens (Android 9 and older) or posts **VIPTV updated**.
   VIPTV is still signed in with the new `versionName` in Settings › About.

The code: `composeApp/src/commonMain/kotlin/org/viptv/app/updates` (feed,
policy, `AppUpdater` state machine, prompt) and
`composeApp/src/androidMain/kotlin/org/viptv/app/updates/AndroidAppUpdatePlatform.kt`.
The tests (desktopTest): `AppUpdateFeedTest` (the feed, the ABI map and
the ABI choice), `AppUpdatePolicyTest`
(check limits, retries, prompt rules), `AppUpdaterTest` (the state machine),
`UpdateFeedFallbackTest` (the two addresses), `UpdateServerTest` (which server's
feed), `EntryUpdateTest` (sign-in, startup and **Update required**) and
`AppUpdateUiTest` (the real composition: banner, TV card, Updating screen,
About row). `ServerUpdateRequiredTest` covers the notice a
`client_update_required` answer raises. The Robolectric tests
(androidHostTest): `AndroidAppUpdateTest` (download, verification,
`PackageInstaller`, the split download not resuming the universal partial) and
`UpdateRelaunchReceiverTest`
(reopening the app on `MY_PACKAGE_REPLACED`, or the notification). The desktop tests drive
`FakeUpdatePlatform` (desktopTest), their shared fake platform. The publisher
and ABI guard tests are `tools/tests/test_publish_android_update.py` and
`tools/tests/test_check_apk_abis.py`.

## Desktop

The desktop app runs the same `AppUpdater` (prompt, About row, check limits,
download, verification, the Updating screen) through
`desktopMain/updates/DesktopAppUpdatePlatform.kt`. The build writes its
version into the packaged launcher's options (`-Dviptv.version.code`,
`-Dviptv.version.name`, `-Dviptv.update.feed` from `-Pviptv.updateFeed` and
`-Dviptv.update.fallback` from `-Pviptv.updateFallback`).
A run without a packaged launcher (`./gradlew run`, tests) or from a location
it cannot update has no updater and no About row.

### Feed

```
GET <server origin>/updates/desktop/<slug>/update.json
```

The Android schema plus a required `kind`, which must match how this copy is
installed; another kind reads as invalid update information. One build can be
installed in more than one way, so `{slug}` in `-Pviptv.updateFallback` stands for
this copy's `<slug>`.

| Install | Detected by | `<slug>` | `kind` | Artifact |
|---|---|---|---|---|
| Linux, user-owned | the launcher is `<root>/versions/<code>/bin/VIPTV` and `<root>/current` is a link | `linux-x64` | `archive` | `.tar.gz` of the `createDistributable` app image |
| Linux, `.deb` | `/var/lib/dpkg/info/viptv-experiment.list` lists the launcher | `linux-x64-deb` | `deb` | `packageDeb` output |
| Windows | the launcher is under `%LOCALAPPDATA%\VIPTV` (or `%ProgramFiles%`) | `windows-x64` | `msi` | `packageMsi` output |
| macOS | the launcher is inside a `.app` bundle | `macos-arm64` / `macos-x64` | `dmg` | `packageDmg` output |

`tools/publish_desktop_update.py` writes the feed and copies the artifact:

```sh
python3 tools/publish_desktop_update.py composeApp/build/compose/binaries/main/app/VIPTV \
    <web root>/updates/desktop/linux-x64 --base-url <server origin>/updates/desktop/linux-x64
```

It packs an app image directory into `viptv-<code>.tar.gz` and reads the
version from its launcher options (also from a `.tar.gz` or `.deb`); an `.msi`
or `.dmg` needs `--version-code` and `--version-name`. Like the Android tool it
writes the artifact before `update.json`, each through a rename, and keeps the
two newest artifacts.

The workspace batch gate publishes `linux-x64` to the dev instance after the
Android feed (`scripts/agents/publish-desktop-update.sh`). The workspace's
`viptv-desktop-installers.timer` publishes `windows-x64` and `macos-arm64`
(`scripts/agents/publish-desktop-installers.sh`) from the `desktop-<os>`
artifacts that `platform-builds.yml` builds for each push to `main`. It reads the
job names `desktop (windows-latest)` and `desktop (macos-15)`, the artifact names,
`VIPTV.cfg` and the installer's file name, and refuses an installer whose version
is not its commit's. No job builds an Intel Mac installer, so `macos-x64` has no
feed.

On `main` each platform has its own queue: a build that started finishes, and a
newer commit replaces the one still waiting behind it. A Mac build waiting for a
runner holds back only the next Mac build.

### Installers

`tools/package_desktop_installer.py` rebuilds the Linux `.deb` and Windows `.msi`
from the app image with the jpackage resources in `packaging/`:

- **Windows MSI:** per-user install (`%LOCALAPPDATA%\VIPTV`, no admin),
  Start menu folder `VIPTV`, desktop shortcut, AppUserModelID `org.viptv.app`
  through the shortcuts' `MsiShortcutProperty` rows, and a fixed `upgradeUuid`
  (`a5a940a6-54e6-45e7-b1b0-ee0842d07620`) so upgrades replace in place and a
  silent `msiexec` update needs no UAC. The old per-machine
  `VIPTV-Experiment` MSI is detected by its upgrade code
  (`1952dd5d-3e36-3d82-af00-5fe7099c2691`); the new installer asks for it to be
  uninstalled first instead of leaving two copies.
- **Linux `.deb`:** `Name=VIPTV`, `Categories=AudioVideo;Video;Player;`,
  `StartupWMClass=org.viptv.app` (the app sets the same AWT `WM_CLASS`) and
  `Icon=org.viptv.app` installed into the hicolor theme and removed on
  uninstall. The `viptv-experiment` package name stays for upgrade detection.
  The package keeps `bin/VIPTV-Experiment` as a launcher for the old `.deb`
  updater and `lib/VIPTV-Experiment.png` for old menu entries; the new build
  rewrites an existing user-owned `viptv-experiment.desktop` once the new build confirms its start.

`tools/verify_desktop_installers.py` checks the packaged `.desktop`/MSI tables,
installs and uninstalls the package, and confirms the running window's
`WM_CLASS` under Xvfb. `platform-builds` runs it on the Linux and Windows
builders.

### Linux install

`tools/install_desktop_linux.sh <viptv-N.tar.gz | update.json URL>` installs
for the current user:

```
$XDG_DATA_HOME/viptv-experiment/app/
  versions/1312/        app image (bin/, lib/)
  versions/1313/
  current -> versions/1313
```

and a menu entry that runs `current/bin/VIPTV` with
`StartupWMClass=org.viptv.app`. A build installed by the old name keeps
`versions/<code>/bin/VIPTV-Experiment`, a wrapper that runs `bin/VIPTV`, and
`lib/VIPTV-Experiment.png`, so the old updater accepts and starts the archive;
the first new launch rewrites its user menu entry. User data stays in
`$XDG_DATA_HOME/viptv-experiment/` beside it, which an update never touches.

**Install** unpacks the verified archive into `versions/.<code>.part`, checks
that its launcher is executable and its options carry the feed's
`version_code`, renames it to `versions/<code>`, records the pending update
(`update-pending.properties` in the data dir) and swaps `current` with one
`rename(2)`. The Updating screen shows the unpack progress, then **Starting
the new version…** while this build saves playback progress and starts the new
launcher. The new build deletes the pending record once its window is up,
shows **Updated to {version}**, and keeps only itself and the previous version.
The old build exits when the record is gone.

If the new build exits, or has not started within two minutes, the old build
points `current` back, deletes the new version, and reopens itself; it then
shows **VIPTV {version} didn't start, so VIPTV {current} is back.** and does
not offer that version again until it restarts. To roll back by hand, run
`ln -sfn versions/<code> current.next && mv -T current.next current` in the
install root.

A `.deb` install hands the verified package to
`pkexec apt-get install -y --allow-downgrades <file>`. The Updating screen says
**Enter your password in the system dialog to install the update.**;
dismissing the dialog acts as **Later**, a failed install offers **Try again**,
and a successful one reopens VIPTV once this process has exited.

Processes the updater starts get this launcher's environment without
`_JPACKAGE*` and without this build's `lib/app` on `LD_LIBRARY_PATH`; otherwise
the new launcher ignores its own options or loads the old build's libraries.

### The window while updating

On desktop the window's title bar (drag, minimise, maximise, close) stays
above the Updating screen, and keys do not reach the app behind it. The handoff
is the point where the new build is committed: `current` swapped, `apt-get`
started, the MSI handed over or the bundle swapped. Before it, **Close** cancels
the install (the partial unpack is deleted, `current` is untouched), the
Updating screen goes and the update waits as **Later**. After it, **Close**
hides the window and the install continues; the process exits as the handoff
completes, or at once if `apt-get` is dismissed or fails. Window focus never
resets an install the way returning to the app does on Android.

### Windows and macOS

- **Windows:** the verified MSI goes to a hidden PowerShell that waits for VIPTV
  to exit, runs `msiexec /i <msi> /passive /norestart` and then starts VIPTV
  again, updated or not. The screen says **VIPTV closes while Windows installs
  the update.**
- **macOS:** when the `.app` and its folder are writable, the DMG is attached
  read-only, its app copied beside the bundle with `ditto`, the bundles swapped
  by rename (the old one is deleted on the next start) and VIPTV reopened with
  `open -n`. Otherwise the DMG is opened and the screen says **Drag VIPTV into
  Applications in the window that opened.**

Both paths are covered by `DesktopInstallersTest` only; no Windows or macOS
machine has run them.

### Testing an upgrade locally (Linux)

1. Build N with a loopback feed and install it into a scratch home:
   `./gradlew :composeApp:createDistributable -Pviptv.updateFeed=http://127.0.0.1:8765/updates/desktop/linux-x64/update.json`,
   publish it into a scratch dir with the tool, then
   `HOME=<tmp> XDG_DATA_HOME=<tmp>/.local/share tools/install_desktop_linux.sh <dir>/updates/desktop/linux-x64/viptv-N.tar.gz`.
2. Make a later commit, build N+1 the same way and publish it into
   `<dir>/updates/desktop/linux-x64` with `--base-url http://127.0.0.1:8765/updates/desktop/linux-x64`.
3. Serve it: `python3 -m http.server 8765 --bind 127.0.0.1 --directory <dir>`.
4. Start `<tmp>/.local/share/viptv-experiment/app/current/bin/VIPTV`
   with the same `HOME`. **Update available** appears; **Update**, and VIPTV
   restarts as N+1 with **Updated to …** and its data in place.

The tests (desktopTest): `DesktopInstallTest` (detection, the `current` swap,
pruning), `DesktopInstallersTest` (archive install, relaunch and rollback,
`.deb`, MSI and DMG hand-offs against a recording `DesktopSystem`) and
`DesktopAppUpdatePlatformTest` (feed kind, startup confirmation and notices,
and a full update through `AppUpdater` against a loopback feed). The tools:
`tools/tests/test_publish_desktop_update.py`,
`tools/tests/test_desktop_installers.py` and
`tools/tests/test_check_packaged_version.py`.

## Other clients

| Client | Delivery | In-app |
|---|---|---|
| iOS | App Store / TestFlight only | none; **Update required** offers **Not now** alone |
| Web (`wasmJs`) | the server serves the bundle | reloads the page on `client_update_required` (`AppUpdateReload.kt`) |
| tv-web (browser, webOS, Tizen, Roku hosts) | owned by the tv-web repository | none here |
