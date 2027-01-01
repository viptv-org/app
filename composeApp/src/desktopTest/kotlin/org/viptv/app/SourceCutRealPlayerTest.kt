package org.viptv.app

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.guardrails.RealPlayerTest
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.player.mediaProgress
import org.viptv.app.player.mpv.MpvSession
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@RealPlayerTest
@TestTimeout(120)
class SourceCutRealPlayerTest {
    private class Film(headerSeconds: Int?, seconds: Int = 720) {
        private val parts = soundFilm(headerSeconds, seconds)
        val bytes = ByteArray(parts.sumOf { it.size }).also { all -> parts.fold(0) { at, part -> part.copyInto(all, at); at + part.size } }
        fun byteAt(second: Int) = parts.take(second + 1).sumOf { it.size }
    }

    private class Host(private val film: Film, cutAt: Int? = null, private val refusal: Int? = 403, private val awayFor: Duration = Duration.INFINITE,
        private val sized: Boolean = true) : AutoCloseable {
        private val end = cutAt?.let(film::byteAt) ?: film.bytes.size
        private val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        private val sockets = ConcurrentHashMap.newKeySet<Socket>()
        @Volatile private var fell: TimeSource.Monotonic.ValueTimeMark? = null
        val requests = RecordedList<Boolean>()
        val uri = "http://127.0.0.1:${server.localPort}/film.mkv"

        init {
            thread(isDaemon = true) { while (true) {
                val socket = try { server.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { runCatching { answer(socket) } }
            } }
        }

        private fun answer(socket: Socket) = socket.use {
            sockets += socket
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val next = socket.getInputStream().read(); if (next < 0) return@use; head.append(next.toChar()) }
            if (!head.startsWith("GET /film.mkv")) return@use
            val back = (fell?.elapsedNow() ?: Duration.ZERO) > awayFor
            val refused = fell != null && !back
            requests += refused
            val out = socket.getOutputStream()
            if (refused) {
                refusal?.let { out.write("HTTP/1.1 $it Refused\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".encodeToByteArray()) }
                return@use
            }
            val from = Regex("[Rr]ange: bytes=(\\d+)-").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            val size = film.bytes.size
            if (!sized) {
                out.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".encodeToByteArray() + film.bytes)
                return@use
            }
            out.write(("HTTP/1.1 206 Partial Content\r\nAccept-Ranges: bytes\r\nContent-Range: bytes $from-${size - 1}/$size\r\n" +
                "Content-Length: ${size - from}\r\nConnection: close\r\n\r\n").encodeToByteArray())
            val until = if (back) size else end
            if (from < until) out.write(film.bytes, from, until - from)
            if (until < size) fell = fell ?: TimeSource.Monotonic.markNow()
        }

        override fun close() { server.close(); sockets.forEach { it.close() } }
    }

    private suspend fun MpvSession.start(input: PlaybackInput) {
        property("ao", "null"); property("video", "no")
        rendererReady.complete(Unit)
        open(input)
        property("pause", "no")
    }

    private suspend fun MpvSession.finish() { closeAfterRenderer(); withTimeout(WAIT_TIMEOUT) { closed.await() } }

    private class Seen(val status: String, val placeMillis: Long, val lengths: Set<Long?>)

    private fun play(host: Host, from: Int, torrent: Boolean = false, within: Duration = 30.seconds, live: Boolean = false,
        during: suspend (MpvSession) -> Unit = {}, until: (MpvSession) -> Boolean = { it.state.value.status in setOf("Ended", "Failed") }) = runBlocking {
        host.use {
            val input = PlaybackInput("film", host.uri, positionMillis = from * 1_000L, localTorrent = torrent, live = live)
            val session = MpvSession(input)
            val lengths = RecordedList<Long?>()
            val watcher = CoroutineScope(Dispatchers.Unconfined)
            try {
                watcher.launch { session.state.collect { if (it.loaded) lengths += it.durationMs } }
                session.start(input)
                during(session)
                awaitState(within, "the end of the reading at $from s") { until(session) }
                session.state.value.let { Seen(it.status, it.positionMs, lengths.toSet()) }
            } finally { watcher.cancel(); session.finish() }
        }
    }

