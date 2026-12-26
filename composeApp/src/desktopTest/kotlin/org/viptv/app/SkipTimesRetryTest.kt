package org.viptv.app

import io.ktor.client.engine.mock.*
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.features.player.TvSkipKind
import org.viptv.app.features.player.TvSkipRange
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.io.IOException
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SkipTimesRetryTest {
    private enum class Start { FirstOpen, SourceChange, PreparedNextEpisode, Download }

    private class Reply(val body: String = "{}", val status: HttpStatusCode = HttpStatusCode.OK, val after: Duration = Duration.ZERO, val unreachable: Boolean = false)

    private val intro = TvSkipRange(60_000, 150_000, TvSkipKind.Intro)
    private val times = """{"segments":[{"kind":"intro","start_ms":60000,"end_ms":150000}]}"""
    private val nothing = Reply("""{"segments":[]}""")
    private val failure = Reply(status = HttpStatusCode.InternalServerError)
    private val unreachable = Reply(unreachable = true)

    private val card = Card(MediaIdentity("made-up-show:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        provider_id = "addon:7", title = "Episode 1", badges = emptyList(), parent_identity = MediaIdentity("made-up-show", "series", emptyList()))

    @Test fun aSlowAnswerIsUsedAndHoldsNothingUp() = everyStart(Reply(times, after = 12.seconds)) {
        assertNotNull(controller.state.value.playback, "$start waits for the skip times")
        clock.pass(11.seconds)
        assertEquals(emptyList(), ranges(), "$start")
        clock.pass(2.seconds)
        assertEquals(listOf(intro), ranges(), "$start")
        assertEquals(1, asked.size, "$start")
        assertQuiet()
    }

    @Test fun aFailedRequestIsAskedAgainUntilItIsAnswered() = everyStart(failure, unreachable, Reply(times)) {
        clock.until("$start: the skip times", timeout = 1.minutes) { ranges() == listOf(intro) }
        clock.pass(3.minutes)
        assertEquals(3, asked.size, "$start")
        assertEquals(listOf(intro), ranges(), "$start")
        assertQuiet()
    }

    @Test fun aRequestThatTimesOutIsAskedAgain() = everyStart(Reply(times, after = 10.minutes), Reply(times)) {
        clock.until("$start: the skip times", timeout = 1.minutes) { ranges() == listOf(intro) }
        assertEquals(2, asked.size, "$start")
        assertEquals(0, answering, "$start keeps the first request open")
    }

    @Test fun anEmptyAnswerIsAnAnswer() = everyStart(nothing, Reply(times)) {
        clock.pass(3.minutes)
        assertEquals(1, asked.size, "$start")
        assertEquals(emptyList(), ranges(), "$start")
    }

    @Test fun aServerThatRefusesIsNotAskedAgain() = everyStart(Reply(status = HttpStatusCode.NotFound), Reply(times)) {
        clock.pass(3.minutes)
        assertEquals(1, asked.size, "$start")
        assertQuiet()
    }

    @Test fun aServerThatIsOnlyBusyIsAskedAgain() {
        for (busy in listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.RequestTimeout)) everyStart(Reply(status = busy), Reply(times)) {
            clock.until("$start: the skip times after ${busy.value}", timeout = 1.minutes) { ranges() == listOf(intro) }
            assertEquals(2, asked.size, "$start")
            assertQuiet()
        }
    }

    @Test fun aServerThatKeepsFailingIsLeftAloneAfterAFewTries()= everyStart(failure) {
        clock.pass(5.minutes)
        assertTrue(asked.size in 3..6, "$start asks ${asked.size} times")
        val pauses = asked.zipWithNext { first, second -> second - first }
        assertEquals(pauses.distinct().sorted(), pauses, "$start: the pauses grow")
        assertQuiet()
    }

    @Test fun closingThePlaybackStopsTheAsking() {
        everyStart(failure) {
            clock.pass(1.seconds)
            clock.act { controller.closePlayer() }
            clock.pass(3.minutes)
            assertEquals(1, asked.size, "$start")
        }
        everyStart(Reply(times, after = 12.seconds)) {
            clock.pass(1.seconds)
            assertEquals(1, answering, "$start")
            clock.act { controller.closePlayer() }
            assertEquals(0, answering, "$start keeps a request open")
        }
    }

    @Test fun changingThePlaybackStopsTheAskingBeforeTheNextOneIsOpen() {
        everyStart(failure) {
            openAnotherSource()
            clock.pass(3.minutes)
            assertEquals(1, asked.size, "$start")
        }
        everyStart(Reply(times, after = 12.seconds)) {
            assertEquals(1, answering, "$start")
            openAnotherSource()
            assertNull(controller.state.value.playback, "$start")
            assertEquals(0, answering, "$start keeps a request open")
        }
    }

    @Test fun aDownloadUsesItsStoredTimesUntilTheServerAnswers() {
        val stored = listOf(DownloadSegment("intro", 58_000, 148_000))
        Watching(Start.Download, listOf(Reply(times, after = 12.seconds)), stored).use {
            it.clock.pass(1.seconds)
            assertEquals(listOf(TvSkipRange(58_000, 148_000, TvSkipKind.Intro)), it.ranges())
            it.clock.pass(12.seconds)
            assertEquals(listOf(intro), it.ranges())
        }
        Watching(Start.Download, listOf(failure), stored).use {
            it.clock.pass(3.minutes)
            assertEquals(listOf(TvSkipRange(58_000, 148_000, TvSkipKind.Intro)), it.ranges())
        }
    }

    private fun everyStart(vararg replies: Reply, check: Watching.() -> Unit) =
        Start.entries.forEach { start -> Watching(start, replies.toList()).use(check) }

    private inner class Watching(val start: Start, private val replies: List<Reply>, stored: List<DownloadSegment> = emptyList()) : AutoCloseable {
        val clock = ControllerClock()
        val asked = RecordedList<Duration>()
        var answering = 0
            private set
        private val sources = listOf("earlier", "watched", "later").map { SourceCandidate(it, "addon:1", "Source $it", delivery = "direct") }
        private val client = clock.server { request ->
            when (request.url.encodedPath) {
                "/api/playback/watched/segments", "/api/segments" -> skipTimes()
                "/api/playback/earlier/segments" -> json(nothing.body)
                "/api/playback/later/segments" -> json(nothing.body)
                "/api/profiles/1/continue/next" -> json("""{"status":"CaughtUp"}""")
                "/api/resume" -> json("""{"position_seconds":0.0,"reason":"no_record"}""")
                else -> json("{}")
            }
        }
        private val engine = DownloadEngine(StoredFile(DownloadRecord(downloadId("1", card), "1", card, "Made-up show", DownloadState.Completed,
            bytesDone = 10, bytesTotal = 10, url = "https://media.example/1", addedAtMillis = 1, segments = stored, subtitlesFetched = true)),
            client, MutableStateFlow(DownloadNetwork.Unmetered), clock.scope)
        private val remote = RemoteConnection("https://watch.example", NoSession, client, browserMode = false)
        val controller = ApplicationController(clock.scope, NoSession, downloads = engine.takeIf { start == Start.Download })

        init {
            controller.connection = remote
            controller.capability = { DeviceCapability() }
            controller.leaseOpener = PlaybackLeaseOpener { _, source, _, _, _, _ ->
                if (source.id == "later") delay(1.minutes)
                lease(source.id)
            }
            controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "1", sourceTitle = card, sources = sources,
                preferences = PreferencesSnapshot(1, ProfilePreferences(source_selection = "ask")))
            when (start) {
                Start.FirstOpen -> play("watched")
                Start.SourceChange -> { play("earlier"); play("watched") }
                Start.PreparedNextEpisode -> clock.act { controller.adoptPromotedPlayback(lease("watched"), source("watched"), card, "1") }
                Start.Download -> clock.act { controller.playDownload(downloadId("1", card)) }
            }
            showFirstFrame()
        }

        fun ranges(): List<TvSkipRange> = controller.state.value.run { playbackSegments.of(playback) }

        fun openAnotherSource() = clock.act { controller.openSource(source("later"), forceGateway = false) }

        fun assertQuiet() = controller.state.value.run {
            assertNotNull(playback, "$start")
            assertEquals(listOf(null, null, null), listOf(error, playbackFailure, playerNotice), "$start")
        }

        private fun source(id: String) = sources.single { it.id == id }

        private fun lease(id: String) = RemotePlaybackLease(PlaybackInput(id, "https://media.example/$id.mp4", profileId = "1"), renewSeconds = 60, remote = remote, gateway = false)

        private fun play(id: String) {
            clock.act { controller.playSource(source(id)) }
            assertEquals(id, controller.state.value.playback?.id)
            showFirstFrame()
        }

        private fun showFirstFrame() = clock.act {
            controller.observePlaybackFor(controller.state.value.playback, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
        }

        private suspend fun MockRequestHandleScope.skipTimes(): HttpResponseData {
            val reply = replies.getOrElse(asked.size) { replies.last() }
            asked += clock.now
            answering++
            try {
                delay(reply.after)
                if (reply.unreachable) throw IOException("No route to the made-up server")
                return json(reply.body, reply.status)
            } finally { answering-- }
        }

        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

        override fun close() {
            controller.job?.cancel()
            clock.close()
            client.close()
        }
    }

    private class StoredFile(record: DownloadRecord) : DownloadFiles {
        private var book: String? = Json.encodeToString(DownloadBook.serializer(), DownloadBook(listOf(record)))
        override fun size(name: String) = 10L
        override fun open(name: String, append: Boolean): DownloadSink = error("Nothing is downloaded here")
        override fun write(name: String, bytes: ByteArray) = Unit
        override fun read(name: String): ByteArray? = null
        override fun delete(name: String) = Unit
        override fun path(name: String) = "/memory/$name"
        override fun freeBytes() = 100L * FakeDownloads.GIB
        override fun readBook() = book
        override fun writeBook(text: String) { book = text }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }
}
