@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.features.player.*
import org.viptv.app.features.settings.*
import org.viptv.app.player.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.*

@RunWith(CaseRunner::class)
class SubtitleStyleUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val stored = ProfilePreferences(subtitle_background_color = "#B3000000", subtitle_edge_style = "auto", subtitle_lift = 0)
    private val tracks = PlaybackTracks(listOf(PlaybackTrack(1, "English · 5.1", true, "en"), PlaybackTrack(2, "Japanese · Stereo", false, "ja")),
        listOf(PlaybackTrack(3, "English", true, "en"), PlaybackTrack(4, "Spanish", false, "es")))

    private inner class Ui(width: Int, height: Int, density: Density = Density(1f), television: Boolean = false, content: @Composable () -> Unit) : AutoCloseable {
        private var frame = 0L
        private var focusManager: FocusManager? = null
        private val scene = uiScene(width, height, density) { ViptvTheme(television) {
            focusManager = LocalFocusManager.current
            Box(Modifier.fillMaxSize().background(Palette.background)) { content() }
        } }

        fun frames(count: Int = 20) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
        fun until(what: String, condition: () -> Boolean) { frame = scene.renderUntil(from = frame, what = what, condition = condition) }
        fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun unmerged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
        fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        fun find(label: String) = nodes().firstOrNull { label(it) == label && it.config.contains(SemanticsActions.OnClick) }
        fun shows(label: String) = nodes().any { label(it) == label }
        fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)
        fun awaitFocus(label: String) = until("focus on '$label', now on '${focused()}'") { focused() == label }
        fun focus(label: String) {
            until("'$label'") { find(label) != null }
            assertTrue(find(label)!!.config[SemanticsActions.RequestFocus].action!!.invoke())
            awaitFocus(label)
        }
        fun invoke(label: String) = assertTrue(assertNotNull(find(label), "No '$label'").config[SemanticsActions.OnClick].action!!.invoke())
        fun click(label: String) { until("'$label'") { find(label) != null }; invoke(label) }
        fun press(key: Key) {
            if (!scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))) when (key) {
                Key.DirectionDown -> focusManager!!.moveFocus(FocusDirection.Down)
                Key.DirectionUp -> focusManager!!.moveFocus(FocusDirection.Up)
                Key.DirectionLeft -> focusManager!!.moveFocus(FocusDirection.Left)
                Key.DirectionRight -> focusManager!!.moveFocus(FocusDirection.Right)
                else -> nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.config[SemanticsActions.OnClick].action!!.invoke()
            }
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }
        fun sample(): Pair<SemanticsNode, TextLayoutResult> {
            val node = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }.first { label(it) == "This is how your subtitles look." }
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            return node to layouts.single()
        }
        fun capture(name: String) { System.getenv("VIPTV_SUBTITLE_STYLE_CAPTURE_DIR")?.let { dir ->
            frames(40)
            File(dir).mkdirs()
            scene.render(frame++ * FRAME_NANOS).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        } }
        override fun close() = scene.close()
    }

    private class Player(initial: ProfilePreferences) {
        var preferences by mutableStateOf(initial)
        val saved = mutableListOf<ProfilePreferences>()
        val clearance = SubtitleClearance()
        var back: (() -> Unit)? = null
        var closed = 0
    }

    private fun tvPanel(player: Player, fontScale: Float = 1f) = Ui(1920, 1080, Density(1f, fontScale), television = true) {
        CompositionLocalProvider(LocalSubtitleClearance provides player.clearance) {
            TvPlayerScreen(null, true, {}, {}, { player.closed++ }, null, TvPlaybackExtras(), null, null, null, { player.back = it },
                scene = TvPlayerScene.Tracks, initialFacts = listOf(PlayerFact.Tracks(tracks)), openSettings = {},
                preferences = player.preferences, updatePreferences = { player.saved += it; player.preferences = it })
        }
    }

    @Test fun theTvPanelSetsEveryStyleWithTheRemoteAndStaysOpen() {
        val player = Player(stored)
        tvPanel(player).use { ui ->
            ui.until("the style column") { ui.find("Position Bottom") != null }
            ui.awaitFocus("English")
            ui.focus("Size Medium")
            for (row in listOf("Background 75%", "Text colour White", "Edge style None", "Position Bottom")) { ui.press(Key.DirectionDown); ui.awaitFocus(row) }
            ui.capture("tv-panel-style")
            ui.press(Key.DirectionCenter); ui.awaitFocus("Bottom")
            assertTrue(ui.shows("Position"), "The setting names its values")
            assertNull(ui.find("Size Medium"), "The values take the column")
            ui.press(Key.DirectionDown); ui.awaitFocus("Raised")
            ui.press(Key.DirectionDown); ui.awaitFocus("High")
            ui.press(Key.DirectionCenter); ui.frames(1)
            assertEquals(stored.copy(subtitle_lift = 20), player.saved.single(), "An old 70% box is saved as it was")
            ui.awaitFocus("High")
            ui.capture("tv-panel-position")
            assertNotNull(player.back).invoke()
            ui.awaitFocus("Position High")
            ui.press(Key.DirectionUp); ui.awaitFocus("Edge style None")
            ui.press(Key.DirectionCenter); ui.awaitFocus("None")
            ui.press(Key.DirectionUp); ui.awaitFocus("Shadow")
            ui.press(Key.DirectionCenter); ui.frames(1)
            assertEquals("shadow", player.saved.last().subtitle_edge_style)
            assertNotNull(player.back).invoke()
            ui.awaitFocus("Edge style Shadow")
            ui.press(Key.DirectionUp); ui.press(Key.DirectionUp); ui.awaitFocus("Background 75%")
            ui.press(Key.DirectionCenter); ui.awaitFocus("75%")
            ui.press(Key.DirectionCenter); ui.frames(1)
            assertEquals("#BF000000", player.saved.last().subtitle_background_color, "Pressing the step stores the step")
            assertNotNull(player.back).invoke()
            ui.awaitFocus("Background 75%")
            assertEquals(0, player.closed)
            assertNotNull(player.back).invoke()
            ui.until("the panel to close") { ui.find("Size Medium") == null }
        }
    }

    @Test fun theTvPanelKeepsSubtitlesAboveIt() {
        val player = Player(stored)
        tvPanel(player).use { ui ->
            ui.until("the panel's top edge") { player.clearance.top?.let { it in 426f..540f } == true }
            assertTrue(captionCovered(0f, 1080f, player.clearance.top) >= .5f)
        }
    }

    @Test fun theTvPanelHidesWhatAnOlderServerCannotStoreAndNamesACustomColour() {
        val player = Player(ProfilePreferences(subtitle_text_color = "#123456"))
        tvPanel(player).use { ui ->
            ui.until("the style column") { ui.find("Text colour Custom") != null }
            assertFalse(ui.nodes().any { ui.label(it).startsWith("Edge style") || ui.label(it).startsWith("Position") })
            ui.click("Text colour Custom"); ui.awaitFocus("White")
        }
    }

    @Test fun theTvColumnScrollsWithLargerTextAndCutsNoLabel() {
        val player = Player(stored)
        tvPanel(player, fontScale = 1.3f).use { ui ->
            ui.until("the style column") { ui.find("Size Medium") != null }
            ui.awaitFocus("English")
            ui.focus("Size Medium")
            for (row in listOf("Background 75%", "Text colour White", "Edge style None", "Position Bottom")) {
                ui.press(Key.DirectionDown); ui.awaitFocus(row); ui.frames()
                val bounds = assertNotNull(ui.find(row)).boundsInRoot
                assertTrue(bounds.height >= 64f && bounds.bottom <= 1080f, "$row is fully drawn: $bounds")
            }
            ui.capture("tv-panel-style-large-text")
        }
    }

    private class Page { var snapshot by mutableStateOf(PreferencesSnapshot(9, ProfilePreferences())); val saved = mutableListOf<Pair<String, ProfilePreferences>>() }

    @Test fun thePhonePageGroupsSettingsAndMovesTheLiveSampleWithPosition() {
        val page = Page().apply { snapshot = PreferencesSnapshot(9, stored) }
        Ui(390, 1200) {
            PhoneProfilePreferences("Subtitles & audio", page.snapshot, false, null, {}, { value, row ->
                page.saved += row to value
                page.snapshot = PreferencesSnapshot(page.snapshot.revision + 1, value)
            })
        }.use { ui ->
            ui.frames()
            assertTrue(ui.shows("Language"))
            assertTrue(ui.shows("Appearance"))
            assertTrue(ui.shows("Synchronization"))
            assertTrue(ui.shows("Open a video to adjust timing."))
            ui.click("Position Bottom")
            ui.until("the position options") { ui.find("High") != null }
            ui.invoke("High")
            ui.until("the selected position") { ui.find("High")?.config?.getOrNull(SemanticsProperties.Selected) == true }
            assertEquals("Position" to stored.copy(subtitle_lift = 20), page.saved.single())
            assertTrue(ui.shows("This is how your subtitles look."))
            ui.click("Done")
            ui.click("Edge style None")
            ui.click("Shadow")
            assertEquals("Edge style" to stored.copy(subtitle_lift = 20, subtitle_edge_style = "shadow"), page.saved.last())
            ui.click("Done")
            assertTrue(ui.shows("No shadow with a background here."))
        }
    }

    private val pages = listOf("phone", "wide")

    @Test @Each("pages") fun thePagesHideWhatAnOlderServerCannotStore(page: String) {
        val old = PreferencesSnapshot(9, ProfilePreferences())
        Ui(800, 1200) {
            if (page == "phone") PhoneProfilePreferences("Subtitles & audio", old, false, null, {}, { _, _ -> })
            else ProfilePreferencesSettings("Subtitles & audio", old, false, null, {}, { _, _ -> })
        }.use { ui ->
            ui.frames()
            assertTrue(ui.nodes().any { ui.label(it).startsWith("Size") })
            assertFalse(ui.nodes().any { ui.label(it).startsWith("Edge style") || ui.label(it).startsWith("Position") })
        }
    }

    private fun layout(node: SemanticsNode) = mutableListOf<TextLayoutResult>()
        .also { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()

    private val textSizes = listOf(1f, 1.3f, 2f)

    @Test @Each("textSizes") fun phoneStepsKeepTheirWholeLabelsAtLargerText(fontScale: Float) {
        Ui(360, 2400, Density(1f, fontScale)) {
            PhoneProfilePreferences("Subtitles & audio", PreferencesSnapshot(9, stored), false, null, {}, { _, _ -> })
        }.use { ui ->
            ui.frames()
            for ((row, labels) in listOf("Background 75%" to listOf("25%", "50%", "75%", "100%"),
                "Edge style None" to listOf("Outline", "Shadow"), "Position Bottom" to listOf("Bottom", "Raised", "High"))) {
                ui.click(row)
                for (label in labels) {
                    ui.until("the '$label' choice") { ui.find(label)?.boundsInRoot?.height?.let { it > 0 } == true }
                    val node = assertNotNull(ui.find(label), "No $label")
                    val labelLayout = ui.unmerged().first { ui.label(it) == label && it.config.contains(SemanticsActions.GetTextLayoutResult) }
                    val width = layout(labelLayout).multiParagraph.intrinsics.maxIntrinsicWidth
                    assertTrue(node.boundsInRoot.width >= width, "$label needs $width, has ${node.boundsInRoot.width}")
                    assertTrue(node.boundsInRoot.left >= 0 && node.boundsInRoot.right <= 360)
                }
                ui.click("Done")
            }
            for (name in SubtitleStyleSetting.entries.map { it.row }) {
                val node = ui.unmerged().first { ui.label(it) == name }
                assertEquals(1, layout(node).lineCount, "$name stays on one line")
            }
            ui.capture("phone-page-text-$fontScale")
        }
    }
}
