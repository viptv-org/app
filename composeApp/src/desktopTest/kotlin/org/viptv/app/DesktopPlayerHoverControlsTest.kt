package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.pointerControlsAutoHideMillis
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class DesktopPlayerHoverControlsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val title = Card(
        MediaIdentity("hover-movie", "movie", emptyList()),
        provider_id = "addon:7",
        title = "A Movie",
        subtitle = "2026 · 1h 52m",
        badges = emptyList(),
    )

    private inner class DesktopPlayer(
        initialPaused: Boolean = false,
        private val phone: Boolean = false,
        pointer: Boolean = !phone,
    ) : AutoCloseable {
        var paused by mutableStateOf(initialPaused)
        private val facts = MutableSharedFlow<PlayerFact>(replay = 2, extraBufferCapacity = 8)
        private var timeNanos = 0L

        val scene = ImageComposeScene(if (phone) 390 else 1280, if (phone) 844 else 720, Density(1f)) {
            ViptvTheme(television = false, pointer = pointer) {
                PlayerScreen(
                    input = null,
                    paused = paused,
                    toggle = { paused = !paused },
                    observe = {},
                    close = {},
                    title = title,
                    preview = PlayerFact.Progress(120_000, 600_000),
                    phone = phone,
                    externalFacts = facts,
                    reduceMotion = true,
                )
            }
        }

        fun startPlaying() {
            assertTrue(facts.tryEmit(PlayerFact.Status("Playing")))
            stepFrames(4)
        }

        fun stepFrames(count: Int = 4, stepMillis: Long = 16) {
            repeat(count) {
                timeNanos += stepMillis * 1_000_000L
                scene.render(timeNanos).close()
            }
        }

        fun advance(millis: Long, stepMillis: Long = 100) {
            var remaining = millis
            while (remaining > 0) {
                val step = minOf(stepMillis, remaining)
                timeNanos += step * 1_000_000L
                scene.render(timeNanos).close()
                remaining -= step
            }
        }

        fun move(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Move, at, type = PointerType.Mouse, timeMillis = timeNanos / 1_000_000L)
            stepFrames(2)
        }

        fun enter(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Enter, at, type = PointerType.Mouse, timeMillis = timeNanos / 1_000_000L)
            stepFrames(2)
        }

        fun exit(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Exit, at, type = PointerType.Mouse, timeMillis = timeNanos / 1_000_000L)
            stepFrames(2)
        }

        fun click(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Mouse, timeMillis = timeNanos / 1_000_000L)
            stepFrames(1)
            scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Mouse, timeMillis = timeNanos / 1_000_000L)
            stepFrames(4)
        }

        fun controlsVisible(): Boolean = nodes().any {
            it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag
        }

        fun controlCenter(label: String): Offset = control(label).boundsInWindow.center

        fun activate(label: String) {
            assertTrue(control(label).config[SemanticsActions.OnClick].action!!.invoke(), "activate \"$label\"")
            stepFrames(4)
        }

        fun hasText(value: String): Boolean = nodes().any { text(it) == value }

        private fun control(label: String): SemanticsNode = assertNotNull(
            nodes().firstOrNull { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    (text(node) == label || node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true)
            },
            "No clickable control \"$label\"",
        )

        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun text(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

        override fun close() = scene.close()
    }

    @Test fun idleCursorAutoHidesControlsAndMouseMovementRevealsThem() {
        DesktopPlayer().use { player ->
            player.startPlaying()
            assertTrue(player.controlsVisible(), "controls start visible when playback opens")

            player.advance(pointerControlsAutoHideMillis - 500)
            assertTrue(player.controlsVisible(), "controls stay visible before the idle timeout expires")

            player.advance(1_000)
            assertFalse(player.controlsVisible(), "controls auto-hide after the idle timeout while playing")

            val surface = Offset(640f, 360f)
            player.move(surface)
            assertTrue(player.controlsVisible(), "mouse movement over the player surface reveals controls")

            player.advance(pointerControlsAutoHideMillis - 800)
            assertTrue(player.controlsVisible(), "controls stay visible before timeout")

            player.move(Offset(660f, 360f))
            player.advance(pointerControlsAutoHideMillis - 800)
            assertTrue(player.controlsVisible(), "continuing to move the mouse resets the idle timeout")

            player.advance(1_400)
            assertFalse(player.controlsVisible(), "controls auto-hide again once the cursor stops moving")

            player.move(Offset(660f, 360f))
            assertFalse(player.controlsVisible(), "a stationary move at the same position does not re-show controls")

            player.exit(Offset(660f, 360f))
            player.enter(Offset(660f, 360f))
            assertTrue(player.controlsVisible(), "re-entering the player surface reveals controls")
        }
    }

    @Test fun hoveringInteractiveControlsKeepsControlsVisibleUntilCursorLeaves() {
        DesktopPlayer().use { player ->
            player.startPlaying()
            val pauseCenter = player.controlCenter("Pause")
            val backCenter = player.controlCenter("Back")
            val emptyVideo = Offset(640f, 360f)

            player.move(pauseCenter)
            player.advance(pointerControlsAutoHideMillis * 2)
            assertTrue(player.controlsVisible(), "hovering bottom playback controls keeps them visible past the idle timeout")

            player.move(backCenter)
            player.advance(pointerControlsAutoHideMillis * 2)
            assertTrue(player.controlsVisible(), "hovering the top back header keeps controls visible past the idle timeout")

            player.move(emptyVideo)
            player.advance(pointerControlsAutoHideMillis + 600)
            assertFalse(player.controlsVisible(), "moving back to empty video lets controls auto-hide")
        }
    }

    @Test fun pausedPlaybackKeepsControlsVisibleAndResumingAutoHides() {
        DesktopPlayer(initialPaused = true).use { player ->
            player.startPlaying()
            player.move(Offset(640f, 360f))

            player.advance(pointerControlsAutoHideMillis * 2)
            assertTrue(player.controlsVisible(), "paused playback keeps controls visible indefinitely")

            player.paused = false
            player.stepFrames(4)
            player.advance(pointerControlsAutoHideMillis - 500)
            assertTrue(player.controlsVisible(), "controls remain visible briefly after resuming")

            player.advance(1_000)
            assertFalse(player.controlsVisible(), "controls auto-hide after idle timeout once playback resumes")

            player.paused = true
            player.stepFrames(4)
            assertTrue(player.controlsVisible(), "pausing brings controls back immediately")
            player.advance(pointerControlsAutoHideMillis * 2)
            assertTrue(player.controlsVisible(), "controls remain visible while paused")
        }
    }

    @Test fun openSpeedMenuKeepsControlsVisibleUntilDismissed() {
        DesktopPlayer().use { player ->
            player.startPlaying()
            val speedCenter = player.controlCenter("1×")
            player.click(speedCenter)
            assertTrue(player.hasText("1.5×"), "speed menu opens")

            player.move(Offset(640f, 360f))
            player.advance(pointerControlsAutoHideMillis * 2)
            assertTrue(player.controlsVisible(), "controls stay visible while the speed menu is open")
            assertTrue(player.hasText("1.5×"), "the speed menu stays open past the idle timeout")

            player.activate("1.5×")
            player.advance(300)
            assertFalse(player.hasText("2×"), "speed menu closes after selection")

            player.move(Offset(640f, 360f))
            player.advance(pointerControlsAutoHideMillis + 600)
            assertFalse(player.controlsVisible(), "controls auto-hide after the menu closes and cursor goes idle")
        }
    }

    @Test fun touchPhonePlayerDoesNotAutoHideBeforeFirstInteraction() {
        DesktopPlayer(phone = true, pointer = false).use { player ->
            player.startPlaying()
            player.advance(pointerControlsAutoHideMillis * 2)
            assertTrue(player.controlsVisible(), "phone controls stay visible until the viewer interacts")
        }
    }
}
