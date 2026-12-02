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
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdaterTest {
    private val hour = UPDATE_CHECK_INTERVAL_MILLIS

    // Not backgroundScope: advanceUntilIdle does not run background work once the test body is idle.
    private fun TestScope.updater(platform: FakeUpdatePlatform, origin: String? = "https://viptv.example"): AppUpdater =
        updater(platform) { updateFeedUrl(origin, null) }

    private fun TestScope.updater(platform: FakeUpdatePlatform, feedUrl: () -> String?): AppUpdater {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        backgroundScope.coroutineContext[Job]!!.invokeOnCompletion { scope.cancel() }
        return AppUpdater(platform, scope, feedUrl)
    }

    @Test fun launchChecksTheServerDownloadsQuietlyThenOffersTheUpdate() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(playing = false)
        advanceUntilIdle()
        assertEquals(listOf("https://viptv.example/updates/android/update.json"), platform.fetched)
        val status = assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertEquals("https://viptv.example/updates/android/viptv-1301.apk", status.feed.url)
        assertEquals(platform.now, platform.lastCheckMillis, "The hourly limit survives restarts")
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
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
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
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
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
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
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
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
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
    }

    @Test fun theDownloadPausesWhileThePlayerIsOpenAndResumesAfter() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        assertEquals(UpdateStatus.Downloading(parseUpdateFeed(feedJson(1301), "https://viptv.example/updates/android/update.json"), 50),
            updater.state.value.status)
        updater.playingChanged(true); advanceUntilIdle()
        assertTrue(assertIs<UpdateStatus.Downloading>(updater.state.value.status).paused)
        platform.downloadGate = null
        updater.playingChanged(false); advanceUntilIdle()
        assertEquals(2, platform.downloads, "The platform resumes the partial file")
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
    }

    @Test fun aDownloadPausedInThePlayerResumesWhenTheAppReturnsOutsideIt() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.downloadGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.playingChanged(true); advanceUntilIdle()
        platform.downloadGate = null
        updater.foreground(playing = false); advanceUntilIdle()
        updater.playingChanged(false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertEquals(2, platform.downloads)
    }

    @Test fun leavingAndroidsConfirmationWithoutAnAnswerLetsInstallRunAgain() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        assertIs<UpdateStatus.Installing>(updater.state.value.status)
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
        assertIs<UpdateStatus.Failed>(updater.state.value.status)
        assertFalse(showUpdatePrompt(updater.state.value.status, true, emptySet()))
        updater.install(); advanceUntilIdle()
        assertTrue(platform.installs.isEmpty())
    }

    @Test fun aFailedDownloadRetriesWithBackoff() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        repeat(2) { platform.downloadOutcomes += IllegalStateException("connection reset") }
        val updater = updater(platform)
        updater.foreground(false)
        advanceTimeBy(1); assertEquals(1, platform.downloads)
        advanceTimeBy(15_000); assertEquals(2, platform.downloads)
        advanceTimeBy(60_000); assertEquals(3, platform.downloads)
        advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
    }

    @Test fun downloadsGiveUpAfterTheLastRetry() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        repeat(4) { platform.downloadOutcomes += IllegalStateException("offline") }
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        assertEquals(4, platform.downloads)
        assertIs<UpdateStatus.Failed>(updater.state.value.status)
    }

    @Test fun laterHidesThePromptForThisVersionOnly() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.later()
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        platform.feed = feedJson(1302); platform.now += hour
        updater.foreground(false); advanceUntilIdle()
        assertTrue(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed), "A newer build asks again")
    }

    @Test fun aRequiredUpdateAsksAgainOnEveryReturn() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301, minimum = 1301))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        assertTrue(updater.state.value.required)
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

    @Test fun updateNowChecksTheFeedWhenNothingIsOffered() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1300))
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        assertEquals(UpdateStatus.UpToDate, updater.state.value.status)
        platform.feed = feedJson(1301)
        updater.updateNow(); advanceUntilIdle()
        assertEquals(2, platform.fetched.size)
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertTrue(platform.installs.isEmpty(), "The prompt offers the build it just found")
    }

    @Test fun installHandsTheVerifiedBuildToAndroid() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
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

    @Test fun withoutTheInstallPermissionTheAppExplainsAndContinuesAfterTheViewerAllowsIt() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.installAllowed = false
        val updater = updater(platform)
        updater.foreground(false); advanceUntilIdle()
        updater.install()
        assertEquals(true, assertIs<UpdateStatus.NeedsPermission>(updater.state.value.status).settingsScreen)
        assertTrue(platform.installs.isEmpty())
        assertTrue(updater.openPermissionSettings())
        updater.foreground(false)
        assertIs<UpdateStatus.NeedsPermission>(updater.state.value.status, "Came back without allowing it")
        platform.installAllowed = true
        updater.foreground(false); advanceUntilIdle()
        assertEquals(1, platform.installs.size, "Came back with it allowed: the install continues")
    }

    @Test fun theUpdatingScreenCoversTheAppWhileTheSessionWritesThenWaitsForAndroid() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.installGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        val writing = assertIs<UpdateStatus.Installing>(updater.state.value.status)
        assertEquals(50, writing.bytes, "The screen shows the session write")
        assertFalse(writing.confirming)
        assertTrue(showUpdatingScreen(updater.state.value.status))
        assertTrue(backIgnoredWhileUpdating(updater.state.value.status))
        platform.installGate!!.complete(Unit); advanceUntilIdle()
        val confirming = assertIs<UpdateStatus.Installing>(updater.state.value.status)
        assertTrue(confirming.confirming, "Android shows its own confirmation from here")
        assertTrue(backIgnoredWhileUpdating(updater.state.value.status))
    }

    @Test fun aReturnToTheAppDoesNotHideTheUpdatingScreenWhileTheSessionWrites() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        platform.installGate = CompletableDeferred()
        val updater = updater(platform)
        updater.foreground(playing = false); advanceUntilIdle()
        updater.install(); advanceUntilIdle()
        updater.foreground(playing = false); advanceUntilIdle()
        val status = assertIs<UpdateStatus.Installing>(updater.state.value.status, "The session write is still running")
        assertEquals(50, status.bytes)
        platform.installGate!!.complete(Unit); advanceUntilIdle()
        assertTrue(assertIs<UpdateStatus.Installing>(updater.state.value.status).confirming)
        updater.foreground(playing = false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
    }

    @Test fun cancellingOrFailingTheInstallTakesTheUpdatingScreenAway() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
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
        val platform = FakeUpdatePlatform(feedJson(1301))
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
        val platform = FakeUpdatePlatform(feedJson(1301))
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
        val platform = FakeUpdatePlatform(feedJson(1301))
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
        assertIs<UpdateStatus.Ready>(updater.state.value.status)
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
        val updater = updater(platform) { updateFeedUrl(origin, null) }
        updater.foreground(playing = false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)

        platform.feed = feedJson(1302)
        origin = "https://other.example"
        platform.now += 1_000
        updater.connectionChanged(); advanceUntilIdle()

        assertEquals("https://other.example/updates/android/update.json", platform.fetched.last())
        val ready = assertIs<UpdateStatus.Ready>(updater.state.value.status)
        assertEquals("https://other.example/updates/android/viptv-1302.apk", ready.feed.url)
        assertTrue(null in platform.kept, "The old server's download is dropped")
    }

    @Test fun signingOutDropsTheDownloadAndOffersNothing() = runTest {
        val platform = FakeUpdatePlatform(feedJson(1301))
        var origin: String? = "https://viptv.example"
        val updater = updater(platform) { updateFeedUrl(origin, null) }
        updater.foreground(playing = false); advanceUntilIdle()
        assertIs<UpdateStatus.Ready>(updater.state.value.status)

        origin = null
        updater.connectionChanged(); advanceUntilIdle()

        assertEquals(UpdateStatus.NoServer, updater.state.value.status)
        assertTrue(null in platform.kept, "The download is dropped on sign-out")
        assertFalse(showUpdatePrompt(updater.state.value.status, true, updater.state.value.snoozed))
        updater.install(); advanceUntilIdle()
        assertTrue(platform.installs.isEmpty(), "The old server's build cannot be installed")
    }
}
