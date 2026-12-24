package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.TvAboutSettings
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.LocalAppUpdater
import org.viptv.app.updates.UpdateFeeds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class AboutVersionPageTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val platform = FakeUpdatePlatform(feedJson(1301))
    private val updater = AppUpdater(platform, scope) { UpdateFeeds("https://viptv.example/updates/android/update.json") }

    @After fun close() = scope.cancel()

    private class Scene(width: Int, height: Int, content: @Composable () -> Unit) : AutoCloseable {
        private val scene = ImageComposeScene(width, height, Density(1f), content = content)
        private var frame = 0L
        fun render() = repeat(16) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun texts() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            .map { it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { span -> span.text }.orEmpty() }
        fun count(value: String) = texts().count { value in it }
        fun shows(value: String) = count(value) > 0
        override fun close() = scene.close()
    }

    private data class Layout(val name: String, val width: Int, val desktop: Boolean = false, val browser: Boolean = false)

    private val layouts = listOf(
        Layout("phone", 390),
        Layout("tablet", 834),
        Layout("desktop", 1280, desktop = true),
        Layout("web", 1440, browser = true),
    )

    @Composable
    private fun Page(layout: Layout) {
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            SettingsScreen(local = false, addons = emptyList(), enabledAddonIds = emptySet(), busy = false, error = null,
                sessionNotice = null, install = {}, toggle = { _, _ -> }, remove = {}, profiles = {}, leave = {},
                initialSection = "About", desktop = layout.desktop, browser = layout.browser,
                serverAddress = "https://viptv.example/")
        }
    }

    private fun page(layout: Layout, version: String?, withUpdater: Boolean, check: (Scene) -> Unit) {
        withLauncherVersion(version) {
            Scene(layout.width, 2600) {
                ViptvTheme(pointer = layout.desktop) {
                    if (withUpdater) CompositionLocalProvider(LocalAppUpdater provides updater) { Page(layout) } else Page(layout)
                }
            }.use { scene ->
                scene.render()
                check(scene)
            }
        }
    }

    @Test fun everyPageLayoutShowsTheVersionTheUpdaterCarriesExactlyOnce() = layouts.forEach { layout ->
        val withUpdater = layout.browser.not()
        page(layout, version = "0.1.2589+b006f28", withUpdater = withUpdater) { scene ->
            val shown = if (withUpdater) updater.state.value.versionName else "0.1.2589+b006f28"
            assertEquals(1, scene.count(shown), "${layout.name}: the version line is drawn once")
            assertTrue(scene.shows("Version $shown"), layout.name)
            assertFalse(scene.shows("Experimental build"), layout.name)
        }
    }

    @Test fun everyPageLayoutCallsAMissingVersionADevelopmentBuild() = layouts.forEach { layout ->
        page(layout, version = null, withUpdater = false) { scene ->
            assertEquals(1, scene.count("Development build"), "${layout.name}: one version line")
            assertFalse(scene.shows("Version Development build"), layout.name)
            assertFalse(scene.shows("0.1.0+unknown"), layout.name)
            assertFalse(scene.shows("Experimental build"), layout.name)
        }
    }

    @Test fun theTvAboutRowCarriesTheSameVersion() = listOf("0.1.2589+b006f28", null).forEach { version ->
        withLauncherVersion(version) {
            Scene(1920, 1080) {
                ViptvTheme(television = true) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvAboutSettings(local = false, address = "https://viptv.example/", profileName = "Alex", addonCount = 3,
                        enabledCount = 2, error = null, notice = null, scale = 1f, initial = FocusRequester(), sidebar = FocusRequester())
                } }
            }.use { scene ->
                scene.render()
                val shown = version ?: "Development build"
                assertEquals(1, scene.count(shown), "TV: one version row, $shown")
                assertFalse(scene.shows("Experimental build"), "TV $shown")
            }
        }
    }

    private fun withLauncherVersion(version: String?, body: () -> Unit) {
        val previous = System.getProperty("viptv.version.name")
        try {
            if (version == null) System.clearProperty("viptv.version.name") else System.setProperty("viptv.version.name", version)
            body()
        } finally {
            if (previous == null) System.clearProperty("viptv.version.name") else System.setProperty("viptv.version.name", previous)
        }
    }
}