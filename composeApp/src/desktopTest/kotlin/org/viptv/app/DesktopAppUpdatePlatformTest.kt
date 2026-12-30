package org.viptv.app

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.viptv.app.updates.*

class DesktopAppUpdatePlatformTest {
    private val temp: Path = createTempDirectory("viptv-desktop-update-test")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val files = DesktopUpdateFiles(temp.resolve("data").toFile())
    private val host = RecordingHost()

    @AfterTest fun clean() { scope.cancel(); temp.toFile().deleteRecursively() }

    private class FeedPlatform(private val base: DesktopAppUpdatePlatform, var feed: String) : AppUpdatePlatform by base {
        var fetched = 0
        var installed = 0
        override suspend fun fetchFeed(url: String): String { fetched++; return feed }
        override suspend fun download(feed: UpdateFeed, progress: (Long) -> Unit) { progress(feed.size) }
        override suspend fun hasVerifiedDownload(feed: UpdateFeed) = false
        override suspend fun install(feed: UpdateFeed, progress: (Long) -> Unit, confirming: () -> Unit, result: (InstallResult) -> Unit) {
            installed++
            result(InstallResult.Success)
        }
    }

    private fun platformWith(store: UpdateStateStore, layout: DesktopInstall.LinuxArchive, clock: () -> Long): DesktopAppUpdatePlatform =
        DesktopAppUpdatePlatform(DesktopBuild(1300, "0.1.1300", null), layout, store, DesktopInstaller { _, _, _, _ -> }, clock = clock)