    @Test fun aFileReadToItsEndEndsNormallyWhateverItsHeaderSays() {
        for (header in listOf(720, 2_400, null)) {
            val seen = play(Host(Film(header)), from = 716)
            assertEquals("Ended", seen.status, "header $header")
            assertTrue(seen.placeMillis >= 718_000, "header $header: ${seen.placeMillis}")
        }
    }

    @Test fun aSourceThatIsCutFailsWhereItStoppedAndLeavesTheLengthAlone() {
        for (header in listOf(720, 2_400, null)) for (torrent in listOf(false, true)) {
            val seen = play(Host(Film(header), cutAt = 304), from = 300, torrent = torrent)
            assertEquals("Failed", seen.status, "header $header")
            assertTrue(seen.placeMillis in 300_000..305_000, "header $header: ${seen.placeMillis}")
            assertEquals(setOf(header?.times(1_000L)), seen.lengths, "header $header")
        }
    }

    @Test fun skippingWhileTheSourceIsGoneStaysAtThePlaceSkippedTo() {
        for ((target, places) in listOf(600 to 300_000L..601_000L, 100 to 99_000L..305_000L)) {
            val seen = play(Host(Film(720), cutAt = 340), from = 300, during = { it.command("seek", "$target", "absolute+exact") })
            assertEquals("Failed", seen.status, "to $target s")
            assertTrue(seen.placeMillis in places, "to $target s: ${seen.placeMillis}")
        }
    }

    @Test fun aSourceThatComesBackPlaysOn() {
        for (refusal in listOf(502, null)) {
            val host = Host(Film(720), cutAt = 304, refusal = refusal, awayFor = 6.seconds)
            val seen = play(host, from = 300, until = { it.state.value.status == "Failed" || it.state.value.status == "Ended" || it.state.value.positionMs > 307_000 })
            assertEquals("Playing", seen.status, "refused with $refusal")
            assertTrue(true in host.requests.snapshot(), "the source was away")
        }
    }

    @Test fun aSourceThatStaysAwayFailsInReasonableTime() {
        val seen = play(Host(Film(720), cutAt = 304, refusal = 502), from = 300, within = 40.seconds)
        assertEquals("Failed", seen.status)
        assertTrue(seen.placeMillis in 300_000..305_000, "${seen.placeMillis}")
    }

    @Test fun aSourceThatRefusesTheFirstRequestFailsAtOnce() = runBlocking<Unit> {
        Host(Film(720), cutAt = 0, refusal = 502).use { host ->
            java.net.URI(host.uri).toURL().openStream().use { it.readBytes() }
            val input = PlaybackInput("film", host.uri)
            val session = MpvSession(input)
            try { assertFailsWith<IllegalStateException> { withTimeout(WAIT_TIMEOUT) { session.start(input) } } } finally { session.finish() }
        }
    }

