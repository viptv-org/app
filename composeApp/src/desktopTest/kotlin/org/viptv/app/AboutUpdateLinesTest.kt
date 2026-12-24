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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Rule
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.TvAboutSettings
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.app.updates.AppUpdater
import org.viptv.app.updates.LocalAppUpdater
import org.viptv.app.updates.UpdateFeeds
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class AboutUpdateLinesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Scene(width: Int, height: Int, content: @Composable () -> Unit) : AutoCloseable {
        private val scene = ImageComposeScene(width, height, Density(1f), content = content)
        private var frame = 0L
        fun render() = repeat(16) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun count(value: String) = nodes().count { value in text(it) }
        fun shows(value: String) = count(value) > 0
        fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) {
                nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && (value in text(it) ||
                    it.children.any { child -> value in text(child) }) }
            }
            render()
        }
        fun capture(name: String) {
            val folder = System.getenv("VIPTV_UPDATE_CAPTURE_DIR") ?: return
            File(folder).mkdirs()
            scene.render(frame++ * 16_666_667L).use { File(folder, "$name.png").writeBytes(it.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
        }
        override fun close() = scene.close()
    }

    private data class Page(val name: String, val width: Int, val desktop: Boolean = false)

    private val pages = listOf(
        Page("phone", 390),
        Page("tablet", 834),
        Page("desktop", 1280, desktop = true),
    )

    private fun checkPages(layout: Page, configure: (FakeUpdatePlatform) -> Unit = {}, check: (Scene, AppUpdater) -> Unit) {
        val platform = FakeUpdatePlatform(feedJson(1300)).also(configure)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val updater = AppUpdater(platform, scope) { UpdateFeeds("https://viptv.example/updates/android/update.json") }
        try {
            Scene(layout.width, 2600) {
                ViptvTheme(pointer = layout.desktop) {
                    CompositionLocalProvider(LocalAppUpdater provides updater) {
                        Box(Modifier.fillMaxSize().background(Palette.background)) {
                            SettingsScreen(local = false, addons = emptyList(), enabledAddonIds = emptySet(), busy = false, error = null,
                                sessionNotice = null, install = {}, toggle = { _, _ -> }, remove = {}, profiles = {}, leave = {},
                                initialSection = "About", desktop = layout.desktop, serverAddress = "https://viptv.example/")
                        }
                    }
                }
            }.use { scene ->
                scene.render()
                check(scene, updater)
            }
        } finally {
            scope.cancel()
        }
    }

    private fun checkTv(configure: (FakeUpdatePlatform) -> Unit = {}, builtIn: String? = null, check: (Scene, AppUpdater) -> Unit) {
        val platform = FakeUpdatePlatform(feedJson(1300)).also(configure)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val updater = AppUpdater(platform, scope) { UpdateFeeds("https://viptv.example/updates/android/update.json", builtIn) }
        try {
            Scene(1920, 1080) {
                ViptvTheme(television = true) {
                    CompositionLocalProvider(LocalAppUpdater provides updater) {
                        Box(Modifier.fillMaxSize().background(Palette.background)) {
                            TvAboutSettings(local = false, address = "https://viptv.example/", profileName = "Alex", addonCount = 3,
                                enabledCount = 2, error = null, notice = null, scale = 1f, initial = FocusRequester(), sidebar = FocusRequester())
                        }
                    }
                }
            }.use { scene ->
                scene.render()
                check(scene, updater)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun everyLayoutShowsNotCheckedYetOnceBeforeTheFirstCheck() {
        val check: (Scene, AppUpdater) -> Unit = { scene, _ ->
            scene.render()
            assertEquals(1, scene.count("Not checked yet"), "the line is drawn once")
            assertTrue(scene.shows("Check for updates"))
            scene.click("Check for updates")
            assertTrue(scene.shows("Up to date"))
            assertEquals(1, scene.count("Checked just now"), "the last check shows once a check has run")
            assertEquals(0, scene.count("Not checked yet"))
        }
        pages.forEach { checkPages(it, check = check) }
        checkTv(check = check)
    }

    @Test fun everyLayoutShowsTheLastCheckOnceAfterARestartWithinTheHour() {
        val fiveMinutesAgo: (FakeUpdatePlatform) -> Unit = { it.lastCheckMillis = it.now - 5 * 60_000 }
        val check: (Scene, AppUpdater) -> Unit = { scene, _ ->
            scene.render()
            assertEquals(0, scene.count("Not checked yet"), "the stale status line is gone")
            assertEquals(1, scene.count("Checked 5 min ago"), "the last check is drawn once")
            assertTrue(scene.shows("Check for updates"))
        }
        pages.forEach { checkPages(it, configure = fiveMinutesAgo, check = check) }
        checkTv(configure = fiveMinutesAgo, check = check)
    }

    @Test fun theTvPanelsMentionTheBuildsAddressOnlyWhenThereIsOne() {
        for (builtIn in listOf(null, "https://releases.example/latest/update.json")) {
            checkTv(builtIn = builtIn) { scene, _ ->
                scene.click("Version")
                assertTrue(scene.shows("Updates come from the server you are signed in to."))
                assertEquals(builtIn != null, scene.shows("they come from an address built into this app"), "Build with $builtIn")
                scene.capture(if (builtIn == null) "tv-about-build-without-address" else "tv-about-build-with-address")
            }
            checkTv(builtIn = builtIn) { scene, _ ->
                scene.click("Privacy")
                assertTrue(scene.shows("This build has no analytics"))
                assertEquals(builtIn != null, scene.shows("An update check can also go to the address built into this app"), "Privacy with $builtIn")
                scene.capture(if (builtIn == null) "tv-about-privacy-without-address" else "tv-about-privacy-with-address")
            }
        }
    }
}
