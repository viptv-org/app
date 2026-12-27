package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.player.FakePage
import org.viptv.app.player.FakeSafari
import org.viptv.app.player.LocalPlayerAirPlay
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackSurface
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

    private fun scene(width: Int, height: Int, available: Boolean, active: Boolean = false, failed: Boolean = false): Pair<ImageComposeScene, PlayerAirPlay> {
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
        val scene = uiScene(width, height) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                CompositionLocalProvider(LocalPlayerAirPlay provides airPlay) {
                    PlayerScreen(null, true, {}, {}, {}, title = episode(24), phone = false,
                        preview = PlayerFact.Progress(842_000, 3_132_000), chooseSources = {},
                        tvExtras = TvPlaybackExtras(episodes = listOf(episode(24), episode(25)), nextEpisode = episode(25)),
                        playEpisode = {}, toggleFullscreen = {}, togglePictureInPicture = {}, controlInsets = WindowInsets(0, 0, 0, 0))
                }
            }
        } }
        var time = 0L
        repeat(20) { scene.renderFrame(time); time += 16_666_667L }
        return scene to airPlay
    }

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
        for ((label, size) in listOf("wide" to (1280 to 720), "narrow" to (390 to 844))) {
            for (active in listOf(false, true)) {
                val (scene, _) = scene(size.first, size.second, available = true, active = active)
                try {
                    scene.render(1_000_000_000L).use { image ->
                        image.encodeToData()!!.use { data ->
                            File(dir, "airplay-$label-${if (active) "active" else "available"}.png").writeBytes(data.bytes)
                        }
                    }
                } finally { scene.close() }
            }
        }
    }
}
