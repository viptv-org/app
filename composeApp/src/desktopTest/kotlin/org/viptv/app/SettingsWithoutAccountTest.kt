package org.viptv.app

import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.components.PageRestoreState
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.features.live.LiveAddonsSection
import org.viptv.app.features.live.LiveNoSourceHeadline
import org.viptv.app.features.live.LiveRoute
import org.viptv.app.features.live.LiveSetUp
import org.viptv.app.features.live.LiveSourceIntegrationsSection
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.features.settings.TvSettingsSidebar
import org.viptv.app.features.settings.changeConnectionBody
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.BackEntry
import org.viptv.app.state.Screen
import org.viptv.app.state.SettingsPage
import org.viptv.app.state.navigateBack
import org.viptv.app.state.openGatewaysSettings
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.showSettingsPage
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.ProfileConfiguration
import org.viptv.engine.wire.Scope
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class SettingsWithoutAccountTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val wholeListDesktop = TestSurface("desktop-1280-tall", 1280, 1400, 1f, FormFactor.Pointer)
    private val wholeListWeb = TestSurface("web-1280-tall", 1280, 1400, 1f, FormFactor.Pointer, browser = true)
    private val surfaces = listOf(Surfaces.phone, Surfaces.tablet, wholeListDesktop, wholeListWeb, Surfaces.tv)
    private val placeholders = listOf("Unavailable on this connection.", "Pairing unavailable", "Add-on pairing is not available yet.",
        "TV sign-in uses a server account", "Retry the household PIN", "Account information is unavailable.", "Loading account information…")

    private class FakeLocal(fixture: LocalSetupFixture) {
        private val addon = IntegrationConnection("addon:local-fixture", "stremio", "device", null, "Local Fixture", true, 1,
            listOf(Capability.SOURCES, Capability.METADATA))
        val connection: LocalConnection = object : LocalConnection by fixture.local {
            override suspend fun addons() = listOf(addon)
            override suspend fun enabledAddons(profile: String) = setOf(addon.id)
            override suspend fun profileConfiguration(profile: String): ProfileConfiguration? = null
            override suspend fun profilePreferences(profile: String) = PreferencesSnapshot()
            override suspend fun sourceIntegrationSchemas(profile: String) = SourceIntegrationSnapshot(listOf(
                SourceIntegrationSchema("m3u", "M3U live TV", "Needs configuration", runtime_enabled = true)))
            override suspend fun refreshHome(profile: String) = HomeSnapshot(Scope("local", "device", profile, 1), 1, rows = emptyList(), complete = true)
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit) = SourcesOutcome()
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext) = RankedSources(sources)
            override suspend fun openSource(id: String) = PlaybackInput(id, "https://media.example/$id")
        }
    }

    private inner class Host(val surface: TestSurface) : AutoCloseable {
        private val fixture = LocalSetupFixture()
        private val store = FakeLocal(fixture)
        val controller: ApplicationController = fixture.controller().also {
            it.local = store.connection
            it.mutable.value = ApplicationState(screen = Screen.Settings, navBack = listOf(BackEntry(Screen.Home)),
                selectedProfile = "default", profiles = listOf(Profile("default", "Viewer", null)),
                localMode = true, preferences = PreferencesSnapshot())
        }
        private var frame = 0L
        private var focusManager: FocusManager? = null
        val scene = uiScene(surface.width, surface.height) {
            focusManager = LocalFocusManager.current
            val state by controller.state.collectAsState()
            surface.Themed {
                when (state.screen) {
                    Screen.Settings -> SettingsRoute(state, controller, browser = surface.browser, television = surface.television,
                        compact = surface.compact, desktop = surface.desktop)
                    Screen.Live -> LiveRoute(state, controller, surface.television)
                    else -> Text("Screen: ${state.screen}")
                }
            }
        }

        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        fun text(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun label(node: SemanticsNode): String = text(node).ifEmpty { node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty() }
        fun labels(): List<String> = nodes().map(::label).filter(String::isNotBlank)
        fun shows(value: String) = labels().any { it == value }
        fun mentions(value: String) = labels().any { it.contains(value) }
        fun frames(count: Int = 24) = repeat(count) {
            fixture.clock.settle()
            scene.renderFrame(frame++ * FRAME_NANOS)
            fixture.clock.pass(FRAME)
        }
        fun until(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(fixture.clock, from = frame, what = { what }, condition = condition)
            frames(2)
        }
        fun clickable(value: String): SemanticsNode? = nodes().filter { it.config.contains(SemanticsActions.OnClick) }
            .firstOrNull { label(it) == value || label(it).startsWith("$value ") }
        fun click(value: String) {
            val what = "a clickable '$value' on ${surface.name}"
            until(what) { clickable(value) != null }
            frame = scene.clickWhenReady(what = what, from = frame) { clickable(value) }
            frames()
        }
        fun focusedLabel(): String? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let { label(it) }
        fun focusRow(label: String): Boolean {
            val node = nodes().firstOrNull { it.config.contains(SemanticsActions.OnClick) && this.label(it) == label } ?: return false
            return node.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke() == true
        }
        fun move(key: Key, direction: FocusDirection) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            if (!consumed) focusManager?.moveFocus(direction)
            frames(4)
        }

        override fun close() {
            scene.close()
            fixture.close(controller)
        }
    }

    private fun eachSurface(check: (TestSurface) -> Unit) {
        val failures = surfaces.mapNotNull { surface ->
            runCatching { check(surface) }.exceptionOrNull()?.let { "${surface.name}: ${it.message ?: it.stackTraceToString().take(400)}" }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private val deviceLabels = listOf("Profile", "Parental controls", "Playback", "Subtitles & audio", "Add-ons", "Source integrations", "Display", "About", "Help")
    private val tvDeviceLabels = listOf("Profile", "Switch profile", "Parental controls", "Playback", "Subtitles & audio", "Account", "Add-ons", "Source integrations", "Display", "About")
    private val hiddenLabels = listOf("Account & security", "Household PIN", "Devices & sessions", "Add a device", "VOD matches", "Playback gateways",
        "Delete account", "Import from Stremio", "Change server")

    @Test fun everyListedSectionWorksWithoutAnAccountOnEverySurface() = eachSurface { surface ->
        Host(surface).use { ui ->
            ui.frames(40)
            val expected = if (surface.television) tvDeviceLabels else deviceLabels
            for (label in expected) assertTrue(ui.shows(label), "${surface.name}: '$label' is listed: ${ui.labels().take(50)}")
            assertTrue(ui.shows("Change connection"), "${surface.name}: the leave row reads Change connection")
            for (hidden in hiddenLabels) assertNull(ui.clickable(hidden), "${surface.name}: '$hidden' is not listed without an account")
            val markers = mapOf(
                "Profile" to "Viewer", "Parental controls" to "Manage each local profile’s PIN in Profiles.",
                "Playback" to if (surface.television) "Next episode button" else "Autoplay next episode",
                "Subtitles & audio" to "Show subtitles",
                "Account" to "Local mode. Your profiles and progress stay on this TV.",
                "Add-ons" to "Local Fixture",
                "Source integrations" to if (surface.television) "This device keeps its sources locally." else "Accounts, playlists and providers for this profile",
                "Display" to "Accent colour", "About" to if (surface.television) "Local mode" else "VIPTV",
                "Help" to "No titles or sources",
            )
            for (label in expected - "Switch profile") {
                ui.click(label)
                ui.until("$label on ${surface.name}") { ui.mentions(markers.getValue(label)) }
                for (placeholder in placeholders) assertFalse(ui.mentions(placeholder), "${surface.name} $label shows '$placeholder'")
                if (!surface.television) {
                    ui.controller.showSettingsPage(SettingsPage())
                    ui.frames(20)
                }
            }
            if (surface.television) {
                ui.click("Switch profile")
                ui.until("the profile picker") { ui.shows("Screen: ${Screen.Profiles}") }
            }
        }
    }

    @Test fun theTvFocusOrderLandsOnlyOnListedRows() {
        Host(Surfaces.tv).use { ui ->
            ui.frames(40)
            for (hidden in hiddenLabels) assertNull(ui.clickable(hidden), "'$hidden' is not in the rail")
            ui.until("the first rail row") { ui.focusRow("Profile") && ui.focusedLabel() == "Profile" }
            val visited = mutableListOf<String>()
            repeat(12) {
                ui.focusedLabel()?.let { if (visited.lastOrNull() != it) visited += it }
                ui.move(Key.DirectionDown, FocusDirection.Down)
            }
            val rail = tvDeviceLabels + "Change connection"
            assertTrue(visited.isNotEmpty(), "the remote walks the rail")
            for (label in visited) assertTrue(label in rail, "focus landed on '$label' outside the listed rail: $visited")
            for (hidden in hiddenLabels) assertFalse(hidden in visited, "focus landed on '$hidden': $visited")
            assertEquals(tvDeviceLabels, visited.filter { it != "Change connection" }, "the rail walks its listed rows in order: $visited")
        }
    }

    @Test fun aRememberedHiddenTvSectionOpensAListedPage() {
        for (saved in listOf("Playback gateways", "VOD matches")) {
            Host(Surfaces.tv).use { ui ->
                ui.controller.mutable.value = ui.controller.state.value.copy(settingsEntrySection = saved)
                ui.frames(40)
                ui.until("a listed page for $saved") { ui.mentions("Autoplay next episode") }
                for (placeholder in placeholders) assertFalse(ui.mentions(placeholder), "$saved shows '$placeholder'")
            }
        }
        val restore = PageRestoreState().apply { lastKey = TvSettingsSection.Gateways.name }
        val scene = uiScene(960, 540) {
            ViptvTheme(true) {
                TvSettingsSidebar(TvSettingsSection.Playback, 0.5f, FocusRequester(), FocusRequester(), local = true,
                    modal = false, changeServer = false, restore = restore, reached = {}, select = {})
            }
        }
        try {
            var frame = 0L
            repeat(20) { scene.renderFrame(frame++ * 16_666_667L) }
            val nodes = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
            val labels = nodes.mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { text -> text.text } }
            assertTrue("Playback" in labels)
            assertFalse(TvSettingsSection.Gateways.label in labels)
            assertTrue(restore.focus.requestFocus(), "the remembered rail focus falls back to the selected row")
            repeat(10) { scene.renderFrame(frame++ * 16_666_667L) }
            val focused = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
                .firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
                ?.let { it.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { text -> text.text } }
            assertEquals("Playback", focused, "focus lands on a listed row")
        } finally { scene.close() }
    }

    @Test fun linksIntoHiddenPagesAreAbsentOrListedWithoutAnAccount() = eachSurface { surface ->
        if (surface.television) return@eachSurface
        Host(surface).use { ui ->
            ui.frames(40)
            ui.click("About")
            ui.until("the About page") { ui.mentions("VIPTV") }
            assertNotNull(ui.clickable("Open-source licences"), "${surface.name}: About keeps its licence row")
            ui.click("Open-source licences")
            ui.until("the licences page") { ui.mentions("Open-source licences") && ui.mentions("VIPTV application") }
            ui.controller.navigateBack(); ui.frames(20)
            ui.controller.showSettingsPage(SettingsPage()); ui.frames(20)

            ui.click("Profile")
            ui.until("the Profile page") { ui.mentions("Language") }
            ui.click("Language")
            ui.until("the language settings") { ui.mentions("Show subtitles") }
            assertEquals("Subtitles & audio", ui.controller.state.value.settingsPage?.section)
            ui.controller.showSettingsPage(SettingsPage()); ui.frames(20)

            if (surface == Surfaces.phone) {
                ui.click("Change connection")
                ui.until("the change connection dialog") { ui.mentions("Change connection?") }
                assertTrue(ui.mentions(changeConnectionBody(false)))
                ui.click("Cancel"); ui.frames(20)
            }
        }
    }

    @Test fun liveEmptyStateLinksOpenListedPagesWithoutAnAccount() {
        Host(Surfaces.phone).use { ui ->
            val page = LivePage(channels = emptyList(), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.AVAILABLE)
            ui.controller.mutable.value = ui.controller.state.value.copy(screen = Screen.Live, livePage = page)
            ui.frames(40)
            ui.until("Live's empty state") { ui.mentions(LiveNoSourceHeadline) }
            assertNotNull(ui.clickable(LiveSetUp))
            ui.click(LiveSetUp)
            ui.until("Source integrations from Live") { ui.controller.state.value.screen == Screen.Settings && ui.mentions("M3U live TV") }
            assertEquals(LiveSourceIntegrationsSection, ui.controller.state.value.settingsEntrySection)
            for (placeholder in placeholders) assertFalse(ui.mentions(placeholder))

            ui.controller.mutable.value = ui.controller.state.value.copy(screen = Screen.Live)
            ui.frames(30)
            ui.until("Live's empty state again") { ui.mentions(LiveNoSourceHeadline) }
            ui.click("Add-ons")
            ui.until("Add-ons from Live") { ui.controller.state.value.screen == Screen.Settings && ui.mentions("Local Fixture") }
            assertEquals(LiveAddonsSection, ui.controller.state.value.settingsEntrySection)
            for (placeholder in placeholders) assertFalse(ui.mentions(placeholder))
        }
    }

    @Test fun hiddenPagesCannotOpenAndEveryGroupHeadingHasRowsWithoutAnAccount() = eachSurface { surface ->
        Host(surface).use { ui ->
            ui.frames(40)
            val headings = listOf("PROFILE", "PLAYBACK", "ACCOUNT", "THIS DEVICE", "ABOUT & HELP")
            val rows = (if (surface.television) tvDeviceLabels else deviceLabels) + "Change connection"
            val order = ui.labels().filter { it in headings || it in rows }
            for (heading in headings.filter { it in order }) {
                val after = order.dropWhile { it != heading }.drop(1)
                val nextHeading = after.indexOfFirst { it in headings }
                val between = if (nextHeading < 0) after else after.take(nextHeading)
                assertTrue(between.isNotEmpty(), "${surface.name}: '$heading' has no row: $order")
            }
            if (!surface.television) {
                val before = ui.controller.state.value
                ui.controller.openGatewaysSettings()
                assertEquals(before.screen, ui.controller.state.value.screen, "Gateways cannot open without an account")
                assertEquals(before.settingsEntrySection, ui.controller.state.value.settingsEntrySection)
                ui.controller.openSettingsSection("Gateways")
                assertEquals(before.screen, ui.controller.state.value.screen)
                ui.frames(20)
                ui.controller.showSettingsPage(SettingsPage("Household PIN"))
                ui.frames(30)
                assertTrue(ui.shows("Add-ons"), "a hidden page falls back to the list")
                assertFalse(ui.mentions("Retry the household PIN"))
            }
        }
    }

    @Test fun tvAccountAndAddonsDrawNoServerOnlyControlsWithoutAnAccount() {
        Host(Surfaces.tv).use { ui ->
            ui.frames(40)
            ui.click("Account")
            ui.until("the local Account page") { ui.mentions("Local mode. Your profiles and progress stay on this TV.") }
            assertFalse(ui.mentions("Devices & sessions"), "no Devices link without an account")
            assertFalse(ui.mentions("Open server dashboard"))
            assertTrue(ui.mentions("Change connection"))

            ui.click("Add-ons")
            ui.until("the Add-ons page") { ui.mentions("Local Fixture") }
            for (placeholder in placeholders) assertFalse(ui.mentions(placeholder), "TV Add-ons shows '$placeholder'")
            ui.click("Add an add-on")
            ui.until("the add-on entry") { ui.nodes().any { it.config.contains(SemanticsActions.SetText) } }
            for (placeholder in placeholders) assertFalse(ui.mentions(placeholder), "TV add-on entry shows '$placeholder'")
        }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