    private fun updates(layout: DesktopInstall.LinuxArchive, code: Long = 1300, feedOverride: String? = null, feedFallback: String? = null,
        system: DesktopSystem = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile())),
        refreshLegacyDesktopEntry: () -> Unit = {}): DesktopUpdates {
        val build = DesktopBuild(code, "0.1.$code", feedOverride, feedFallback)
        val context = DesktopInstallContext(system, host, files, scope, code, "0.1.$code")
        val platform = DesktopAppUpdatePlatform(build, layout, files, desktopInstaller(layout, context, 10_000),
            refreshLegacyDesktopEntry = refreshLegacyDesktopEntry)
        return DesktopUpdates(AppUpdater(platform, scope) { platform.buildFeeds.withServer("https://viptv.example") }, platform)
    }

    @Test fun aNativeImageUsesItsEmbeddedVersionAndInstallerSpecificFeed() {
        val build = DesktopBuild.fromNativeImage("""
            [JavaOptions]
            java-options=-Dviptv.version.code=6412
            java-options=-Dviptv.version.name=0.1.5412+abcdef0
            java-options=-Dviptv.update.fallback=https://releases.example/update-{slug}.json
        """.trimIndent())
        assertEquals(6412L, build.versionCode)
        assertEquals("0.1.5412+abcdef0", build.versionName)
        assertNull(build.feedOverride)
        val files = installedArchiveLayout(temp.resolve("app"), build.versionCode)
        val feeds = updates(files, build.versionCode, build.feedOverride, build.feedFallback).platform.buildFeeds
        assertEquals(listOf("https://releases.example/update-linux-x64.json"), feeds.withServer(null).urls)
    }

    @Test fun theFeedComesFromTheServersDesktopPathOrTheBuildsOverride() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        fun urls(server: String?, override: String? = null) = updates(layout, feedOverride = override).platform.buildFeeds.withServer(server).urls
        assertEquals(listOf("https://viptv.example/updates/desktop/linux-x64/update.json"), urls("https://viptv.example/"))
        assertEquals(emptyList(), urls(null))
        assertEquals(listOf("http://127.0.0.1:8765/u.json"), urls(null, override = "http://127.0.0.1:8765/u.json"))
    }

    @Test fun theBuildsAddressNamesThisPackageAndComesAfterTheServer() {
        val feeds = updates(installedArchiveLayout(temp.resolve("app"), 1300), feedFallback = "https://releases.example/update-{slug}.json").platform.buildFeeds
        val own = "https://releases.example/update-linux-x64.json"
        assertEquals(listOf("https://viptv.example/updates/desktop/linux-x64/update.json", own), feeds.withServer("https://viptv.example").urls)
        assertEquals(listOf(own), feeds.withServer(null).urls)
    }

    @Test fun theAddressOfADownloadSurvivesARestartUntilTheDownloadGoes() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        fun platform() = updates(layout).platform
        val feed = parseUpdateFeed(feedJson(1301), "https://releases.example/latest/update.json")
        assertNull(platform().savedDownload)
        val saved = SavedDownload(feed, "https://releases.example/latest/update.json")
        platform().savedDownload = saved
        platform().deleteDownloads(keep = feed)
        assertEquals(saved, platform().savedDownload)
        val record = files.directory.resolve("updates/download.json")
        record.writeText("{")
        assertNull(platform().savedDownload, "An unreadable record is no download")
        platform().savedDownload = saved
        platform().deleteDownloads(keep = null)
        assertNull(platform().savedDownload)
    }

    @Test fun aFeedForAnotherPackageKindIsRejected() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val deb = """{"version_code":1301,"version_name":"0.1.1301","url":"a.deb","sha256":"${"ab".repeat(32)}","size":10,"kind":"deb"}"""
        LoopbackFeedServer(mapOf("/u.json" to { deb.toByteArray() })).use { server ->
            val error = assertFailsWith<UpdateFeedException> { updates(layout).platform.fetchFeed("${server.origin}/u.json") }
            assertFalse(error.missing)
        }
    }

    @Test fun theNewBuildConfirmsItsStartAnnouncesTheUpdateAndKeepsOnlyTheRollbackBuild() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        listOf("1299", "1301").forEach { Files.createDirectories(layout.versions.resolve(it)) }
        files.pending = PendingUpdate(1300, 1301, "0.1.1301")
        val updates = updates(layout, code = 1301)
        updates.platform.started(updates.updater, rolledBack = null)
        assertNull(files.pending, "Deleting the record tells the old build it can exit")
        assertEquals("0.1.1301", updates.updater.state.value.updatedTo)
        assertEquals(setOf("1300", "1301"), layout.versions.toFile().list()!!.toSet())
    }

    @Test fun aConfirmedStartRewritesTheLegacyMenuEntryButAnUnconfirmedOneDoesNot() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        Files.createDirectories(layout.versions.resolve("1301"))
        val dataHome = Files.createDirectories(temp.resolve("home/applications"))
        val entry = dataHome.resolve("viptv-experiment.desktop")
        val oldEntry = """
            [Desktop Entry]
            Type=Application
            Name=VIPTV
            Exec="${layout.root}/current/bin/VIPTV-Experiment"
            Icon=${layout.root}/current/lib/VIPTV-Experiment.png
            Terminal=false
        """.trimIndent() + "\n"
        entry.writeText(oldEntry)
        var refreshes = 0
        val refresh = {
            refreshes++
            refreshLegacyLinuxDesktopEntry(dataHome = temp.resolve("home").toString(), userHome = temp.toString())
        }
        files.pending = PendingUpdate(1300, 1301, "0.1.1301")
        val oldBuild = updates(layout, code = 1300, refreshLegacyDesktopEntry = refresh)
        oldBuild.platform.started(oldBuild.updater, rolledBack = null)
        assertEquals(oldEntry, entry.readText(), "The old build must not rewrite the entry")
        assertEquals(0, refreshes)

        files.pending = PendingUpdate(1300, 1301, "0.1.1301")
        val confirmed = updates(layout, code = 1301, refreshLegacyDesktopEntry = refresh)
        confirmed.platform.started(confirmed.updater, rolledBack = null)
        assertTrue(entry.readText().contains("bin/VIPTV\""))
        assertTrue(entry.readText().contains("StartupWMClass=org.viptv.app"))
        assertEquals(1, refreshes)
    }

    @Test fun anOldBuildThatOutlivedItsUpdateDropsTheStaleRecord() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        files.pending = PendingUpdate(1300, 1301, "0.1.1301")
        val updates = updates(layout)
        updates.platform.started(updates.updater, rolledBack = null)
        assertNull(files.pending)
        assertNull(updates.updater.state.value.updatedTo)
    }

    @Test fun aRolledBackStartSaysSoAndDoesNotOfferThatBuildAgainThisSession() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val updates = updates(layout)
        updates.platform.started(updates.updater, rolledBack = "1301:0.1.1301")
        val state = updates.updater.state.value
        assertEquals("0.1.1301", state.rolledBackFrom)
        assertTrue(1301L in state.snoozed)
    }

    @Test fun theCheckTimeAndReopenRouteSurviveARestart() {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val first = updates(layout).platform
        first.lastCheckMillis = 1234
        first.reopenRoute = SavedReopenRoute(1301, "search?q=x")
        val second = updates(layout).platform
        assertEquals(1234, second.lastCheckMillis)
        assertEquals(SavedReopenRoute(1301, "search?q=x"), second.reopenRoute)
        second.reopenRoute = null
        assertNull(updates(layout).platform.reopenRoute)
    }

    @Test fun aStateStoreThatCannotBeWrittenDoesNotStopTheUpdaterOrRepeatTheCheck() = runTest {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val store = FailingUpdateStore(temp.resolve("state").toFile())
        var now = 10L * UPDATE_CHECK_INTERVAL_MILLIS
        val platform = FeedPlatform(platformWith(store, layout) { now }, feedJson(1300))
        val updaterScope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        backgroundScope.coroutineContext[Job]!!.invokeOnCompletion { updaterScope.cancel() }
        val updater = AppUpdater(platform, updaterScope) { UpdateFeeds("https://viptv.example/updates/desktop/linux-x64/update.json") }
        updater.foreground(false)
        advanceUntilIdle()
        assertIs<UpdateStatus.UpToDate>(updater.state.value.status)
        assertEquals(1, platform.fetched)
        assertEquals(now, updater.state.value.lastCheckMillis)
        assertNull(platform.lastCheckMillis, "The check time could not be stored")
        now += 5 * 60_000L
        updater.foreground(false)
        advanceUntilIdle()
        assertEquals(1, platform.fetched, "A check time that could not be stored is still remembered for this run")
        now += UPDATE_CHECK_INTERVAL_MILLIS
        updater.foreground(false)
        advanceUntilIdle()
        assertEquals(2, platform.fetched)
    }

    @Test fun aReopenRouteThatCannotBeStoredStillStartsTheInstall() = runTest {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val store = FailingUpdateStore(temp.resolve("state").toFile())
        val platform = FeedPlatform(platformWith(store, layout) { 10L * UPDATE_CHECK_INTERVAL_MILLIS }, feedJson(1301))
        val updaterScope = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        backgroundScope.coroutineContext[Job]!!.invokeOnCompletion { updaterScope.cancel() }
        val updater = AppUpdater(platform, updaterScope) { UpdateFeeds("https://viptv.example/updates/desktop/linux-x64/update.json") }
        updater.currentRoute = { "details" }
        updater.foreground(false)
        advanceUntilIdle()
        assertIs<UpdateStatus.Available>(updater.state.value.status)
        updater.accept()
        advanceUntilIdle()
        val installing = assertIs<UpdateStatus.Installing>(updater.state.value.status)
        assertEquals(1301, installing.feed.versionCode)
        assertTrue(installing.committed)
        assertEquals(1, platform.installed)
        assertNull(platform.reopenRoute)
    }

    @Test fun anUpdateTakenThroughTheUpdaterInstallsRelaunchesAndKeepsUserData() = runBlocking {
        val layout = installedArchiveLayout(temp.resolve("app"), 1300)
        val userData = temp.resolve("data/local.sqlite").also { Files.createDirectories(it.parent); Files.writeString(it, "profiles") }
        val archive = fakeAppArchive(temp, 1301)
        LoopbackFeedServer(mapOf(
            "/updates/desktop/linux-x64/update.json" to {
                """{"version_code":1301,"version_name":"0.1.1301","url":"viptv-1301.tar.gz","sha256":"${sha256(archive)}","size":${archive.length()},"kind":"archive"}""".toByteArray()
            },
            "/updates/desktop/linux-x64/viptv-1301.tar.gz" to { archive.readBytes() },
        )).use { server ->
            val system = RecordingDesktopSystem(JvmDesktopSystem(temp.resolve("update.log").toFile()))
            val updates = updates(layout, feedOverride = "${server.origin}/updates/desktop/linux-x64/update.json", system = system)
            val updater = updates.updater
            updater.checkNow()
            awaitState(what = "the update is offered") { updater.state.value.status is UpdateStatus.Available }
            assertTrue(updates.platform.relaunchesAfterUpdate)
            updater.accept()
            assertIs<UpdateStatus.Downloading>(updater.state.value.status, "Update shows the download in the same frame")
            awaitState(what = "the new build starts while the Updating screen says so") {
                system.started.isNotEmpty() && (updater.state.value.status as? UpdateStatus.Installing)?.committed == true
            }
            assertEquals(SelfInstallCopy.confirming, updater.installCopy.confirming)
            assertEquals(1301, currentVersionCode(layout))

            val relaunched = updates(layout, code = 1301)
            relaunched.platform.started(relaunched.updater, rolledBack = null)
            awaitState(what = "the old build exits") { "exit" in host.events }
            assertEquals("0.1.1301", relaunched.updater.state.value.updatedTo)
            assertEquals("profiles", Files.readString(userData))
            assertTrue(layout.versions.resolve("1300").exists())
        }
    }
}
