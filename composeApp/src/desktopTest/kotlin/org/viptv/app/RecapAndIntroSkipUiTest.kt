package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.features.player.*
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.playerScreenKey
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(180)
class RecapAndIntroSkipUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun recap(start: Long, end: Long) = TvSkipRange(start, end, TvSkipKind.Recap)
    private fun intro(start: Long, end: Long) = TvSkipRange(start, end, TvSkipKind.Intro)
    private val touching = listOf(recap(20_000, 50_000), intro(50_000, 140_000))

    @Test fun rangesThatTouchAreOneSkip() = skipsOnce(touching, to = 140_000)

    @Test fun rangesAMomentApartAreOneSkip() = skipsOnce(listOf(recap(17_195, 65_982), intro(66_532, 156_532)), to = 156_532)

    @Test fun rangesTwoAndAHalfSecondsApartAreOneSkip() = skipsOnce(listOf(recap(17_378, 47_932), intro(50_444, 140_444)), to = 140_444)

    @Test fun rangesThatOverlapAreOneSkip() = skipsOnce(listOf(recap(17_278, 129_110), intro(122_482, 212_482)), to = 212_482)

    @Test fun rangesThatOverlapALotAreOneSkip() = skipsOnce(listOf(recap(17_623, 97_623), intro(80_028, 170_028)), to = 170_028)

    @Test fun anIntroBeforeItsRecapIsOneSkip() =
        skipsOnce(listOf(intro(2_000, 92_076), recap(93_338, 281_180)), to = 281_180, notice = "Skipped intro and recap")

    @Test fun rangesThatEndTogetherAreOneSkip() = skipsOnce(listOf(recap(20_000, 140_000), intro(50_000, 140_000)), to = 140_000)

    @Test fun anIntroInsideItsRecapIsOneSkip() = skipsOnce(listOf(recap(20_000, 140_000), intro(50_000, 90_000)), to = 140_000)

    @Test fun rangesFarApartSkipOneByOne() = everywhere(listOf(listOf(18_000L, 234_000L), "Skipped intro")) {
        opens(listOf(recap(5_000, 18_000), intro(143_000, 234_000)))
        plays(4_500, 5_200)
        lands()
        plays(142_800, 143_200)
        listOf(seeks.map { it.positionMillis }, skipText())
    }

    @Test fun theSkipButtonPassesBothWithOnePress() = everywhere(
        listOf("Skip recap and intro", listOf(140_000L), null, null),
    ) {
        opens(touching, automatic = false)
        plays(19_500, 20_500)
        val label = skipText()
        press("Skip")
        val whileLoading = skipText()
        lands()
        listOf(label, seeks.map { it.positionMillis }, whileLoading, skipText())
    }

    @Test fun theSkipButtonNamesOnlyWhatIsLeft() = everywhere(listOf("Skip recap and intro", "Skip intro", "Skip intro", null)) {
        opens(listOf(recap(20_000, 50_000), intro(51_000, 140_000)), automatic = false)
        listOf(20_500L, 50_400L, 51_200L, 140_100L).map { plays(it); skipText() }
    }

    @Test fun undoReturnsToWhereTheSkipStartedAndPlaysBoth() = everywhere(listOf(140_000L, 20_000L)) {
        opens(touching)
        plays(19_500, 20_200)
        lands()
        plays(140_500)
        press("Undo")
        lands()
        plays(20_500, 49_900, 50_100, 51_000, 139_900)
        seeks.map { it.positionMillis }
    }

    @Test fun aRecapTheViewerGoesIntoPlaysAndItsIntroStillSkips() = everywhere(listOf(140_000L, "Skipped intro")) {
        opens(touching, at = 30_000)
        plays(30_500, 49_900)
        assertEquals(emptyList(), seeks.toList(), "$surface: the recap plays")
        plays(50_100)
        listOf(seeks.single().positionMillis, skipText())
    }

    @Test fun anIntroWithStoryOverItIsNotPartOfTheSkip() = everywhere(listOf(50_000L)) {
        opens(listOf(recap(20_000, 50_000), intro(50_000, 140_000).copy(mixed = true)))
        plays(19_500, 20_200)
        lands()
        plays(50_500, 52_000)
        seeks.map { it.positionMillis }
    }

    @Test fun theSkipButtonStopsAtAnIntroWithStoryOverIt() = everywhere(listOf("Skip recap", listOf(50_000L), "Skip intro")) {
        opens(listOf(recap(20_000, 50_000), intro(50_000, 140_000).copy(mixed = true)), automatic = false)
        plays(19_500, 20_500)
        val label = skipText()
        press("Skip")
        lands()
        listOf(label, seeks.map { it.positionMillis }, skipText())
    }

    @Test fun landingAMomentShortOfTheEndDoesNotSkipAgain() = everywhere(listOf(140_000L)) {
        opens(touching)
        plays(19_500, 20_200)
        plays(138_900, 139_500, 140_200)
        seeks.map { it.positionMillis }
    }

    private fun skipsOnce(ranges: List<TvSkipRange>, to: Long, notice: String = "Skipped recap and intro") =
        everywhere(listOf(listOf(PlayerCommand.Seek(to, automatic = true)), listOf(notice, notice))) {
            val start = ranges.first().startMillis
            val seen = mutableListOf<String?>()
            opens(ranges)
            plays(start - 400, start + 200)
            seen += skipText()
            lands()
            seen += skipText()
            plays(seeks.last().positionMillis + 400, seeks.last().positionMillis + 1_600)
            listOf(seeks.toList(), seen)
        }

    private fun everywhere(expected: Any?, steps: Watching.() -> Any?) =
        assertEquals(Surface.entries.associateWith { expected }, Surface.entries.associateWith { surface -> Watching(surface).use { it.steps() } })

    private enum class Surface(val width: Int, val height: Int) { Phone(844, 390), Desktop(1280, 800), Television(1920, 1080) }

    private class Watching(val surface: Surface) : AutoCloseable {
        val seeks = mutableListOf<PlayerCommand.Seek>()
        private val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        private var back: (() -> Unit)? = null
        private var time = 0L
        private val episode = Card(MediaIdentity("made-up-show:1:2", "series", emptyList(), EpisodeCoordinates("aired", 1, 2)),
            metadata = CardMetadata(runtime_minutes = 24), provider_id = "addon:7", title = "Episode 2", badges = emptyList())
        private lateinit var scene: androidx.compose.ui.ImageComposeScene

        fun opens(ranges: List<TvSkipRange>, at: Long = 0, automatic: Boolean = true) {
            val input = PlaybackInput("stream", "file:///episode.mkv", positionMillis = at, durationMillis = LENGTH)
            scene = uiScene(surface.width, surface.height) { ViptvTheme(television = surface == Surface.Television) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PlayerScreen(input, false, {}, {}, {}, episode, phone = surface == Surface.Phone, television = surface == Surface.Television,
                        canvasColor = Color.Transparent, externalFacts = facts, backChanged = { back = it }, tvExtras = TvPlaybackExtras(skips = ranges, skipIntros = automatic),
                        playbackKey = playerScreenKey("episode", null), controlInsets = WindowInsets(0, 0, 0, 0),
                        surface = { _, _, _, _, _, commands ->
                            LaunchedEffect(commands) { commands.collect { if (it is PlayerCommand.Seek) seeks += it } }
                        })
                }
            } }
            frames()
            assertTrue(facts.tryEmit(PlayerFact.Status("Playing")))
            frames()
            if (surface == Surface.Television) hideControls()
        }

        private fun hideControls() { assertNotNull(back)(); frames() }
        fun plays(vararg positions: Long) = positions.forEach { assertTrue(facts.tryEmit(PlayerFact.Progress(it, LENGTH))); frames() }
        fun lands() = plays(seeks.last().positionMillis)
        fun skipText() = nodes().map(::text).firstOrNull { it.startsWith("Skip") }
        fun press(start: String) {
            val button = nodes().first { node -> node.config.contains(SemanticsActions.OnClick) && flatten(node).any { text(it).startsWith(start) } }
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
        }

        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        private fun frames() = repeat(8) { time += FRAME_NANOS; scene.renderFrame(time) }
        override fun close() = scene.close()
    }

    private companion object { const val LENGTH = 1_422_097L }
}
