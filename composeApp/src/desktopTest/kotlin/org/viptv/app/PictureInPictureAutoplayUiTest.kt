package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.flow.MutableSharedFlow
import org.viptv.app.components.UserInputRoot
import org.viptv.app.features.player.*
import org.viptv.app.player.PictureInPictureWindow
import org.viptv.app.player.PlayerFact
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import org.junit.After
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PictureInPictureAutoplayUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
    private val parent = MediaIdentity("private-show", "series", emptyList())
    private val still = "file://" + File("src/commonMain/composeResources/files/ui-preview/landscape.jpg").absolutePath
    private fun episode(number: Long) = Card(MediaIdentity("private-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        metadata = CardMetadata(runtime_minutes = 24), provider_id = "addon:7", title = "Episode $number", badges = emptyList(),
        parent_identity = parent, metadata_origin = origin, landscape = still)
    private val credits = listOf(TvSkipRange(1_700_000, 1_790_000, TvSkipKind.Credits))

    @After fun leaveTheWindow() { PictureInPictureWindow.set(false) }

    @Test fun autoplayStartsTheNextEpisodeInTheWindowWithoutDrawingThePanel() {
        val player = Player(autoplay = true)
        try {
            player.window(true)
            player.end(); player.seconds(1.0)
            assertFalse(player.hasText("Up next"), "The window shows only the video")
            assertTrue(player.played.isEmpty())
            player.seconds(2.5)
            assertEquals(listOf(17L), player.playedNumbers(), "The countdown keeps running in the window")
            player.end(); player.seconds(3.5)
            assertEquals(listOf(17L, 18L), player.playedNumbers(), "The next end advances again")
        } finally { player.close() }
    }

    @Test fun autoplayAtTheCreditsAdvancesInTheWindow() {
        val player = Player(autoplay = true, skips = credits)
        try {
            player.window(true)
            player.facts(PlayerFact.Status("Playing"), PlayerFact.Progress(1_700_500, 1_800_000))
            player.seconds(3.5)
            assertEquals(listOf(17L), player.playedNumbers())
        } finally { player.close() }
    }

    @Test fun autoplayOffPlaysNothingAndExpandingShowsThePanel() {
        val player = Player(autoplay = false)
        try {
            player.window(true)
            player.end(); player.seconds(12.0)
            assertTrue(player.played.isEmpty(), "Autoplay off plays nothing in the window")
            player.window(false)
            assertTrue(player.hasText("Up next")); assertTrue(player.hasText("Next episode"))
            assertFalse(player.nodes().any { player.text(it).startsWith("Next episode in") })
        } finally { player.close() }
    }

    @Test fun expandingDuringTheCountdownKeepsTheTimeLeft() {
        val player = Player(autoplay = true)
        try {
            player.window(true)
            player.end(); player.seconds(1.2)
            player.window(false)
            val counting = player.nodes().map(player::text).filter { it.startsWith("Next episode in ") }
            assertEquals(1, counting.size, "The panel counts down after expanding")
            assertNotEquals("Next episode in 3", counting.single(), "Expanding doesn't restart the countdown")
            player.seconds(1.0)
            assertEquals(listOf(17L), player.playedNumbers())
        } finally { player.close() }
    }

    @Test fun theStillWatchingCapStopsInTheWindowAndAsksAfterExpanding() {
        val player = Player(autoplay = true)
        try {
            player.window(true)
            repeat(3) { player.end(); player.seconds(3.5) }
            assertEquals(listOf(17L, 18L, 19L), player.playedNumbers())
            player.end(); player.seconds(12.0)
            assertEquals(listOf(17L, 18L, 19L), player.playedNumbers(), "The cap holds in the window")
            assertFalse(player.hasText("Are you still watching Spice and Wolf?"), "The window draws no prompt")
            player.window(false)
            assertTrue(player.hasText("Are you still watching Spice and Wolf?"))
            player.click("Continue watching")
            assertEquals(listOf(17L, 18L, 19L, 20L), player.playedNumbers())
        } finally { player.close() }
    }

    @Test fun pausingAtTheCreditsCancelsTheCountdown() {
        val player = Player(autoplay = true, skips = credits)
        try {
            player.window(true)
            player.facts(PlayerFact.Status("Playing"), PlayerFact.Progress(1_700_500, 1_800_000))
            player.seconds(1.0)
            player.paused = true; player.frames()
            player.seconds(5.0)
            assertTrue(player.played.isEmpty(), "Pausing from the window cancels")
            player.window(false)
            assertTrue(player.hasText("Next episode")); assertFalse(player.nodes().any { player.text(it).startsWith("Next episode in") })
        } finally { player.close() }
    }

    @Test fun fullScreenStillCountsDownOnThePanel() {
        val player = Player(autoplay = true)
        try {
            player.end(); player.frames()
            assertTrue(player.hasText("Next episode in 3"))
            player.seconds(3.5)
            assertEquals(listOf(17L), player.playedNumbers())
        } finally { player.close() }
    }

    @Test fun theWindowOffersNextWhileANextEpisodeIsKnown() {
        val player = Player(autoplay = false)
        try {
            val offer = assertNotNull(PictureInPictureWindow.next.value, "A known next episode offers the window action")
            offer(); player.frames()
            assertEquals(listOf(17L), player.playedNumbers(), "The window action is the Next control")
            player.close()
            assertNull(PictureInPictureWindow.next.value, "Leaving the player withdraws it")
        } finally { player.close() }
    }

    @Test fun upNextOpensAtTheCreditsAndClosesOnASeekBackBefore() {
        val player = Player(autoplay = false, skips = credits)
        try {
            player.facts(PlayerFact.Status("Playing"), PlayerFact.Progress(600_000, 1_800_000))
            assertFalse(PictureInPictureWindow.upNext.value)
            player.facts(PlayerFact.Progress(1_700_500, 1_800_000))
            assertTrue(PictureInPictureWindow.upNext.value, "The credits open up next")
            player.facts(PlayerFact.Progress(1_600_000, 1_800_000))
            assertFalse(PictureInPictureWindow.upNext.value, "A seek back before the credits closes it")
        } finally { player.close() }
    }

    @Test fun cancellingUpNextClosesIt() {
        val player = Player(autoplay = false, skips = credits)
        try {
            player.facts(PlayerFact.Status("Playing"), PlayerFact.Progress(1_700_500, 1_800_000))
            assertTrue(PictureInPictureWindow.upNext.value)
            player.click("Watch credits")
            assertFalse(PictureInPictureWindow.upNext.value)
        } finally { player.close() }
    }

    @Test fun startingTheNextEpisodeClosesUpNext() {
        val player = Player(autoplay = false, skips = credits)
        try {
            player.facts(PlayerFact.Status("Playing"), PlayerFact.Progress(1_700_500, 1_800_000))
            assertTrue(PictureInPictureWindow.upNext.value)
            assertNotNull(PictureInPictureWindow.next.value)()
            player.frames()
            assertEquals(listOf(17L), player.playedNumbers())
            assertFalse(PictureInPictureWindow.upNext.value)
            assertNotNull(PictureInPictureWindow.next.value, "The new episode offers its own next")
        } finally { player.close() }
    }

    private inner class Player(autoplay: Boolean, skips: List<TvSkipRange> = emptyList()) {
        var clock = 0L
        val tracker = StillWatching { clock }
        val played = mutableListOf<Card>()
        var paused by mutableStateOf(false)
        private var title by mutableStateOf(episode(16))
        private val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        private var time = 0L
        private var closed = false
        val scene = ImageComposeScene(390, 844, Density(1f)) { ViptvTheme {
            val current = title
            SideEffect { tracker.playing(current) }
            val next = episode(current.identity.episode!!.episode + 1)
            UserInputRoot(tracker::input) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                PlayerScreen(null, paused, {}, {}, {}, title = current.copy(title = "Spice and Wolf",
                    subtitle = "S1 E${current.identity.episode.episode} · ${current.title}"), phone = true,
                    canvasColor = Color.Transparent, externalFacts = facts, previewFrame = still,
                    tvExtras = TvPlaybackExtras(episodes = listOf(current), nextEpisode = next, skips = skips),
                    playEpisode = { played += it; title = it }, playbackKey = current.identity.id, controlInsets = WindowInsets(0, 0, 0, 0),
                    autoplayNext = autoplay, stillWatching = tracker, stillWatchingEpisodes = StillWatchingDefaultEpisodes, show = "Spice and Wolf")
            } }
        } }
        init { frames() }
        fun playedNumbers() = played.map { it.identity.episode!!.episode }
        fun window(active: Boolean) { PictureInPictureWindow.set(active); frames() }
        fun frames() = repeat(4) { time += 66_666_668L; scene.renderSettlingFrame(time, it, 4) }
        fun seconds(value: Double) {
            time += (value * 1_000_000_000).toLong()
            repeat(2) { time += 1_000_000; scene.renderSettlingFrame(time, it, 2) }
            frames()
        }
        fun end() { facts(PlayerFact.Status("Playing"), PlayerFact.Status("Ended")) }
        fun facts(vararg values: PlayerFact) { values.forEach { assertTrue(facts.tryEmit(it)); frames() } }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun hasText(value: String) = nodes().any { text(it) == value }
        fun click(value: String) {
            time = maxOf(time, scene.clickWhenReady(what = "a clickable '$value'", from = time / FRAME_NANOS) {
                nodes().firstOrNull { node -> (text(node) == value || node.children.any { text(it) == value }) && node.config.contains(SemanticsActions.OnClick) }
            } * FRAME_NANOS)
            frames()
        }
        fun close() { if (!closed) { closed = true; scene.close() } }
    }
}
