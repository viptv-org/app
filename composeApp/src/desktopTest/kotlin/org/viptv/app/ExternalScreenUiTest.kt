package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.viptv.app.features.player.*
import org.viptv.app.player.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class ExternalScreenUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val embedded = PlaybackTrack(0, "Full Subtitles", false, "en", name = "Full Subtitles")
    private val provider = PlaybackTrack(Int.MIN_VALUE, "eng · Example subtitles", false, "en")
    private fun tracks(selected: PlaybackTrack?) = PlaybackTracks(subtitles = listOf(embedded, provider).map { it.copy(selected = it.id == selected?.id) })
    private val title = Card(MediaIdentity("movie", "movie", emptyList()), metadata = CardMetadata(runtime_minutes = 52),
        provider_id = "addon:7", title = "Harbour Lights", badges = emptyList(), metadata_origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32)))

    private inner class Player(val width: Int, val height: Int, val phone: Boolean, density: Float = 1f, selected: PlaybackTrack? = embedded) {
        var screen by mutableStateOf<ExternalScreen?>(null)
        var failure by mutableStateOf<PlaybackFailure?>(null)
        val chosen = mutableListOf<PlaybackTrackKind>()
        val facts = MutableStateFlow<PlayerFact>(PlayerFact.Tracks(tracks(selected)))
        private var frame = 0L
        val scene = ImageComposeScene((width * density).toInt(), (height * density).toInt(), Density(density)) { ViptvTheme {
            PlayerScreen(null, false, {}, {}, {}, title = title, phone = phone, preview = PlayerFact.Progress(842_000, 3_132_000),
                externalFacts = facts, trackChosen = { kind, _ -> chosen += kind }, canvasColor = Palette.background, externalScreen = screen, failure = failure)
        } }

        fun frames(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun texts() = nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        fun shows(text: String) = text in texts()
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun bounds(text: String): Rect = nodes().first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }.boundsInRoot
        fun described(label: String): Rect = nodes().first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }.boundsInRoot
        fun openTracks() {
            if (phone) nodes().first { text(it) == "Audio & subtitles" && it.config.contains(SemanticsActions.OnClick) }.config[SemanticsActions.OnClick].action!!()
            else nodes().first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Audio and subtitles") == true && it.config.contains(SemanticsActions.OnClick) }
                .config[SemanticsActions.OnClick].action!!()
            frames()
        }
        fun capture(name: String) = System.getenv("VIPTV_EXTERNAL_SCREEN_CAPTURE_DIR")?.let { path ->
            File(path).mkdirs()
            scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
        }
    }

    private fun player(width: Int = 844, height: Int = 390, phone: Boolean = true, density: Float = 1f, selected: PlaybackTrack? = embedded, block: Player.() -> Unit) =
        Player(width, height, phone, density, selected).run { try { frames(); block() } finally { scene.close() } }

    @Test fun thePhoneSaysWhereThePicturePlaysAndForgetsItAfterwards() = player {
        assertFalse(texts().any { it.startsWith("Playing on") })
        screen = ExternalScreen("Living Room"); frames(1)
        assertTrue(shows("Playing on Living Room"))
        assertFalse(shows(ExternalScreenSubtitles))
        screen = ExternalScreen(null); frames(1)
        assertTrue(shows("Playing on TV"))
        screen = null; frames(1)
        assertFalse(texts().any { it.startsWith("Playing on") })
    }

    @Test fun aProviderSubtitleSaysItCannotShowInTheFrameTheTvTakesOver() = player(selected = provider) {
        assertFalse(shows(ExternalScreenSubtitles))
        screen = ExternalScreen("Living Room"); frames(1)
        assertTrue(shows("Playing on Living Room"))
        assertTrue(shows(ExternalScreenSubtitles))
        facts.value = PlayerFact.Tracks(tracks(embedded)); frames(2)
        assertFalse(shows(ExternalScreenSubtitles))
    }

    @Test fun theTrackPanelOffersOnlySubtitlesTheTvCanShow() = player(selected = provider) {
        openTracks()
        assertFalse(shows(ExternalScreenSubtitleRow))
        screen = ExternalScreen("Living Room"); frames(1)
        assertTrue(shows(ExternalScreenSubtitleRow))
        assertTrue(shows(ExternalScreenCaptionLook))
        assertEquals(1, nodes().count { it.config.contains(SemanticsProperties.Disabled) }, "Only the provider's row is disabled")
        nodes().first { "Full Subtitles" in text(it) && it.config.contains(SemanticsActions.OnClick) }.config[SemanticsActions.OnClick].action!!()
        assertEquals(listOf(PlaybackTrackKind.Subtitle), chosen)
        screen = null; frames(1)
        assertFalse(shows(ExternalScreenSubtitleRow))
        assertFalse(shows(ExternalScreenCaptionLook))
    }

    @Test fun theLabelStaysClearOfTheControlsOnEveryPhoneSize() {
        for ((width, height) in listOf(844 to 390, 667 to 375, 390 to 844, 320 to 640)) player(width, height, selected = provider) {
            screen = ExternalScreen("The Living Room Television Upstairs"); frames()
            val label = bounds("Playing on The Living Room Television Upstairs")
            val note = bounds(ExternalScreenSubtitles)
            val title = bounds("Harbour Lights")
            val play = described("Pause")
            val size = "$width x $height, title $title, label $label, note $note, play button $play"
            assertTrue(maxOf(label.bottom, note.bottom) <= play.top, "$size: above the play button")
            assertTrue(label.top >= title.bottom, "$size: below the title")
            assertTrue(label.left >= 0 && label.right <= width, "$size: inside the screen")
        }
    }

    @Test fun aScreenTooShortForTheLabelSaysItUnderTheTitle() {
        for ((selected, line) in listOf(embedded to "Playing on Living Room", provider to ExternalScreenSubtitles)) player(568, 320, selected = selected) {
            screen = ExternalScreen("Living Room"); frames(1)
            assertEquals(1, texts().count { it == "Playing on Living Room" || it == ExternalScreenSubtitles })
            val shown = bounds(line)
            assertTrue(shown.top >= bounds("Harbour Lights").bottom && shown.bottom <= described("Pause").top, "$line at $shown")
            assertTrue(shown.right <= width, "$line at $shown")
        }
    }

    @Test fun aFailedSourceShowsItsPageInsteadOfTheTv() = player {
        screen = ExternalScreen("Living Room"); frames(1)
        failure = PlaybackFailure.Undecodable; frames()
        assertFalse(shows("Playing on Living Room"))
    }

    @Test fun capturesEveryLayoutForThePr() {
        if (System.getenv("VIPTV_EXTERNAL_SCREEN_CAPTURE_DIR") == null) return
        val layouts = listOf(Triple("phone-390x844", 390 to 844, true), Triple("phone-landscape-844x390", 844 to 390, true), Triple("tablet-1180x820", 1180 to 820, false),
            Triple("phone-short-568x320", 568 to 320, true))
        for ((name, size, phone) in layouts) for ((state, screen) in listOf("before" to null, "after" to ExternalScreen("Living Room"))) {
            player(size.first, size.second, phone, 2f, embedded) { this.screen = screen; frames(); capture("$name-embedded-$state") }
            player(size.first, size.second, phone, 2f, provider) {
                this.screen = screen; frames(); capture("$name-provider-$state")
                openTracks(); capture("$name-panel-$state")
            }
        }
    }
}
