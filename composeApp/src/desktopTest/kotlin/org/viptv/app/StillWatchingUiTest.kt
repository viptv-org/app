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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.flow.MutableSharedFlow
import org.viptv.app.components.UserInputRoot
import org.viptv.app.features.player.*
import org.viptv.app.features.sources.*
import org.viptv.app.player.PlayerFact
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class StillWatchingUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
    private val parent = MediaIdentity("private-show", "series", emptyList())
    private val still = "file://" + File("src/commonMain/composeResources/files/ui-preview/landscape.jpg").absolutePath
    private fun episode(number: Long) = Card(MediaIdentity("private-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        metadata = CardMetadata(runtime_minutes = 24), provider_id = "addon:7", title = "Wolf and the Merchant's Road $number", badges = emptyList(),
        parent_identity = parent, metadata_origin = origin, landscape = still)

    @Test fun threeAutoAdvancesWithoutInputAskAndTheFourthEpisodeDoesNotStart() {
        val player = Player(390, 844, phone = true)
        try {
            repeat(3) { player.endAndWait() }
            assertEquals(listOf(17L, 18L, 19L), player.playedNumbers())
            player.end(); player.seconds(12.0)
            assertTrue(player.hasText("Are you still watching Spice and Wolf?"))
            assertTrue(player.hasText("Up next · S1 E20 · Wolf and the Merchant's Road 20"))
            assertEquals(listOf(17L, 18L, 19L), player.playedNumbers(), "The next episode waits behind the prompt")
            assertFalse(player.nodes().any { player.text(it).startsWith("Next episode in") })
        } finally { player.close() }
    }

    @Test fun anInputBetweenEpisodesResetsTheCount() {
        val player = Player(844, 390, phone = true)
        try {
            repeat(2) { player.endAndWait() }
            player.press(420, 200)
            repeat(3) { player.endAndWait() }
            assertEquals(listOf(17L, 18L, 19L, 20L, 21L), player.playedNumbers())
            player.end(); player.seconds(12.0)
            assertTrue(player.hasText("Are you still watching Spice and Wolf?"))
        } finally { player.close() }
    }

    @Test fun aKeyPressResetsTheCountOnTv() {
        val player = Player(1920, 1080, television = true)
        try {
            repeat(2) { player.endAndWait() }
            player.key(Key.DirectionDown)
            repeat(3) { player.endAndWait() }
            assertEquals(5, player.played.size)
            player.end(); player.seconds(12.0)
            assertTrue(player.hasText("Continue watching"))
        } finally { player.close() }
    }

    @Test fun continueWatchingPlaysTheNextEpisodeAndStartsANewCount() {
        val player = Player(1280, 720)
        try {
            repeat(3) { player.endAndWait() }
            player.end(); player.seconds(12.0)
            player.click("Continue watching")
            assertEquals(listOf(17L, 18L, 19L, 20L), player.playedNumbers())
            repeat(3) { player.endAndWait() }
            assertEquals(7, player.played.size, "Continue counts as input")
            assertEquals(0, player.closed)
        } finally { player.close() }
    }

    @Test fun backToTheShowLeavesThePlayerWithoutPlaying() {
        val player = Player(390, 844, phone = true)
        try {
            repeat(3) { player.endAndWait() }
            player.end(); player.seconds(12.0)
            player.click("Back to the show")
            assertEquals(1, player.closed); assertEquals(3, player.played.size)
        } finally { player.close() }
    }

    @Test fun offNeverAsks() {
        val player = Player(390, 844, phone = true, episodes = 0)
        try {
            player.clock += 4 * 60 * 60_000L
            repeat(6) { player.endAndWait() }
            assertEquals(6, player.played.size)
            assertFalse(player.hasText("Continue watching"))
        } finally { player.close() }
    }

    @Test fun ninetyMinutesWithoutInputAsksBeforeTheEpisodeLimit() {
        val player = Player(1920, 1080, television = true, episodes = 5)
        try {
            player.endAndWait()
            player.clock += StillWatchingIdleMillis
            player.end(); player.seconds(12.0)
            assertEquals(1, player.played.size)
            assertTrue(player.hasText("Are you still watching Spice and Wolf?"))
        } finally { player.close() }
    }

    @Test fun tvPromptFocusesContinueAndBackLeavesThePlayer() {
        val player = Player(1920, 1080, television = true, density = 2f)
        try {
            repeat(3) { player.endAndWait() }
            player.end(); player.seconds(12.0)
            assertTrue(player.focused("Continue watching"), "Continue watching takes focus")
            player.key(Key.DirectionCenter)
            assertEquals(4, player.played.size)
            repeat(3) { player.endAndWait() }
            player.end(); player.seconds(12.0)
            player.key(Key.Escape)
            assertEquals(1, player.closed); assertEquals(7, player.played.size)
        } finally { player.close() }
    }

    @Test fun aManualStartResetsTheCountAndARetryOfTheSameEpisodeKeepsIt() {
        var now = 0L
        val tracker = StillWatching { now }
        tracker.playing(episode(1))
        tracker.autoAdvanced(episode(2)); tracker.playing(episode(2))
        tracker.autoAdvanced(episode(3)); tracker.playing(episode(3)); tracker.playing(episode(3))
        assertFalse(tracker.asks(3)); assertTrue(tracker.asks(2))
        tracker.playing(episode(9))
        assertFalse(tracker.asks(2), "Starting another episode by hand is input")
        now += StillWatchingIdleMillis - 1; assertFalse(tracker.asks(3))
        now += 1; assertTrue(tracker.asks(3)); assertFalse(tracker.asks(0))
    }

    @Test fun aKeyInsideTheSourcePickerAfterAnAutoplayResetsTheCount() {
        val tracker = StillWatching { 0L }
        tracker.playing(episode(16))
        (17L..19L).forEach { tracker.autoAdvanced(episode(it)); tracker.playing(episode(it)) }
        assertTrue(tracker.asks(3))
        val source = SourceCandidate("tv", "addon:fixture", "Torrentio 4K", quality_height = 2160,
            presentation = SourcePresentation(provider_name = "Fixture Group"))
        val scene = ImageComposeScene(1920, 1080, Density(2f)) { ViptvTheme(television = true) {
            UserInputRoot(tracker::input) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvSourcesScreen(episode(20), listOf(source), false, null, {}, {}, info = mapOf("tv" to TvSourceInfo("4K")))
            } }
        } }
        try {
            repeat(60) { scene.render(it * 16_666_667L).close() }
            assertTrue(tracker.asks(3), "Opening the picker is not input")
            scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
            assertFalse(tracker.asks(3), "A key inside the picker's popup window is input")
        } finally { scene.close() }
    }

    @Test fun everyPlayerAndSourceOverlayReportsInput() {
        val roots = listOf("features/player", "features/sources").map { File("src/commonMain/kotlin/org/viptv/app/$it") }
        val shared = listOf("components/PopoverMenu.kt", "components/SearchableSelect.kt", "features/settings/PhonePreferenceDialog.kt")
            .map { File("src/commonMain/kotlin/org/viptv/app/$it") }
        val files = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() } + shared
        assertTrue(files.size > 20)
        val raw = Regex("(?<![A-Za-z.])(Popup|Dialog)\\(")
        val material = Regex("(?<![A-Za-z.])(DropdownMenu|AlertDialog|ModalBottomSheet)\\(")
        files.forEach { file ->
            val text = file.readText()
            assertNull(raw.find(text), "${file.name} opens a window the input root can't see: use InputPopup or InputDialog")
            assertEquals(material.findAll(text).count(), Regex("reportsUserInput\\(\\)").findAll(text).count(),
                "${file.name}: each DropdownMenu or AlertDialog needs modifier = Modifier.reportsUserInput()")
        }
    }

    @Test fun rendersThePromptOnEveryLayout() {
        val dir = System.getenv("VIPTV_STILL_WATCHING_CAPTURE_DIR") ?: return
        listOf(Triple("phone-portrait", 390 to 844, false), Triple("phone-landscape", 844 to 390, false),
            Triple("desktop-1280", 1280 to 800, false), Triple("desktop-1440", 1440 to 900, false), Triple("tv-1920", 1920 to 1080, true)).forEach { (name, size, tv) ->
            listOf("before" to null, "after" to 3).forEach { (state, episodes) ->
                val player = Player(size.first, size.second, phone = name.startsWith("phone"), television = tv, density = if (tv) 2f else 1f,
                    episodes = episodes ?: 0, tracked = episodes != null)
                try {
                    repeat(3) { player.endAndWait() }
                    player.end(); player.seconds(if (episodes == null) 3.0 else 1.0)
                    player.capture(File(dir, "$state-$name.png"))
                } finally { player.close() }
            }
        }
    }

    private inner class Player(val width: Int, val height: Int, phone: Boolean = false, television: Boolean = false,
        episodes: Int = StillWatchingDefaultEpisodes, density: Float = 1f, tracked: Boolean = true) {
        var clock = 0L
        val tracker = StillWatching { clock }
        val played = mutableListOf<Card>()
        var closed = 0
        private var title by mutableStateOf(episode(16))
        private val facts = MutableSharedFlow<PlayerFact>(extraBufferCapacity = 16)
        private var time = 0L
        val scene = ImageComposeScene(width, height, Density(density)) { ViptvTheme(television = television) {
            val current = title
            SideEffect { tracker.playing(current) }
            val next = episode(current.identity.episode!!.episode + 1)
            UserInputRoot(tracker::input) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                PlayerScreen(null, true, {}, {}, { closed++ }, title = current.copy(title = "Spice and Wolf",
                    subtitle = "S1 E${current.identity.episode!!.episode} · ${current.title}"), phone = phone, television = television,
                    canvasColor = Color.Transparent, externalFacts = facts, previewFrame = still,
                    tvExtras = TvPlaybackExtras(episodes = listOf(current), nextEpisode = next),
                    playEpisode = { played += it; title = it }, playbackKey = current.identity.id, controlInsets = WindowInsets(0, 0, 0, 0),
                    autoplayNext = true, stillWatching = tracker.takeIf { tracked }, stillWatchingEpisodes = episodes, show = "Spice and Wolf")
            } }
        } }
        init { frames() }
        fun playedNumbers() = played.map { it.identity.episode!!.episode }
        fun frames() = repeat(4) { time += 66_666_668L; scene.renderSettlingFrame(time, it, 4) }
        fun seconds(value: Double) {
            time += (value * 1_000_000_000).toLong()
            repeat(2) { time += 1_000_000; scene.renderSettlingFrame(time, it, 2) }
            frames()
        }
        fun end() { facts(PlayerFact.Status("Playing"), PlayerFact.Status("Ended")) }
        fun endAndWait() { val before = played.size; end(); seconds(10.5); assertEquals(before + 1, played.size, "Autoplay advanced"); frames() }
        fun facts(vararg values: PlayerFact) { values.forEach { assertTrue(facts.tryEmit(it)); frames() } }
        fun press(x: Int, y: Int) {
            scene.sendPointerEvent(PointerEventType.Press, Offset(x.toFloat(), y.toFloat()))
            scene.sendPointerEvent(PointerEventType.Release, Offset(x.toFloat(), y.toFloat())); frames()
        }
        fun key(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)); frames()
        }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun hasText(value: String) = nodes().any { text(it) == value }
        private fun action(value: String) = nodes().single { node ->
            (text(node) == value || node.children.any { text(it) == value }) && node.config.contains(SemanticsActions.OnClick) }
        fun click(value: String) {
            time = maxOf(time, scene.clickWhenReady(what = "a clickable '$value'", from = time / FRAME_NANOS) {
                nodes().firstOrNull { node -> (text(node) == value || node.children.any { text(it) == value }) && node.config.contains(SemanticsActions.OnClick) }
            } * FRAME_NANOS)
            frames()
        }
        fun focused(value: String) = action(value).config.getOrNull(SemanticsProperties.Focused) == true
        fun capture(file: File) {
            file.parentFile.mkdirs()
            scene.render(time).use { image -> image.encodeToData()!!.use { file.writeBytes(it.bytes) } }
        }
        fun close() = scene.close()
    }
}
