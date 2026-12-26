package org.viptv.app

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFocusColumn
import androidx.compose.material3.Text
import org.viptv.app.features.settings.*
import org.viptv.app.features.sources.SourceRow
import org.viptv.app.features.sources.TvSourceRow
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.SourceCandidate
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvPreferenceRowsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun playbackStartsOnTheFirstStoredRowAndMovesUpDownAndLeft() = runBlocking {
        val choices = mutableListOf<String>()
        var prefs by mutableStateOf(TvSettingsPreferences())
        val scene = tvSettings("Playback", { prefs }) { updated, _ -> prefs = updated; choices += updated.hdr }
        try {
            frames(scene)
            val rows = nodes(scene).filter { it.config.contains(SemanticsActions.OnClick) }.map(::text)
                .mapNotNull { label -> tvPlaybackRows().firstOrNull { label.startsWith(it) } }
            assertEquals(listOf("Next episode button", "Skip intros and recaps automatically", "Skip credits and outros automatically", "Remember source choices", "Default source", "Preferred quality", "HDR and Dolby Vision", "Match frame rate"), rows)
            assertFalse(nodes(scene).any { text(it).startsWith("Start with subtitles") })
            assertFocused(scene, "Next episode button")
            press(scene, Key.DirectionDown); assertFocused(scene, "Skip intros and recaps automatically")
            press(scene, Key.Enter); frames(scene, 20)
            assertFalse(prefs.skipIntros, "Enter toggles the switch")
            press(scene, Key.DirectionDown); assertFocused(scene, "Skip credits and outros automatically")
            press(scene, Key.Enter); frames(scene, 20)
            assertFalse(prefs.skipCredits)
            press(scene, Key.DirectionDown); assertFocused(scene, "Remember source choices")
            press(scene, Key.DirectionDown); assertFocused(scene, "Default source")
            press(scene, Key.DirectionDown); assertFocused(scene, "Preferred quality")
            assertTrue(focused(scene)!!.let(::text).contains("Auto"))
            press(scene, Key.DirectionDown); assertFocused(scene, "HDR and Dolby Vision")
            assertTrue(focused(scene)!!.let(::text).contains("No preference"))
            press(scene, Key.Enter); frames(scene, 20)
            click(scene, "Avoid"); frames(scene, 40)
            assertEquals("Avoid", prefs.hdr)
            press(scene, Key.DirectionDown); assertFocused(scene, "Match frame rate")
            press(scene, Key.Enter); frames(scene, 20)
            assertFalse(prefs.frameRate)
            press(scene, Key.Enter); frames(scene, 20)
            assertTrue(prefs.frameRate)
            capture(scene, "tv-playback-settings")
            press(scene, Key.DirectionLeft); frames(scene, 60)
            assertTrue(focused(scene)!!.let(::text).startsWith("Playback"), "Left reaches the sidebar: ${focused(scene)?.let(::text)}")
            press(scene, Key.DirectionRight); frames(scene, 80); assertFocused(scene, "Next episode button")
        } finally { scene.close() }
    }

    @Test fun subtitlesAndAudioIsOneVerticalList() = runBlocking {
        var prefs by mutableStateOf(TvSettingsPreferences(audioLanguage = "French",
            subtitleStyle = ProfilePreferences(subtitle_edge_style = "auto", subtitle_lift = 0)))
        val scene = tvSettings("Subtitles & audio", { prefs }) { updated, _ -> prefs = updated }
        try {
            frames(scene)
            assertFocused(scene, "Preferred audio")
            val rows = tvSubtitleRows(prefs.subtitleStyle)
            assertEquals("Position", rows.last())
            for (row in rows.drop(1)) { press(scene, Key.DirectionDown); assertFocused(scene, row) }
            assertFocused(scene, "Position")
            press(scene, Key.Enter); frames(scene, 20)
            click(scene, "High"); frames(scene, 40)
            assertEquals(20, prefs.subtitleStyle.subtitle_lift)
            click(scene, "Done"); frames(scene, 40)
            assertFocused(scene, "Position")
            repeat(rows.indexOf("Position") - rows.indexOf("Show subtitles")) { press(scene, Key.DirectionUp) }
            assertFocused(scene, "Show subtitles")
            assertTrue(focused(scene)!!.let(::text).contains("Always"))
            press(scene, Key.Enter); frames(scene, 20)
            click(scene, "When audio isn’t French Signs & songs on dubs"); frames(scene, 40)
            assertEquals("foreign", prefs.subtitleMode)
            assertFalse(nodes(scene).any { text(it).startsWith("The preview updates") })
            capture(scene, "tv-subtitle-settings")
            press(scene, Key.DirectionLeft); frames(scene, 60)
            assertTrue(focused(scene)!!.let(::text).startsWith("Subtitles & audio"), "Left reaches the sidebar: ${focused(scene)?.let(::text)}")
        } finally { scene.close() }
    }

    @Test fun subtitleSettingsRepeatHeldDirectionsOnceAndStopOnReleaseOrFocusLoss() {
        val first = FocusRequester()
        val outside = FocusRequester()
        val scene = uiScene(1920, 1080) {
            ViptvTheme(true) {
                Column(Modifier.fillMaxSize()) {
                    TvFocusColumn(Modifier.weight(1f)) {
                        TvSubtitleSettings(TvSettingsPreferences(), 1f, first, outside, { _, _ -> }, { _, _, _, _ -> })
                    }
                    TvAction(Modifier.size(200.dp, 72.dp), 1f, requester = outside, activate = {}) { ink ->
                        Text("Outside settings", color = ink)
                    }
                }
            }
        }
        var timeMillis = 0L
        fun frame(elapsedMillis: Long) {
            timeMillis += elapsedMillis
            scene.renderFrame(timeMillis * 1_000_000)
        }
        fun key(key: Key, type: KeyEventType = KeyEventType.KeyDown) {
            scene.sendKeyEvent(KeyEvent(key, type))
            pumpSceneEvents()
        }
        fun focusedRow(label: String) {
            val current = focused(scene)?.let(::text).orEmpty()
            assertTrue(current.startsWith(label), "expected focus on $label, was '$current'")
        }
        try {
            frame(0)
            first.requestFocus()
            frame(1)
            focusedRow("Preferred audio")

            key(Key.DirectionDown)
            frame(1)
            focusedRow("Subtitle language")
            frame(399)
            key(Key.DirectionDown)
            focusedRow("Subtitle language")
            frame(1)
            focusedRow("Show subtitles")
            frame(99)
            focusedRow("Show subtitles")
            frame(1)
            focusedRow("Size")
            key(Key.DirectionDown, KeyEventType.KeyUp)
            frame(500)
            focusedRow("Size")

            key(Key.DirectionUp)
            frame(1)
            focusedRow("Show subtitles")
            frame(400)
            focusedRow("Subtitle language")
            outside.requestFocus()
            frame(500)
            focusedRow("Outside settings")
        } finally { scene.close() }
    }

    private var focusManager: FocusManager? = null
    private fun tvSettings(section: String, current: () -> TvSettingsPreferences = { TvSettingsPreferences() },
        change: (TvSettingsPreferences, String) -> Unit) = ImageComposeScene(1920, 1080, Density(1f)) { ViptvTheme(true) {
        focusManager = LocalFocusManager.current
        SettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, {}, television = true,
            initialSection = section, tvPreferences = current(), changeTvPreferences = change)
    } }
    private var clock = 0L
    private suspend fun frames(scene: ImageComposeScene, @Suppress("UNUSED_PARAMETER") start: Int = 0) = repeat(16) { scene.render(clock++ * 16_666_667L).close(); delay(4) }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun unmerged(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun focused(scene: ImageComposeScene) = nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
    private suspend fun assertFocused(scene: ImageComposeScene, label: String) {
        frames(scene)
        val now = focused(scene)?.let(::text).orEmpty()
        assertTrue(now.startsWith(label), "expected focus on $label, was '$now'")
    }
    // Desktop maps no arrow key to a focus move, so an unconsumed D-pad press has to drive the focus manager.
    private suspend fun press(scene: ImageComposeScene, key: Key) {
        when (key) {
            Key.DirectionDown -> focusManager!!.moveFocus(FocusDirection.Down)
            Key.DirectionUp -> focusManager!!.moveFocus(FocusDirection.Up)
            Key.DirectionLeft -> focusManager!!.moveFocus(FocusDirection.Left)
            Key.DirectionRight -> focusManager!!.moveFocus(FocusDirection.Right)
            else -> focused(scene)!!.config[SemanticsActions.OnClick].action!!.invoke()
        }
        frames(scene)
    }
    private fun click(scene: ImageComposeScene, label: String) {
        clock = scene.clickWhenReady(what = "a clickable '$label'", from = clock / FRAME_NANOS) {
            nodes(scene).firstOrNull { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
        } * FRAME_NANOS
    }
    private fun capture(scene: ImageComposeScene, name: String) { System.getenv("VIPTV_PREFERENCES_CAPTURE_DIR")?.let { path ->
        File(path).mkdirs(); scene.render(4_000_000_000L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
    } }
}
