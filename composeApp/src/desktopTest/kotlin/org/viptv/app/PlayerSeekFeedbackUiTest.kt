package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.flow.MutableSharedFlow
import org.viptv.app.features.player.*
import org.viptv.app.player.PlaybackControl
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class PlayerSeekFeedbackUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun aSeekKeepsThePlaybackIndicatorUntilPlaybackSettles() {
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        scene(facts) { scene ->
            frames(scene)
            assertFalse(spinning(scene), "playback with no pending seek shows no indicator")
            seekAhead(scene); frames(scene, 20)
            assertTrue(spinning(scene), "a seek that is still waiting shows the indicator")
            assertTrue(facts.tryEmit(PlayerFact.Status("Buffering"))); frames(scene, 40)
            assertTrue(spinning(scene), "the platform still waiting keeps the indicator")
            assertTrue(facts.tryEmit(PlayerFact.Status("Playing"))); frames(scene, 60)
            assertFalse(spinning(scene), "resumed playback clears the indicator")
        }
    }

    @Test fun aReplacedSourceKeepsTheIndicatorUntilTheNewSourcePresentsAFrame() {
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        scene(facts) { scene ->
            frames(scene)
            seekAhead(scene); frames(scene, 20)
            frames(scene, 120)
            assertTrue(spinning(scene), "a seek whose source is being replaced never reports settled playback")
            assertTrue(facts.tryEmit(PlayerFact.Presentation(PresentationProof.BrowserCompositorPresented))); frames(scene, 140)
            assertFalse(spinning(scene), "a presented frame ends the seek")
        }
    }

    @Test fun repeatedSeeksAndAResumedClockResolveTheIndicator() {
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        scene(facts) { scene ->
            frames(scene)
            seekAhead(scene); frames(scene, 20)
            seekAhead(scene); frames(scene, 40)
            assertTrue(spinning(scene), "a repeated seek replaces the target and keeps waiting")
            assertTrue(facts.tryEmit(PlayerFact.Progress(130_000, 600_000))); frames(scene, 60)
            assertTrue(spinning(scene), "the seek target alone is not playback")
            assertTrue(facts.tryEmit(PlayerFact.Progress(141_000, 600_000))); frames(scene, 80)
            assertFalse(spinning(scene), "a clock past the target clears the indicator")
        }
    }

    @Test fun aFailedSeekClearsTheIndicator() {
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        scene(facts) { scene ->
            frames(scene)
            seekAhead(scene); frames(scene, 20)
            assertTrue(spinning(scene))
            assertTrue(facts.tryEmit(PlayerFact.Failed)); frames(scene, 40)
            assertFalse(spinning(scene), "a failed seek never leaves a spinner behind")
        }
    }

    @Test fun everySkipPressShowsItsTargetInTheFrameOfThePress() {
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        scene(facts) { scene ->
            frames(scene)
            repeat(10) { press ->
                seekAhead(scene)
                scene.render((20 + press) * 16_666_667L).close()
                val target = playbackTime(120_000L + (press + 1) * 10_000L)
                assertTrue(nodes(scene).any { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == target } == true },
                    "press ${press + 1} shows $target on the timeline")
            }
        }
    }

    @Test fun aSkipMovesThePlaceAndARefusedSkipGivesTheClockBack() {
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        val input = PlaybackInput("playing", "file:///film.mkv", positionMillis = 120_000, durationMillis = 600_000)
        val beforeTheSkip = PlayerFact.Progress(95_000, 600_000)
        scene(facts, input) { scene ->
            frames(scene)
            assertTrue(facts.tryEmit(PlayerFact.Status("Playing"))); frames(scene, 20)
            assertFalse(spinning(scene), "playback has begun")
            assertFalse(input.place.missed(beforeTheSkip))
            seekAhead(scene); frames(scene, 40)
            assertTrue(spinning(scene), "the skip is still waiting")
            assertTrue(input.place.missed(beforeTheSkip), "the skip is the place playback has to reach")
            assertTrue(facts.tryEmit(PlayerFact.ControlFailed(PlaybackControl.Seek))); frames(scene, 60)
            assertTrue(facts.tryEmit(PlayerFact.Progress(121_000, 600_000))); frames(scene, 80)
            assertFalse(spinning(scene), "a refused skip leaves no indicator")
            assertTrue(nodes(scene).any { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == playbackTime(121_000) } == true },
                "the timeline shows where playback really is")
        }
    }

    @Test fun aSkipForwardPastTheLengthStaysWhereItIs() {
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        val input = PlaybackInput("playing", "file:///film.mkv", positionMillis = 120_000, durationMillis = 600_000)
        scene(facts, input) { scene ->
            frames(scene)
            assertTrue(facts.tryEmit(PlayerFact.Progress(610_000, 600_000))); frames(scene, 20)
            seekAhead(scene); frames(scene, 40)
            assertEquals(610_000, input.place.toReopen(PlayerFact.Progress(0, null)))
            assertTrue(nodes(scene).any { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == playbackTime(610_000) } == true })
        }
    }

    private fun scene(facts: MutableSharedFlow<PlayerFact>, input: PlaybackInput? = null, body: (ImageComposeScene) -> Unit) {
        val scene = ImageComposeScene(844, 390, Density(1f)) { ViptvTheme {
            PlayerScreen(input, true, {}, {}, {}, phone = true, preview = PlayerFact.Progress(120_000, 600_000),
                playbackKey = "playing", externalFacts = facts, surface = { _, _, _, _, _, _ -> })
        } }
        try { body(scene) } finally { scene.close() }
    }

    private fun spinning(scene: ImageComposeScene) = nodes(scene).any {
        it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate }

    private fun seekAhead(scene: ImageComposeScene) {
        assertTrue(nodes(scene).single {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { description -> description.contains("Forward 10 seconds") } == true &&
                it.config.contains(SemanticsActions.OnClick)
        }.config[SemanticsActions.OnClick].action!!.invoke(), "the transport seeks ahead")
    }

    private fun frames(scene: ImageComposeScene, start: Int = 0) = repeat(16) { scene.render((start + it) * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
