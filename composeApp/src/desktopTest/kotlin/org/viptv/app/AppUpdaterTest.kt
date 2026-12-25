package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.viptv.app.updates.*
import java.io.IOException
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdaterTest {
    private val hour = UPDATE_CHECK_INTERVAL_MILLIS
    private val leftFeedUrl = "https://viptv.example/updates/android/update.json"

    // Not backgroundScope: advanceUntilIdle does not run background work once the test body is idle.
    private fun TestScope.updater(platform: FakeUpdatePlatform, origin: String? = "https://viptv.example"): AppUpdater =
        updater(platform) { BuildFeeds().withServer(origin) }

    private fun downloaded(code: Long) = FakeUpdatePlatform(feedJson(code)).apply { verified += code }

    private fun TestScope.updater(platform: FakeUpdatePlatform, feeds: () -> UpdateFeeds?): AppUpdater {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        backgroundScope.coroutineContext[Job]!!.invokeOnCompletion { scope.cancel() }
        return AppUpdater(platform, scope, feeds)
    }

    @Test fun launchChecksTheServerAndOffersTheUpdateWithoutDownloadingIt() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(playing = false)
        advanceUntilIdle()
        assertEquals(listOf("https://viptv.example/updates/android/update.json"), platform.fetched)
        assertEquals(0, platform.downloads, "A check fetches only update.json")
        val status = assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertEquals("https://viptv.example/updates/android/viptv-1301.apk", status.feed.url)
        assertEquals(platform.now, platform.lastCheckMillis, "The hourly limit survives restarts")
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
    }

    private val arm64Sha = "1a".repeat(32)
    private val v7aSha = "2b".repeat(32)
    private fun splitFeedJson(code: Long) = """{"version_code":$code,"version_name":"0.1.$code","url":"viptv-$code.apk","sha256":"$FAKE_UPDATE_SHA","size":84000000,"apks":{"arm64-v8a":{"url":"viptv-$code-arm64-v8a.apk","sha256":"$arm64Sha","size":38000000},"armeabi-v7a":{"url":"viptv-$code-armeabi-v7a.apk","sha256":"$v7aSha","size":37000000}}}"""

    @Test fun theOfferedUpdateIsTheSplitForTheDevicesAbi() = runTest {
        val platform = FakeUpdatePlatform(splitFeedJson(1301))
        platform.supportedAbis = listOf("armeabi-v7a", "armeabi")
        val updater = updater(platform)
        updater.foreground(playing = false)
        advanceUntilIdle()
        val available = assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertEquals("https://viptv.example/updates/android/viptv-1301-armeabi-v7a.apk", available.feed.url)
        assertEquals(v7aSha, available.feed.sha256)
        assertEquals(37000000, available.feed.size)
        updater.accept()
        advanceUntilIdle()
        assertEquals(1, platform.downloads)
        assertEquals(available.feed, platform.installs.single(), "The download and the install use the split's file")
    }

    @Test fun aDeviceWhoseAbisTheFeedLacksGetsTheUniversalFile() = runTest {
        val platform = FakeUpdatePlatform(splitFeedJson(1301))
        platform.supportedAbis = listOf("x86_64", "x86")
        val updater = updater(platform)
        updater.foreground(playing = false)
        advanceUntilIdle()
        val available = assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertEquals("https://viptv.example/updates/android/viptv-1301.apk", available.feed.url)
        assertEquals(FAKE_UPDATE_SHA, available.feed.sha256)
        assertEquals(84000000, available.feed.size)
    }

    @Test fun anOlderOrSameBuildIsUpToDateAndStaleDownloadsAreDeleted() = runTest {
        for (code in listOf(1300L, 1299L)) {
            val platform = FakeUpdatePlatform(feedJson(code))
            val updater = updater(platform)
            updater.foreground(playing = false); advanceUntilIdle()
            assertEquals(UpdateStatus.UpToDate, updater.state.value.status)
            assertEquals(0, platform.downloads)
            assertEquals(listOf<UpdateFeed?>(null), platform.kept)
        }
    }

    private val minute = 60_000L

    @Test fun returningElevenMinutesAfterACheckChecksAgain() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1300))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        platform.feed = feedJson(1301)
        platform.now += 11 * minute
        updater.foreground(false); advanceUntilIdle()
        assertEquals(2, platform.fetched.size)
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertEquals(0, platform.downloads)
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
    }

    @Test fun returningFiveMinutesAfterACheckDoesNotCheckButCheckForUpdatesDoes() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1300))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        platform.now += 5 * minute
        updater.foreground(false); advanceUntilIdle()
        assertEquals(1, platform.fetched.size)
        updater.checkNow(); advanceUntilIdle()
        assertEquals(2, platform.fetched.size)
    }

    @Test fun returningToThePlayerNeitherChecksNorOffersAPrompt() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1300))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        platform.feed = feedJson(1301)
        platform.now += 11 * minute
        updater.foreground(playing = true); advanceUntilIdle()
        assertEquals(1, platform.fetched.size)
        assertEquals(UpdateStatus.UpToDate, updater.state.value.status)
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        updater.playingChanged(false); advanceUntilIdle()
        assertEquals(1, platform.fetched.size, "Closing the player keeps the hourly limit")
        platform.now += hour
        updater.playingChanged(false); advanceUntilIdle()
        assertEquals(2, platform.fetched.size)
    }

    @Test fun anUpdateFoundBeforePlaybackIsNotPromptedInThePlayerOnReturn() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.playingChanged(true); advanceUntilIdle()
        platform.now += 11 * minute
        updater.foreground(playing = true); advanceUntilIdle()
        assertEquals(1, platform.fetched.size)
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertTrue(platform.installs.isEmpty())
    }

    @Test fun aTvIdleOnHomeForOverAnHourChecks() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1300))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        val ticks = launch { updater.checkHourlyWhileOpen() }; runCurrent()
        platform.feed = feedJson(1301)
        platform.now += hour - 1
        advanceTimeBy(hour - 1); runCurrent()
        assertEquals(1, platform.fetched.size)
        platform.now += 1 + minute
        advanceTimeBy(1 + minute); runCurrent()
        assertEquals(2, platform.fetched.size)
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertEquals(0, platform.downloads, "The hourly check downloads nothing")
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        ticks.cancel()
    }

    @Test fun theHourlyCheckSkipsPlaybackAndRunsWhenThePlayerCloses() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.later()
        platform.feed = feedJson(1302)
        updater.playingChanged(true); runCurrent()
        val ticks = launch { updater.checkHourlyWhileOpen() }; runCurrent()
        platform.now += 3 * hour
        advanceTimeBy(3 * hour); runCurrent()
        assertEquals(1, platform.fetched.size)
        updater.playingChanged(false); runCurrent()
        assertEquals(2, platform.fetched.size)
        ticks.cancel()
    }

    @Test fun nonReturnTriggersKeepTheHourlyLimit() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1300))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        platform.now += hour - 1
        updater.connectionChanged(); advanceUntilIdle()
        updater.playingChanged(false); advanceUntilIdle()
        assertEquals(1, platform.fetched.size)
        platform.now += 1
        updater.connectionChanged(); advanceUntilIdle()
        assertEquals(2, platform.fetched.size)
    }

    @Test fun noCheckRunsWhilePlayingAndADueCheckRunsWhenThePlayerCloses() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(playing = true); advanceUntilIdle()
        assertTrue(platform.fetched.isEmpty())
        updater.playingChanged(false); advanceUntilIdle()
        assertEquals(1, platform.fetched.size)
        assertIs<UpdateStatus.Available>(updater.state.value.status)
    }

    @Test fun theDownloadPausesWhileThePlayerIsOpenAndResumesAfter() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept(); advanceUntilIdle()
        assertEquals(UpdateStatus.Downloading(parseUpdateFeed(feedJson(1301), "https://viptv.example/updates/android/update.json"), 50),
            updater.state.value.status)
        updater.playingChanged(true); advanceUntilIdle()
        assertTrue(assertIs<UpdateStatus.Downloading>(updater.state.value.status).paused)
        platform.downloadGate = null
        updater.playingChanged(false); advanceUntilIdle()
        assertEquals(2, platform.downloads, "The platform resumes the partial file")
        assertEquals(listOf(1301L), platform.installs.map { it.versionCode }, "The finished download installs")
    }

    @Test fun aDownloadPausedInThePlayerResumesWhenTheAppReturnsOutsideIt() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept(); advanceUntilIdle()
        updater.playingChanged(true); advanceUntilIdle()
        platform.downloadGate = null
        updater.foreground(playing = false); advanceUntilIdle()
        updater.playingChanged(false); advanceUntilIdle()
        assertEquals(1, platform.installs.size)
        assertEquals(2, platform.downloads)
    }

    @Test fun leavingAndroidsConfirmationWithoutAnAnswerLetsInstallRunAgain() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        assertIs<UpdateStatus.Installing>(updater.state.value.status)
        platform.askConfirmation()
        updater.foreground(false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        updater.install(); advanceUntilIdle()
        assertEquals(2, platform.installs.size)
    }

    @Test fun aChecksumMismatchIsNeverOffered() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadOutcomes += UpdateVerificationException("sha256 mismatch")
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept(); advanceUntilIdle()
        val failed = assertIs<UpdateStatus.Failed>(updater.state.value.status)
        assertEquals(DOWNLOAD_DAMAGED_MESSAGE, failed.message)
        assertTrue(showUpdatePrompt(failed, true, emptySet()), "The viewer who chose Update hears it failed")
        updater.install(); advanceUntilIdle()
        assertTrue(platform.installs.isEmpty())
        updater.accept(); advanceUntilIdle()
        assertEquals(2, platform.downloads, "Try again downloads it again")
        assertEquals(1, platform.installs.size)
    }

    @Test fun aFailedDownloadRetriesWithBackoff() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        repeat(2) { platform.downloadOutcomes += IllegalStateException("connection reset") }
        val updater = updater(platform)
        updater.foreground(false); runCurrent()
        updater.accept()
        advanceTimeBy(1); assertEquals(1, platform.downloads)
        advanceTimeBy(15_000); assertEquals(2, platform.downloads)
        advanceTimeBy(60_000); assertEquals(3, platform.downloads)
        advanceUntilIdle()
        assertEquals(1, platform.installs.size)
    }

    @Test fun downloadsGiveUpAfterTheLastRetry() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        repeat(4) { platform.downloadOutcomes += IllegalStateException("offline") }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept(); advanceUntilIdle()
        assertEquals(4, platform.downloads)
        val failed = assertIs<UpdateStatus.Failed>(updater.state.value.status)
        assertEquals(DOWNLOAD_FAILED_MESSAGE, failed.message)
        assertEquals("Download update", updateActionLabel(failed))
    }

    @Test fun laterHidesThePromptForThisVersionOnly() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.later()
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        advanceUntilIdle()
        assertEquals(0, platform.downloads, "Later downloads nothing")
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        platform.feed = feedJson(1302); platform.now += hour
        updater.foreground(false); advanceUntilIdle()
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed), "A newer build asks again")
    }

    @Test fun aRequiredUpdateAsksAgainOnEveryReturn() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301, minimum = 1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        assertTrue(updater.state.value.required)
        assertIs<UpdateStatus.Available>(updater.state.value.status, "A required update still asks first")
        assertEquals(0, platform.downloads)
        updater.later()
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        updater.foreground(false)
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
    }

    @Test fun theNoticeActionRunsTheUpdater() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        val action = assertNotNull(appUpdateAction(updater))
        action()
        advanceUntilIdle()
        assertEquals(listOf(1301L), platform.installs.map { it.versionCode })
        assertNull(appUpdateAction(null), "This platform has no in-app delivery to open")
    }

    @Test fun updateNowInstallsABuildTheViewerHadPutOff() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.later()
        assertTrue(updater.state.value.snoozed.isNotEmpty())
        updater.updateNow(); advanceUntilIdle()
        assertEquals(listOf(1301L), platform.installs.map { it.versionCode })
        assertTrue(updater.state.value.snoozed.isEmpty())
    }

    @Test fun updateNowChecksTheFeedAndDownloadsWhatItFinds() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1300))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        assertEquals(UpdateStatus.UpToDate, updater.state.value.status)
        platform.feed = feedJson(1301)
        updater.updateNow(); advanceUntilIdle()
        assertEquals(2, platform.fetched.size)
        assertEquals(1, platform.downloads, "The viewer already chose Update")
        assertEquals(listOf(1301L), platform.installs.map { it.versionCode })
    }

    @Test fun updateNowWaitsForInstallWhenThePageIsInUseByTheTimeADownloadedBuildIsFound() = runTest {
        for (inUse in listOf(false, true)) {
            val platform = downloaded(1301).apply { fetchGate = CompletableDeferred() }
            val updater = updater(platform)
            updater.updateNow(); runCurrent()
            if (inUse) updater.page.take()
            platform.fetchGate!!.complete(Unit); advanceUntilIdle()
            assertEquals(if (inUse) 0 else 1, platform.installs.size, "in use: $inUse")
            assertTrue(updater.state.value.asked, "The viewer pressed Update, so the prompt may open")
            if (inUse) assertIs<UpdateStatus.Ready>(updater.state.value.status)
        }
    }

    @Test fun installHandsTheVerifiedBuildToAndroid() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        assertEquals(listOf(1301L), platform.installs.map { it.versionCode })
        assertIs<UpdateStatus.Installing>(updater.state.value.status)
        platform.installResult!!(InstallResult.Cancelled)
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed), "Backing out acts as Later")
        updater.install(); advanceUntilIdle(); platform.installResult!!(InstallResult.Failed)
        assertIs<UpdateStatus.Failed>(updater.state.value.status)
    }

    @Test fun closingBeforeTheHandoffCancelsTheInstallAndKeepsTheUpdateReady() = runTest {
        val platform = downloaded(1301).apply { installGate = CompletableDeferred(); returnCancelsInstall = false }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); runCurrent()
        assertFalse(updater.handingOff)
        assertTrue(updater.cancelInstall())
        assertEquals(UpdateStatus.Ready(platform.installs.single()), updater.state.value.status)
        assertEquals(setOf(1301L), updater.state.value.snoozed, "Closing acts as Later")
        advanceUntilIdle()
        assertTrue(platform.installCancelled)
        assertFalse(updater.cancelInstall(), "Nothing is installing any more")
    }

    @Test fun closingAfterTheHandoffWaitsOnlyForAnInstallThatExitsTheApp() = runTest {
        for ((relaunches, expected) in listOf(true to WindowClose.ExitAfterInstall, false to WindowClose.Exit)) {
            val platform = downloaded(1301).apply { returnCancelsInstall = false; relaunchesAfterUpdate = relaunches }
            val updater = updater(platform)
            updater.foreground(false); advanceUntilIdle()
            updater.install(); advanceUntilIdle()
            platform.installResult!!(InstallResult.Success)
            assertTrue(updater.handingOff)
            assertEquals(expected, updater.windowClose(), "relaunches=$relaunches")
        }
    }

    @Test fun afterTheHandoffClosingAndRegainingFocusLeaveTheInstallRunning() = runTest {
        val platform = downloaded(1301).apply { returnCancelsInstall = false }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        platform.installResult!!(InstallResult.Success)
        assertTrue(updater.handingOff)
        assertFalse(updater.cancelInstall())
        updater.foreground(false); advanceUntilIdle()
        assertEquals(UpdateStatus.Installing(platform.installs.single(), 100, committed = true),
            updater.state.value.status)
    }

    private fun AppUpdater.step() = assertIs<UpdateStatus.NeedsSetting>(state.value.status)

    private fun tvWithoutReopen(code: Long) = downloaded(code).apply { relaunchesAfterUpdate = false; reopenScreen = true }

    private fun tvThatAsksFor(setting: UpdateSetting) = when (setting) {
        UpdateSetting.InstallApps -> downloaded(1301).apply { installAllowed = false }
        UpdateSetting.ReopenAfterUpdate -> tvWithoutReopen(1301)
    }

    private fun onEachStep(check: suspend TestScope.(UpdateSetting, FakeUpdatePlatform, AppUpdater) -> Unit) = runTest {
        for (setting in UpdateSetting.entries) {
            val platform = tvThatAsksFor(setting)
            val updater = updater(platform)
            updater.foreground(false); advanceUntilIdle()
            updater.install(); runCurrent()
            assertEquals(setting, updater.step().setting, "Shown in the frame of the Install press")
            assertEquals(SettingAnswer.Asking, updater.step().answer)
            check(setting, platform, updater)
        }
    }

    @Test fun aSettingTurnedOnBehindASidePanelIsShownAtOnceAndContinuesOnceOnReturn() = onEachStep { setting, platform, updater ->
        updater.openSettings(); updater.leftFront(); runCurrent()
        assertEquals(SettingAnswer.Asking, updater.step().answer)
        platform.setAllowed(setting, true); runCurrent()
        assertEquals(SettingAnswer.Allowed, updater.step().answer, "The page beside the panel changes in the same moment")
        advanceUntilIdle()
        assertTrue(platform.installs.isEmpty(), "An install would restart the app over the open panel")
        updater.returnedToFront(); updater.returnedToFront(); updater.foreground(false); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "$setting")
    }

    @Test fun aSettingTurnedOnWithoutAnyReportFromAndroidContinuesOnReturn() = onEachStep { setting, platform, updater ->
        updater.openSettings(); updater.leftFront()
        platform.setAllowed(setting, true, reported = false); runCurrent()
        assertEquals(SettingAnswer.Asking, updater.step().answer)
        updater.returnedToFront(); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "$setting")
    }

    @Test fun aSettingTurnedOnAfterLeavingWithoutOpenSettingsContinuesOnReturn() = onEachStep { setting, platform, updater ->
        updater.leftFront()
        platform.setAllowed(setting, true, reported = false)
        updater.returnedToFront(); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "$setting: reached through the device's own settings")
    }

    @Test fun aSettingTurnedOnWhileTheAppIsInFrontContinuesWithoutLeaving() = onEachStep { setting, platform, updater ->
        platform.setAllowed(setting, true); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "$setting")
    }

    @Test fun aSettingReportedOnlyAfterTheReturnStillContinuesOnce() = onEachStep { setting, platform, updater ->
        if (setting == UpdateSetting.ReopenAfterUpdate) return@onEachStep
        updater.openSettings(); updater.leftFront(); updater.returnedToFront(); runCurrent()
        assertEquals(SettingAnswer.StillOff, updater.step().answer)
        platform.setAllowed(setting, true); platform.setAllowed(setting, true); advanceUntilIdle()
        assertEquals(1, platform.installs.size)
    }

    @Test fun aStartUnderTheOpenPanelIsNotAReturn() = onEachStep { setting, platform, updater ->
        updater.openSettings(); updater.leftFront()
        platform.setAllowed(setting, true); runCurrent()
        updater.foreground(false); advanceUntilIdle()
        assertTrue(platform.installs.isEmpty(), "Android recreates the Activity while Settings covers it")
        assertEquals(SettingAnswer.Allowed, updater.step().answer)
    }

    @Test fun aSettingTurnedOnAndOffAgainAsksAgain() = onEachStep { setting, platform, updater ->
        updater.openSettings(); updater.leftFront()
        platform.setAllowed(setting, true); runCurrent()
        platform.setAllowed(setting, false); runCurrent()
        assertEquals(SettingAnswer.Asking, updater.step().answer)
        assertTrue(platform.installs.isEmpty())
    }

    @Test fun continueOnATurnedOnStepInstalls() = onEachStep { setting, platform, updater ->
        updater.openSettings(); updater.leftFront()
        platform.setAllowed(setting, true); runCurrent()
        updater.install(); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "$setting")
    }

    @Test fun theSettingIsWatchedOnlyWhileItsStepShows() = onEachStep { setting, platform, updater ->
        assertEquals(setting, platform.watching)
        updater.openSettings(); updater.leftFront(); runCurrent()
        assertEquals(listOf(setting), platform.watched, "One watch for the whole step")
        updater.dismissPendingInstall(); runCurrent()
        assertNull(platform.watching, "Later ends the step")
        platform.setAllowed(setting, true)
        updater.returnedToFront(); advanceUntilIdle()
        assertTrue(platform.installs.isEmpty(), "Later stays Later")
        updater.install(); advanceUntilIdle()
        assertNull(platform.watching)
    }

    @Test fun comingBackWithoutTheInstallPermissionSaysSo() = runTest {
        val platform = tvThatAsksFor(UpdateSetting.InstallApps)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install()
        assertTrue(updater.step().settingsScreen)
        updater.openSettings()
        assertEquals(1, platform.permissionOpened)
        updater.leftFront(); updater.returnedToFront()
        assertEquals(SettingAnswer.StillOff, updater.step().answer)
        updater.openSettings()
        assertEquals(2, platform.permissionOpened, "Open settings opens it again")
        platform.setAllowed(UpdateSetting.InstallApps, true); updater.returnedToFront(); advanceUntilIdle()
        assertEquals(1, platform.installs.size)
    }

    @Test fun comingBackWithoutTheReopenSettingContinuesTheUpdate() = runTest {
        val platform = tvWithoutReopen(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); updater.openSettings()
        assertEquals(1, platform.reopenOpened)
        assertTrue(platform.reopenStepDone)
        updater.leftFront(); updater.returnedToFront()
        assertIs<UpdateStatus.Installing>(updater.state.value.status)
        advanceUntilIdle()
        assertEquals(1, platform.installs.size)
    }

    @Test fun leavingTheReopenStepWithoutOpeningSettingsKeepsItAsking() = runTest {
        val platform = tvWithoutReopen(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install()
        updater.leftFront(); updater.returnedToFront(); advanceUntilIdle()
        assertEquals(SettingAnswer.Asking, updater.step().answer)
        assertFalse(platform.reopenStepDone)
        assertTrue(platform.installs.isEmpty())
    }

    @Test fun withoutASettingsScreenTryAgainSaysTheSettingIsStillOff() = runTest {
        val platform = tvThatAsksFor(UpdateSetting.InstallApps).apply { permissionScreen = false }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install()
        assertFalse(updater.step().settingsScreen)
        updater.openSettings()
        assertEquals(0, platform.permissionOpened)
        assertEquals(SettingAnswer.StillOff, updater.step().answer)
        updater.leftFront()
        platform.setAllowed(UpdateSetting.InstallApps, true, reported = false)
        updater.returnedToFront(); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "The page promises to continue by itself")
    }

    @Test fun aTvThatCannotReopenItselfAsksOnceThenSkipInstallsInTheSameFrame() = runTest {
        val platform = tvWithoutReopen(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install()
        assertTrue(showUpdatingScreen(updater.state.value.status))
        assertTrue(platform.installs.isEmpty())
        updater.skipReopen()
        assertIs<UpdateStatus.Installing>(updater.state.value.status, "Skip starts the install at once")
        assertTrue(platform.reopenStepDone)
        advanceUntilIdle()
        assertEquals(1, platform.installs.size)
        platform.installResult!!(InstallResult.Cancelled); advanceUntilIdle()
        updater.install()
        assertIs<UpdateStatus.Installing>(updater.state.value.status, "Never asked twice")
    }

    @Test fun aSettingsScreenThatDoesNotOpenInstallsAtOnce() = runTest {
        val platform = tvWithoutReopen(1301).apply { reopenScreenOpens = false }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); updater.openSettings()
        assertIs<UpdateStatus.Installing>(updater.state.value.status)
    }

    @Test fun backOnTheReopenStepIsLaterAndAsksAgainNextTime() = runTest {
        val platform = tvWithoutReopen(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install()
        assertEquals(UpdatingBack.Later, updatingBack(updater.state.value.status))
        updater.dismissPendingInstall()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        assertFalse(platform.reopenStepDone)
        updater.install()
        assertEquals(UpdateSetting.ReopenAfterUpdate, updater.step().setting)
    }

    @Test fun theReopenStepFollowsTheInstallPermission() = runTest {
        val platform = tvWithoutReopen(1301).apply { installAllowed = false }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); updater.openSettings(); updater.leftFront(); runCurrent()
        platform.setAllowed(UpdateSetting.InstallApps, true); runCurrent()
        updater.returnedToFront(); runCurrent()
        assertEquals(UpdateSetting.ReopenAfterUpdate, updater.step().setting)
        assertEquals(SettingAnswer.Asking, updater.step().answer)
        assertEquals(UpdateSetting.ReopenAfterUpdate, platform.watching)
        updater.returnedToFront()
        assertEquals(SettingAnswer.Asking, updater.step().answer, "Nothing opened yet: the step stays")
        updater.openSettings(); updater.leftFront(); updater.returnedToFront(); advanceUntilIdle()
        assertEquals(1, platform.installs.size)
    }

    @Test fun theReopenStepIsNeverShownWhereItIsNotNeededOrDuringPlayback() = runTest {
        for (platform in listOf(downloaded(1301).apply { relaunchesAfterUpdate = false },
            tvWithoutReopen(1301).apply { relaunchesAfterUpdate = true },
            tvWithoutReopen(1301).apply { reopenStepDone = true })) {
            val updater = updater(platform)
            updater.foreground(false); advanceUntilIdle()
            updater.install()
            assertIs<UpdateStatus.Installing>(updater.state.value.status)
        }
        val platform = tvWithoutReopen(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install()
        updater.playingChanged(true)
        assertIs<UpdateStatus.Ready>(updater.state.value.status, "The player takes the step away")
        assertFalse(showUpdatingScreen(updater.state.value.status))
        assertFalse(platform.reopenStepDone)
        updater.install()
        assertIs<UpdateStatus.Installing>(updater.state.value.status, "Not asked over the player")
    }

    @Test fun thePlayerTakesAnySettingsStepAway() = onEachStep { _, platform, updater ->
        updater.playingChanged(true); runCurrent()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertNull(platform.watching)
    }

    @Test fun theUpdatingScreenCoversTheAppWhileTheSessionWritesThenWaitsForAndroid() = runTest {
        val platform = downloaded(1301)
        platform.installGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        val writing = assertIs<UpdateStatus.Installing>(updater.state.value.status)
        assertEquals(50, writing.bytes, "The screen shows the session write")
        assertFalse(writing.committed)
        assertFalse(writing.confirming)
        assertTrue(showUpdatingScreen(updater.state.value.status))
        assertTrue(backIgnoredWhileUpdating(updater.state.value.status))
        platform.installGate!!.complete(Unit); advanceUntilIdle()
        val installing = assertIs<UpdateStatus.Installing>(updater.state.value.status)
        assertTrue(installing.committed, "The session is committed")
        assertFalse(installing.confirming, "Android has not asked for its confirmation")
        platform.askConfirmation()
        val confirming = assertIs<UpdateStatus.Installing>(updater.state.value.status)
        assertTrue(confirming.confirming, "Android asked for its confirmation")
        assertTrue(backIgnoredWhileUpdating(updater.state.value.status))
    }

    @Test fun aReturnToTheAppDoesNotHideTheUpdatingScreenWhileTheSessionWrites() = runTest {
        val platform = downloaded(1301)
        platform.installGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        updater.foreground(playing = false); advanceUntilIdle()
        val status = assertIs<UpdateStatus.Installing>(updater.state.value.status, "The session write is still running")
        assertEquals(50, status.bytes)
        platform.installGate!!.complete(Unit); advanceUntilIdle()
        assertTrue(assertIs<UpdateStatus.Installing>(updater.state.value.status).committed)
        platform.askConfirmation()
        updater.foreground(playing = false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
    }

    @Test fun aSilentCommittedInstallStaysInstallingWhenTheAppReturns() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        val committed = assertIs<UpdateStatus.Installing>(updater.state.value.status)
        assertTrue(committed.committed)
        assertFalse(committed.confirming)
        updater.foreground(false); advanceUntilIdle()
        val still = assertIs<UpdateStatus.Installing>(updater.state.value.status, "A silent install is not cancelled by returning")
        assertTrue(still.committed)
        assertFalse(still.confirming)
        assertTrue(showUpdatingScreen(updater.state.value.status))
        updater.install(); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "install() starts no second session while Android is installing")
    }

    @Test fun anInstallAndroidAskedToConfirmGoesBackToReadyOnReturn() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        platform.askConfirmation()
        assertTrue(assertIs<UpdateStatus.Installing>(updater.state.value.status).confirming)
        updater.foreground(false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
    }

    @Test fun aConfirmationAskedWhileInTheBackgroundGoesBackToReadyOnReturn() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        updater.foreground(false); advanceUntilIdle()
        assertIs<UpdateStatus.Installing>(updater.state.value.status)
        platform.askConfirmation()
        updater.foreground(false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
    }

    @Test fun aSilentInstallThatFailsAfterAReturnOffersTryAgain() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        updater.foreground(false); advanceUntilIdle()
        assertIs<UpdateStatus.Installing>(updater.state.value.status)
        platform.installResult!!(InstallResult.Failed); advanceUntilIdle()
        val failed = assertIs<UpdateStatus.Failed>(updater.state.value.status)
        assertEquals("Android didn't install the update.", failed.message)
        assertTrue(showUpdatePrompt(failed, true, updater.state.value.snoozed), "The failure offers Try again")
    }

    @Test fun cancellingOrFailingTheInstallTakesTheUpdatingScreenAway() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        platform.installResult!!(InstallResult.Cancelled); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertFalse(showUpdatingScreen(updater.state.value.status), "Never stuck on the Updating screen")
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed), "Backing out acts as Later")

        updater.install(); advanceUntilIdle()
        platform.installResult!!(InstallResult.Failed); advanceUntilIdle()
        val failed = assertIs<UpdateStatus.Failed>(updater.state.value.status)
        assertEquals("Android didn't install the update.", failed.message)
        assertFalse(showUpdatingScreen(failed))
        assertTrue(showUpdatePrompt(failed, true, updater.state.value.snoozed), "The failure offers Try again")
    }

    @Test fun aStartedInstallCannotBeCancelledByBack() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        assertTrue(backIgnoredWhileUpdating(updater.state.value.status))
        val installs = platform.installs.size
        updater.later()
        assertEquals(installs, platform.installs.size)
        assertIs<UpdateStatus.Installing>(updater.state.value.status, "Later does nothing while committing")
    }

    @Test fun thePermissionStepKeepsTheUpdatingScreenAndBackActsAsLater() = runTest {
        val platform = downloaded(1301)
        platform.installAllowed = false
        val updater = updater(platform)
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        assertTrue(showUpdatingScreen(updater.state.value.status))
        assertEquals(UpdatingBack.Later, updatingBack(updater.state.value.status), "Back leaves the permission step as Later (app#146)")
        updater.dismissPendingInstall()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertFalse(showUpdatingScreen(updater.state.value.status))
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
    }

    @Test fun theNewVersionIsConfirmedForAMomentAfterTheRelaunch() = runTest {
        val updater = updater(FakeUpdatePlatform(feedJson(1301)))
        updater.announceUpdated("0.1.301+bbbbbbb")
        assertEquals("0.1.301+bbbbbbb", updater.state.value.updatedTo)
        advanceTimeBy(UPDATE_NOTICE_MILLIS - 1)
        assertEquals("0.1.301+bbbbbbb", updater.state.value.updatedTo, "Still on screen")
        advanceUntilIdle()
        assertNull(updater.state.value.updatedTo)
        updater.announceUpdated("   ")
        assertNull(updater.state.value.updatedTo, "Nothing to confirm")
    }

    @Test fun aFailedQuietCheckKeepsAReadyDownload() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        platform.fetchFails = true
        updater.checkNow(); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
    }

    @Test fun aFailedCheckDoesNotStartTheHourlyLimit() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.fetchFails = true
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        assertNull(platform.lastCheckMillis)
        platform.fetchFails = false; platform.now += 60_000
        updater.foreground(false); advanceUntilIdle()
        assertEquals(2, platform.fetched.size, "Back online a minute later: checks again")
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertEquals(platform.now, platform.lastCheckMillis)
    }

    @Test fun aFailedCheckIsReported() = runTest {
        val platform = FakeUpdatePlatform("{}")
        val updater = updater(platform)
        updater.checkNow(); advanceUntilIdle()
        assertEquals("The server's update information is invalid.", assertIs<UpdateStatus.Failed>(updater.state.value.status).message)
        platform.fetchFails = true
        updater.checkNow(); advanceUntilIdle()
        assertIs<UpdateStatus.Failed>(updater.state.value.status)
    }

    @Test fun localModeHasNoFeed() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform, origin = null)
        updater.foreground(false); advanceUntilIdle()
        assertEquals(UpdateStatus.NoServer, updater.state.value.status)
        assertTrue(platform.fetched.isEmpty())
    }

    @Test fun anAlreadyVerifiedDownloadIsReused() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.verified += 1301
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertEquals(0, platform.downloads)
    }

    @Test fun switchingServersWithinTheHourDropsTheOldBuildAndChecksTheNewServerAtOnce() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        var origin: String? = "https://viptv.example"
        val updater = updater(platform) { BuildFeeds().withServer(origin) }
        updater.foreground(playing = false); advanceUntilIdle()
        assertIs<UpdateStatus.Available>(updater.state.value.status)

        platform.feed = feedJson(1302)
        origin = "https://other.example"
        platform.now += 1_000
        updater.connectionChanged(); advanceUntilIdle()

        assertEquals("https://other.example/updates/android/update.json", platform.fetched.last())
        val available = assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertEquals("https://other.example/updates/android/viptv-1302.apk", available.feed.url)
        assertTrue(null in platform.kept, "The old server's download is dropped")
    }

    @Test fun signingOutDropsTheDownloadAndOffersNothing() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        var origin: String? = "https://viptv.example"
        val updater = updater(platform) { BuildFeeds().withServer(origin) }
        updater.foreground(playing = false); advanceUntilIdle()
        updater.accept(); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        platform.installResult!!(InstallResult.Cancelled)
        assertIs<UpdateStatus.Ready>(updater.state.value.status)

        origin = null
        updater.connectionChanged(); advanceUntilIdle()

        assertEquals(UpdateStatus.NoServer, updater.state.value.status)
        assertTrue(null in platform.kept, "The download is dropped on sign-out")
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        updater.install(); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "The old server's build cannot be installed")
    }

    @Test fun updateShowsTheDownloadAtOnceAndItsProgress() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept()
        val started = assertIs<UpdateStatus.Downloading>(updater.state.value.status, "The tap shows the download before any work runs")
        assertEquals(0, started.bytes)
        assertTrue(showUpdatePrompt(started, true, updater.state.value.snoozed))
        runCurrent()
        assertEquals(50, assertIs<UpdateStatus.Downloading>(updater.state.value.status).bytes)
        assertEquals("Downloading VIPTV 0.1.1301 · 50%", updateStatusLabel(updater.state.value.status))
        assertEquals("Cancel download", updateActionLabel(updater.state.value.status))
        platform.downloadGate!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(1301L), platform.installs.map { it.versionCode })
        assertIs<UpdateStatus.Installing>(updater.state.value.status)
    }

    @Test fun hidingTheDownloadKeepsItRunningThenOffersInstall() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept(); runCurrent()
        updater.later()
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        assertIs<UpdateStatus.Downloading>(updater.state.value.status)
        platform.downloadGate!!.complete(Unit); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertTrue(platform.installs.isEmpty(), "A hidden download does not cover the app when it finishes")
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed), "Update ready asks to install")
    }

    @Test fun aDownloadThatFinishesWhileThePageIsInUseWaitsForInstall() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301)).apply { downloadGate = CompletableDeferred() }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept(); runCurrent()
        updater.page.take(); updater.page.take(); updater.page.release()
        platform.downloadGate!!.complete(Unit); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed), "Update ready asks to install")
        updater.page.release(); advanceUntilIdle()
        assertTrue(platform.installs.isEmpty(), "Nothing installs when the page is free again")
        updater.install(); advanceUntilIdle()
        assertEquals(1, platform.installs.size)
    }

    @Test fun anInstallLeftBehindWaitsWhileThePageIsInUse() = runTest {
        for (inUse in listOf(false, true)) {
            val platform = downloaded(1301)
            platform.leftInstall = LeftInstall(parseUpdateFeed(platform.feed, leftFeedUrl), leftFeedUrl, platform.now)
            val updater = updater(platform) { UpdateFeeds(leftFeedUrl) }
            if (inUse) updater.page.take()
            updater.foreground(false); advanceUntilIdle()
            assertEquals(if (inUse) 0 else 1, platform.installs.size, "in use: $inUse")
            if (inUse) assertIs<UpdateStatus.Ready>(updater.state.value.status)
        }
    }

    @Test fun cancellingTheDownloadStopsItAndPutsTheVersionOff() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept(); runCurrent()
        updater.stopDownload()
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        platform.downloadGate!!.complete(Unit); advanceUntilIdle()
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        assertTrue(platform.installs.isEmpty())
        assertEquals("Download update", updateActionLabel(updater.state.value.status))
    }

    @Test fun aFailedQuietCheckKeepsAnOfferedUpdate() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        platform.fetchFails = true; platform.now += hour
        updater.foreground(false); advanceUntilIdle()
        assertIs<UpdateStatus.Available>(updater.state.value.status)
    }

    @Test fun aCheckDuringTheDownloadLeavesItRunning() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.accept(); runCurrent()
        updater.checkNow(); runCurrent()
        assertIs<UpdateStatus.Downloading>(updater.state.value.status)
        assertEquals(1, platform.downloads)
    }

    @Test fun aFileDamagedBeforeTheInstallIsDownloadedAgainOnTryAgain() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        platform.installFailure = UpdateVerificationException("changed on disk")
        updater.install(); advanceUntilIdle()
        val failed = assertIs<UpdateStatus.Failed>(updater.state.value.status)
        assertTrue(failed.downloadAttempt)
        platform.installFailure = null
        updater.accept(); advanceUntilIdle()
        assertEquals(1, platform.downloads)
    }

    @Test fun anInstallThatCannotSaveItsStateShowsTheNormalFailureCard() = runTest {
        val platform = downloaded(1301).apply {
            installFailure = IOException("No space left on device")
            reopenRoute = SavedReopenRoute(1299, "settings")
        }
        val updater = updater(platform).apply { currentRoute = { "settings" } }
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        val failed = assertIs<UpdateStatus.Failed>(updater.state.value.status)
        assertEquals(platform.installCopy.failure, failed.message)
        assertTrue(failed.installAttempt)
        assertEquals(1301, failed.feed?.versionCode)
        assertNull(platform.reopenRoute)
        assertTrue(showUpdatePrompt(failed, true, updater.state.value.snoozed))
    }

    @Test fun downloadSizesReadInMegabytes() {
        assertEquals("98\u00A0MB", updateSizeLabel(98_400_000))
        assertEquals("4.2\u00A0MB", updateSizeLabel(4_200_000))
        assertEquals("0.1\u00A0MB", updateSizeLabel(100))
    }

    @Test fun theScreenIsSavedWhenTheInstallStartsAndReopenedOnlyByTheNewVersion() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform).apply { currentRoute = { "details" } }
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        assertEquals(SavedReopenRoute(1301, "details"), platform.reopenRoute)

        platform.installedVersionCode = 1301
        val relaunched = updater(platform)
        assertEquals("details", relaunched.takeReopenRoute())
        assertNull(platform.reopenRoute)
        assertNull(updater(platform).takeReopenRoute(), "A later cold start opens normally")
    }

    @Test fun aCancelledOrFailedInstallForgetsTheSavedScreen() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform).apply { currentRoute = { "settings" } }
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        platform.installResult!!(InstallResult.Cancelled)
        assertNull(platform.reopenRoute)
        updater.install(); advanceUntilIdle()
        platform.installResult!!(InstallResult.Failed)
        assertNull(platform.reopenRoute)

        platform.reopenRoute = SavedReopenRoute(1301, "settings")
        assertNull(updater(platform).takeReopenRoute(), "The old version never reopens the saved screen")
        assertNull(platform.reopenRoute)
    }

    private enum class Busy { Writing, Committed, Confirming, InstallStep, ReopenStep }

    private fun onEveryBusyInstall(check: suspend TestScope.(Busy, FakeUpdatePlatform, AppUpdater) -> Unit) = runTest {
        for (busy in Busy.entries) {
            val platform = when (busy) {
                Busy.InstallStep -> tvThatAsksFor(UpdateSetting.InstallApps)
                Busy.ReopenStep -> tvThatAsksFor(UpdateSetting.ReopenAfterUpdate)
                else -> downloaded(1301)
            }
            if (busy == Busy.Writing) platform.installGate = CompletableDeferred()
            val updater = updater(platform)
            updater.foreground(false); advanceUntilIdle()
            updater.install(); advanceUntilIdle()
            if (busy == Busy.Confirming) platform.askConfirmation()
            check(busy, platform, updater)
        }
    }

    private fun FakeUpdatePlatform.publish(code: Long) { feed = feedJson(code); now += hour }

    private fun assertUntouched(busy: Busy, before: UpdateStatus, platform: FakeUpdatePlatform, updater: AppUpdater) {
        assertEquals(before, updater.state.value.status, "$busy keeps its screen")
        assertTrue(1301L in platform.verified, "$busy keeps its file")
    }

    @Test fun aNewerBuildNeverTakesTheScreenOrTheFileOfAnInstall() = onEveryBusyInstall { busy, platform, updater ->
        val before = updater.state.value.status
        val triggers = listOf<Pair<String, () -> Unit>>("hourly" to { updater.playingChanged(false) },
            "connection" to updater::connectionChanged, "by hand" to updater::checkNow)
        for ((_, trigger) in triggers) {
            platform.publish(1302)
            trigger(); advanceUntilIdle()
            assertUntouched(busy, before, platform, updater)
        }
        if (busy != Busy.Confirming) {
            platform.publish(1302)
            updater.foreground(false); advanceUntilIdle()
            assertUntouched(busy, before, platform, updater)
        }
    }

    @Test fun aServerThatTakesTheBuildBackLeavesTheInstallAlone() = onEveryBusyInstall { busy, platform, updater ->
        val before = updater.state.value.status
        platform.publish(1300)
        updater.connectionChanged(); advanceUntilIdle()
        assertUntouched(busy, before, platform, updater)
    }

    @Test fun aLostSessionLeavesTheInstallAlone() = runTest {
        val platform = downloaded(1301).apply { installGate = CompletableDeferred() }
        var origin: String? = "https://viptv.example"
        val updater = updater(platform) { BuildFeeds().withServer(origin) }
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        val before = updater.state.value.status
        origin = null
        updater.connectionChanged(); advanceUntilIdle()
        assertUntouched(Busy.Writing, before, platform, updater)
        platform.installResult!!(InstallResult.Failed); advanceUntilIdle()
        assertEquals(UpdateStatus.NoServer, updater.state.value.status, "Dropped once the install is over")
        assertTrue(platform.verified.isEmpty())
    }

    @Test fun aCheckThatWasRunningWhenTheInstallStartedLeavesItAlone() = runTest {
        val platform = downloaded(1301).apply { installGate = CompletableDeferred() }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        platform.publish(1302)
        platform.fetchGate = CompletableDeferred()
        updater.foreground(false); runCurrent()
        updater.install(); advanceUntilIdle()
        val before = updater.state.value.status
        platform.fetchGate!!.complete(Unit); advanceUntilIdle()
        assertUntouched(Busy.Writing, before, platform, updater)
        platform.installResult!!(InstallResult.Failed); advanceUntilIdle()
        assertEquals(1302, assertIs<UpdateStatus.Available>(updater.state.value.status).feed.versionCode)
    }

    @Test fun theNewerBuildIsOfferedAtOnceWhenTheInstallEnds() = onEveryBusyInstall { busy, platform, updater ->
        platform.publish(1302)
        updater.connectionChanged(); advanceUntilIdle()
        assertEquals(1301, (updater.state.value.status as? UpdateStatus.Installing)?.feed?.versionCode ?: updater.step().feed.versionCode)
        when (busy) {
            Busy.Writing, Busy.Committed -> platform.installResult!!(InstallResult.Failed)
            Busy.Confirming -> platform.installResult!!(InstallResult.Cancelled)
            Busy.InstallStep, Busy.ReopenStep -> updater.later()
        }
        advanceUntilIdle()
        val offered = assertIs<UpdateStatus.Available>(updater.state.value.status, "$busy")
        assertEquals(1302, offered.feed.versionCode)
        assertTrue(showUpdatePrompt(offered, true, updater.state.value.snoozed), "$busy: Later was for the older build")
        assertFalse(1301L in platform.verified, "The older file goes with the offer")
    }

    @Test fun theNewerBuildIsOfferedRightAfterTheInstallRestartedTheApp() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        platform.publish(1302)
        updater.connectionChanged(); advanceUntilIdle()
        platform.installedVersionCode = 1301
        val updated = updater(platform)
        updated.connectionChanged(); advanceUntilIdle()
        assertEquals(1302, assertIs<UpdateStatus.Available>(updated.state.value.status).feed.versionCode)
    }

    @Test fun anInstallWithNothingNewerEndsAsBefore() = onEveryBusyInstall { busy, platform, updater ->
        val fetched = platform.fetched.size
        if (busy == Busy.InstallStep || busy == Busy.ReopenStep) updater.later() else platform.installResult!!(InstallResult.Cancelled)
        advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status, "$busy")
        assertEquals(fetched, platform.fetched.size, "No check was put off, so none runs")
    }

    @Test fun aColdStartKeepsTheVerifiedDownload() = runTest {
        val platform = downloaded(1301)
        var origin: String? = null
        val updater = updater(platform) { BuildFeeds().withServer(origin) }
        updater.playingChanged(false); advanceUntilIdle()
        origin = "https://viptv.example"
        updater.connectionChanged(); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status, "The session is restored after the first frame")
    }

    private fun TestScope.closedByAndroidInSettings(platform: FakeUpdatePlatform, settingsScreen: Boolean = true) {
        platform.permissionScreen = settingsScreen
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        if (settingsScreen) updater.openSettings()
        updater.leftFront()
        platform.setAllowed(UpdateSetting.InstallApps, true, reported = false)
    }

    private fun TestScope.startedAgain(platform: FakeUpdatePlatform, focused: Boolean = true, playing: Boolean = false,
        server: String = "https://viptv.example"): AppUpdater {
        var origin: String? = null
        val updater = updater(platform) { BuildFeeds().withServer(origin) }
        updater.leftFront()
        updater.playingChanged(false); advanceUntilIdle()
        if (focused) updater.returnedToFront()
        if (playing) updater.playingChanged(true)
        origin = server
        updater.connectionChanged(); advanceUntilIdle()
        return updater
    }

    private fun assertOfferedOnly(platform: FakeUpdatePlatform, updater: AppUpdater, installs: Int = 0, why: String) {
        assertEquals(installs, platform.installs.size, why)
        val ready = assertIs<UpdateStatus.Ready>(updater.state.value.status, why)
        assertTrue(showUpdatePrompt(ready, true, updater.state.value.snoozed), why)
    }

    @Test fun theInstallContinuesOnceAfterAndroidClosedTheAppInSettings() = runTest {
        for (settingsScreen in listOf(true, false)) {
            val platform = tvThatAsksFor(UpdateSetting.InstallApps)
            closedByAndroidInSettings(platform, settingsScreen)
            platform.now += 10 * 60_000L
            platform.feed = feedJson(1302)
            val updater = startedAgain(platform)
            assertEquals(1301, assertIs<UpdateStatus.Installing>(updater.state.value.status).feed.versionCode)
            assertEquals(1, platform.installs.size, "settings screen: $settingsScreen")
            assertEquals(0, platform.downloads, "From the file on disk")
            platform.feed = feedJson(1301)
            assertOfferedOnly(platform, startedAgain(platform), installs = 1, why = "A second start only offers it")
        }
    }

    @Test fun anInstallContinuedUnderAnOpenPanelWaitsForTheViewer() = runTest {
        val platform = tvThatAsksFor(UpdateSetting.InstallApps)
        closedByAndroidInSettings(platform)
        val updater = startedAgain(platform, focused = false)
        assertEquals(SettingAnswer.Allowed, updater.step().answer, "Turned on")
        assertTrue(platform.installs.isEmpty())
        assertOfferedOnly(platform, startedAgain(platform), why = "Closed again before the return: not a second time")
        updater.returnedToFront(); advanceUntilIdle()
        assertEquals(1, platform.installs.size)
    }

    @Test fun anInstallIsNotContinuedLateElsewhereOrWithoutTheSetting() = runTest {
        val changes = mapOf<String, (FakeUpdatePlatform) -> Unit>(
            "too late" to { it.now += 10 * 60_000L + 1 },
            "the clock went back" to { it.now -= 1 },
            "still off" to { it.setAllowed(UpdateSetting.InstallApps, false, reported = false) },
        )
        for ((why, change) in changes) {
            val platform = tvThatAsksFor(UpdateSetting.InstallApps)
            closedByAndroidInSettings(platform)
            change(platform)
            assertOfferedOnly(platform, startedAgain(platform), why = why)
        }
        val elsewhere = tvThatAsksFor(UpdateSetting.InstallApps)
        closedByAndroidInSettings(elsewhere)
        assertOfferedOnly(elsewhere, startedAgain(elsewhere, server = "https://other.example"), why = "another server")
        val updated = tvThatAsksFor(UpdateSetting.InstallApps)
        closedByAndroidInSettings(updated)
        updated.installedVersionCode = 1301
        assertEquals(UpdateStatus.UpToDate, startedAgain(updated).state.value.status)
        assertTrue(updated.installs.isEmpty())
    }

    @Test fun aContinuedInstallThatFailsSaysSo() = runTest {
        val platform = FakeUpdatePlatform(splitFeedJson(1301)).apply {
            supportedAbis = listOf("arm64-v8a"); verified += 1301; installAllowed = false
        }
        closedByAndroidInSettings(platform)
        val updater = startedAgain(platform)
        platform.installResult!!(InstallResult.Failed); advanceUntilIdle()
        val failed = assertIs<UpdateStatus.Failed>(updater.state.value.status)
        assertTrue(failed.installAttempt)
        assertEquals(arm64Sha, failed.feed?.sha256)
    }

    @Test fun anInstallPutOffAfterTheReturnIsNotContinued() = runTest {
        val platform = tvThatAsksFor(UpdateSetting.InstallApps)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        updater.openSettings(); updater.leftFront()
        updater.returnedToFront()
        updater.later(); advanceUntilIdle()
        platform.setAllowed(UpdateSetting.InstallApps, true, reported = false)
        assertOfferedOnly(platform, startedAgain(platform), why = "Later was the last answer")
    }

    @Test fun anInstallIsNeverContinuedOverThePlayer() = runTest {
        val platform = tvThatAsksFor(UpdateSetting.InstallApps)
        closedByAndroidInSettings(platform)
        val updater = startedAgain(platform, playing = true)
        assertTrue(platform.installs.isEmpty())
        updater.playingChanged(false); advanceUntilIdle()
        assertOfferedOnly(platform, updater, why = "Offered when the player closes")
    }

    @Test fun aPlayerThatOpensStopsAnInstallThatIsStillWriting() = runTest {
        val platform = downloaded(1301).apply { installGate = CompletableDeferred() }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        updater.playingChanged(true); advanceUntilIdle()
        assertTrue(platform.installCancelled)
        assertOfferedOnly(platform, updater, installs = 1, why = "Ready after playback")
        updater.install(); advanceUntilIdle()
        updater.foreground(playing = true); advanceUntilIdle()
        assertIs<UpdateStatus.Installing>(updater.state.value.status, "An install chosen over the player goes on")
    }

    @Test fun aFailedInstallKeepsItsMessageWhenTheCheckFindsNothingNewer() = runTest {
        val platform = downloaded(1301)
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        platform.now += hour
        updater.connectionChanged(); advanceUntilIdle()
        val fetched = platform.fetched.size
        platform.installResult!!(InstallResult.Failed); advanceUntilIdle()
        assertEquals(fetched + 1, platform.fetched.size, "The check that was put off")
        assertTrue(assertIs<UpdateStatus.Failed>(updater.state.value.status).installAttempt)
        platform.fetchFails = true
        updater.checkNow(); advanceUntilIdle()
        assertTrue(assertIs<UpdateStatus.Failed>(updater.state.value.status).installAttempt)
    }
}
