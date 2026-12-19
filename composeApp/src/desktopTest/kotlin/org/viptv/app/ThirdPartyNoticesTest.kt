package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.features.settings.SettingsInformation
import org.viptv.app.features.settings.TvAboutSettings
import org.viptv.app.features.settings.thirdPartyNotices
import org.viptv.app.resources.Res
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class ThirdPartyNoticesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Scene(width: Int, height: Int, content: @androidx.compose.runtime.Composable () -> Unit) : AutoCloseable {
        val scene = ImageComposeScene(width, height, Density(1f), content = content)
        private var frame = 0L
        fun render() = repeat(12) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
        fun shows(value: String) = nodes().any { value in text(it) }
        fun showsSoon(value: String) = runCatching { frame = scene.renderUntil(from = frame, what = value) { shows(value) } }.isSuccess
        fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) {
                nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && (value in text(it) ||
                    it.children.any { child -> value in text(child) }) }
            }
            render()
        }
        fun capture(name: String) {
            val dir = System.getenv("VIPTV_NOTICES_CAPTURE_DIR") ?: return
            File(dir).mkdirs()
            scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        }
        override fun close() = scene.close()
    }

    @Test fun everyNoticeIsBundledWithItsNameLicenceAndSource() = runBlocking {
        assertEquals(8, thirdPartyNotices.size)
        thirdPartyNotices.forEach { notice ->
            val lines = Res.readBytes("files/licenses/${notice.path}.txt").decodeToString().lines()
            assertTrue(lines[0].startsWith(notice.name), notice.name)
            assertTrue(lines[1].startsWith("Licence: "), notice.name)
            assertEquals("Source: https://${notice.source}", lines[2], notice.name)
            assertTrue(lines.drop(4).joinToString("\n").length > 500, notice.name)
        }
    }

    @Test fun tvAboutListsEveryComponentWithItsLicenceAndSource() {
        Scene(1920, 1080) {
            ViptvTheme(television = true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                TvAboutSettings(local = false, address = "https://viptv.example/", profileName = "Alex", addonCount = 3, enabledCount = 2,
                    error = null, notice = null, scale = 1f, initial = FocusRequester(), sidebar = FocusRequester())
            } }
        }.use { scene ->
            scene.render()
            scene.capture("tv-1920-about")
            scene.click("Third-party notices")
            thirdPartyNotices.forEach { notice ->
                assertTrue(scene.shows("${notice.name} — ${notice.licence}"), notice.name)
                assertTrue(scene.shows(notice.source), notice.source)
            }
            scene.capture("tv-1920-third-party")
        }
    }

    @Test fun aboutOnOtherLayoutsOpensEachNotice() {
        listOf(Triple("phone-390", 390 to 2200, true), Triple("desktop-1280", 1280 to 2000, false), Triple("desktop-1440", 1440 to 2000, false))
            .forEach { (name, size, compact) ->
                Scene(size.first, size.second) {
                    ViptvTheme { Box(Modifier.fillMaxSize().background(Palette.background)) {
                        SettingsInformation("About", local = false, address = "https://viptv.example/", compact = compact)
                    } }
                }.use { scene ->
                    scene.render()
                    thirdPartyNotices.forEach { notice ->
                        assertTrue(scene.shows("${notice.name} — ${notice.licence}"), "$name ${notice.name}")
                        assertTrue(scene.shows(notice.source), "$name ${notice.source}")
                    }
                    scene.capture("$name-about")
                    scene.click("FreeType — FreeType License")
                    assertTrue(scene.showsSoon("Source: https://gitlab.freedesktop.org/freetype/freetype"), name)
                    scene.capture("$name-freetype")
                }
            }
    }
}
