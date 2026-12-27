package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.viptv.app.components.BehindCovers
import org.viptv.app.components.LocalScreenCovers
import org.viptv.app.components.rememberScreenCovers
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.ProfileManagement
import org.viptv.app.connection.ParentAccess
import org.viptv.app.connection.ServerProfile
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.ProfileCapabilities
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.BackEntry
import org.viptv.app.state.Screen
import org.viptv.app.features.settings.addonManagementUnavailable
import org.viptv.app.state.discoverSources
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.ProfileConfiguration
import org.viptv.engine.wire.Scope
import org.viptv.engine.wire.SourceCandidate
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class LocalAddonSettingsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class FakeLocalAddons(fixture: LocalSetupFixture, listComesAfter: Duration) {
        val installed = RecordedList<IntegrationConnection>()
        val enabled = mutableSetOf<String>()
        var sourceReads = 0
        private val addon = IntegrationConnection("addon:local-fixture", "stremio", "device", null, "Local Fixture", true, 1,
            listOf(Capability.SOURCES, Capability.METADATA))

        val connection: LocalConnection = object : LocalConnection by fixture.local {
            override suspend fun addons(): List<IntegrationConnection> {
                if (installed.isNotEmpty()) delay(listComesAfter)
                return installed.toList()
            }
            override suspend fun enabledAddons(profile: String) = enabled.toSet()
            override suspend fun installAddon(profile: String, manifestUrl: String): List<IntegrationConnection> {
                if (installed.none { it.id == addon.id }) installed += addon
                enabled += addon.id
                return installed.toList()
            }
            override suspend fun commitAddonInstallation(profile: String, manifestUrl: String) { installAddon(profile, manifestUrl) }
            override suspend fun removeAddon(id: String) {
                val kept = installed.filterNot { it.id == id }
                installed.clear()
                installed.addAll(kept)
                enabled -= id
            }
            override suspend fun setAddonEnabled(profile: String, id: String, enabled: Boolean) {
                if (enabled) this@FakeLocalAddons.enabled += id else this@FakeLocalAddons.enabled -= id
            }
            override val addonsReorderable: Boolean = true
            override suspend fun reorderAddons(orderedIds: List<String>) {
                val position = orderedIds.withIndex().associate { it.value to it.index }
                val sorted = installed.sortedBy { position[it.id] ?: Int.MAX_VALUE }
                installed.clear()
                installed.addAll(sorted)
            }
            override suspend fun profileConfiguration(profile: String): ProfileConfiguration? = null
            override suspend fun profilePreferences(profile: String) = PreferencesSnapshot()
            override suspend fun sourceIntegrationSchemas(profile: String) = SourceIntegrationSnapshot()
            override suspend fun refreshHome(profile: String) = HomeSnapshot(Scope("local", "device", profile, 1), 1, rows = emptyList(), complete = true)
            override suspend fun discoveryControls(profile: String, type: String) = throw LocalFailure("Browse is unavailable for this profile.")
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                sourceReads++
                val used = installed.filter { it.id in enabled }
                return SourcesOutcome(candidates = used.map {
                    SourceCandidate("source:${it.id}", it.id, "Local Fixture 1080p", quality_height = 1080)
                })
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext) =
                RankedSources(sources)
            override suspend fun openSource(id: String) = PlaybackInput(id, "https://media.example/$id")
        }
    }

    private class Host(
        width: Int,
        height: Int,
        television: Boolean,
        compact: Boolean = false,
        desktop: Boolean = false,
        parentSettings: ProfileManagement? = null,
        listComesAfter: Duration = Duration.ZERO,
    ) : AutoCloseable {
        private val fixture = LocalSetupFixture()
        val store = FakeLocalAddons(fixture, listComesAfter)
        val controller = fixture.controller().also {
            it.local = store.connection
            it.mutable.value = ApplicationState(
                screen = Screen.Settings,
                navBack = listOf(BackEntry(Screen.Home)),
                selectedProfile = "default",
                profiles = listOf(Profile("default", "Viewer", null)),
                localMode = true,
                settingsEntrySection = "Add-ons",
                parentSettings = parentSettings,
            )
        }
        private var frame = 0L
        private var focusManager: FocusManager? = null
        private val scene = uiScene(width, height) {
            focusManager = LocalFocusManager.current
            val state by controller.state.collectAsState()
            val covers = rememberScreenCovers()
            CompositionLocalProvider(LocalScreenCovers provides covers) {
                ViptvTheme(television) {
                    Surface(Modifier.fillMaxSize(), color = Palette.background) {
                        BehindCovers(covers, television) {
                            SettingsRoute(state, controller, browser = false, television = television, compact = compact, desktop = desktop)
                        }
                    }
                }
            }
        }

        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        fun text(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun shows(value: String) = nodes().any { text(it) == value }
        fun mentions(value: String) = nodes().any { text(it).contains(value) }
        fun actions(label: String) = nodes().filter { text(it) == label && it.config.contains(SemanticsActions.OnClick) }
        fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map(::text)
        fun frames(count: Int = 24) = repeat(count) {
            fixture.clock.settle()
            scene.renderFrame(frame++ * FRAME_NANOS)
            fixture.clock.pass(FRAME)
        }
        fun until(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(fixture.clock, from = frame, what = { "$what, focused: ${focused()}" }, condition = condition)
            frames(1)
        }
        fun finish(what: String, action: suspend () -> Unit) {
            val work = fixture.clock.scope.launch { action() }
            until(what) { work.isCompleted }
        }
        fun press(label: String, last: Boolean = false) {
            val candidates = actions(label)
            assertTrue(candidates.isNotEmpty(), "no clickable '$label'; page=${nodes().map(::text).filter(String::isNotBlank)}")
            val node = if (last) candidates.last() else candidates.first()
            assertFalse(node.config.contains(SemanticsProperties.Disabled), "'$label' is disabled")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke(), "'$label' did not react")
            frames()
        }
        fun field() = nodes().single { it.config.contains(SemanticsActions.SetText) }
        fun setText(value: String) {
            field().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
            frames()
        }
        fun left() {
            val consumed = scene.sendKeyEvent(KeyEvent(Key.DirectionLeft, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.DirectionLeft, KeyEventType.KeyUp))
            if (!consumed) checkNotNull(focusManager).moveFocus(FocusDirection.Left)
        }
        fun holdFocused() {
            scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
            frame = scene.renderUntil(from = frame, what = "the add-on's manage dialog") {
                shows("Manage Local Fixture") || actions("Remove add-on").isNotEmpty()
            }
            scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
            frames()
        }
        fun capture(name: String) {
            System.getenv("VIPTV_LOCAL_ADDON_CAPTURE_DIR")?.let { path ->
                File(path).mkdirs()
                scene.render(frame++ * 16_666_667L).use { image ->
                    image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) }
                }
            }
        }
        override fun close() {
            scene.close()
            fixture.close(controller)
        }
    }

    private val card = Card(MediaIdentity("tt-local-fixture", "movie", emptyList()), provider_id = "local", title = "Local Fixture Film", badges = emptyList())

    private fun Host.verifyInstalledAddonIsUsedForSources() {
        controller.mutable.value = controller.state.value.copy(sourceTitle = card)
        finish("the end of the source search") { controller.discoverSources(card) }
        assertEquals(1, store.sourceReads, "the store's source discovery ran")
        assertTrue(controller.state.value.sources.any { it.id == "source:addon:local-fixture" },
            "the installed add-on supplied a source: ${controller.state.value.sources}")
        assertTrue(store.installed.any { it.id == "addon:local-fixture" })
    }

    private fun Host.sendForm(layout: String, television: Boolean) {
        until("$layout add-on page") { !controller.state.value.busy && controller.state.value.addonsLoaded }
        capture("$layout-before")
        assertTrue(shows("Add an add-on") || shows("Add from a link"), "$layout offers the add-on form")
        if (shows("Add an add-on")) {
            press("Add an add-on")
            until("$layout add-on URL field") { nodes().any { it.config.contains(SemanticsActions.SetText) } }
        } else {
            assertTrue(shows("Add from a link"), "$layout keeps the inline add-on form")
        }
        setText("https://addons.example/manifest.json")
        frames()
        press("Install")
        if (television) {
            until("$layout install confirmation") { shows("Install this add-on?") }
            press("Install", last = true)
        }
    }

    private fun Host.installFromForm(layout: String, television: Boolean) {
        sendForm(layout, television)
        until("$layout installed add-on") {
            store.installed.any { it.id == "addon:local-fixture" } &&
                controller.state.value.addons.any { it.id == "addon:local-fixture" } &&
                controller.state.value.addonsLoaded && !controller.state.value.busy
        }
        frames()
        assertTrue(mentions("Local Fixture"), "$layout shows the installed add-on")
        capture("$layout-installed")
    }

    private fun Host.removeFromSettings(television: Boolean) {
        if (television) {
            until("the TV add-on row focus") { focused().any { "Local Fixture" in it } }
            holdFocused()
            press("Remove add-on", last = true)
        } else {
            press("Remove", last = false)
        }
        until("the remove confirmation") { shows("Remove Local Fixture?") }
        press("Remove", last = true)
        until("the removed add-on") {
            store.installed.none { it.id == "addon:local-fixture" } &&
                controller.state.value.addons.none { it.id == "addon:local-fixture" } && !controller.state.value.busy
        }
        frames()
        assertFalse(mentions("Local Fixture"), "the removed add-on is gone")
    }

    @Test fun localPhoneAddsUsesAndRemovesAnAddonThroughSettingsRoute() {
        Host(390, 844, television = false, compact = true).use { host ->
            host.installFromForm("phone", television = false)
            host.verifyInstalledAddonIsUsedForSources()
            host.removeFromSettings(television = false)
            host.capture("phone-after")
        }
    }

    @Test fun localDesktopAddsUsesAndRemovesAnAddonThroughSettingsRoute() {
        Host(1280, 900, television = false, desktop = true).use { host ->
            host.installFromForm("desktop", television = false)
            host.verifyInstalledAddonIsUsedForSources()
            host.removeFromSettings(television = false)
            host.capture("desktop-after")
        }
    }

    @Test fun localTvAddsUsesAndRemovesAnAddonThroughSettingsRoute() {
        Host(1920, 1080, television = true).use { host ->
            host.installFromForm("tv", television = true)
            host.verifyInstalledAddonIsUsedForSources()
            host.removeFromSettings(television = true)
            host.capture("tv-after")
        }
    }

    @Test fun theFirstAddonOnTvTakesTheFocusHoweverLateTheListComes() {
        val lost = listOf(Duration.ZERO, FRAME, 1.seconds).mapNotNull { late ->
            Host(1920, 1080, television = true, listComesAfter = late).use { host ->
                host.installFromForm("tv-list-after-$late", television = true)
                host.focused().takeUnless { it.size == 1 && "Local Fixture" in it.single() }?.let { "$late: $it" }
            }
        }
        assertEquals(emptyList(), lost, "the new add-on's row has the focus")
    }

    @Test fun aListThatComesLateLeavesTheFocusInTheRail() {
        Host(1920, 1080, television = true, listComesAfter = 1.seconds).use { host ->
            host.sendForm("tv", television = true)
            host.until("the page without the new add-on") { host.focused() == listOf("Add an add-on") }
            host.left()
            host.until("the rail") { host.focused() == listOf("Add-ons") }
            assertFalse(host.mentions("Local Fixture"), "the list has not come yet")
            host.until("the new add-on") { host.mentions("Local Fixture") }
            host.frames()
            assertEquals(listOf("Add-ons"), host.focused())
        }
    }

    @Test fun localKidsAndRestrictedParentStillBlockAddonChanges() {
        val blocked = listOf(
            ProfileManagement(
                listOf(ServerProfile("default", "Viewer", kids = true)),
                ProfileCapabilities(FeatureAvailability("Available"), FeatureAvailability("Available"), FeatureAvailability("Available"),
                    FeatureAvailability("Available"), FeatureAvailability("Unsupported"), FeatureAvailability("Available")),
                ParentAccess(pin_configured = false, unlocked = false, restricted = false),
            ),
            ProfileManagement(
                listOf(ServerProfile("default", "Viewer")),
                ProfileCapabilities(FeatureAvailability("Available"), FeatureAvailability("Available"), FeatureAvailability("Available"),
                    FeatureAvailability("Available"), FeatureAvailability("Unsupported"), FeatureAvailability("Available")),
                ParentAccess(pin_configured = true, unlocked = false, restricted = true),
            ),
        )
        for (parentSettings in blocked) {
            Host(390, 844, television = false, compact = true, parentSettings = parentSettings).use { host ->
                host.until("the local parent block") {
                    !host.controller.state.value.busy && host.controller.state.value.addonsLoaded && host.shows(addonManagementUnavailable)
                }
                assertFalse(host.shows("Add an add-on"), "a blocked local profile gets no add form")
                assertTrue(host.actions("Add an add-on").isEmpty())
            }
        }
    }
}
