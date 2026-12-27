# app

Kotlin Compose Multiplatform client: `composeApp` (shared UI and state for
Android, Android TV, desktop and web) and `androidApp` (the Android shell).
Read the workspace `AGENTS.md` first.

## Toolchain

- `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`; the default java has no javac.
- The helper selects Rust 1.98.0, including the installed Android targets.
- A worktree needs an Android SDK path and `git submodule update --init native/core`
  (`scripts/agents/claim.sh` does both), plus the host packages in the workspace
  `docs/platform-deps.md`. `native/core` only moves forward: a PR may bump it and
  never roll it back, and `scripts/ci/native-core-forward-only.sh` fails the checks
  when the pin goes backwards. A commit that swept in a stale checkout is undone
  with `git checkout origin/edge -- native/core`.
- The first `desktopTest` in a fresh worktree builds the Rust engine (about 7 minutes).

## Fast local builds

From the current worktree, run `bash tools/dev-build.sh android` for an emulator
APK, `bash tools/dev-build.sh desktop` for a desktop compile, or
`bash tools/dev-build.sh test --tests 'fully.qualified.TestClass'` for an edit
loop. Use the full ABI set for releases. See `docs/DEVELOPMENT_BUILDS.md` for
cache diagnostics and the full-suite command.

Before a push that touches app code or tests, run `bash tools/rule-tests.sh`. It
finds every desktop test class that reads the repository's sources, runs those
whole classes and `scripts/ci/tests` through `scripts/agents/heavy.sh` and
`tools/dev-build.sh`, prints how long it took and exits non-zero on failure.
`RuleTestsCommandScanTest` fails when a source-reading class is missing from it.

## Checks

- `:composeApp:desktopTest` with `LC_ALL=C` (`MpvNativeTest` fails under other locales).
- `:composeApp:compileAndroidMain` and `:composeApp:compileKotlinWasmJs`: desktop
  tests don't catch platform-only APIs in `commonMain`.
- `:composeApp:compileKotlinIosSimulatorArm64` and
  `:composeApp:compileTestKotlinIosSimulatorArm64` compile `iosMain` and its
  tests on the Linux host; only linking the iOS framework needs macOS.
- `:composeApp:testAndroidHostTest` (Robolectric) when `androidMain` changes;
  `:androidApp:assembleDebug -Pviptv.abis=x86_64` when `androidApp/` changes.
- Compose "LayoutNode not found in RectList" is a known flake: rerun that class alone.
- A full-screen cover calls `CoversScreen()` and the page it hides sits in `BehindCovers`
  (`components/ScreenCover.kt`), so no field behind it keeps the keyboard; `ScreenCoverScanTest`
  lists everything drawn over a page. A control outside the `pointer*` modifiers puts
  `getsFocusBack()` in front of its focus target, a text field `fieldGetsFocusBack()`: the
  focus returns to it when the cover goes away.
- Every desktop test fails after 60 s with a thread dump in
  `composeApp/build/reports/test-guardrails/timeouts`; give a slow class
  `@TestTimeout(seconds)`. A test over many pages or layouts takes them as
  `@Each("property")` cases under `CaseRunner`, so each is a test of its own. A test
  that leaves `ApplicationController` coroutines active fails the task (`.../leaks`):
  cancel the controller's scope before returning.
- CI retries a failed test once and lists every retried pass as a flake in the job
  summary; on `edge` each flake files or updates a `Flaky desktop test:` issue.
- Classes that start libmpv carry `@RealPlayerTest` and run only in the
  `app real-player` workflow (`edge` pushes and nightly), never in `app checks`, on the
  mpv the app ships, which has no lavfi source: draw a clip with `rawClip`;
  `RealPlayerTestScanTest` enforces the marker.
- Wait for asynchronous controller work with `scene.renderUntil { … }`
  (`composeApp/src/desktopTest/kotlin/org/viptv/app/RenderUntil.kt`), never a fixed
  frame count; fixed counts are only for animations, which need the frame clock.
