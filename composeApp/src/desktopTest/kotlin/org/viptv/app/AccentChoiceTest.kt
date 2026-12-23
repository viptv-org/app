package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.features.live.LiveGuideMark
import org.viptv.app.features.live.LiveGuideProgrammeBlock
import org.viptv.app.features.live.LiveGuideRowHeight
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.settings.*
import org.viptv.app.theme.LocalAccent
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class AccentChoiceTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class MemoryStore(var raw: String? = null) : DeviceRecordStore {
        override fun read() = raw
        override fun write(value: String) { raw = value }
    }

    private val silver = 0xFFD4D4D8
    private val amber = 0xFFF5C542
    private val purple = 0xFFC8A0FF

    @Test fun aDeviceThatNeverChoseGetsSilver() {
        assertEquals(silver, decodeTvDisplay(null).accent, "no record")
        assertEquals(silver, decodeTvDisplay("{}").accent, "an empty record")
        assertEquals(silver, decodeTvDisplay("""{"ratings":false,"textSize":"Large"}""").accent,
            "a record written while Amber was the default never stored the accent")
        assertEquals(silver, decodeTvDisplay("not json").accent, "an unreadable record")
    }

    @Test fun anExplicitChoiceSurvivesARestart() {
        for (choice in AccentChoices) {
            val stored = encodeTvDisplay(TvDisplayPreferences(accent = choice.color))
            assertEquals(choice.color, decodeTvDisplay(stored).accent, "${choice.name} survives the round trip")
        }
        assertTrue("accent" in encodeTvDisplay(TvDisplayPreferences(accent = amber)), "a chosen Amber is written, not left as a default")
    }

    @Test fun thePickerListsSilverFirstThenAmberAndPurple() {
        assertEquals(listOf("Silver", "Amber", "Coral", "Mint", "Periwinkle", "Purple"), AccentChoices.map { it.name })
        assertEquals(silver, AccentChoices.first().color)
        assertEquals(amber, AccentChoices.single { it.name == "Amber" }.color)
        assertEquals(purple, AccentChoices.single { it.name == "Purple" }.color)
        assertEquals("Silver", accentChoice(TvDisplayPreferences()).name)
        assertEquals(silver, nextAccent(TvDisplayPreferences(accent = purple)).accent, "TV OK cycles from Purple back to Silver")
    }

    @Test fun everyAccentKeepsEightAndAHalfAndTheFocusRingSevenToOneOnTvSurfaces() {
        val tvSurfaces = listOf(Palette.background, Palette.surface, Palette.raised, Palette.surface3, Color(0xFF191919), Color(0xFF222222))
        for (choice in AccentChoices) {
            val ratio = contrast(Color(choice.color), Palette.background)
            println("ACCENT ${choice.name} on background ${"%.2f".format(ratio)}:1")
            assertTrue(ratio >= 8.5, "${choice.name} reads ${"%.2f".format(ratio)}:1 on the background")
        }
        for (surface in tvSurfaces) {
            val ratio = contrast(Color.White, surface)
            assertTrue(ratio >= 7.0, "the white focus ring reads ${"%.2f".format(ratio)}:1 on ${surface.toArgb().toUInt().toString(16)}")
        }
    }

    @Test fun theLiveGuideSelectionRingFollowsTheAccent() {
        for (accent in listOf(silver, amber, purple)) {
            val scene = ImageComposeScene(400, 120, Density(1f)) {
                CompositionLocalProvider(LocalAccent provides Color(accent)) {
                    ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                        LiveGuideProgrammeBlock(LiveProgram("p", "News", 0, 60), LiveGuideMark.Ringed, onNow = true,
                            Modifier.padding(20.dp).width(300.dp).height(LiveGuideRowHeight), onClick = {})
                    } }
                }
            }
            try {
                frames(scene)
                assertEquals(Color(accent).toArgb(), pixel(scene, 21, 50), "the ringed block's ring is the accent ${accent.toString(16)}")
            } finally { scene.close() }
        }
    }

    @Test fun phoneOpensDisplayAndAPickAppliesInTheSameFrame() {
        val store = MemoryStore()
        val display = TvDisplayState(decodeTvDisplay(store.raw), store)
        val scene = ImageComposeScene(390, 1600, Density(1f)) {
            CompositionLocalProvider(LocalTvDisplayState provides display, LocalAccent provides accentColor(display.value)) {
                ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    Column {
                        Box(Modifier.size(20.dp).background(Palette.accent))
                        settings(browser = false, desktop = false)
                    }
                } }
            }
        }
        try {
            frames(scene)
            assertTrue(nodes(scene).any { text(it).startsWith("Display") && text(it).contains("Silver") }, "the Display row shows the current accent")
            click(scene, "Display"); frames(scene)
            assertTrue(nodes(scene).any { text(it) == "Accent colour" }, "Display opens the accent picker")
            click(scene, "Purple")
            assertEquals(Color(purple).toArgb(), pixel(scene, 10, 10), "the pick repaints the accent in the next frame")
            assertEquals(purple, display.value.accent)
            assertEquals(purple, decodeTvDisplay(store.raw).accent, "the pick is stored")
            assertTrue(nodes(scene).single { labelled(it, "Purple") && it.config.contains(SemanticsActions.OnClick) }
                .config.getOrNull(SemanticsProperties.Selected) == true, "Purple is the selected swatch")
        } finally { scene.close() }
    }

    @Test fun webAndDesktopReachTheAccentPicker() {
        for (browser in listOf(true, false)) {
            val display = TvDisplayState(TvDisplayPreferences(), MemoryStore())
            val scene = ImageComposeScene(1440, 1600, Density(1f)) {
                CompositionLocalProvider(LocalTvDisplayState provides display) {
                    ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) { settings(browser, desktop = !browser) } }
                }
            }
            try {
                frames(scene)
                click(scene, "Display"); frames(scene)
                assertTrue(nodes(scene).any { text(it) == "Accent colour" }, "browser=$browser: Display opens the accent picker")
                click(scene, "Amber"); frames(scene)
                assertEquals(amber, display.value.accent, "browser=$browser: Amber is chosen")
            } finally { scene.close() }
        }
    }

    @Test fun tvDisplayShowsTheAccentRow() {
        val display = TvDisplayState(TvDisplayPreferences(), MemoryStore())
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            CompositionLocalProvider(LocalTvDisplayState provides display) {
                ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    SettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, {},
                        profile = Profile("1", "Viewer", null), television = true, initialSection = "Display",
                        tvPreferences = TvSettingsPreferences(), changeTvPreferences = { _, _ -> })
                } }
            }
        }
        try {
            frames(scene)
            val row = nodes(scene).firstOrNull { text(it).startsWith("Accent colour") && it.config.contains(SemanticsActions.OnClick) }
            assertNotNull(row, "TV Display holds the Accent colour row")
            assertEquals("Silver", row.config.getOrNull(SemanticsProperties.StateDescription))
            row.config[SemanticsActions.OnClick].action!!.invoke(); frames(scene)
            assertEquals(amber, display.value.accent, "OK moves from Silver to Amber")
        } finally { scene.close() }
    }

    @Composable
    private fun settings(browser: Boolean, desktop: Boolean) =
        SettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, {},
            profile = Profile("1", "Viewer", null), account = { Text("account page") }, browser = browser, desktop = desktop)

    private fun contrast(a: Color, b: Color): Double {
        val (light, dark) = listOf(a.luminance() + .05, b.luminance() + .05).sortedDescending()
        return light / dark
    }

    private fun frames(scene: ImageComposeScene, count: Int = 16) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
    private var frame = 0L

    private fun pixel(scene: ImageComposeScene, x: Int, y: Int): Int {
        val image = scene.render(frame++ * 16_666_667L)
        val bitmap = Bitmap.makeFromImage(image)
        return bitmap.getColor(x, y).also { image.close(); bitmap.close() }
    }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun labelled(node: SemanticsNode, label: String): Boolean {
        val held = text(node)
        return held == label || held.startsWith("$label ") ||
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }
    private fun click(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'") {
            nodes(scene).firstOrNull { labelled(it, label) && it.config.contains(SemanticsActions.OnClick) }
        }
    }
}
