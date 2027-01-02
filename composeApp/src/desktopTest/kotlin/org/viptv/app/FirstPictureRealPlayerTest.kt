package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.guardrails.RealPlayerTest
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.*
import org.viptv.app.player.mpv.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@OptIn(ExperimentalComposeUiApi::class)
@RealPlayerTest
@TestTimeout(120)
class FirstPictureRealPlayerTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Host(private val film: PictureFilm, private val silentFrom: Int? = null) : AutoCloseable {
        private val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        private val sockets = ConcurrentHashMap.newKeySet<Socket>()
        private val goesOn = CountDownLatch(1)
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
            val from = Regex("[Rr]ange: bytes=(\\d+)-").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            val size = film.bytes.size
            val out = socket.getOutputStream()
            out.write(("HTTP/1.1 206 Partial Content\r\nAccept-Ranges: bytes\r\nContent-Range: bytes $from-${size - 1}/$size\r\n" +
                "Content-Length: ${size - from}\r\nConnection: close\r\n\r\n").encodeToByteArray())
            val silent = maxOf(from, silentFrom ?: size)
            out.write(film.bytes, from, silent - from)
            if (silent < size) { goesOn.await(); out.write(film.bytes, silent, size - silent) }
        }

        fun goOn() = goesOn.countDown()
        override fun close() { goOn(); server.close(); sockets.forEach { it.close() } }
    }

    private class Window(private val options: Map<String, String>) : MpvRenderHost {
        private val renderers = RecordedList<MpvRenderer>()
        private val leaving = RecordedList<MpvRenderer>()
        val sessions = RecordedList<MpvSession>()
        override val window = null
        override fun session(input: PlaybackInput) = MpvSession(input).also {
            sessions += it
            (mapOf("ao" to "null") + options).forEach { (name, value) -> mpvCheck(it.api.mpv_set_property_string(it.handle, name, value)) }
        }
        override fun add(renderer: MpvRenderer) { renderers += renderer }
        override fun leave(renderer: MpvRenderer) { renderers.removeAll(listOf(renderer)) }
        override fun remove(renderer: MpvRenderer) { renderers.removeAll(listOf(renderer)); leaving += renderer }
        override fun skikoGl() = MpvGlAvailability.Unavailable
        override fun redraw() = Unit
        fun frame() {
            leaving.forEach { it.destroy() }
            leaving.clear()
            renderers.forEach { it.prepare() }
        }
    }

    private val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
    private val episode = show.copy(identity = MediaIdentity("show:1:4", "series", emptyList(), EpisodeCoordinates("aired", 1, 4)),
        parent_identity = show.identity, title = "Episode 4")
    private fun source(id: String) = SourceCandidate(id, "addon:$id", "Source $id", delivery = "direct", binge_group = id)

    private inner class Viewer(private val hosts: List<Host>, from: Int, private val deadlineMillis: Long, options: Map<String, String>) : AutoCloseable {
        private val fixture = LocalSetupFixture()
        private val scope = CoroutineScope(SupervisorJob() + UiSceneDispatcher)
        private val window = Window(options)
        val facts = RecordedList<Pair<String, PlayerFact>>()
        val commands = MutableSharedFlow<PlayerCommand>(extraBufferCapacity = 8)
        val controller = ApplicationController(scope, fixture.store, bestMatchNoticeMillis = 20, startDeadlineMillis = deadlineMillis).also { controller ->
            controller.local = object : LocalConnection by fixture.local {
                override suspend fun openSource(id: String) = PlaybackInput(id, hosts[id.toInt()].uri, positionMillis = from * 1_000L, profileId = "default")
                override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
            }
            controller.sourceMemory = SourceMemoryBook()
            controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "default", localMode = true, sourceTitle = episode,
                sources = hosts.indices.map { source("$it") }, detail = DetailSnapshot(show, episodes = listOf(episode)), preferences = PreferencesSnapshot())
        }
        val state get() = controller.state.value
        private val scene = uiScene(320, 180) {
            val shown by controller.state.collectAsState()
            CompositionLocalProvider(LocalMpvHost provides window) {
                shown.playback?.let { input ->
                    MpvPlayerSurface(input, shown.paused, false, Modifier.fillMaxSize(), { fact ->
                        facts += input.id to fact
                        controller.observePlaybackFor(input, fact)
                    }, commands)
                }
            }
        }
        private var frame = 0L

        fun until(what: String, condition: () -> Boolean) {
            frame = try { scene.renderUntil(from = frame, what = what) { window.frame(); condition() } }
            catch (error: AssertionError) {
                val told = facts.filter { (_, fact) -> fact is PlayerFact.Status || fact is PlayerFact.Presentation || fact is PlayerFact.Failed }
                throw AssertionError("${error.message}; source ${state.playback?.id}, failure ${state.playbackFailure}, facts ${told.takeLast(12)}", error)
            }
        }

        fun hold(what: String, condition: () -> Boolean) {
            val end = TimeSource.Monotonic.markNow() + 1.seconds
            until("a second of $what") { assertTrue(condition(), what); end.hasPassedNow() }
        }

        fun automatic() = state.sources.let { rows -> controller.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), rows.first()) }
        fun status(id: String) = facts.lastOrNull { it.first == id && it.second is PlayerFact.Status }?.second?.let { (it as PlayerFact.Status).name }
        fun started(id: String) = facts.any { it.first == id && it.second is PlayerFact.Presentation }
        fun place() = facts.map { it.second }.filterIsInstance<PlayerFact.Progress>().last().positionMillis
        fun toneMapped() = window.sessions.last().toneMapped

        fun picture(): String {
            val bitmap = Bitmap()
            scene.render(frame++ * FRAME_NANOS).use { image -> bitmap.allocN32Pixels(image.width, image.height); image.readPixels(bitmap) }
            val color = bitmap.getColor(160, 90)
            val red = color shr 16 and 0xFF; val green = color shr 8 and 0xFF
            return when { green > 80 && green > red * 2 -> "at the place"; red > 80 && red > green * 2 -> "before the place"; red + green < 40 -> "black"; else -> "%06x".format(color) }
        }

        override fun close() {
            fixture.close(controller)
            scope.cancel()
            scene.close()
            window.frame()
            runBlocking { withTimeout(WAIT_TIMEOUT) { window.sessions.forEach { it.closed.await() } } }
        }
    }

    private fun viewing(vararg hosts: Host, from: Int = 0, deadlineMillis: Long = 60_000, options: Map<String, String> = emptyMap(), check: Viewer.() -> Unit) = try {
        Viewer(hosts.toList(), from, deadlineMillis, options).use(check)
    } finally { hosts.forEach { it.close() } }

    private fun Viewer.waitsForItsPicture(id: String) {
        assertFalse(started(id), "source $id counts as started")
        assertFalse(controller.firstFrameSeen)
        assertNotNull(state.startup, "the loading picture")
    }

    @Test fun aSourceThatGoesSilentBeforeItsPictureNeverStartsAndTheNextOneIsTried() {
        for (from in listOf(0, 65)) {
            val film = PictureFilm(placeSeconds = from)
            for ((what, silentFrom) in listOf("before the header" to 40, "after the header" to film.headerBytes, "on the way to the place" to film.byteAt(64).takeIf { from > 0 }))
                viewing(Host(film, silentFrom = silentFrom ?: continue), Host(film), from = from, deadlineMillis = 2_500) {
                    automatic()
                    until("the first source to open") { state.playback?.id == "0" }
                    until("the next source, silent $what from $from s") { if (state.playback?.id == "0") waitsForItsPicture("0"); state.playback?.id == "1" }
                    until("the picture of the next source") { controller.firstFrameSeen }
                    assertFalse(started("0"), "silent $what from $from s")
                    assertEquals("at the place", picture(), "silent $what from $from s")
                    assertEquals(listOf("0"), state.failedOpens)
                    assertTrue(place() in from * 1_000L..from * 1_000L + 2_000, "${place()}")
                    assertEquals("addon:1", controller.seriesMemoryOf("default", episode)?.providerId)
                }
        }
    }

    @Test fun aSlowStartKeepsTheLoadingPictureUntilThePlaceIsShown() {
        for (paused in listOf(false, true)) {
            val film = PictureFilm(placeSeconds = 65)
            val host = Host(film, silentFrom = film.byteAt(64))
            viewing(host, from = 65) {
                controller.playSource(state.sources.single())
                until("the wait") { status("0") == "Buffering" }
                if (paused) controller.setPlaybackPaused(true)
                hold("the loading picture") { waitsForItsPicture("0"); status("0") == "Buffering" && controller.playbackStall?.isActive == true }
                host.goOn()
                until("the picture") { controller.firstFrameSeen }
                assertEquals("at the place", picture())
                assertNull(state.startup)
                until("the player to be ${if (paused) "paused" else "playing"}") { status("0") == if (paused) "Paused" else "Playing" }
                assertNull(controller.playbackStall)
            }
        }
    }

    @Test fun aSlowHdrStartIsStillToneMapped() {
        val film = PictureFilm(placeSeconds = 65, hdr = true)
        val host = Host(film, silentFrom = film.byteAt(KEYFRAME_SECONDS * 6))
        viewing(host, from = 65) {
            controller.playSource(state.sources.single())
            until("the wait") { status("0") == "Buffering" }
            repeat(4) { hold("the loading picture") { waitsForItsPicture("0"); true } }
            host.goOn()
            until("the picture") { controller.firstFrameSeen }
            assertTrue(toneMapped())
        }
    }

    private fun startsWithItsSound(film: PictureFilm, from: Int, options: Map<String, String> = emptyMap()) = viewing(Host(film), from = from, options = options) {
        controller.playSource(state.sources.single())
        until("the sound from $from s") { controller.firstFrameSeen }
        until("the sound to play on") { status("0") == "Playing" && place() > from * 1_000L + 300 }
        assertNull(state.startup)
        assertNull(state.playbackFailure)
    }

    @Test fun aFileWithoutAPictureStartsWithItsSound() {
        for (from in listOf(0, 65)) for (cover in listOf(false, true)) startsWithItsSound(PictureFilm(placeSeconds = from, picture = false, cover = cover), from)
    }

    @Test fun videoTurnedOffOnPurposeStartsWithItsSound() = startsWithItsSound(PictureFilm(placeSeconds = 65), 65, mapOf("vid" to "no"))

    @Test fun aPictureThatCannotBeDecodedIsSaidAtOnceAndNeverHeardOnly() {
        for (from in listOf(0, 65)) viewing(Host(PictureFilm(placeSeconds = from, codec = "V_UNKNOWN")), from = from) {
            controller.playSource(state.sources.single())
            until("the failure page from $from s") { state.playbackFailure != null }
            assertEquals(PlaybackFailure.Undecodable, state.playbackFailure)
            assertFalse(started("0"))
            assertTrue(facts.none { it.second == PlayerFact.Status("Playing") })
        }
    }

    @Test fun aBestMatchWhosePictureCannotBeDecodedGivesWayToTheNextSource() =
        viewing(Host(PictureFilm(placeSeconds = 65, codec = "V_UNKNOWN")), Host(PictureFilm(placeSeconds = 65)), from = 65) {
            automatic()
            until("the picture of the next source") { controller.firstFrameSeen }
            assertEquals("1", state.playback?.id)
            assertEquals(listOf("0"), state.failedOpens)
            assertFalse(started("0"))
            assertEquals("at the place", picture())
        }

    @Test fun aSkipIntoSilenceWaitsUntilItsPictureArrives() {
        val film = PictureFilm(placeSeconds = 65, sound = false)
        val host = Host(film, silentFrom = film.byteAt(64))
        viewing(host) {
            controller.playSource(state.sources.single())
            until("the start") { controller.firstFrameSeen && status("0") == "Playing" }
            assertEquals("before the place", picture())
            commands.tryEmit(PlayerCommand.Seek(65_000))
            until("the wait") { status("0") == "Buffering" }
            hold("the wait") { status("0") == "Buffering" && controller.playbackStall?.isActive == true }
            host.goOn()
            until("the picture at the new place") { status("0") == "Playing" && picture() == "at the place" }
            assertNull(controller.playbackStall)
        }
    }
}
