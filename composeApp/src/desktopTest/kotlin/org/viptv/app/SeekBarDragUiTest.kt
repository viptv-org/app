@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.ComposeScenePointer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.cast.*
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.playbackTime
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.controlsAutoHideMillis
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupSignals
import org.viptv.app.state.startupProgress
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import java.io.File
import kotlin.math.abs
import kotlin.test.*

@RunWith(CaseRunner::class)
class SeekBarDragUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    class Layout(val name: String, val width: Int, val height: Int, val phone: Boolean = false, val mouse: Boolean = false,
        val cast: Boolean = false, val rightToLeft: Boolean = false) {
        override fun toString() = name
    }

    private val touchPlayers = listOf(
        Layout("phone-landscape", 844, 390, phone = true),
        Layout("phone-portrait", 390, 844, phone = true),
        Layout("tablet-and-touch-web", 1280, 800),
    )
    private val castPages = listOf(
        Layout("cast-phone-landscape", 844, 390, cast = true),
        Layout("cast-phone-portrait", 390, 844, cast = true),
        Layout("cast-tablet", 1280, 800, cast = true),
    )
    private val mousePlayers = listOf(
        Layout("desktop-1280", 1280, 720, mouse = true),
        Layout("desktop-1440", 1440, 900, mouse = true),
    )
    private val touchBars = touchPlayers + castPages
    private val rightToLeftPlayer = Layout("phone-right-to-left", 844, 390, phone = true, rightToLeft = true)
    private val bars = touchBars + mousePlayers + rightToLeftPlayer
    private val players = touchPlayers + mousePlayers + rightToLeftPlayer

    @Test @Each("touchPlayers") fun aHeldDragKeepsTheControlsAndTheTimerStartsAtRelease(layout: Layout) = Page(layout).use { page ->
        page.drag(from = .25f, to = .5f)
        page.advance(controlsAutoHideMillis + 2_000)
        assertTrue(page.controlsShown(), "$layout: the controls leave while the finger holds the bar")
        page.move(.75f)
        page.advance(32)
        page.release(.75f)
        page.advance(32)
        page.assertSoughtOnce(.75f)
        val released = page.millis
        page.until(released + controlsAutoHideMillis - 300)
        assertTrue(page.controlsShown(), "$layout: the timer starts afresh at release")
        page.until(released + controlsAutoHideMillis + 600)
        assertFalse(page.controlsShown(), "$layout: the controls stay after the drag ended")
    }

    @Test @Each("touchPlayers") fun aFingerRestingOnTheBarKeepsTheControls(layout: Layout) = Page(layout).use { page ->
        page.press(.6f)
        page.advance(controlsAutoHideMillis + 2_000)
        assertTrue(page.controlsShown(), "$layout: the controls leave under a finger that rests on the bar")
        page.release(.6f)
        page.advance(32)
        page.assertSoughtOnce(.6f)
        page.advance(controlsAutoHideMillis + 600)
        assertFalse(page.controlsShown(), "$layout: the controls stay after the finger left")
    }

    @Test @Each("bars") fun theSeekGoesToTheTimeInTheBubble(layout: Layout) = Page(layout).use { page ->
        page.drag(from = .25f, to = .6f)
        val bubble = assertNotNull(page.bubble(), "$layout: no bubble during the drag")
        page.release(.6f)
        page.advance(32)
        page.assertSoughtOnce(.6f)
        assertEquals(bubble, playbackTime(page.seeks.single()), "$layout: the seek differs from the bubble")
        assertEquals(bubble, page.positionLabel(), "$layout: the position label differs from the bubble")
    }

    @Test @Each("bars") fun aLastMoveAndReleaseInOneFrameLandWhereTheFingerLifts(layout: Layout) = Page(layout).use { page ->
        page.drag(from = .25f, to = .5f)
        page.move(.7f)
        page.release(.8f)
        page.advance(32)
        page.assertSoughtOnce(.8f)
    }

    @Test @Each("touchBars") fun aCancelledDragSeeksNothing(layout: Layout) = Page(layout).use { page ->
        page.drag(from = .25f, to = .6f)
        page.cancel()
        page.advance(32)
        assertEquals(emptyList(), page.seeks.toList(), "$layout: a cancelled drag still seeks")
        assertNull(page.bubble(), "$layout: the bubble stays after a cancelled drag")
        assertEquals(playbackTime(START), page.positionLabel(), "$layout: the label stays on the cancelled target")
        page.drag(from = .3f, to = .4f)
        page.release(.4f)
        page.advance(32)
        page.assertSoughtOnce(.4f)
    }

    @Test @Each("touchPlayers") fun aCancelledDragLetsTheControlsHideAgain(layout: Layout) = Page(layout).use { page ->
        page.drag(from = .25f, to = .6f)
        page.advance(controlsAutoHideMillis + 2_000)
        assertTrue(page.controlsShown(), "$layout: the controls leave while the finger holds the bar")
        page.cancel()
        val cancelled = page.millis
        page.until(cancelled + controlsAutoHideMillis - 300)
        assertTrue(page.controlsShown(), "$layout: the timer starts afresh when the drag is cancelled")
        page.until(cancelled + controlsAutoHideMillis + 600)
        assertFalse(page.controlsShown(), "$layout: the controls are stuck after a cancelled drag")
    }

    @Test @Each("touchPlayers") fun aSecondFingerOnThePictureLeavesTheHeldBarAlone(layout: Layout) = Page(layout).use { page ->
        page.drag(from = .25f, to = .5f)
        page.secondFinger(pressed = true)
        page.advance(32)
        page.secondFinger(pressed = false)
        page.advance(1_000)
        assertTrue(page.controlsShown(), "$layout: a second finger takes the bar away")
        page.move(.7f)
        page.release(.7f)
        page.advance(32)
        page.assertSoughtOnce(.7f)
    }

    @Test @Each("touchPlayers") fun aDragThatStartsWhileTheControlsFadeInSeeks(layout: Layout) = Page(layout).use { page ->
        page.until(controlsAutoHideMillis + 600)
        assertFalse(page.controlsShown(), "$layout: the controls are hidden first")
        page.touchPicture()
        page.advance(32)
        assertTrue(page.controlsShown(), "$layout: the controls fade in")
        page.drag(from = .25f, to = .6f)
        page.release(.6f)
        page.advance(32)
        page.assertSoughtOnce(.6f)
    }

    @Test @Each("touchPlayers") fun aDragThatStartsWhileTheControlsFadeOutSeeksAndKeepsThem(layout: Layout) = Page(layout).use { page ->
        page.until(controlsAutoHideMillis - 300)
        while (page.pictureOffers("Hide controls")) page.advance(16)
        page.advance(32)
        assertTrue(page.controlsShown(), "$layout: the controls still fade out")
        page.drag(from = .25f, to = .6f)
        page.advance(1_000)
        assertTrue(page.controlsShown(), "$layout: the controls leave under the finger")
        page.release(.6f)
        page.advance(32)
        page.assertSoughtOnce(.6f)
    }

    @Test @Each("touchPlayers") fun aDragWhereTheHiddenBarWasOnlyBringsTheControlsUp(layout: Layout) = Page(layout).use { page ->
        page.until(controlsAutoHideMillis + 600)
        assertFalse(page.controlsShown(), "$layout: the controls are hidden first")
        page.drag(from = .25f, to = .6f)
        page.release(.6f)
        page.advance(32)
        assertTrue(page.controlsShown(), "$layout: the touch brings the controls up")
        assertEquals(emptyList(), page.seeks.toList(), "$layout: a bar that isn't there seeks")
    }

    @Test @Each("touchPlayers") fun aBarThatLeavesDuringADragDoesNotHoldTheControls(layout: Layout) = Page(layout).use { page ->
        page.drag(from = .25f, to = .6f)
        page.opening.value = startupProgress(null, StartupSignals(buffering = true))
        page.advance(500)
        assertFalse(page.controlsShown(), "$layout: the opening screen covers the controls")
        page.release(.6f)
        page.opening.value = null
        page.advance(500)
        assertTrue(page.controlsShown(), "$layout: the controls come back with the picture")
        page.advance(controlsAutoHideMillis + 600)
        assertFalse(page.controlsShown(), "$layout: the controls are stuck after the bar left during a drag")
    }

    @Test @Each("bars") fun aScreenReaderStillMovesTheBar(layout: Layout) = Page(layout).use { page ->
        assertTrue(page.barNode().config[SemanticsActions.SetProgress].action!!.invoke(.4f))
        page.advance(32)
        page.assertSoughtOnce(.4f)
    }

    @Test @Each("players") fun aDragSeeksTheFilmThatStartedBeforeTheControlsHadFaded(layout: Layout) = Page(layout).use { page ->
        page.startAnotherFilmBeforeTheControlsHaveFaded()
        page.drag(from = .25f, to = .6f)
        page.release(.6f)
        page.advance(32)
        page.assertSoughtOnce(.6f)
        assertEquals(playbackTime(page.seeks.single()), page.positionLabel(), "$layout: the label stays behind the seek")
    }

    @Test @Each("players") fun aScreenReaderSeeksTheFilmThatStartedBeforeTheControlsHadFaded(layout: Layout) = Page(layout).use { page ->
        page.startAnotherFilmBeforeTheControlsHaveFaded()
        assertTrue(page.barNode().config[SemanticsActions.SetProgress].action!!.invoke(.4f))
        page.advance(32)
        page.assertSoughtOnce(.4f)
    }

    @Test fun aVerticalDragFromTheCastBarScrollsThePage() = Page(Layout("cast-small-phone-landscape", 800, 360, cast = true)).use { page ->
        val before = page.barNode().boundsInRoot.top
        page.press(.5f)
        repeat(12) { page.moveBy(Offset(0f, -12f)); page.advance(16) }
        page.releaseHere()
        page.advance(500)
        assertTrue(page.barNode().boundsInRoot.top < before - 20, "the page doesn't scroll from the bar: $before → ${page.barNode().boundsInRoot.top}")
        assertEquals(emptyList(), page.seeks.toList(), "scrolling the page seeks")
    }

    @Test @Each("bars") fun captureADrag(layout: Layout) {
        if (CAPTURES == null) return
        Page(layout).use { page ->
            page.capture("1-before")
            page.drag(from = .25f, to = .6f); page.capture("2-dragging")
            page.advance(controlsAutoHideMillis + 2_000); page.capture("3-held-7s")
            page.release(.6f)
            page.advance(320); page.capture("4-released")
        }
    }

    private class Page(private val layout: Layout) : AutoCloseable {
        val seeks = RecordedList<Long>()
        val opening = mutableStateOf<StartupProgress?>(null)
        var millis = 0L
            private set
        private var finger = Offset.Zero
        private val facts = flowOf(PlayerFact.Progress(START, LENGTH), PlayerFact.Status("Playing"))
        private var film by mutableStateOf(film("film"))
        private val clock = ControllerClock()
        private val cast = CastController(clock.scope, Host)
        private val composeScene = ImageComposeScene::class.java.getDeclaredField("scene").apply { isAccessible = true }
        private val scene: ImageComposeScene
        private val bar: Rect

        init {
            if (layout.cast) {
                cast.attach(Sender(seeks))
                clock.settle()
                val card = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "fixture", title = "Harbour Lights", badges = emptyList())
                assertTrue(cast.cast(CastTarget(card, source = SourceCandidate(id = "film", provider_id = "fixture", label = "Film")), positionMillis = START))
                clock.settle()
                assertEquals(CastPhase.Playing, cast.state.value.session?.phase)
            }
            scene = uiScene(layout.width, layout.height) {
                ViptvTheme(pointer = layout.mouse) {
                    CompositionLocalProvider(LocalLayoutDirection provides if (layout.rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        Box(Modifier.fillMaxSize().background(Palette.background)) { if (layout.cast) CastPage() else Player() }
                    }
                }
            }
            until(1_000)
            bar = barNode().boundsInRoot
        }

        @Composable private fun Player() = PlayerScreen(film, false, {}, {}, {}, PreviewData.playerTitle, phone = layout.phone,
            canvasColor = Palette.background, startup = opening.value, externalFacts = facts, desktopShortcuts = layout.mouse,
            surface = { _, _, _, _, _, commands -> Seeks(commands) })

        @Composable private fun Seeks(commands: Flow<PlayerCommand>) = LaunchedEffect(commands) {
            commands.collect { if (it is PlayerCommand.Seek) seeks += it.positionMillis }
        }

        @Composable private fun CastPage() {
            val state by cast.state.collectAsState()
            state.session?.let { CastExpandedController(it.copy(phase = CastPhase.Playing, durationMillis = LENGTH), cast, {}, null) }
        }

        fun until(target: Long) {
            while (millis < target) {
                millis += if (target - millis > 500) 96 else 16
                scene.renderFrame(millis * 1_000_000L)
            }
        }
        fun advance(by: Long) = until(millis + by)

        fun press(fraction: Float) = send(PointerEventType.Press, on(fraction))
        fun move(fraction: Float) = send(PointerEventType.Move, on(fraction))
        fun moveBy(offset: Offset) = send(PointerEventType.Move, finger + offset)
        fun release(fraction: Float) = send(PointerEventType.Release, on(fraction))
        fun releaseHere() = send(PointerEventType.Release, finger)
        fun drag(from: Float, to: Float) {
            press(from)
            advance(16)
            for (step in 1..8) { move(from + (to - from) * step / 8); advance(16) }
        }
        fun cancel() = (composeScene.get(scene) as ComposeScene).cancelPointerInput()
        fun startAnotherFilmBeforeTheControlsHaveFaded() {
            opening.value = startupProgress(null, StartupSignals(opening = true))
            advance(96)
            assertTrue(controlsShown(), "$layout: the controls still fade out")
            film = film("another film")
            opening.value = null
            advance(320)
        }
        fun touchPicture() { send(PointerEventType.Press, picture); send(PointerEventType.Release, picture) }
        fun secondFinger(pressed: Boolean) = scene.sendPointerEvent(if (pressed) PointerEventType.Press else PointerEventType.Release,
            listOf(ComposeScenePointer(PointerId(0), finger, true, PointerType.Touch), ComposeScenePointer(PointerId(1), picture, pressed, PointerType.Touch)),
            timeMillis = millis)

        fun controlsShown() = nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag }
        fun pictureOffers(label: String) = nodes().any { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }
        fun barNode() = nodes().single(::isBar)
        fun bubble(): String? = times().firstOrNull { (_, at) -> at.bottom <= bar.top && at.bottom > bar.top - 40 }?.first
        fun positionLabel(): String = times().first { (_, at) ->
            at.center.y in bar.top..bar.bottom && if (layout.rightToLeft) at.left >= bar.right else at.right <= bar.left
        }.first
        fun assertSoughtOnce(fraction: Float) {
            assertEquals(1, seeks.size, "$layout: one drag, one seek: ${seeks.map(::playbackTime)}")
            val wanted = (LENGTH * fraction.toDouble()).toLong()
            assertTrue(abs(seeks.single() - wanted) <= 1_000, "$layout: the finger lifts at ${playbackTime(wanted)}, the seek goes to ${playbackTime(seeks.single())}")
        }
        fun capture(name: String) {
            val dir = File(CAPTURES ?: return, layout.name).apply { mkdirs() }
            scene.render(millis * 1_000_000L).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        }

        private val picture get() = Offset(layout.width / 2f, layout.height * .26f)
        private fun send(type: PointerEventType, at: Offset) {
            finger = at
            scene.sendPointerEvent(type, at, timeMillis = millis, type = if (layout.mouse) PointerType.Mouse else PointerType.Touch)
        }
        private fun on(fraction: Float): Offset {
            val along = if (layout.rightToLeft) 1 - fraction else fraction
            return Offset(bar.left + BAR_INSET + (bar.width - BAR_INSET * 2) * along, bar.center.y)
        }
        private fun isBar(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Playback position") } == true
        private fun times() = nodes().mapNotNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.takeIf(TIME::matches)?.let { it to node.boundsInRoot }
        }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

        override fun close() {
            scene.close()
            clock.close()
        }
    }

    private class Sender(private val seeks: RecordedList<Long>) : CastSender by NoCastSender {
        override val link = MutableStateFlow<CastLink>(CastLink.Connected(CastDevice("Living Room TV")))
        override val events = MutableSharedFlow<CastEvent>(replay = 1, extraBufferCapacity = 4).apply { tryEmit(CastEvent.Facts(JsonObject(emptyMap()))) }
        override suspend fun load(load: CastLoad) { events.tryEmit(CastEvent.FirstFrame(null)) }
        override fun seek(positionMillis: Long) { seeks += positionMillis }
    }

    private object Host : CastHost {
        override val profileId = "1"
        override val server: ServerIdentity? = null
        override val senderName = "Phone"
        override suspend fun admit(target: CastTarget, source: SourceCandidate, client: JsonObject, positionMillis: Long?, defaultReceiver: Boolean) =
            CastLease(film("film"), JsonObject(emptyMap())) {}
        override suspend fun channelSource(target: CastTarget): SourceCandidate? = null
        override fun chooseSource(target: CastTarget) = Unit
        override fun playHere(target: CastTarget, positionMillis: Long?) = Unit
        override fun started(target: CastTarget) = Unit
        override fun refusal(error: Exception): String? = null
    }

    private companion object {
        const val START = 842_000L
        const val LENGTH = 3_132_000L
        fun film(id: String) = PlaybackInput(id, "https://example.invalid/film.m3u8", positionMillis = START, durationMillis = LENGTH)
        // Material widens a slider's semantics bounds by 10 dp at each end; the thumb adds its 6 dp radius.
        const val BAR_INSET = 16f
        val TIME = Regex("""(?:\d+:)?\d{1,2}:\d{2}""")
        val CAPTURES: String? = System.getenv("VIPTV_SEEK_BAR_CAPTURE_DIR")
    }
}
