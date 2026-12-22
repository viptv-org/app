package org.viptv.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.guardrails.RealPlayerTest
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.mediaProgress
import org.viptv.app.player.mpv.MpvSession
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.*

@RealPlayerTest
class StandInRealPlayerTest {
    private val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
    private fun episode(number: Long, minutes: Long?) = show.copy(
        identity = MediaIdentity("show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = show.identity, title = "Episode $number", metadata = minutes?.let { CardMetadata(runtime_minutes = it) })
    private fun source(id: String) = SourceCandidate(id, "addon:$id", "Source $id", delivery = "direct")
    private data class Saved(val positionMillis: Long, val durationMillis: Long?)

    private class MediaServer(private val seconds: Map<String, Int>) : AutoCloseable {
        private val workers = Executors.newCachedThreadPool { Thread(it, "stand-in-media").apply { isDaemon = true } }
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = workers
            createContext("/") { exchange -> exchange.use { runCatching { serve(it) } } }
            start()
        }
        fun url(id: String) = "http://127.0.0.1:${server.address.port}/$id.wav"

        private fun serve(exchange: HttpExchange) {
            val length = seconds[exchange.requestURI.path.removePrefix("/").removeSuffix(".wav")] ?: return exchange.sendResponseHeaders(404, -1)
            val file = silence(length)
            val from = exchange.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            exchange.responseHeaders.add("Content-Type", "audio/wav")
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Content-Range", "bytes $from-${file.size - 1}/${file.size}")
            exchange.sendResponseHeaders(206, (file.size - from).toLong())
            exchange.responseBody.write(file, from, file.size - from)
        }

        private fun silence(length: Int): ByteArray {
            val samples = length * SAMPLES_PER_SECOND
            val file = ByteArray(44 + samples) { 0x80.toByte() }
            ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".encodeToByteArray()).putInt(36 + samples).put("WAVEfmt ".encodeToByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(SAMPLES_PER_SECOND).putInt(SAMPLES_PER_SECOND).putShort(1).putShort(8)
                .put("data".encodeToByteArray()).putInt(samples)
            return file
        }

        override fun close() { server.stop(0); workers.shutdownNow() }

        private companion object { const val SAMPLES_PER_SECOND = 8_000 }
    }

    private class Viewer(val controller: ApplicationController, val saved: RecordedList<Saved>, val opened: RecordedList<String>) {
        val state get() = controller.state.value

        suspend fun watch(what: String, until: () -> Boolean) {
            val input = assertNotNull(state.playback)
            val session = MpvSession(input)
            try {
                session.property("ao", "null")
                session.property("video", "no")
                session.rendererReady.complete(Unit)
                session.open(input)
                session.property("pause", "no")
                awaitState(what = what) {
                    val now = session.state.value
                    controller.observePlaybackFor(input, input.mediaProgress(now.positionMs, now.durationMs))
                    controller.observePlaybackFor(input, PlayerFact.Status(now.status))
                    until()
                }
            } finally {
                session.closeAfterRenderer()
                withTimeout(WAIT_TIMEOUT) { session.closed.await() }
            }
        }
    }

    private fun viewing(resumeAt: Long, title: Card, sources: Map<String, Int>, check: suspend Viewer.() -> Unit) = runBlocking {
        MediaServer(sources).use { media ->
            val fixture = LocalSetupFixture()
            val saved = RecordedList<Saved>()
            val opened = RecordedList<String>()
            val rows = sources.keys.map(::source)
            val device = object : LocalConnection by fixture.local {
                override suspend fun openSource(id: String): PlaybackInput {
                    opened += id
                    return PlaybackInput(id, media.url(id), positionMillis = saved.lastOrNull()?.positionMillis ?: resumeAt, profileId = "default")
                }
                override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) {
                    saved += Saved(positionMillis, durationMillis)
                }
            }
            val scope = CoroutineScope(SupervisorJob() + coroutineContext[ContinuationInterceptor]!!)
            val controller = ApplicationController(scope, fixture.store, bestMatchNoticeMillis = 20)
            controller.local = device
            controller.sourceMemory = SourceMemoryBook()
            controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "default", localMode = true, sourceTitle = title,
                sources = rows, detail = DetailSnapshot(show, episodes = (1L..12L).map { if (it == title.identity.episode?.episode) title else episode(it, 24) }),
                preferences = PreferencesSnapshot())
            try {
                Viewer(controller, saved, opened).check()
            } finally {
                fixture.close(controller)
                scope.cancel()
            }
        }
    }

    private suspend fun Viewer.start(automatic: Boolean) {
        val rows = state.sources
        if (automatic) controller.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), rows.first()) else controller.playSource(rows.first())
        awaitState(what = "the first source to open") { state.playback != null }
    }

    private suspend fun Viewer.playsOn(source: String, from: Long) {
        awaitState(what = "$source to open") { state.playback?.id == source }
        watch("$source to play past $from ms") { (controller.lastProgress?.positionMillis ?: 0) > from && state.playbackFailure == null }
        assertEquals(1_440_000L, controller.lastProgress?.durationMillis)
        assertTrue(controller.lastProgress!!.positionMillis in from..from + 60_000, "${controller.lastProgress}")
        controller.saveLeavingProgress()?.join()
        assertEquals(1, saved.size, "only the real episode is saved: ${saved.snapshot()}")
        assertTrue(saved.single().positionMillis >= from)
        assertFalse(state.playbackEnded)
    }

    private val clipThenEpisode = linkedMapOf("clip" to 30, "episode" to 24 * 60)

    @Test fun anAutomaticStartLeavesTheClipAndPlaysTheEpisodeFromWhereThePersonWas() {
        for (resumeAt in listOf(467_000L, 0L)) viewing(resumeAt, episode(11, 24), clipThenEpisode) {
            start(automatic = true)
            watch("the clip to be refused at $resumeAt") { state.playbackFailure == PlaybackFailure.NotReady }
            assertEquals(emptyList(), saved.snapshot())
            playsOn("episode", resumeAt)
            assertEquals(listOf("clip", "episode"), opened.snapshot())
        }
    }

    @Test fun aPickedClipIsRefusedAndAnotherSourceContinuesFromTheSamePosition() = viewing(467_000, episode(11, 24), clipThenEpisode) {
        start(automatic = false)
        watch("the clip to be refused") { state.playbackFailure == PlaybackFailure.NotReady }
        assertNull(state.fallbackNotice)
        assertEquals(emptyList(), saved.snapshot())
        controller.chooseAnotherSource()
        controller.pickPlayerSource(state.sources.last())
        playsOn("episode", 467_000)
    }

    @Test fun aRealThreeMinuteEpisodePlaysToItsEndAndCounts() {
        for (minutes in listOf(3L, null)) viewing(178_000, episode(5, minutes), linkedMapOf("short" to 180)) {
            start(automatic = true)
            watch("the three-minute episode to finish") { state.playbackEnded }
            controller.progressJob?.join()
            assertNull(state.playbackFailure)
            assertEquals(listOf(Saved(180_000, 180_000)), saved.snapshot(), "listed as $minutes minutes")
        }
    }
}
