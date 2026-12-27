package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerNoticeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.player.PlaybackControl
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.control
import org.viptv.app.player.controlFailed
import org.viptv.app.player.failureObserver
import org.viptv.app.player.seekErrorCopy
import org.viptv.app.player.playbackControlErrorVisibleMillis
import org.viptv.app.state.AppNotice
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*
import kotlin.time.TimeSource

@OptIn(ExperimentalComposeUiApi::class)
class PlayerControlFailureTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun automaticWorkReportsItsFailureOnlyInDiagnostics() {
        val lines = mutableListOf<String>()
        val input = PlaybackInput("opaque", "opaque", diagnostics = { lines += it })
        val observed = mutableListOf<PlayerFact>()
        input.controlFailed(PlaybackControl.Track, "sub-add-failed", null)
        assertTrue(observed.isEmpty(), "an automatic subtitle attach is not the viewer's command")
        assertEquals(listOf("control_failed control=Track cause=sub-add-failed user=false"), lines)
    }

    @Test fun aViewerCommandFailureCarriesItsControl() {
        val lines = mutableListOf<String>()
        val input = PlaybackInput("opaque", "opaque", diagnostics = { lines += it })
        val observed = mutableListOf<PlayerFact>()
        input.controlFailed(PlaybackControl.Seek, "IllegalStateException", observed::add)
        assertEquals(listOf<PlayerFact>(PlayerFact.ControlFailed(PlaybackControl.Seek)), observed)
        assertEquals(listOf("control_failed control=Seek cause=IllegalStateException user=true"), lines)
    }

    @Test fun anAutomaticSkipReportsItsFailureOnlyInDiagnostics() {
        val lines = mutableListOf<String>()
        val input = PlaybackInput("opaque", "opaque", diagnostics = { lines += it })
        val observed = mutableListOf<PlayerFact>()
        val skip = PlayerCommand.Seek(90_000, automatic = true)
        input.controlFailed(skip.control, "IOException", skip.failureObserver(observed::add))
        assertTrue(observed.isEmpty(), "an intro or recap skip is not the viewer's command")
        assertEquals(listOf("control_failed control=Seek cause=IOException user=false"), lines)
    }

    @Test fun theViewersSkipReportsItsFailure() {
        val lines = mutableListOf<String>()
        val input = PlaybackInput("opaque", "opaque", diagnostics = { lines += it })
        val observed = mutableListOf<PlayerFact>()
        val skip = PlayerCommand.Seek(90_000)
        input.controlFailed(skip.control, "IOException", skip.failureObserver(observed::add))
        assertEquals(listOf<PlayerFact>(PlayerFact.ControlFailed(PlaybackControl.Seek)), observed)
        assertEquals(listOf("control_failed control=Seek cause=IOException user=true"), lines)
    }

    @Test fun theTvPlayerShowsTheNoticeUntilTheNextControl() {
        val state = TvPlayerState(null, emptyList<PlayerFact>(), TvPlayerScene.Controls)
        state.observe(PlayerFact.ControlFailed(PlaybackControl.Seek))
        assertEquals(seekErrorCopy, state.controlError)
        state.send(PlayerCommand.Volume(0.4f), null)
        assertNull(state.controlError)
    }

    @Test fun aRefusedSeekGivesTheTvPlayerItsPositionBack() {
        val state = TvPlayerState(null, emptyList<PlayerFact>(), TvPlayerScene.Controls)
        state.observe(PlayerFact.Progress(20_000, 3_132_000))
        state.skip(10_000)
        assertEquals(30_000, state.position)
        state.observe(PlayerFact.ControlFailed(PlaybackControl.Seek))
        state.observe(PlayerFact.Progress(20_500, 3_132_000))
        assertEquals(20_500, state.position)
    }

    @Test fun theNoticeAppearsCentrallyAndDoesNotOutliveItsWindow() {
        val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 4)
        val scene = uiScene(1280, 720) { ViptvTheme {
            PlayerScreen(null, true, {}, {}, {}, preview = PlayerFact.Progress(842_000, 3_132_000), externalFacts = facts)
        } }
        val step = 250_000_000L
        var frame = 0L
        fun render(times: Int = 1) = repeat(times) { scene.renderFrame(frame++ * step) }
        fun sceneMillis() = frame * step / 1_000_000
        try {
            render()
            assertFalse(showsNotice(scene), "a healthy player shows no control error")
            assertTrue(facts.tryEmit(PlayerFact.ControlFailed(PlaybackControl.Seek)))
            render(2)
            assertTrue(showsNotice(scene), "a failed viewer command is visible over the picture")
            render(17)
            assertTrue(showsNotice(scene), "at ${sceneMillis()} ms of scene time the notice is still inside its window")
            render(3)
            assertTrue(sceneMillis() > playbackControlErrorVisibleMillis, "the window is counted in the frames the scene renders")
            val deadline = TimeSource.Monotonic.markNow() + WAIT_TIMEOUT
            while (showsNotice(scene)) {
                assertTrue(!deadline.hasPassedNow(), "the notice clears instead of staying over working playback")
                render()
            }
        } finally { scene.close() }
    }

    @Test fun aRefusedSkipIsReadableInEveryLayoutAndGoesBeforeOtherNotices() {
        val film = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "addon:7", title = "A Movie", subtitle = "2026", badges = emptyList())
        for ((width, height, kind) in listOf(Triple(390, 844, "phone"), Triple(844, 390, "phone"), Triple(1280, 800, "wide"), Triple(1920, 1080, "tv")))
            for (fontScale in listOf(1f, 2f)) {
                val name = "$kind $width x $height at text $fontScale"
                val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 8)
                var failure by mutableStateOf<PlaybackFailure?>(null)
                val scene = uiScene(width, height, Density(1f, fontScale)) { ViptvTheme(television = kind == "tv") {
                    PlayerScreen(PlaybackInput("film", "https://media.example/film", durationMillis = 3_132_000), false, {}, {}, {}, title = film,
                        phone = kind == "phone", television = kind == "tv", externalFacts = facts, surface = { _, _, _, _, _, _ -> },
                        playerNotice = AppNotice("Another notice", serial = 1), failure = failure)
                } }
                var time = 0L
                fun render() = repeat(20) { scene.renderFrame(time); time += 16_666_667L }
                fun placed(tag: String) = nodes(scene).filter { it.layoutInfo.isPlaced && it.config.getOrNull(SemanticsProperties.TestTag) == tag }
                try {
                    render()
                    facts.tryEmit(PlayerFact.Status("Playing")); facts.tryEmit(PlayerFact.Progress(842_000, 3_132_000))
                    facts.tryEmit(PlayerFact.ControlFailed(PlaybackControl.Seek))
                    render()
                    assertTrue(showsNotice(scene), "$name: the refused skip is said")
                    val pill = placed(PlayerNoticeTag).single().boundsInRoot
                    val others = nodes(scene).filter { it.layoutInfo.isPlaced && label(it) in setOf("Play", "Pause", "A Movie", "2026") }
                    assertTrue(others.size >= 3, "$name: the controls are up: ${others.map(::label)}")
                    for (other in others) assertFalse(pill.overlaps(other.boundsInRoot), "$name: the notice at $pill covers ${label(other)} at ${other.boundsInRoot}")
                    failure = PlaybackFailure.Failed
                    render()
                    assertFalse(showsNotice(scene), "$name: the failure page says it now")
                } finally { scene.close() }
            }
    }

    private fun showsNotice(scene: ImageComposeScene) = nodes(scene).any { text(it) == seekErrorCopy }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun label(node: SemanticsNode) = text(node).ifEmpty { node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty() }
}
