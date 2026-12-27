@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerScreen
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupStage
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity

class TvPlayerFeedbackUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun ui(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private val title = Card(MediaIdentity("movie-1", "movie", emptyList()), provider_id = "test", title = "The Long Way Home",
        subtitle = "S1 E2 · Please Don’t Go", badges = emptyList())

    private inner class Player(width: Int = 1920, height: Int = 1080, density: Float = 1f, startPaused: Boolean = false,
        scene: TvPlayerScene = TvPlayerScene.Controls, startup: StartupProgress? = null, failure: PlaybackFailure? = null,
        durationMillis: Long? = 3_132_000) : AutoCloseable {
        var paused by mutableStateOf(startPaused)
        var toggles = 0
        var closes = 0
        val seeks = mutableListOf<Long>()
        private val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        private var back: (() -> Unit)? = null
        private var time = 0L
        val scene = uiScene(width, height, Density(density)) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvPlayerScreen(null, paused, { toggles++; paused = !paused }, {}, { closes++ }, title, TvPlaybackExtras(), null, null, null, { back = it },
                        scene = scene, playbackKey = "current", externalFacts = facts, startup = startup, failure = failure,
                        previewCommand = { if (it is PlayerCommand.Seek) seeks += it.positionMillis })
                }
            }
        }

        init {
            frames()
            facts.tryEmit(PlayerFact.Progress(842_000, durationMillis))
            facts.tryEmit(PlayerFact.Status("Playing"))
            frames()
        }

        fun frames(count: Int = 16) = repeat(count) { time += 16_666_667L; scene.renderFrame(time) }
        fun until(what: String, condition: () -> Boolean) { time = scene.renderUntil(from = time / 16_666_667L, what = what, condition = condition) * 16_666_667L }
        fun press(key: Key) { scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)) }
        fun back() { assertNotNull(back, "the player registers a Back handler").invoke() }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
            .ifEmpty { node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty() }
        fun action(value: String) = nodes().singleOrNull { label(it) == value && it.config.contains(SemanticsActions.OnClick) }
        fun click(value: String) {
            time = maxOf(time, scene.clickWhenReady(what = "a clickable '$value'", from = time / FRAME_NANOS) { action(value) } * FRAME_NANOS)
        }
        fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)
        fun shows(text: String) = nodes().any { label(it) == text }
        fun capture(name: String) {
            System.getenv("VIPTV_2299_CAPTURE_DIR")?.let { path ->
                java.io.File(path).mkdirs()
                scene.render(time).use { image ->
                    image.encodeToData()!!.use { java.io.File(path, "$name.png").writeBytes(it.bytes) }
                }
            }
        }
        override fun close() = scene.close()
    }

    @Test fun thePlayPausePillNamesWhatOkWillDoAndFlipsInTheNextFrame() = ui {
        Player().use { player ->
            player.until("the Pause pill to show") { player.action("Pause") != null }
            player.click("Pause")
            player.frames(1)
            assertEquals(1, player.toggles)
            assertNotNull(player.action("Play"), "the pill reads Play in the frame after pausing")
        }
    }

    @Test fun aDpadSeekCommitsItselfAfterASecondIdle() = ui {
        Player().use { player ->
            player.until("the timeline to take focus") { player.focused()?.startsWith("Position") == true }
            player.press(Key.DirectionRight); player.press(Key.DirectionRight)
            player.frames(3)
            assertTrue(player.seeks.isEmpty(), "the preview waits while the viewer is still stepping")
            player.frames(60)
            assertEquals(listOf(862_000L), player.seeks, "the preview commits after a second without a step")
        }
    }

    @Test fun upAfterStepsKeepsTheSeekInsteadOfDiscardingIt() = ui {
        Player().use { player ->
            player.until("the timeline to take focus") { player.focused()?.startsWith("Position") == true }
            player.press(Key.DirectionLeft)
            player.press(Key.DirectionUp)
            player.frames(2)
            assertEquals(listOf(832_000L), player.seeks)
        }
    }

    @Test fun remoteStepsWithoutALengthKeepsTheBarWithoutAnEndAndSelectCommits() = ui {
        Player(durationMillis = null).use { player ->
            player.until("the bar shows no length") { player.shows("--:--") }
            player.capture("unknown-length-before-skip")
            player.press(Key.DirectionRight); player.press(Key.DirectionRight)
            player.frames(3)
            assertTrue(player.seeks.isEmpty(), "the preview waits while the viewer is still stepping")
            assertTrue(player.shows("--:--"), "the bar still shows no length while skipping")
            player.capture("unknown-length-skipping")
            assertTrue(player.focused()?.startsWith("Position") == true, "the remote holds the timeline while skipping")
            player.press(Key.DirectionCenter)
            player.frames(2)
            assertEquals(listOf(862_000L), player.seeks, "Select commits the stepped place")
        }
    }

    @Test fun backCancelsAnUnknownLengthStepWithoutSeeking() = ui {
        Player(durationMillis = null).use { player ->
            player.until("the timeline to take focus") { player.focused()?.startsWith("Position") == true }
            player.press(Key.DirectionRight)
            player.frames(3)
            player.back()
            player.frames(60)
            assertTrue(player.seeks.isEmpty(), "Back discards the stepped place")
            assertTrue(player.shows("--:--"), "the bar stays without a length")
        }
    }

    @Test fun okOnHiddenChromeRevealsItWithoutPausing() = ui {
        Player().use { player ->
            player.until("the timeline to take focus") { player.focused()?.startsWith("Position") == true }
            player.back()
            player.until("the chrome to hide") { player.action("Pause") == null }
            player.press(Key.DirectionCenter)
            player.until("the chrome to return") { player.action("Pause") != null }
            assertEquals(0, player.toggles)
        }
    }

    @Test fun backOnTheOpeningScreenLeavesOnTheFirstPress() = ui {
        Player(startup = StartupProgress(StartupStage.Opening, .4f, "Opening Fixture 1080p")).use { player ->
            player.back()
            assertEquals(1, player.closes)
        }
    }

    @Test fun backOnAStartFailureLeavesOnTheFirstPress() = ui {
        Player(failure = PlaybackFailure.Undecodable).use { player ->
            player.until("the failure page") { player.action("Back") != null }
            player.back()
            assertEquals(1, player.closes)
        }
    }

    @Test fun backWithTheChromeDrawnStillHidesItFirst() = ui {
        Player().use { player ->
            player.until("the Pause pill to show") { player.action("Pause") != null }
            player.back()
            assertEquals(0, player.closes)
            player.back()
            assertEquals(1, player.closes)
        }
    }
}
