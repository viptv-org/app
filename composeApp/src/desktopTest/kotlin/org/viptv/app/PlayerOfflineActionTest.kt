package org.viptv.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.downloads.DownloadBook
import org.viptv.app.downloads.DownloadEngine
import org.viptv.app.downloads.DownloadFiles
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.downloads.DownloadRecord
import org.viptv.app.downloads.DownloadSink
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.downloadId
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.BestMatchSession
import org.viptv.app.state.OfflineCause
import org.viptv.app.state.RefusedStandIn
import org.viptv.app.state.Screen
import org.viptv.app.state.SourceChoice
import org.viptv.app.state.backendOutcome
import org.viptv.app.state.chooseAnotherSource
import org.viptv.app.state.closePlayer
import org.viptv.app.state.nextEpisodePlayable
import org.viptv.app.state.updateState
import org.viptv.app.state.playEpisode
import org.viptv.app.state.playNextSource
import org.viptv.app.state.retryPlayerSources
import org.viptv.app.state.retrySource
import org.viptv.app.state.retryStandIn
import org.viptv.app.state.pickPlayerSource
import org.viptv.app.state.showNotice
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlayerOfflineActionTest {
    private val series = MediaIdentity("tt-series", "series", emptyList())
    private val show = Card(series, provider_id = "addon:7", title = "Show", badges = emptyList())
    private fun episode(number: Long) = Card(
        MediaIdentity("tt-series:1:$number", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, number)),
        provider_id = "addon:7", title = "Episode $number", badges = emptyList(), parent_identity = series)
    private val first = episode(1)
    private val second = episode(2)
    private val third = episode(3)
    private val rows = listOf(SourceCandidate("best", "addon:7", "Best", quality_height = 1080),
        SourceCandidate("other", "addon:7", "Other", quality_height = 720))

    private class Store : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class MemoryFiles : DownloadFiles {
        private val stored = mutableMapOf<String, ByteArray>()
        private var book: String? = null
        override fun size(name: String) = stored[name]?.size?.toLong() ?: 0L
        override fun open(name: String, append: Boolean) = object : DownloadSink {
            override fun write(bytes: ByteArray, count: Int) = Unit
            override fun close() = Unit
        }
        override fun write(name: String, bytes: ByteArray) { stored[name] = bytes }
        override fun read(name: String): ByteArray? = stored[name]
        override fun delete(name: String) { stored.remove(name) }
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private inner class Shell(downloaded: List<Card> = listOf(first), initialNetwork: DownloadNetwork = DownloadNetwork.None) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val network = MutableStateFlow(initialNetwork)
        private val files = MemoryFiles()
        private val client = HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) })
        val input = PlaybackInput("download:${first.identity.id}", "file:///memory/first", profileId = "p1", durationMillis = 1_800_000)
        val engine: DownloadEngine

        init {
            val records = downloaded.map { card ->
                DownloadRecord(id = downloadId("p1", card), profileId = "p1", card = card, seriesTitle = show.title,
                    state = DownloadState.Completed, bytesDone = 10, bytesTotal = 10, url = "https://cdn.test/1", addedAtMillis = FakeDownloads.NOW)
            }
            records.forEach { files.write(it.fileName, ByteArray(10)) }
            files.writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(records)))
            engine = DownloadEngine(files, client, network, scope, clock = { FakeDownloads.NOW }, retryDelays = listOf(10), saveDelayMillis = 10)
        }

        val controller = ApplicationController(scope, Store(), downloads = engine)

        init {
            controller.mutable.value = ApplicationState(
                screen = Screen.Player, selectedProfile = "p1", profiles = listOf(Profile("p1", "Me", null)),
                sourceTitle = first, nextEpisode = second, nextEpisodeStatus = ContinuationStatus.NEXT,
                detail = DetailSnapshot(show, episodes = listOf(first, second, third)),
                playback = input, playingSource = rows.first(), sources = rows,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")),
                bestMatch = BestMatchSession(ranked = rows, tried = listOf("best"), playingId = "best", expanded = true),
                offline = true, offlineCause = OfflineCause.NoNetwork)
        }

        override fun close() {
            controller.job?.cancel()
            scope.cancel()
            client.close()
        }
    }

    private fun assertAnsweredInThePlayer(name: String, shell: Shell, press: () -> Unit) {
        val before = shell.controller.state.value
        press()
        val after = shell.controller.state.value
        assertEquals(OFFLINE_ACTION_REASON, after.playerNotice?.text, "$name shows the player notice")
        assertNull(after.notice, "$name sets no app notice for after the player")
        assertSame(before.playback, after.playback, "$name leaves the current playback untouched")
        assertEquals(Screen.Player, after.screen, "$name stays in the player")
        assertEquals(before.sourceTitle, after.sourceTitle, "$name keeps the same episode")
        assertNull(after.pendingAction, "$name leaves no pending action")
    }

    @Test fun thePressedNextEpisodeOfflineAnswersInThePlayerAndLeavesNothingForLater() {
        Shell().use { shell ->
            assertAnsweredInThePlayer("Next episode", shell) { shell.controller.playEpisode(second) }
            shell.controller.closePlayer()
            val left = shell.controller.state.value
            assertNull(left.playerNotice, "the player notice leaves with the player")
            assertNull(left.notice, "nothing left the player for a toast")
        }
    }

    @Test fun everyPlayerPressThatNeedsTheServerAnswersInThePlayerOffline() {
        val entries: List<Pair<String, Shell.() -> Unit>> = listOf(
            "Next, episode list, media session and picture in picture" to { controller.playEpisode(second) },
            "previous episode" to { controller.playEpisode(third) },
            "next source" to { controller.playNextSource() },
            "retry the failed source" to { controller.retrySource(rows.first()) },
            "source picker row" to { controller.updateState { it.copy(playerSources = true) }; controller.pickPlayerSource(rows.last()) },
            "source picker retry" to { controller.updateState { it.copy(playerSources = true) }; controller.retryPlayerSources() },
            "source picker open" to { controller.chooseAnotherSource() },
            "stand-in try again" to { controller.refusedStandIn = RefusedStandIn(input, SourceChoice.None); controller.retryStandIn() },
        )
        for ((name, press) in entries) Shell().use { shell -> assertAnsweredInThePlayer(name, shell) { shell.press() } }
    }

    @Test fun theNextEpisodeThatIsDownloadedStillPlaysOffline() = runBlocking<Unit> {
        Shell(downloaded = listOf(first, second)).use { shell ->
            shell.controller.playEpisode(second)
            awaitState(what = "the downloaded next episode plays") {
                val state = shell.controller.state.value
                state.sourceTitle?.identity == second.identity && state.playback != null && state.playback !== shell.input
            }
            val after = shell.controller.state.value
            assertNull(after.playerNotice)
            assertNull(after.notice)
            assertEquals(second, after.sourceTitle)
            val playing = assertNotNull(after.playback)
            assertTrue(playing.uri.startsWith("file://"), "the next episode plays its local copy: ${playing.uri}")
        }
    }

    @Test fun aLayoutWithoutDownloadsAnswersOfflinePressesToo() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = ApplicationController(scope, Store(), downloads = null)
        try {
            val input = PlaybackInput("stream", "https://media.example/first.mp4", profileId = "p1")
            controller.mutable.value = ApplicationState(
                screen = Screen.Player, selectedProfile = "p1", profiles = listOf(Profile("p1", "Me", null)),
                sourceTitle = first, nextEpisode = second, nextEpisodeStatus = ContinuationStatus.NEXT,
                detail = DetailSnapshot(show, episodes = listOf(first, second)),
                playback = input, playingSource = rows.first(), sources = rows,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
            controller.backendOutcome(false)
            assertNotNull(controller.state.value.backendUnreachableSince)
            controller.playEpisode(second)
            val after = controller.state.value
            assertEquals(OFFLINE_ACTION_REASON, after.playerNotice?.text)
            assertNull(after.notice)
            assertSame(input, after.playback)
            assertEquals(first, after.sourceTitle)
            controller.closePlayer()
            assertNull(controller.state.value.playerNotice)
            assertNull(controller.state.value.notice)
        } finally {
            controller.job?.cancel()
            scope.cancel()
        }
    }

    @Test fun aNoticeSetInThePlayerNeverBecomesAToastAfterLeaving() {
        Shell().use { shell ->
            shell.controller.showNotice("Anything")
            assertEquals("Anything", shell.controller.state.value.playerNotice?.text)
            assertNull(shell.controller.state.value.notice)
            shell.controller.closePlayer()
            assertNull(shell.controller.state.value.playerNotice)
            assertNull(shell.controller.state.value.notice)
        }
    }

    @Test fun nextEpisodePlayableReadsTheServerAndTheDownloadTogether() {
        Shell().use { shell ->
            assertFalse(shell.controller.nextEpisodePlayable(second), "offline without a download the next episode cannot play")
            assertTrue(shell.controller.nextEpisodePlayable(first), "a downloaded episode plays offline")
            shell.controller.backendOutcome(true)
            shell.controller.mutable.value = shell.controller.state.value.copy(
                offline = false, backendUnreachableSince = null)
            shell.network.value = DownloadNetwork.Unmetered
            assertTrue(shell.controller.nextEpisodePlayable(second), "online the next episode plays")
        }
    }
}
