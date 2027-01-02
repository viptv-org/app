package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.features.player.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.test.*

internal open class FakeMiniPlayer(onTop: Boolean? = true) : MiniPlayer {
    override var onTop by mutableStateOf(onTop)
    override var held by mutableStateOf(false)
    val calls = mutableListOf<String>()
    override fun toggleOnTop() { onTop = onTop?.not() }
    override fun openPlayer() { calls += "open" }
    override fun close() { calls += "close" }
    override fun backToShow() { calls += "show" }
    override fun ended() { calls += "ended" }
    @Composable override fun BoxScope.Grips() = Unit
}

@OptIn(ExperimentalComposeUiApi::class)
class MiniPlayerOverlayUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val captures = System.getenv("VIPTV_MINI_CAPTURE_DIR")?.let(::File)
    private val episode = Card(MediaIdentity("show", "series", emptyList(), EpisodeCoordinates("aired", 1, 3)), provider_id = "addon:7", title = "The Lighthouse", badges = emptyList())

    private inner class Window(width: Int, mini: FakeMiniPlayer = FakeMiniPlayer(), playback: MiniPlayback = film()) : AutoCloseable {
        val mini = mini
        val height = width * 9 / 16
        var playback by mutableStateOf(playback)
        val calls = mutableListOf<String>()
        val controls = MiniControls()
        private val width = width
        private var nanos = 0L
        val millis get() = nanos / 1_000_000
        private val actions = MiniActions(toggle = { calls += "toggle" }, seek = { calls += "seek $it" }, seekBy = { calls += "by $it" }, volume = { calls += "volume $it" },
            volumeBy = { calls += "volume by $it" }, mute = { calls += "mute" }, subtitles = { calls += "subtitles" },
            previousChannel = { calls += "previous" }, nextChannel = { calls += "next" }, skip = { calls += "skip" }, undo = { calls += "undo" },
            playNext = { calls += "play next" }, credits = { calls += "credits" })
        val scene = uiScene(width, height) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF6B7F8F), Color(0xFF2B3A33))))) {
                    MiniPlayerOverlay(mini, controls, this@Window.playback, actions)
                }
            }
        }

        fun frames(count: Int = 30) = repeat(count) { nanos += 16_000_000; scene.renderFrame(nanos) }
        fun until(what: String, condition: () -> Boolean) { nanos = scene.renderUntil(from = nanos / FRAME_NANOS + 1, what = what, condition = condition) * FRAME_NANOS }
        fun move(x: Int, y: Int) { scene.sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), y.toFloat()), type = PointerType.Mouse, timeMillis = nanos / 1_000_000); frames() }
        fun over() = move(width / 2, height / 2)
        fun leave() { scene.sendPointerEvent(PointerEventType.Exit, Offset(-1f, -1f), type = PointerType.Mouse, timeMillis = nanos / 1_000_000); frames() }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun texts() = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        fun named() = nodes().filter { it.boundsInRoot.width > 0 }.flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.distinct()
        fun tagged(tag: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        fun press(label: String) {
            val node = nodes().first { (it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true ||
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true) && it.config.contains(SemanticsActions.OnClick) }
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke()); frames(4)
        }
        fun capture(name: String) = captures?.let { it.mkdirs(); scene.render(nanos).use { image -> image.encodeToData()!!.use { data -> File(it, "$name.png").writeBytes(data.bytes) } } }
        override fun close() = scene.close()
    }

    private fun film(stage: MiniStage = MiniStage.Picture, subtitles: Boolean? = true, notice: String? = null, skip: SkipRun? = null) = MiniPlayback(
        title = "The Lighthouse", line = "2026 · 1h 04m left", live = false, paused = false, positionMillis = 2_400_000, durationMillis = 6_240_000,
        buffered = emptyList(), skips = emptyList(), volume = .7f, subtitles = subtitles, favourite = null, stage = stage, skip = skip, skipped = null, notice = notice)

    private fun live(favourite: Boolean = true) = MiniPlayback(
        title = "7 · Harbour News", line = "Evening Report · until 6:30", live = true, paused = false, positionMillis = 0, durationMillis = null,
        buffered = emptyList(), skips = emptyList(), volume = .7f, subtitles = null, favourite = if (favourite) TvLiveFavourite(PlaybackInput("channel", "https://media.example/live.ts", live = true), false, false) {} else null,
        stage = MiniStage.Picture, skip = null, skipped = null, notice = null)

    private val corner = listOf("Open in player", "Close")

    @Test fun withTheMouseAwayOnlyThePictureShows() {
        Window(480).use { window ->
            window.frames()
            assertNull(window.tagged(MiniControlsTag))
            assertEquals(emptyList(), window.texts())
            window.over()
            assertNotNull(window.tagged(MiniControlsTag))
            window.leave()
            assertNull(window.tagged(MiniControlsTag))
        }
    }

    @Test fun controlsDropAwayAsAFilmWindowNarrows() {
        for ((width, wanted) in listOf(
            480 to listOf("Playback position", "Pause", "Back 10 seconds", "Forward 10 seconds", "Mute or unmute", "Volume", "Subtitles", "Keep on top"),
            420 to listOf("Playback position", "Pause", "Back 10 seconds", "Forward 10 seconds", "Mute or unmute", "Volume", "Subtitles", "Keep on top"),
            419 to listOf("Playback position", "Pause", "Back 10 seconds", "Forward 10 seconds", "Mute or unmute", "Subtitles", "Keep on top"),
            340 to listOf("Playback position", "Pause", "Back 10 seconds", "Forward 10 seconds", "Mute or unmute", "Subtitles", "Keep on top"),
            339 to listOf("Playback position", "Pause", "Back 10 seconds", "Forward 10 seconds", "Mute or unmute"),
            240 to listOf("Playback position", "Pause", "Back 10 seconds", "Forward 10 seconds", "Mute or unmute"),
        )) Window(width).use { window ->
            window.over()
            assertEquals((wanted + corner).toSet(), window.named().toSet(), "$width wide")
            assertEquals(width >= 340, "The Lighthouse" in window.texts(), "$width wide")
            assertEquals(width >= 420, "40:00" in window.texts(), "$width wide")
            window.fits(width)
            window.capture("film-$width")
        }
    }

    @Test fun controlsDropAwayAsALiveWindowNarrows() {
        for ((width, wanted) in listOf(
            480 to listOf("Pause", "Previous channel", "Next channel", "Mute or unmute", "Volume", "Favourite channel", "Keep on top"),
            380 to listOf("Pause", "Previous channel", "Next channel", "Mute or unmute", "Favourite channel", "Keep on top"),
            240 to listOf("Pause", "Previous channel", "Next channel", "Mute or unmute"),
        )) Window(width, playback = live()).use { window ->
            window.over()
            assertEquals((wanted + corner).toSet(), window.named().toSet(), "$width wide")
            assertEquals(width >= 420, "LIVE" in window.texts(), "$width wide")
            window.fits(width)
            window.capture("live-$width")
        }
    }

    private fun Window.fits(width: Int) {
        val placed = nodes().filter { it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.ContentDescription) != null }.map { it.boundsInRoot }
        assertTrue(placed.all { it.left >= 0 && it.right <= width && it.top >= 0 && it.bottom <= height }, "$width wide: $placed")
        for (one in placed) for (two in placed) if (one !== two) assertFalse(one.deflate(.5f).overlaps(two), "$width wide: $one over $two")
    }

    @Test fun absentControlsLeaveNoGap() {
        Window(480, FakeMiniPlayer(onTop = null), film(subtitles = null)).use { window ->
            window.over()
            assertFalse("Keep on top" in window.named())
            assertFalse("Subtitles" in window.named())
        }
        Window(480, FakeMiniPlayer(onTop = null)).use { window ->
            window.over()
            assertEquals(480f - 12f, assertNotNull(window.tagged("Subtitles")).boundsInRoot.right)
        }
    }

    @Test fun promptsShowWithTheMouseAway() {
        val next = NextEpisodeCountdown()
        for (width in listOf(480, 240)) {
            Window(width, playback = film(MiniStage.UpNext(episode, next))).use { window ->
                window.frames()
                assertEquals(width >= 340, "Up next" in window.texts())
                window.capture("up-next-$width")
                window.press("Next episode"); window.press("Watch credits")
                assertEquals(listOf("play next", "credits"), window.calls)
            }
            Window(width, playback = film(MiniStage.StillWatching(episode, "Harbour"))).use { window ->
                window.frames(); window.capture("still-watching-$width")
                window.press("Continue watching"); window.press("Back to the show")
                assertEquals(listOf("play next"), window.calls)
                assertEquals(listOf("show"), window.mini.calls)
            }
            Window(width, playback = film(MiniStage.Failed("This video stopped playing"))).use { window ->
                window.frames(); window.capture("failed-$width")
                assertTrue("This video stopped playing" in window.texts())
                window.press("Open in player")
                assertEquals(listOf("open"), window.mini.calls)
            }
            Window(width, playback = film(MiniStage.Waiting(covered = false), notice = "Volume 75%")).use { window ->
                window.frames(); window.capture("waiting-$width")
                assertTrue("Volume 75%" in window.texts())
            }
        }
    }

    @Test fun theControlsStayWhileTheWindowIsHeldAndForAWhileAfterAKey() {
        Window(480).use { window ->
            window.mini.held = true; window.frames()
            assertNotNull(window.tagged(MiniControlsTag))
            window.mini.held = false; window.frames()
            assertNull(window.tagged(MiniControlsTag))
            window.controls.byKey(); window.frames(200)
            assertNotNull(window.tagged(MiniControlsTag))
            window.frames(100)
            assertNull(window.tagged(MiniControlsTag))
        }
    }

    @Test fun theWheelChangesTheVolumeAndThePinTurnsOff() {
        Window(480).use { window ->
            window.over()
            window.scene.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 120f), scrollDelta = Offset(0f, -1f), type = PointerType.Mouse)
            window.scene.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 120f), scrollDelta = Offset(0f, 2f), type = PointerType.Mouse)
            assertEquals(listOf("volume by 1", "volume by -2"), window.calls)
            val pin = assertNotNull(window.tagged("Keep on top"))
            assertTrue(pin.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(false, window.mini.onTop)
        }
    }

    @Test fun aClickPausesAndADoubleClickOpensThePlayer() {
        Window(480).use { window ->
            fun click() {
                window.scene.sendPointerEvent(PointerEventType.Press, Offset(240f, 130f), type = PointerType.Mouse, timeMillis = window.millis); window.frames(2)
                window.scene.sendPointerEvent(PointerEventType.Release, Offset(240f, 130f), type = PointerType.Mouse, timeMillis = window.millis); window.frames(4)
            }
            window.over()
            click(); window.until("the click") { window.calls.isNotEmpty() }
            assertEquals(listOf("toggle"), window.calls)
            click(); click(); window.until("the double click") { window.mini.calls.isNotEmpty() }
            assertEquals(listOf("open"), window.mini.calls)
            assertEquals(listOf("toggle"), window.calls)
        }
    }
}
