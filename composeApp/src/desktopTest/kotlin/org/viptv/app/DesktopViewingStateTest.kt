package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Rule
import org.viptv.app.features.player.*
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class DesktopViewingStateTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val film = Card(MediaIdentity("film", "movie", emptyList()), provider_id = "addon:7", title = "Film", badges = emptyList())
    private fun episode(number: Long) = Card(MediaIdentity("show-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        provider_id = "addon:7", title = "Episode $number", badges = emptyList(), parent_identity = MediaIdentity("show", "series", emptyList()))
    private val source = SourceCandidate("stream", "addon:7", "Fixture")
    private val intro = TvSkipRange(60_000, 120_000, TvSkipKind.Intro)
    private val credits = TvSkipRange(1_700_000, 1_790_000, TvSkipKind.Credits)
    private val atTheCredits = arrayOf(PlayerFact.Status("Playing"), PlayerFact.Progress(1_750_000, LENGTH))

    private fun desktop(title: Card, check: Desktop.() -> Unit) {
        val desktop = Desktop(title)
        try { desktop.check() } finally { desktop.close() }
    }

    @Test fun theSameEpisodeOpenedAgainOffersTheNextOneAtItsCredits() = desktop(episode(1)) {
        facts(*atTheCredits)
        click("Watch credits")
        assertFalse(shows("Up next"))
        leave(); watch(episode(1))
        facts(*atTheCredits)
        assertTrue(shows("Up next"))
    }

    @Test fun theSameEpisodeStartedInTheMainWindowDuringTheSmallOneOffersTheNextOne() = desktop(episode(1)) {
        facts(*atTheCredits)
        click("Watch credits")
        open()
        watch(episode(1))
        assertNull(pip.playing)
        facts(*atTheCredits)
        assertTrue(shows("Up next"))
    }

    @Test fun aFinishedFilmOpenedAgainDoesNotStartAtItsEndPage() = desktop(film) {
        facts(PlayerFact.Status("Playing"), PlayerFact.Status("Ended"))
        assertTrue(shows(PlaybackEndReplayLabel))
        leave(); watch(film, frames = 1)
        assertFalse(shows(PlaybackEndReplayLabel))
        frames()
        assertFalse(shows(PlaybackEndReplayLabel))
    }

    @Test fun anotherViewingStartsWithItsSkipsAndThePictureAsTheyAlwaysStart() = desktop(episode(1)) {
        undoTheIntro()
        fill()
        leave(); watch(episode(1))
        assertTrue(shows("Fill video"))
        facts(PlayerFact.Status("Playing"), PlayerFact.Progress(61_000, LENGTH))
        assertTrue(shows(undoSkipLabel))
    }

    @Test fun movingToTheSmallWindowAndBackKeepsWhatTheViewerChose() = desktop(episode(1)) {
        undoTheIntro()
        fill()
        facts(*atTheCredits)
        click("Watch credits")
        fun keeps() {
            assertTrue(shows("Fit video"))
            facts(*atTheCredits)
            assertFalse(shows("Up next"))
            facts(PlayerFact.Progress(61_000, LENGTH))
            assertFalse(shows(undoSkipLabel))
        }
        open(); keeps()
        pip.openPlayer(); settle()
        assertNull(pip.playing)
        keeps()
    }

    private inner class Desktop(title: Card) {
        private val scope = TestScope()
        private val owner = DesktopPictureInPicture(scope.backgroundScope, ApplicationController(scope.backgroundScope.childScope()).also {
            it.mutable.value = ApplicationState(screen = Screen.Library, selectedProfile = "fixture", localMode = true)
        })
        private val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        private var time = 0L
        val pip = owner.pip
        private val scene = run {
            pip.main.show(title)
            uiScene(1600, 450) { ViptvTheme(pointer = true) {
                Row(Modifier.fillMaxSize().background(Color.Black)) {
                    Side(pip.main, Modifier.weight(1f))
                    pip.playing?.let { key(it) { Side(it, Modifier.weight(1f)) } }
                }
            } }
        }

        @Composable
        private fun Side(controller: ApplicationController, modifier: Modifier) = Box(modifier.fillMaxHeight()) {
            val state by controller.state.collectOwnState()
            val title = state.sourceTitle ?: return@Box
            val next = title.identity.episode?.let { episode(it.episode + 1) }
            if (state.screen == Screen.Player) owner.Shared(controller) {
                PlayerScreen(null, false, {}, {}, {}, title = title, canvasColor = Color.Transparent, externalFacts = facts,
                    tvExtras = TvPlaybackExtras(episodes = listOfNotNull(title, next), nextEpisode = next, skips = listOf(intro, credits), skipIntros = true),
                    playEpisode = {}, backChanged = {}, playbackKey = playerScreenKey(state.currentPlayback().key, null))
            }
        }

        private fun ApplicationController.show(title: Card) = updateState { it.copy(screen = Screen.Player, sourceTitle = title, playingSource = source) }

        init { frames() }

        fun watch(title: Card, frames: Int = FRAMES) { pip.main.show(title); frames(frames) }
        fun leave() { pip.main.updateState { it.copy(screen = Screen.Library) }; frames() }
        fun open() { owner.open!!(); settle(); assertNotSame(pip.main, assertNotNull(pip.playing)) }
        fun settle() { frames(); scope.advanceTimeBy(2_000); frames() }
        fun frames(count: Int = FRAMES) = repeat(count) { time += FRAME_NANOS; scope.runCurrent(); scene.renderFrame(time) }
        fun facts(vararg values: PlayerFact) { values.forEach { assertTrue(facts.tryEmit(it)); frames() } }
        fun fill() { click("Fill video"); assertTrue(shows("Fit video")) }

        fun undoTheIntro() {
            facts(PlayerFact.Status("Playing"), PlayerFact.Progress(59_500, LENGTH), PlayerFact.Progress(61_000, LENGTH))
            click(undoSkipLabel)
            facts(PlayerFact.Progress(61_000, LENGTH))
            assertFalse(shows(undoSkipLabel))
        }

        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun SemanticsNode.says(value: String) = config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true ||
            config.getOrNull(SemanticsProperties.ContentDescription)?.contains(value) == true
        fun shows(value: String) = nodes().any { it.says(value) }
        fun click(value: String) {
            time = maxOf(time, scene.clickWhenReady(what = "a clickable '$value'", from = time / FRAME_NANOS) {
                nodes().firstOrNull { it.says(value) && it.config.contains(SemanticsActions.OnClick) }
            } * FRAME_NANOS)
            frames()
        }
        fun close() { scene.close(); scope.runCurrent() }
    }

    private companion object { const val LENGTH = 1_800_000L; const val FRAMES = 20 }
}
