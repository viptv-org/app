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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Airplay
import com.composables.icons.lucide.Lucide
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.components.PageBackTag
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.player.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import kotlin.test.*

class ExternalScreenPickerUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val sizes = listOf("phone-390x844" to (390 to 844), "phone-landscape-844x390" to (844 to 390), "phone-short-568x320" to (568 to 320),
        "ipad-1180x820" to (1180 to 820), "ipad-portrait-820x1180" to (820 to 1180))

    private fun card(title: String) = Card(MediaIdentity("movie", "movie", emptyList()), metadata = CardMetadata(runtime_minutes = 52),
        provider_id = "addon:7", title = title, badges = emptyList(), metadata_origin = MetadataOrigin("stremio", "addon:7", "a".repeat(32)))

    private inner class Player(val width: Int, val height: Int, title: String, density: Float) : AutoCloseable {
        val search = FakeReceiverSearch()
        val picker = ExternalScreenPicker(search) { picker, opacity, modifier ->
            Box(modifier.graphicsLayer { alpha = opacity() }.semantics { contentDescription = "AirPlay"; onClick { picker.choosing = true; true } }, Alignment.Center) {
                Icon(Lucide.Airplay, null, Modifier.size(20.dp), tint = Palette.text)
            }
        }
        var screen by mutableStateOf<ExternalScreen?>(null)
        var sources by mutableStateOf(false)
        private var millis = 0L
        val scene = ImageComposeScene((width * density).toInt(), (height * density).toInt(), Density(density)) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                PlayerScreen(null, false, {}, {}, {}, title = card(title), phone = false, canvasColor = Palette.background, externalScreen = screen,
                    screenPicker = picker, sourcesOpen = sources,
                    externalFacts = flowOf(PlayerFact.Progress(842_000, 3_132_000), PlayerFact.Status("Playing")))
            }
        } }

        fun frame() { scene.render(millis * 1_000_000L).close(); millis += 16 }
        suspend fun advance(by: Long) { val target = millis + by; while (millis <= target) { frame(); delay(1) } }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        private fun tagged(tag: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        val button get() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("AirPlay") == true }
        val back get() = assertNotNull(tagged(PageBackTag)).boundsInRoot
        val controls get() = tagged(PlayerChromeTag) != null
        fun title(text: String) = nodes().first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }.boundsInRoot
        fun press() = assertNotNull(button).config[SemanticsActions.OnClick].action!!()
        fun capture(name: String) = System.getenv("VIPTV_SCREEN_PICKER_CAPTURE_DIR")?.let { path ->
            File(path).mkdirs()
            scene.render(millis * 1_000_000L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
        }
        override fun close() = scene.close()
    }

    private fun player(width: Int = 844, height: Int = 390, title: String = "Harbour Lights", density: Float = 1f, block: suspend Player.() -> Unit): Unit =
        runBlocking { Player(width, height, title, density).use { it.advance(500); it.block() } }

    @Test fun theButtonAppearsInTheFrameAReceiverIsFound() = player {
        assertNull(button)
        search.find(true); frame()
        assertNotNull(button)
        search.find(false); frame()
        assertNull(button)
    }

    @Test fun theButtonStaysWhileTheTvPlaysSoThePictureCanComeBack() = player {
        screen = ExternalScreen("Living Room"); frame()
        assertNotNull(button)
        screen = null; frame()
        assertNull(button)
    }

    @Test fun theTargetSitsAtTheTopEndClearOfTheTitleOnEverySize() {
        val long = "The Extraordinarily Long Voyage of the Harbour Lights and Everyone Who Sailed Beneath Them"
        for ((name, size) in sizes) player(size.first, size.second, long) {
            search.find(true); advance(100)
            val target = assertNotNull(button).boundsInRoot
            assertEquals(44f, target.width, name)
            assertEquals(44f, target.height, name)
            assertEquals(back.left, width - target.right, 1f, "$name: mirrors Back")
            assertEquals(back.center.y, target.center.y, 1f, "$name: level with Back")
            assertTrue(title(long).right <= target.left, "$name: title ${title(long)}, button $target")
        }
    }

    @Test fun theSourceDrawerCoversTheButton() = player {
        search.find(true); frame()
        sources = true; advance(100)
        assertNull(button)
        sources = false; advance(100)
        assertNotNull(button)
    }

    @Test fun theControlsWaitForTheChoiceAndThenHideAndStopTheSearch() = player {
        search.find(true); frame()
        press()
        advance(controlsAutoHideMillis * 2)
        assertTrue(controls)
        assertTrue(search.running)
        picker.choosing = false
        advance(controlsAutoHideMillis + 1_000)
        assertFalse(controls)
        assertFalse(search.running)
    }

    @Test fun capturesEveryLayoutForThePr() {
        if (System.getenv("VIPTV_SCREEN_PICKER_CAPTURE_DIR") == null) return
        for ((name, size) in sizes) player(size.first, size.second, density = 2f) {
            capture("$name-before")
            search.find(true); advance(400); capture("$name-after")
            screen = ExternalScreen("Living Room"); advance(400); capture("$name-after-on-tv")
        }
    }
}
