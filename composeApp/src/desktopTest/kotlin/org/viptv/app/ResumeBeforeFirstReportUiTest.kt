package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.features.player.*
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.playerScreenKey
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class ResumeBeforeFirstReportUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun skipTimesThatBeatTheFirstReportLeaveASavedPlaceAlone() = everywhere(emptyList()) {
        opens(105_193)
        skipTimesArrive()
        reports(105_600)
    }

    @Test fun aPlaceFarIntoTheEpisodeIsLeftAloneToo() = everywhere(emptyList()) {
        opens(681_796)
        skipTimesArrive()
        reports(682_200)
    }

    @Test fun aStreamReopenedBeforeItPlayedKeepsItsPlace() = everywhere(emptyList()) {
        opens(105_193)
        closes()
        opens(105_193)
        skipTimesArrive()
        reports(105_600)
    }

    @Test fun aPlayerThatReportsZeroBeforeItReachesItsPlaceIsLeftAlone() = everywhere(emptyList()) {
        opens(105_193)
        skipTimesArrive()
        reports(0)
        reports(105_600)
    }

    @Test fun aNewEpisodeStillSkipsAnIntroAtItsStart() = everywhere(listOf(PlayerCommand.Seek(INTRO_END, automatic = true))) {
        opens(0)
        skipTimesArrive()
        reports(400)
    }

    @Test fun tenSecondsForwardBeforeTheFirstReportCountsFromTheSavedPlace() =
        everywhere(listOf(PlayerCommand.Seek(115_193)), listOf(Surface.Phone, Surface.Desktop)) {
            opens(105_193)
            forward()
        }

    private fun everywhere(expected: List<PlayerCommand>, surfaces: List<Surface> = Surface.entries, steps: Opening.() -> Unit) =
        assertEquals(surfaces.associateWith { expected }, surfaces.associateWith { surface -> Opening(surface).use { it.steps(); it.seeks.toList() } })

    private enum class Surface(val width: Int, val height: Int) { Phone(844, 390), Desktop(1280, 800), Television(1920, 1080) }

    private class Opening(private val surface: Surface) : AutoCloseable {
        val seeks = mutableListOf<PlayerCommand>()
        private val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        private var input by mutableStateOf<PlaybackInput?>(null)
        private var skips by mutableStateOf(emptyList<TvSkipRange>())
        private var time = 0L
        private val episode = Card(MediaIdentity("made-up-show:1:2", "series", emptyList(), EpisodeCoordinates("aired", 1, 2)),
            metadata = CardMetadata(runtime_minutes = 24), provider_id = "addon:7", title = "Episode 2", badges = emptyList())
        private val scene = uiScene(surface.width, surface.height) { ViptvTheme(television = surface == Surface.Television) {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                PlayerScreen(input, false, {}, {}, {}, episode, phone = surface == Surface.Phone, television = surface == Surface.Television,
                    canvasColor = Color.Transparent, externalFacts = facts, tvExtras = TvPlaybackExtras(skips = skips, skipIntros = true),
                    playbackKey = playerScreenKey("episode", null), controlInsets = WindowInsets(0, 0, 0, 0),
                    surface = { _, _, _, _, _, commands ->
                        LaunchedEffect(commands) { commands.collect { if (it is PlayerCommand.Seek) seeks += it } }
                    })
            }
        } }

        init { frames() }

        fun opens(place: Long) {
            input = PlaybackInput("stream", "file:///episode.mkv", positionMillis = place, durationMillis = LENGTH)
            frames()
        }

        fun closes() { input = null; skips = emptyList(); frames() }
        fun skipTimesArrive() { skips = listOf(TvSkipRange(0, INTRO_END, TvSkipKind.Intro)); frames() }
        fun reports(position: Long) { assertTrue(facts.tryEmit(PlayerFact.Progress(position, LENGTH))); frames() }
        fun forward() {
            val button = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }.first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Forward 10 seconds") == true && it.config.contains(SemanticsActions.OnClick)
            }
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
        }

        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun frames() = repeat(16) { time += FRAME_NANOS; scene.renderFrame(time) }
        override fun close() = scene.close()
    }
}

private const val LENGTH = 1_422_097L
private const val INTRO_END = 90_000L