- Run a test's `ApplicationController` on a `ControllerClock`, which `LocalSetupFixture`
  hands out: `act` runs a step and all it starts, `until`, `holds` and `pass` move its time.
  A fake server for it comes from `clock.server { request -> … }`.
  `ControllerClockScanTest` rejects a thread pool. Moving a class off one takes its name off
  `NotOnTheControllerClock.kt`; never add a name.
- Desktop and host tests share `WAIT_TIMEOUT`, `awaitState` and `EngineRequests` from
  `composeApp/src/commonTest`. Wait for the loaded result, never the pending state a
  controller `run` sets at once: leaving the screen cancels that job. Assert a timing
  claim as a lower bound measured from the event it counts from, never as "nothing yet"
  after a `delay`. Record what another thread sees in `EngineRequests`.
  `SceneWaitGuardTest` and `EngineRequestRecorderScanTest` scan both test source sets.
- `.github/workflows/app-checks.yml` runs the same tasks on every PR into
  `edge` and `main` and on pushes to `edge`; it clones `playback-gateway` for the
  desktop torrent resource and uploads failed `desktopTest` reports. Every `edge`
  commit gets its own run, side by side with the others; a new PR push cancels that PR's older run.
  On a push to `main`, `scripts/ci/main-checks-needed.py` skips the checks when the exact commit
  already has successful `app checks` and iOS simulator runs on `edge`; a commit without them
  runs the full checks, as does a failed lookup. The Kotlin/Native caches are saved on both
  `edge` and `main`, so pull requests keep restoring them from their base branch.
- `.github/workflows/ios-simulator.yml` runs on macOS: `bash tools/build_ios_app.sh --qa` builds the unsigned simulator app, asserts its `Info.plist` with `tools/ios_plist.py`, `:composeApp:iosSimulatorArm64Test` runs the simulator tests, and `scripts/ci/ios-simulator-screenshot.sh` installs the app and captures the home screen, the launch frames and the first frame on a phone and on an iPad.
  Nothing holds a Linux runner while it waits. On a PR the simulator job is a check of its own next to
  `app checks`: the PR is green once both passed, and the `ios-simulator` job in `app checks` fails unless that check is there.
  On `edge` and `main` the `ios-simulator` job fails until the commit has a successful simulator run and runs again by itself
  after that; the app gate reads a commit that lacks only this as "no result yet".
  `macos-requeue.yml` is one short pass (`scripts/ci/macos-run.py --sweep`) after every macOS workflow run and every 10 minutes.
  It re-queues the jobs GitHub never gave a runner, for the newest push to each branch and for every open PR, unless another check
  of that commit failed. A PR is held back while an `edge` run has no runner (at most 30 minutes), the newest `edge` commit
  while an older one is unfinished; the app gate re-queues the commit it tests. Its passes share the repository token's
  1,000 API requests an hour. They run `main`'s copy of the script: `gh workflow run macos-requeue.yml --ref edge` tries `edge`'s.
  A push to `main` runs the macOS job only when the commit has no successful simulator run or the
  Kotlin/Native cache for its key is missing; `app checks` on `main` accepts the commit's earlier successful run.
  A PR push starts the macOS job only when `scripts/ci/ios-run-needed.py` finds a change since the merge base that Linux
  can't check for iOS; otherwise the job is skipped and the log says why. List a new file the macOS job uses there.
  `gh workflow run ios-simulator.yml --ref <branch>` runs it for any branch; read the result in that run, it isn't among the PR's checks.
  Each PR push has its own workflow run and force-cancels the older ones, so a queued macOS job never blocks a later push.
- CI runs every Gradle invocation through `scripts/ci/gradle-retry.sh`, which reruns
  a build that failed on a transient repository error; `scripts/ci/tests` fails when
  a workflow calls `./gradlew` directly. In CI `settings.gradle.kts` asks Google's
  Maven Central mirror first and falls back to `mavenCentral()`.

## Wire types

`composeApp/src/commonMain/kotlin/org/viptv/engine/wire/EngineWire.kt` is a
checked-in copy of core's `generated/engine/EngineWire.kt` with `@Immutable`
added. When `native/core` moves, refresh it from that file.
