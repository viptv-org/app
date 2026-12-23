@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Airplay
import com.composables.icons.lucide.Lucide
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.features.player.*
import org.viptv.app.player.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import kotlin.test.*

private const val CaptureDirectory = "VIPTV_PICTURE_IN_PICTURE_CAPTURE_DIR"

class SystemPictureInPictureUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val sizes = listOf("phone-390x844" to (390 to 844), "phone-landscape-844x390" to (844 to 390), "phone-short-568x320" to (568 to 320),
        "ipad-1180x820" to (1180 to 820), "ipad-portrait-820x1180" to (820 to 1180))
    private val show = MediaIdentity("show", "series", emptyList())
    private fun episode(number: Long) = Card(MediaIdentity("show-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        metadata = CardMetadata(runtime_minutes = 52), provider_id = "addon:7", title = "Harbour Lights", badges = emptyList(), parent_identity = show)
    private val embedded = PlaybackTrack(0, "Full Subtitles", false, "en", name = "Full Subtitles")
    private val provider = PlaybackTrack(Int.MIN_VALUE, "eng · Example subtitles", false, "en")
    private fun tracks(selected: PlaybackTrack?) = PlayerFact.Tracks(PlaybackTracks(subtitles = listOf(embedded, provider).map { it.copy(selected = it.id == selected?.id) }))

    private inner class Player(val width: Int, val height: Int, supported: Boolean, density: Float) : AutoCloseable {
        val window = FakePictureWindow()
        val picture = PlayerPicture(window.takeIf { supported }, playing = { true })
        val signal = FakeExternalSignal()
        val subtitles = MutableStateFlow<PlayerFact>(tracks(embedded))
        var failure by mutableStateOf<PlaybackFailure?>(null)
        private val search = FakeReceiverSearch()
        private val picker = ExternalScreenPicker(search) { _, opacity, modifier ->
            Box(modifier.graphicsLayer { alpha = opacity() }, Alignment.Center) { Icon(Lucide.Airplay, "AirPlay", Modifier.size(20.dp), tint = Palette.text) }
        }
        private var millis = 0L
        val scene = ImageComposeScene((width * density).toInt(), (height * density).toInt(), Density(density)) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                PlayerScreen(null, false, {}, {}, {}, title = episode(1), phone = false, canvasColor = Palette.background, chooseSources = {}, playEpisode = {},
                    tvExtras = TvPlaybackExtras(episodes = (1L..4L).map(::episode), nextEpisode = episode(2)), failure = failure,
                    externalScreen = picture.screen, screenPicker = picker, picture = picture,
                    externalFacts = merge(flowOf(PlayerFact.Progress(842_000, 3_132_000), PlayerFact.Status("Playing")), subtitles))
            }
        } }

        init {
            picture.open(signal) { }
            picture.sourceReady()
            search.find(true)
        }

        fun frame() { scene.render(millis * 1_000_000L).close(); millis += 16 }
        suspend fun advance(by: Long) { val target = millis + by; while (millis <= target) { frame(); delay(1) } }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        private fun described(label: String) = nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { label in it } }
        fun bounds(label: String): Rect = assertNotNull(described(label), label).boundsInRoot
        private val button get() = generateSequence(described("picture in picture")) { it.parent }.firstOrNull { SemanticsActions.OnClick in it.config }
        val shown get() = button != null
        val target get() = assertNotNull(button).boundsInRoot
        val on get() = assertNotNull(button).config[SemanticsProperties.ToggleableState] == ToggleableState.On
        val enabled get() = SemanticsProperties.Disabled !in assertNotNull(button).config
        fun press() = assertNotNull(assertNotNull(button).config[SemanticsActions.OnClick].action)()
        private fun line(text: String) = nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
        fun shows(text: String) = line(text) != null
        fun text(text: String): Rect = assertNotNull(line(text), text).boundsInRoot
        fun capture(name: String) = System.getenv(CaptureDirectory)?.let { path ->
            File(path).mkdirs()
            scene.render(millis * 1_000_000L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
        }
        override fun close() = scene.close()
    }

    private fun player(width: Int = 844, height: Int = 390, supported: Boolean = true, density: Float = 1f, block: suspend Player.() -> Unit): Unit =
        runBlocking { Player(width, height, supported, density).use { it.advance(500); it.block() } }

    @Test fun theButtonIsAbsentWhereTheDeviceHasNoPictureInPicture() {
        for ((_, size) in sizes) player(size.first, size.second, supported = false) { assertFalse(shown) }
    }

    @Test fun theButtonKeepsItsPlaceAndSizeOnEveryLayout() {
        for ((name, size) in sizes) player(size.first, size.second) {
            val place = target
            assertEquals(44f, place.width, name)
            assertEquals(44f, place.height, name)
            val (before, after) = if (width < 1000) "Next episode" to "Mute or unmute" else "Volume" to null
            assertTrue(bounds(before).right <= place.left, "$name: after $before")
            if (after != null) assertTrue(place.right <= bounds(after).left, "$name: before $after")
            assertTrue(place.right <= width, "$name: inside the screen")
            window.allow(false); frame()
            assertEquals(place, target, "$name: while disabled")
            window.allow(true); press(); window.opens(); frame()
            assertEquals(place, target, "$name: while on")
        }
    }

    @Test fun aPressShowsInTheNextFrameAndTheWindowBringsThePlaceholder() = player {
        assertFalse(on)
        press(); frame()
        assertTrue(on)
        assertEquals(1, window.starts)
        assertFalse(shows(PictureInPictureLine), "The picture is still in the player")
        window.opens(); frame()
        assertTrue(shows(PictureInPictureLine))
        press(); frame()
        assertFalse(on)
        assertEquals(1, window.stops)
        window.closes(); frame()
        assertFalse(shows(PictureInPictureLine))
    }

    @Test fun theButtonIsDisabledWithoutAPictureAndWhileTheTvPlays() = player {
        window.allow(false); frame()
        assertFalse(enabled)
        window.allow(true); frame()
        assertTrue(enabled)
        signal.change(true); frame()
        assertFalse(enabled)
        assertTrue(shows("Playing on Living Room"))
        assertFalse(shows(PictureInPictureLine))
        signal.change(false); frame()
        assertTrue(enabled)
    }

    @Test fun airPlayReplacesTheWindowsPlaceholderInTheSameFrame() = player {
        press(); window.opens(); frame()
        signal.change(true); frame()
        assertTrue(shows("Playing on Living Room"))
        assertFalse(shows(PictureInPictureLine))
        assertFalse(on)
    }

    @Test fun onlyCaptionsTheAppDrawsAreSaidToBeMissing() = player {
        subtitles.value = tracks(provider); advance(50)
        assertFalse(shows(PictureInPictureSubtitles))
        press(); window.opens(); frame()
        assertTrue(shows(PictureInPictureSubtitles))
        subtitles.value = tracks(embedded); advance(50)
        assertFalse(shows(PictureInPictureSubtitles))
        subtitles.value = tracks(null); advance(50)
        assertFalse(shows(PictureInPictureSubtitles))
        assertTrue(shows(PictureInPictureLine))
    }

    @Test fun thePlaceholderStaysClearOfTheControlsOnEverySize() {
        for ((name, size) in sizes) for (selected in listOf(embedded, provider)) player(size.first, size.second) {
            subtitles.value = tracks(selected)
            press(); window.opens(); advance(100)
            val short = size.second == 320
            val lines = listOfNotNull(PictureInPictureLine.takeUnless { short && selected == provider }, PictureInPictureSubtitles.takeIf { selected == provider }).map(::text)
            for (line in lines) {
                assertTrue(line.top >= text("Harbour Lights").bottom, "$name: $line below the title")
                assertTrue(line.bottom <= bounds("Pause").top, "$name: $line above the controls")
                assertTrue(line.left >= 0 && line.right <= width, "$name: $line inside the screen")
            }
        }
    }

    @Test fun aFailedSourceShowsItsPageInsteadOfThePlaceholder() = player {
        press(); window.opens(); frame()
        failure = PlaybackFailure.Undecodable; advance(100)
        assertFalse(shows(PictureInPictureLine))
    }

    @Test fun capturesEveryLayoutForThePr() {
        if (System.getenv(CaptureDirectory) == null) return
        for ((name, size) in sizes) {
            player(size.first, size.second, supported = false, density = 2f) { capture("$name-1-before") }
            player(size.first, size.second, density = 2f) {
                capture("$name-2-after")
                window.allow(false); advance(300); capture("$name-3-after-no-picture-yet")
                window.allow(true); press(); window.opens(); advance(300); capture("$name-4-after-window")
                subtitles.value = tracks(provider); advance(300); capture("$name-5-after-window-provider-subtitle")
                signal.change(true); window.closes(); advance(300); capture("$name-6-after-on-tv")
            }
        }
    }
}
