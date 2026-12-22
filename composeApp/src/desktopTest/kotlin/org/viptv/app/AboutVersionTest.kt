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
import org.junit.Rule
import org.viptv.app.features.settings.TvAboutSettings
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class AboutVersionTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Scene(content: @androidx.compose.runtime.Composable () -> Unit) : AutoCloseable {
        private val scene = ImageComposeScene(1920, 1080, Density(1f), content = content)
        private var frame = 0L
        fun render() = repeat(12) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
        fun shows(value: String) = nodes().any { value in text(it) }
        fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) {
                nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && (value in text(it) ||
                    it.children.any { child -> value in text(child) }) }
            }
            render()
        }
        override fun close() = scene.close()
    }

    private fun about(version: String?, check: (shows: (String) -> Boolean, click: (String) -> Unit) -> Unit) {
        val previous = System.getProperty("viptv.version.name")
        try {
            if (version == null) System.clearProperty("viptv.version.name") else System.setProperty("viptv.version.name", version)
            Scene {
                ViptvTheme(television = true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvAboutSettings(local = false, address = "https://viptv.example/", profileName = "Alex", addonCount = 3,
                        enabledCount = 2, error = null, notice = null, scale = 1f, initial = FocusRequester(), sidebar = FocusRequester())
                } }
            }.use { scene ->
                scene.render()
                check(scene::shows, scene::click)
            }
        } finally {
            if (previous == null) System.clearProperty("viptv.version.name") else System.setProperty("viptv.version.name", previous)
        }
    }

    @Test fun aboutShowsTheBuildVersionInTheRowTheBuildPanelAndDiagnostics() = about("0.1.2589+b006f28") { shows, click ->
        assertTrue(shows("0.1.2589+b006f28"))
        assertFalse(shows("Development build"))
        click("Version")
        assertTrue(shows("VIPTV 0.1.2589+b006f28"))
        click("Close")
        click("Send diagnostics")
        assertTrue(shows("0.1.2589+b006f28"))
    }

    @Test fun aboutCallsAMissingVersionADevelopmentBuild() = about(null) { shows, click ->
        assertTrue(shows("Development build"))
        assertFalse(shows("0.1.0+unknown"))
        click("Version")
        assertTrue(shows("VIPTV Development build"))
        click("Close")
        click("Send diagnostics")
        assertTrue(shows("Development build"))
    }
}