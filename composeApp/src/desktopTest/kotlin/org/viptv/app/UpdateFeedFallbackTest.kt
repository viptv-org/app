package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.viptv.app.updates.*
import java.io.IOException
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateFeedFallbackTest {
    private val builtIn = "https://releases.example/latest/update.json"
    private val build = BuildFeeds(builtIn = builtIn)
    private fun feedOf(origin: String) = "$origin/updates/android/update.json"
    private val home = "https://viptv.example"
    private val other = "https://other.example"

    private val unreachable: () -> String = { throw IOException("no route to host") }
    private val missing: () -> String = { throw UpdateFeedException("none", missing = true) }
    private fun publishes(code: Long, minimum: Long? = null): () -> String = { feedJson(code, minimum) }

    private class Device(val platform: FakeUpdatePlatform, val updater: AppUpdater, private val moved: (String?) -> Unit) {
        val state get() = updater.state.value
        val status get() = state.status
        fun moveTo(origin: String?) { moved(origin); updater.connectionChanged() }
        fun prompted() = showUpdatePrompt(status, true, state.snoozed)
    }

    private fun TestScope.device(platform: FakeUpdatePlatform = FakeUpdatePlatform(""), server: String? = home, build: BuildFeeds = this@UpdateFeedFallbackTest.build): Device {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        backgroundScope.coroutineContext[Job]!!.invokeOnCompletion { scope.cancel() }
        var origin = server
        return Device(platform, AppUpdater(platform, scope) { build.withServer(origin) }) { origin = it }
    }

    private fun answering(server: () -> String, builtIn: () -> String) = FakeUpdatePlatform("").apply {
        answers[feedOf(home)] = server
        answers[this@UpdateFeedFallbackTest.builtIn] = builtIn
    }

    private fun Device.checkAgain() { platform.now += UPDATE_CHECK_INTERVAL_MILLIS; updater.foreground(false) }
    private fun Device.answers(origin: String, answer: () -> String) { platform.answers[feedOf(origin)] = answer }
    private fun Device.offered() = assertIs<UpdateStatus.Available>(status).feed
    private fun Device.ready() = assertIs<UpdateStatus.Ready>(status).feed

    private fun TestScope.downloadedFrom(server: () -> String, builtIn: () -> String): Device {
        val device = device(answering(server, builtIn))
        device.updater.foreground(false); advanceUntilIdle()
        device.updater.accept(); device.updater.later(); advanceUntilIdle()
        device.ready()
        return device
    }

    @Test fun aServerThatAnswersIsTheOnlyOneAsked() = runTest {
        for (code in listOf(1300L, 1301L)) {
            val device = device(answering(publishes(code), publishes(1400)))
            device.updater.foreground(false); advanceUntilIdle()
            assertEquals(listOf(feedOf(home)), device.platform.fetched, "The server publishes $code")
            if (code == 1301L) assertEquals(1301, device.offered().versionCode) else assertEquals(UpdateStatus.UpToDate, device.status)
        }
    }

    @Test fun aServerWithoutAUsableFeedLeavesTheUpdateToTheBuildsAddress() = runTest {
        val servers = mapOf("unreachable" to unreachable, "no feed" to missing, "not a feed" to { "<html></html>" }, "broken" to { "{}" })
        for ((why, answer) in servers) {
            val device = device(answering(answer, publishes(1301)))
            device.updater.foreground(false); advanceUntilIdle()
            assertEquals(listOf(feedOf(home), builtIn), device.platform.fetched, why)
            assertEquals("https://releases.example/latest/viptv-1301.apk", device.offered().url, why)
            assertTrue(device.prompted(), why)
            assertEquals(device.platform.now, device.state.lastCheckMillis, why)
        }
    }

    @Test fun withoutAServerTheBuildsAddressIsAsked() = runTest {
        val device = device(answering(unreachable, publishes(1301)), server = null)
        device.updater.foreground(false); advanceUntilIdle()
        assertEquals(listOf(builtIn), device.platform.fetched)
        assertEquals(1301, device.offered().versionCode)
    }

    @Test fun theBuildsAddressNeverOffersAnOlderBuild() = runTest {
        for (code in listOf(1300L, 1299L)) {
            val device = device(answering(unreachable, publishes(code)))
            device.updater.foreground(false); advanceUntilIdle()
            assertEquals(UpdateStatus.UpToDate, device.status)
        }
    }

    @Test fun aBuildWithoutAnAddressBehavesAsBefore() = runTest {
        val signedOut = device(server = null, build = BuildFeeds())
        signedOut.updater.foreground(false); advanceUntilIdle()
        assertEquals(UpdateStatus.NoServer, signedOut.status)
        val failures = mapOf(missing to "This server doesn't publish app updates.",
            { "{}" } to "The server's update information is invalid.",
            unreachable to "Couldn't check for updates. Check your connection and try again.")
        for ((answer, message) in failures) {
            val device = device(answering(answer, publishes(1301)), build = BuildFeeds())
            device.updater.foreground(false); advanceUntilIdle()
            assertEquals(message, assertIs<UpdateStatus.Failed>(device.status).message)
            assertEquals(listOf(feedOf(home)), device.platform.fetched)
        }
    }

    @Test fun fallingBackKeepsTheServersDownloadUnlessTheBuildsAddressHasANewerOne() = runTest {
        for (code in listOf(1300L, 1301L, 1302L)) {
            val device = downloadedFrom(publishes(1302), publishes(code))
            val held = device.ready()
            device.answers(home, unreachable)
            device.checkAgain(); advanceUntilIdle()
            assertEquals(builtIn, device.platform.fetched.last())
            assertEquals(held, device.ready(), "The build's address publishes $code")
            assertTrue(1302 in device.platform.verified)
            assertEquals(1, device.platform.downloads)
        }
        val newer = downloadedFrom(publishes(1302), publishes(1303))
        newer.answers(home, unreachable)
        newer.checkAgain(); advanceUntilIdle()
        assertEquals(1303, newer.offered().versionCode)
    }

    @Test fun aServerThatComesBackKeepsTheDownloadUnlessItHasANewerOne() = runTest {
        for (code in listOf(1300L, 1301L, 1302L)) {
            val device = downloadedFrom(unreachable, publishes(1302))
            val held = device.ready()
            device.answers(home, publishes(code))
            device.checkAgain(); advanceUntilIdle()
            assertEquals(feedOf(home), device.platform.fetched.last(), "Nothing else is asked once the server answers")
            assertEquals(held, device.ready(), "The server publishes $code")
        }
        val newer = downloadedFrom(unreachable, publishes(1302))
        newer.answers(home, publishes(1303))
        newer.checkAgain(); advanceUntilIdle()
        assertEquals("$home/updates/android/viptv-1303.apk", newer.offered().url)
    }

    @Test fun anOfferIsNeverReplacedByAnOlderOneFromAnotherAddress() = runTest {
        val device = device(answering(publishes(1302), publishes(1301)))
        device.updater.foreground(false); advanceUntilIdle()
        device.answers(home, unreachable)
        for (code in listOf(1301L, 1300L)) {
            device.platform.answers[builtIn] = publishes(code)
            device.checkAgain(); advanceUntilIdle()
            assertEquals(1302, device.offered().versionCode, "The build's address publishes $code")
        }
        device.answers(home, publishes(1301))
        device.checkAgain(); advanceUntilIdle()
        assertEquals(1301, device.offered().versionCode, "A server can take its own build back")
    }

    @Test fun theSameBuildIsOfferedFromTheAddressThatAnswers() = runTest {
        val device = device(answering(publishes(1301), publishes(1301)))
        device.updater.foreground(false); advanceUntilIdle()
        device.updater.later()
        device.answers(home, unreachable)
        device.checkAgain(); advanceUntilIdle()
        assertEquals("https://releases.example/latest/viptv-1301.apk", device.offered().url)
        assertFalse(device.prompted(), "The viewer already put this version off")
    }

    @Test fun signingInToAnUpToDateServerDropsAnOfferNobodyTook() = runTest {
        val device = device(answering(publishes(1300), publishes(1301)), server = null)
        device.updater.foreground(false); advanceUntilIdle()
        assertEquals(1301, device.offered().versionCode)
        device.moveTo(home); advanceUntilIdle()
        assertEquals(UpdateStatus.UpToDate, device.status)
    }

    @Test fun signingInOrOutKeepsADownloadFromTheBuildsAddress() = runTest {
        val device = device(answering(publishes(1300), publishes(1301)), server = null)
        device.updater.foreground(false); advanceUntilIdle()
        device.updater.accept(); device.updater.later(); advanceUntilIdle()
        val held = device.ready()
        for (server in listOf(home, null, home)) {
            device.moveTo(server); advanceUntilIdle()
            assertEquals(held, device.ready(), "On $server")
        }
        assertEquals(1, device.platform.downloads)
        assertFalse(null in device.platform.kept)
    }

    @Test fun signingInDoesNotStopADownloadFromTheBuildsAddress() = runTest {
        val device = device(answering(publishes(1300), publishes(1301)).apply { downloadGate = CompletableDeferred() }, server = null)
        device.updater.foreground(false); advanceUntilIdle()
        device.updater.accept(); device.updater.later(); runCurrent()
        device.moveTo(home); advanceUntilIdle()
        assertIs<UpdateStatus.Downloading>(device.status)
        device.platform.downloadGate!!.complete(Unit); advanceUntilIdle()
        assertEquals(1301, device.ready().versionCode)
        assertEquals(1, device.platform.downloads)
    }

    @Test fun leavingAServerDropsItsBuild() = runTest {
        for (next in listOf(null, other)) {
            val device = downloadedFrom(publishes(1302), publishes(1301))
            device.answers(other, unreachable)
            device.moveTo(next); advanceUntilIdle()
            assertEquals("https://releases.example/latest/viptv-1301.apk", device.offered().url, "Moved to $next")
            assertTrue(null in device.platform.kept)
            assertNull(device.platform.savedDownload)
        }
        val away = downloadedFrom(publishes(1302), unreachable)
        away.moveTo(null); advanceUntilIdle()
        assertIs<UpdateStatus.Failed>(away.status)
        away.updater.install(); advanceUntilIdle()
        assertTrue(away.platform.installs.isEmpty())
    }

    @Test fun aRestartWhileTheServerIsAwayStillOffersItsDownload() = runTest {
        val answers = listOf(unreachable, publishes(1300), publishes(1301), publishes(1302))
        for (answer in answers) {
            val before = downloadedFrom(publishes(1302), answer)
            val held = before.ready()
            before.answers(home, unreachable)
            before.platform.now += UPDATE_CHECK_INTERVAL_MILLIS
            val restarted = device(before.platform)
            restarted.updater.connectionChanged(); advanceUntilIdle()
            assertEquals(held, restarted.ready())
            assertTrue(restarted.prompted())
        }
    }

    @Test fun aSavedDownloadIsKeptUntilItsServerIsKnown() = runTest {
        val before = downloadedFrom(publishes(1302), unreachable)
        val held = before.ready()
        before.answers(home, unreachable)
        before.platform.now += UPDATE_CHECK_INTERVAL_MILLIS
        val restarted = device(before.platform, server = null)
        restarted.updater.connectionChanged(); advanceUntilIdle()
        assertIs<UpdateStatus.Failed>(restarted.status)
        restarted.moveTo(home); advanceUntilIdle()
        assertEquals(held, restarted.ready())
        assertTrue(restarted.prompted())
    }

    @Test fun aRestartOffersNoDownloadOfAServerTheViewerLeftOrOfAnOldOrDamagedFile() = runTest {
        fun restarted(server: String?, change: (FakeUpdatePlatform) -> Unit = {}): Device {
            val before = downloadedFrom(publishes(1302), unreachable)
            before.answers(home, unreachable)
            before.answers(other, unreachable)
            before.platform.now += UPDATE_CHECK_INTERVAL_MILLIS
            change(before.platform)
            return device(before.platform, server).also { it.updater.connectionChanged(); advanceUntilIdle() }
        }
        assertIs<UpdateStatus.Failed>(restarted(other).status)
        assertIs<UpdateStatus.Failed>(restarted(null).status)
        assertIs<UpdateStatus.Failed>(restarted(home) { it.installedVersionCode = 1302 }.status)
        assertIs<UpdateStatus.Failed>(restarted(home) { it.verified.clear() }.status)
    }

    @Test fun aServerThatTookItsBuildBackIsBelievedAfterARestart() = runTest {
        val before = downloadedFrom(publishes(1302), publishes(1302))
        before.answers(home, publishes(1300))
        before.platform.now += UPDATE_CHECK_INTERVAL_MILLIS
        val restarted = device(before.platform)
        restarted.updater.connectionChanged(); advanceUntilIdle()
        assertEquals(UpdateStatus.UpToDate, restarted.status)
        assertTrue(before.platform.verified.isEmpty())
    }

    @Test fun aDownloadWhoseServerGoesAwayContinuesFromTheBuildsAddress() = runTest {
        for (code in listOf(1301L, 1302L)) {
            val device = device(answering(publishes(1301), publishes(code)))
            device.updater.foreground(false); advanceUntilIdle()
            device.platform.unreachableFiles = { it.startsWith(home) }
            device.answers(home, unreachable)
            device.updater.accept(); advanceUntilIdle()
            assertEquals(listOf("$home/updates/android/viptv-1301.apk", "https://releases.example/latest/viptv-$code.apk"), device.platform.downloaded)
            assertEquals(code, device.platform.installs.single().versionCode)
        }
    }

    @Test fun aDownloadIsNotContinuedWithAnOlderBuild() = runTest {
        val device = device(answering(publishes(1302), publishes(1301)))
        device.updater.foreground(false); advanceUntilIdle()
        device.platform.unreachableFiles = { it.startsWith(home) }
        device.answers(home, unreachable)
        device.updater.accept(); advanceUntilIdle()
        assertTrue(device.platform.downloaded.all { it.startsWith(home) })
        assertEquals(DOWNLOAD_FAILED_MESSAGE, assertIs<UpdateStatus.Failed>(device.status).message)
    }

    @Test fun aDamagedFileIsFetchedFromTheNextAddressAndNeverTwiceFromTheSame() = runTest {
        for (damagedFiles in 1..2) {
            val device = device(answering(publishes(1301), publishes(1301)))
            device.updater.foreground(false); advanceUntilIdle()
            repeat(damagedFiles) { device.platform.downloadOutcomes += UpdateVerificationException("sha256") }
            device.updater.accept(); advanceUntilIdle()
            assertEquals(listOf("$home/updates/android/viptv-1301.apk", "https://releases.example/latest/viptv-1301.apk"), device.platform.downloaded)
            if (damagedFiles == 1) assertEquals(1301, device.platform.installs.single().versionCode)
            else assertEquals(DOWNLOAD_DAMAGED_MESSAGE, assertIs<UpdateStatus.Failed>(device.status).message)
        }
    }

    @Test fun anUpdateTheServerDemandsIsFoundWhereverItIs() = runTest {
        for (server in listOf(unreachable, missing, publishes(1300))) {
            val device = device(answering(server, publishes(1301)))
            device.updater.updateNow(); advanceUntilIdle()
            assertEquals(1301, device.platform.installs.single().versionCode)
            assertEquals("https://releases.example/latest/viptv-1301.apk", device.platform.downloaded.single())
        }
        val first = device(answering(publishes(1301), publishes(1302)))
        first.updater.updateNow(); advanceUntilIdle()
        assertEquals(1301, first.platform.installs.single().versionCode, "The server's own update comes first")
        val nowhere = device(answering(publishes(1300), publishes(1300)))
        nowhere.updater.updateNow(); advanceUntilIdle()
        assertEquals(UpdateStatus.UpToDate, nowhere.status)
    }

    @Test fun anAppWithoutInternetSaysSo() = runTest {
        val offline = "You're offline. Connect to the internet to check for updates."
        for (server in listOf(home, null)) {
            val device = device(answering(unreachable, unreachable).apply { this.offline = true }, server)
            device.updater.checkNow(); advanceUntilIdle()
            assertEquals(offline, assertIs<UpdateStatus.Failed>(device.status).message, "On $server")
        }
        val connected = device(answering(unreachable, unreachable))
        connected.updater.checkNow(); advanceUntilIdle()
        assertEquals("Couldn't check for updates. Check your connection and try again.", assertIs<UpdateStatus.Failed>(connected.status).message)
        val noAddress = device(server = null, build = BuildFeeds())
        noAddress.platform.offline = true
        noAddress.updater.checkNow(); advanceUntilIdle()
        assertEquals(UpdateStatus.NoServer, noAddress.status, "The internet would not help")
    }

    @Test fun aBuildsAddressThatHasNoFeedIsNotBlamedOnTheServer() = runTest {
        for (server in listOf(home, null)) for (answer in listOf(missing, { "{}" })) {
            val device = device(answering(unreachable, answer), server)
            device.updater.checkNow(); advanceUntilIdle()
            assertEquals("Couldn't check for updates. Try again later.", assertIs<UpdateStatus.Failed>(device.status).message)
        }
    }

    @Test fun nothingIsAskedOrDroppedWhileTheServerIsStillUnknown() = runTest {
        val platform = answering(publishes(1301), publishes(1301))
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        var starting = false
        val updater = AppUpdater(platform, scope) { if (starting) null else build.withServer(home) }
        try {
            updater.foreground(false); advanceUntilIdle()
            updater.accept(); updater.later(); advanceUntilIdle()
            starting = true
            platform.now += UPDATE_CHECK_INTERVAL_MILLIS
            updater.playingChanged(false); updater.connectionChanged(); advanceUntilIdle()
            assertEquals(1, platform.fetched.size)
            assertIs<UpdateStatus.Ready>(updater.state.value.status, "Try again on the startup screen keeps the download")
        } finally { scope.cancel() }
    }

    @Test fun anInstallLeftForAndroidsSettingsContinuesWhileTheServerIsAway() = runTest {
        val device = downloadedFrom(publishes(1302), publishes(1301))
        device.platform.installAllowed = false
        device.updater.install()
        device.updater.openSettings()
        device.answers(home, unreachable)
        device.platform.installAllowed = true
        val restarted = device(device.platform)
        restarted.updater.connectionChanged(); advanceUntilIdle()
        assertEquals(1302, device.platform.installs.single().versionCode)
    }
}
