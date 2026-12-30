package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.features.player.ExternalScreenSubtitleRow
import org.viptv.app.features.player.ExternalScreenSubtitles
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.player.AIRPLAY_DROP_MILLIS
import org.viptv.app.player.AirPlayPhase
import org.viptv.app.player.FakePage
import org.viptv.app.player.FakeSafari
import org.viptv.app.player.LocalPlayerAirPlay
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackSurface
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.player.PlayerAirPlay
import org.viptv.app.player.PlayerFact
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import java.io.File
import kotlin.test.*

private const val PlayingOnTv = "Playing on TV"

@OptIn(ExperimentalComposeUiApi::class)
class AirPlayButtonUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32))
    private val parent = MediaIdentity("private-show", "series", emptyList())
    private fun episode(number: Long) = Card(MediaIdentity("private-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        metadata = CardMetadata(runtime_minutes = 52), provider_id = "addon:7", title = "The Long Road Home", badges = emptyList(),
        parent_identity = parent, metadata_origin = origin)

    private fun film(id: String) = PlaybackInput(id, "https://media.example.test/$id.m3u8", positionMillis = 842_000, durationMillis = 3_132_000)

    private val playlistSubtitle = PlaybackTrack(0, "Full Subtitles", false, "en", name = "Full Subtitles")
    private val pageSubtitle = PlaybackTrack(Int.MIN_VALUE, "eng · Example subtitles", false, "en")
    private fun chosen(subtitle: PlaybackTrack) =
        PlayerFact.Tracks(PlaybackTracks(subtitles = listOf(playlistSubtitle, pageSubtitle).map { it.copy(selected = it.id == subtitle.id) }))

    private fun scene(width: Int, height: Int, available: Boolean, active: Boolean = false, failed: Boolean = false,
        subtitle: PlaybackTrack = playlistSubtitle): Pair<ImageComposeScene, PlayerAirPlay> {
        val safari = FakeSafari()
        val airPlay = PlayerAirPlay { safari.clock }
        airPlay.available = available
        if (active || failed) FakePage(safari, airPlay).apply {
            safari.nativePlays = !failed
            show(film("film"))
            safari.settle()
            pickTv()
            safari.settle()
        }
        assertEquals(active, airPlay.active)
        val scene = player(width, height, airPlay, MutableStateFlow(chosen(subtitle)))
        var time = 0L
        repeat(20) { scene.renderFrame(time); time += 16_666_667L }
        return scene to airPlay
    }

    private fun player(width: Int, height: Int, airPlay: PlayerAirPlay, facts: Flow<PlayerFact>) =
        uiScene(width, height) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                CompositionLocalProvider(LocalPlayerAirPlay provides airPlay) {
                    PlayerScreen(null, true, {}, {}, {}, title = episode(24), phone = false, canvasColor = Palette.background,
                        preview = PlayerFact.Progress(842_000, 3_132_000), externalFacts = facts, chooseSources = {},
                        tvExtras = TvPlaybackExtras(episodes = listOf(episode(24), episode(25)), nextEpisode = episode(25)),
                        playEpisode = {}, toggleFullscreen = {}, togglePictureInPicture = {}, controlInsets = WindowInsets(0, 0, 0, 0))
                }
            }
        } }

    private fun controls(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        .filter { it.config.contains(SemanticsActions.OnClick) }
    private fun airPlayControl(scene: ImageComposeScene) = controls(scene).firstOrNull {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("AirPlay") == true
    }

    @Test fun theAirPlayButtonSitsInThePlayerControlsOnWideAndNarrowWindows() {
        for ((width, height) in listOf(1280 to 720, 390 to 844)) {
            val (scene, airPlay) = scene(width, height, available = true)
            try {
                val node = assertNotNull(airPlayControl(scene), "$width×$height: no AirPlay button in the player controls")
                val bounds = node.boundsInRoot
                assertTrue(bounds.left >= -1f && bounds.right <= width + 1f && bounds.top >= -1f && bounds.bottom <= height + 1f,
                    "$width×$height: the AirPlay button at $bounds leaves the window")
                assertTrue(bounds.width >= 40f && bounds.height >= 40f, "$width×$height: the AirPlay target is ${bounds.width}×${bounds.height}")
                var picked = 0
                val page = FakePage(FakeSafari(), airPlay)
                page.show(film("picked"))
                page.element!!.onRoute = { if (it) picked++ }
                node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                page.safari.settle()
                assertEquals(1, picked, "$width×$height: pressing the button opens the picker")
            } finally { scene.close() }
        }
    }

    @Test fun theAirPlayButtonIsHiddenUntilATargetIsAvailable() {
        val (scene, _) = scene(1280, 720, available = false)
        try { assertNull(airPlayControl(scene), "an unavailable AirPlay target draws no button") } finally { scene.close() }
    }

    @Test fun theFailureNoticeUsesTheExistingPlayerNotice() {
        val (scene, _) = scene(1280, 720, available = true, failed = true)
        try {
            val texts = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            assertTrue(texts.any { it.contains("Couldn't play on the TV. Playing here.") }, "the failure notice appears in the player pill; saw $texts")
        } finally { scene.close() }
    }

    @Test fun onlyTheWindowWithATvShowsAButtonAndThereIsOne() {
        for ((width, height) in listOf(1280 to 720, 390 to 844)) {
            val (scene, _) = scene(width, height, available = true)
            try {
                assertEquals(1, controls(scene).count { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("AirPlay") == true }, "$width×$height")
            } finally { scene.close() }
        }
    }

    @Test fun onANarrowWindowTheButtonLeavesTheOtherControlsTheirRoom() {
        fun others(available: Boolean): List<Pair<String, Float>> {
            val (scene, _) = scene(390, 844, available)
            return try {
                controls(scene).filter { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("AirPlay") != true }.map {
                    val label = it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                        ?: it.config.getOrNull(SemanticsProperties.Text)?.joinToString { text -> text.text }.orEmpty()
                    label to it.boundsInRoot.width
                }
            } finally { scene.close() }
        }
        val without = others(available = false)
        assertTrue(without.size > 8, "the narrow player draws its controls; saw $without")
        assertEquals(without, others(available = true))
    }

    @Test fun theButtonShowsThatATvPlaysWhateverTheAccentColour() {
        for ((width, height) in listOf(1280 to 720, 390 to 844)) {
            fun besideTheGlyph(active: Boolean): Int {
                val (scene, _) = scene(width, height, available = true, active = active)
                return try {
                    val node = assertNotNull(airPlayControl(scene))
                    assertEquals(active, node.config.getOrNull(SemanticsProperties.Selected))
                    scene.render(1_000_000_000L).use { image ->
                        Bitmap.makeFromImage(image).use { it.getColor(node.boundsInRoot.center.x.toInt(), node.boundsInRoot.top.toInt() + 4) }
                    }
                } finally { scene.close() }
            }
            assertNotEquals(besideTheGlyph(active = false), besideTheGlyph(active = true), "$width×$height: no disc behind the active button")
        }
    }

    @Test fun thePlayerSaysThatTheTvPlaysOnlyWhileItDoes() {
        for ((width, height, inHeader) in listOf(Triple(1280, 720, false), Triple(390, 844, false), Triple(390, 320, true))) {
            val window = "$width×$height"
            val safari = FakeSafari()
            val airPlay = PlayerAirPlay { safari.clock }
            airPlay.available = true
            val page = FakePage(safari, airPlay)
            page.show(film("film"))
            safari.settle()
            val facts = MutableStateFlow<PlayerFact>(chosen(playlistSubtitle))
            val scene = player(width, height, airPlay, facts)
            var time = 0L
            fun frames(count: Int) = repeat(count) { scene.renderFrame(time); time += 16_666_667L }
            fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            fun lines(text: String) = nodes().filter { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
                .map { it.boundsInRoot }
            fun assertBetweenTitleAndControls(line: Rect) {
                val title = lines("The Long Road Home").first()
                val controls = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag }.boundsInRoot
                assertTrue(line.top >= title.bottom && line.bottom <= controls.top && line.left >= 0 && line.right <= width,
                    "$window: $line, title $title, controls $controls")
                if (inHeader) assertEquals(title.left, line.left, "$window: under the title")
                else assertEquals(width / 2f, line.center.x, 20f, "$window: in the middle")
            }
            try {
                frames(20)
                assertEquals(emptyList(), lines(PlayingOnTv), "$window: before a TV is chosen")

                safari.tvTakesNative = false
                page.pickTv()
                safari.settle()
                assertEquals(AirPlayPhase.Starting, airPlay.phase)
                frames(1)
                assertEquals(emptyList(), lines(PlayingOnTv), "$window: while the TV starts")

                page.element!!.route(true)
                safari.settle()
                assertEquals(AirPlayPhase.OnTv, airPlay.phase)
                frames(2)
                assertBetweenTitleAndControls(lines(PlayingOnTv).single())
                assertEquals(emptyList(), lines(ExternalScreenSubtitles), "$window: the TV shows the playlist's subtitle")

                facts.value = chosen(pageSubtitle)
                frames(2)
                assertBetweenTitleAndControls(lines(ExternalScreenSubtitles).single())
                assertEquals(if (inHeader) 0 else 1, lines(PlayingOnTv).size, "$window: the header has room for one line")
                facts.value = chosen(playlistSubtitle)
                frames(2)
                assertEquals(emptyList(), lines(ExternalScreenSubtitles), window)
                assertEquals(1, lines(PlayingOnTv).size, window)

                page.leaveTv()
                safari.settle()
                safari.clock += AIRPLAY_DROP_MILLIS
                airPlay.tick(AIRPLAY_DROP_MILLIS)
                assertEquals(AirPlayPhase.Returning, airPlay.phase)
                frames(1)
                assertEquals(emptyList(), lines(PlayingOnTv), "$window: once the TV is gone")
            } finally { scene.close() }
        }
    }

    @Test fun theTrackPanelOffersOnlySubtitlesTheTvCanShow() {
        for (active in listOf(false, true)) {
            val (scene, _) = scene(1280, 720, available = true, active = active, subtitle = pageSubtitle)
            try {
                val open = controls(scene).first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Audio and subtitles") == true }
                open.config[SemanticsActions.OnClick].action!!()
                repeat(20) { scene.renderFrame(1_000_000_000L + it * 16_666_667L) }
                val texts = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                assertTrue("Off" in texts, "the panel is open; saw $texts")
                assertEquals(active, ExternalScreenSubtitleRow in texts, "on the TV: $active; saw $texts")
            } finally { scene.close() }
        }
    }

    @Test fun theElementOnTheTvOutlivesTitlesAndFailuresAndEndsWithThePlayer() {
        val safari = FakeSafari()
        var page: FakePage? = null
        var input by mutableStateOf<PlaybackInput?>(film("episode-24"))
        var title by mutableStateOf(episode(24))
        var failure by mutableStateOf<PlaybackFailure?>(null)
        var open by mutableStateOf(true)
        val surface: PlaybackSurface = { shown, _, _, _, _, _ ->
            val airPlay = LocalPlayerAirPlay.current!!
            DisposableEffect(shown.id) {
                val current = page?.also { assertSame(it.airPlay, airPlay) } ?: FakePage(safari, airPlay).also { page = it }
                current.show(shown, paused = false)
                onDispose { current.leave() }
            }
        }
        val scene = uiScene(1280, 720) { ViptvTheme {
            if (open) PlayerScreen(input, false, {}, {}, {}, title = title, phone = false, surface = surface, failure = failure, retry = {})
        } }
        var time = 0L
        fun render() = repeat(5) { scene.renderFrame(time); time += 16_666_667L; safari.settle() }
        try {
            render()
            val element = assertNotNull(page?.element, "the player shows its picture")
            page!!.pickTv()
            render()
            assertTrue(page!!.airPlay.active)

            input = null
            title = episode(25)
            render()
            assertNull(page!!.element, "between two episodes nothing is on the page")
            assertFalse(element.released)
            input = film("episode-25")
            render()
            assertSame(element, page!!.element)

            failure = PlaybackFailure.Failed
            render()
            assertNull(page!!.element, "the failure page covers the player")
            assertFalse(element.released)
            failure = null
            input = film("episode-25-again")
            render()
            assertSame(element, page!!.element)
            assertTrue(page!!.airPlay.active)

            open = false
            render()
            assertTrue(element.released, "closing the player ends it")
        } finally { scene.close() }
    }

    @Test fun capturesTheButtonAndActiveStateOnWideAndNarrowWindows() {
        val dir = System.getenv("VIPTV_AIRPLAY_CAPTURE_DIR")?.let(::File) ?: return
        dir.mkdirs()
        for ((label, size) in listOf("wide" to (1280 to 720), "narrow" to (390 to 844), "short" to (390 to 320))) {
            for ((state, subtitle) in listOf("available" to playlistSubtitle, "active" to playlistSubtitle, "active-page-subtitle" to pageSubtitle)) {
                val (scene, _) = scene(size.first, size.second, available = true, active = state != "available", subtitle = subtitle)
                try {
                    scene.render(1_000_000_000L).use { image ->
                        image.encodeToData()!!.use { data ->
                            File(dir, "airplay-$label-$state.png").writeBytes(data.bytes)
                        }
                    }
                } finally { scene.close() }
            }
        }
    }
}