    private val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
    private fun episode(number: Long) = show.copy(identity = MediaIdentity("show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = show.identity, title = "Episode $number", metadata = CardMetadata(runtime_minutes = 12))
    private val film = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "addon:1", title = "Film", badges = emptyList(),
        metadata = CardMetadata(runtime_minutes = 12))
    private val channel = Card(MediaIdentity("channel", "tv", emptyList()), provider_id = "live", title = "Channel", badges = emptyList())
    private val source = SourceCandidate("one", "addon:one", "Source one", delivery = "direct")

    private class Viewer(val controller: ApplicationController, val saved: RecordedList<Pair<Long, Long?>>, val statuses: RecordedList<String>) {
        val state get() = controller.state.value
        var played: PlaybackInput? = null
    }

    private fun watching(title: Card, host: Host, from: Int, live: Boolean = false, check: suspend Viewer.() -> Unit) = runBlocking {
        host.use {
            val fixture = LocalSetupFixture()
            val saved = RecordedList<Pair<Long, Long?>>()
            val device = object : LocalConnection by fixture.local {
                override suspend fun openSource(id: String) =
                    PlaybackInput(id, host.uri, positionMillis = saved.lastOrNull()?.first ?: (from * 1_000L), profileId = "default", live = live)
                override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) { saved += positionMillis to durationMillis }
            }
            val scope = CoroutineScope(SupervisorJob() + coroutineContext[ContinuationInterceptor]!!)
            val controller = ApplicationController(scope, fixture.store)
            controller.local = device
            controller.sourceMemory = SourceMemoryBook()
            controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "default", localMode = true, sourceTitle = title,
                sources = listOf(source), detail = DetailSnapshot(if (title === film) film else show, episodes = (1L..12L).map(::episode)), preferences = PreferencesSnapshot())
            try { Viewer(controller, saved, RecordedList()).check() }
            finally { fixture.close(controller); scope.cancel() }
        }
    }

    private suspend fun Viewer.watch(what: String, until: () -> Boolean) {
        awaitState(what = "the source to open") { state.playback != null && state.playback !== played }
        val input = state.playback!!.also { played = it }
        val session = MpvSession(input)
        try {
            if (input.live) session.property("speed", "5")
            session.start(input)
            awaitState(1.minutes, what) {
                val now = session.state.value
                controller.observePlaybackFor(input, input.mediaProgress(now.positionMs, now.durationMs))
                if (input.live && now.atPlace && state.presentation == null)
                    controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted, statesEnd = now.statesEnd))
                if (now.error != null) controller.observePlaybackFor(input, PlayerFact.Failed)
                else controller.observePlaybackFor(input, PlayerFact.Status(now.status))
                if (statuses.lastOrNull() != now.status) statuses += now.status
                until()
            }
            controller.progressJob?.join()
        } finally { session.finish() }
    }

    @Test fun aCutFilmOrEpisodeKeepsItsPlaceShowsTheFailureAndOpensThereAgain() {
        for (title in listOf(film, episode(4))) watching(title, Host(Film(720), cutAt = 304, awayFor = 6.seconds), from = 300) {
            controller.playSource(source)
            watch("the failure of ${title.title}") { state.playbackFailure != null || state.playbackEnded }
            assertEquals(PlaybackFailure.Failed, state.playbackFailure)
            assertFalse(state.playbackEnded)
            assertFalse("Ended" in statuses.snapshot(), "nothing may offer the next episode: ${statuses.snapshot()}")
            assertTrue(sameTitle(title, state.sourceTitle), "${state.sourceTitle?.title}")
            controller.saveLeavingProgress()?.join()
            assertTrue(saved.isNotEmpty() && saved.snapshot().all { (place, length) -> place in 300_000..305_000 && length == 720_000L }, "${saved.snapshot()}")
            delay(6.seconds)
            controller.retrySource(source)
            watch("${title.title} to go on") { (controller.lastProgress?.positionMillis ?: 0) > 306_000 }
            assertNull(state.playbackFailure)
        }
    }

    @Test fun aChannelThatStopsReconnectsInsteadOfEnding() {
        for (host in listOf(Host(Film(null, seconds = 8), cutAt = 4), Host(Film(null, seconds = 8), sized = false))) watching(channel, host, from = 0, live = true) {
            controller.playSource(source)
            watch("the channel to reconnect") { state.liveReconnecting || state.playbackEnded || state.playbackFailure != null }
            assertTrue(state.liveReconnecting, "${statuses.snapshot()}")
            assertFalse(state.playbackEnded)
        }
    }

    @Test fun aRecordingListedAsAChannelEndsForGood() {
        for (header in listOf(70, null)) watching(channel, Host(Film(header, seconds = 70)), from = 0, live = true) {
            controller.playSource(source)
            watch("the recording to end") { state.liveReconnecting || state.playbackEnded || state.playbackFailure != null }
            assertEquals(PlaybackFailure.RecordingEnded, state.playbackFailure, "header $header: ${statuses.snapshot()}")
            assertFalse(state.liveReconnecting)
        }
    }
}
