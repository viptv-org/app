@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import org.junit.Rule
import org.viptv.app.components.PageBackTag
import org.viptv.app.components.textChromeWidth
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.features.settings.accountSecurityLead
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.BackEntry
import org.viptv.app.state.Screen
import org.viptv.app.state.SettingsPage
import org.viptv.app.state.navigateBack
import org.viptv.app.state.showSettingsPage
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private object OnePaneNoSession : RemoteSessionStore {
    override suspend fun read(): SavedRemoteSession? = null
    override suspend fun save(session: SavedRemoteSession) = Unit
    override suspend fun clear() = Unit
}

class SettingsOnePaneUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun settingsState(localMode: Boolean = true) = ApplicationState(screen = Screen.Settings,
        navBack = listOf(BackEntry(Screen.Home)), selectedProfile = "1", localMode = localMode)

    private class Harness(scale: Float, start: ApplicationState, remote: Boolean = false, height: Int = 768) : AutoCloseable {
        private val clock = ControllerClock()
        private val connection = if (remote) RemoteConnection("https://watch.example", OnePaneNoSession,
            clock.server { respond("{}", HttpStatusCode.NotFound) }, browserMode = false) else null
        val controller = ApplicationController(clock.scope, OnePaneNoSession).also {
            it.connection = connection
            it.mutable.value = start
        }
        var systemBack: (() -> Unit)? = null
        var density by mutableStateOf(Density(1f, scale))
        var size by mutableStateOf(1024 to height)
        private var frame = 0L
        private val scene = uiScene(1440, 1200, Density(1f)) {
            val state by controller.state.collectAsState()
            CompositionLocalProvider(LocalDensity provides density) {
                ViptvTheme {
                    Surface(Modifier.size(size.first.dp, size.second.dp), color = Palette.background) {
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.width(textChromeWidth(92.dp)).fillMaxHeight())
                            Box(Modifier.weight(1f)) {
                                SettingsRoute(state, controller, browser = false, television = false,
                                    entryBackChanged = { systemBack = it })
                            }
                        }
                    }
                }
            }
        }
        fun await(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(clock, from = frame, what = { what }, condition = condition)
        }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun rowsOf(node: SemanticsNode): List<String> = texts(node)
        private fun texts(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
        private fun described(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        fun shows(value: String): Boolean = nodes().any { value in texts(it) || value in described(it) }
        fun showsPrefix(prefix: String): Boolean = nodes().any { texts(it).any { text -> text.startsWith(prefix) } || described(it).any { text -> text.startsWith(prefix) } }
        fun hasBack(): Boolean = nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == PageBackTag }
        fun listShown(): Boolean = shows("Switch profile")
        fun prefsShown(): Boolean = shows("Load settings")
        fun addonsShown(): Boolean = showsPrefix("Add-ons find the movies")
        fun accountShown(): Boolean = shows(accountSecurityLead)
        fun passwordShown(): Boolean = shows("Change password")
        fun click(value: String) {
            var target: SemanticsNode? = null
            await("a clickable '$value'") {
                target = nodes().firstOrNull { (value in texts(it) || value in described(it)) && it.config.contains(SemanticsActions.OnClick) }
                target != null
            }
            assertTrue(target!!.config[SemanticsActions.OnClick].action!!.invoke())
        }
        fun clickBack() {
            var target: SemanticsNode? = null
            await("the Back control") {
                target = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == PageBackTag && it.config.contains(SemanticsActions.OnClick) }
                target != null
            }
            assertTrue(target!!.config[SemanticsActions.OnClick].action!!.invoke())
        }
        fun scrollable(): SemanticsNode = nodes().single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        fun scrollOffset(): Float = scrollable().config[SemanticsProperties.VerticalScrollAxisRange].value()
        fun settledScroll(): Float {
            var last = -1f
            var stable = 0
            while (stable < 3) {
                frame = scene.renderUntil(clock, from = frame, what = { "the list to settle" }) { true }
                clock.pass(FRAME)
                val now = scrollOffset()
                if (now == last) stable++ else { last = now; stable = 0 }
            }
            return last
        }
        override fun close() { scene.close(); clock.close(); connection?.close() }
    }

    @Test fun theSectionTakesAPaneOfItsOwnOnlyBelowAPhoneWidth() {
        for (scale in listOf(1f, 1.3f, 2f)) {
            val split = scale >= 2f
            Harness(scale, settingsState()).use { ui ->
                ui.await("@${scale}x: the Settings list") { ui.listShown() }
                assertEquals(!split, ui.addonsShown(), "@${scale}x: the Add-ons pane should ${if (split) "not " else ""}stand beside the list")
                assertFalse(ui.hasBack(), "@${scale}x: the list has a Back control")
                ui.click("Playback")
                ui.await("@${scale}x: the Playback section") { ui.prefsShown() }
                assertEquals(!split, ui.listShown(), "@${scale}x: the list should ${if (split) "not " else ""}stay beside the open section")
                assertEquals(split, ui.hasBack(), "@${scale}x: the open section should ${if (split) "" else "not "}have a Back control")
                assertEquals(SettingsPage("Playback", subpage = split), ui.controller.state.value.settingsPage, "@${scale}x: the section's Back level")
                if (split) {
                    assertNotNull(ui.systemBack, "@${scale}x: system Back must reach the open section")
                    ui.clickBack()
                    ui.await("@${scale}x: Back to the list") { ui.listShown() && !ui.prefsShown() }
                    assertEquals(SettingsPage(), ui.controller.state.value.settingsPage, "@${scale}x: the list must not stay a sub-page")
                    assertEquals(null, ui.systemBack, "@${scale}x: the list must leave system Back to the parent screen")
                } else {
                    assertEquals(null, ui.systemBack, "@${scale}x: two panes are not a sub-page")
                }
            }
        }
    }

    @Test fun backAndSystemBackReturnToTheListFromAnOpenSection() {
        Harness(2f, settingsState()).use { ui ->
            ui.await("the Settings list") { ui.listShown() }
            ui.click("Playback")
            ui.await("the Playback section open") { ui.prefsShown() && !ui.listShown() && ui.hasBack() }
            val systemBack = assertNotNull(ui.systemBack, "system Back was not routed into the open section")
            systemBack(); ui.await("system Back to the list") { ui.listShown() && !ui.prefsShown() }
            ui.click("Playback")
            ui.await("the Playback section open again") { ui.prefsShown() && !ui.listShown() && ui.hasBack() }
            ui.clickBack()
            ui.await("the Back control to the list") { ui.listShown() && !ui.prefsShown() }
            ui.click("Playback")
            ui.await("the Playback section open a third time") { ui.prefsShown() && !ui.listShown() && ui.hasBack() }
            ui.controller.navigateBack(); ui.await("navigateBack to the list") { ui.listShown() && !ui.prefsShown() }
        }
    }

    @Test fun onePaneBackFromPasswordGoesToAccountThenTheList() {
        Harness(2f, settingsState(localMode = false), remote = true, height = 1100).use { ui ->
            ui.await("the Settings list") { ui.listShown() }
            ui.click("Account & security")
            ui.await("the Account section") { ui.accountShown() && !ui.listShown() && ui.hasBack() }
            ui.controller.showSettingsPage(SettingsPage("Password"))
            ui.await("the Password section") { ui.passwordShown() && !ui.accountShown() && ui.hasBack() }
            assertEquals(SettingsPage("Password", subpage = true), ui.controller.state.value.settingsPage)
            assertNotNull(ui.systemBack, "system Back must stay in Settings on the Password page")
            ui.clickBack()
            ui.await("the Back control from Password to Account") { ui.accountShown() && !ui.passwordShown() && !ui.listShown() && ui.hasBack() }
            assertEquals(SettingsPage("Account", subpage = true), ui.controller.state.value.settingsPage)
            ui.clickBack()
            ui.await("the Back control from Account to the list") { ui.listShown() && !ui.accountShown() && ui.hasBack() == false }
            assertEquals(SettingsPage(), ui.controller.state.value.settingsPage)
        }
    }

    @Test fun systemBackFromPasswordStepsBackToAccountThenTheList() {
        Harness(2f, settingsState(localMode = false), remote = true, height = 1100).use { ui ->
            ui.await("the Settings list") { ui.listShown() }
            ui.click("Account & security")
            ui.await("the Account section") { ui.accountShown() && !ui.listShown() && ui.hasBack() }
            ui.controller.showSettingsPage(SettingsPage("Password"))
            ui.await("the Password section") { ui.passwordShown() && !ui.accountShown() && ui.hasBack() }
            val systemBack = assertNotNull(ui.systemBack, "system Back must stay in Settings on the Password page")
            systemBack(); ui.await("system Back from Password to Account") { ui.accountShown() && !ui.passwordShown() && !ui.listShown() }
            assertEquals(SettingsPage("Account", subpage = true), ui.controller.state.value.settingsPage)
            val listBack = assertNotNull(ui.systemBack, "system Back must return from Account to the list")
            listBack(); ui.await("system Back from Account to the list") { ui.listShown() && !ui.accountShown() }
            assertEquals(SettingsPage(), ui.controller.state.value.settingsPage)
        }
    }

    @Test fun backKeepsTheListsPlace() {
        Harness(2f, settingsState()).use { ui ->
            ui.await("the Settings list") { ui.listShown() }
            ui.scrollable().config[SemanticsActions.ScrollBy]!!.action!!.invoke(0f, 400f)
            ui.await("the list to scroll") { ui.scrollOffset() > 0f }
            val scrolled = ui.settledScroll()
            assertTrue(scrolled > 100f, "the list did not scroll far: $scrolled")
            ui.click("Playback")
            ui.await("Playback as the only pane") { ui.hasBack() && ui.prefsShown() }
            ui.clickBack()
            ui.await("the list after Back") { !ui.hasBack() && !ui.prefsShown() }
            val restored = ui.settledScroll()
            assertTrue(abs(restored - scrolled) <= 1f, "the list moved from $scrolled to $restored")
        }
    }

    @Test fun anOpenSectionStaysOpenAcrossTextSizeAndRotation() {
        Harness(1f, settingsState()).use { ui ->
            ui.await("the Settings panes") { ui.listShown() && ui.addonsShown() }
            ui.click("Playback")
            ui.await("the Playback section beside the list") { ui.prefsShown() && ui.listShown() && !ui.hasBack() }
            ui.density = Density(1f, 2f)
            ui.await("the open section alone at 2.0 text") { ui.prefsShown() && !ui.listShown() && ui.hasBack() }
            ui.density = Density(1f, 1f)
            ui.await("the open section beside the list again at 1.0 text") { ui.prefsShown() && ui.listShown() && !ui.hasBack() }
            ui.density = Density(1f, 2f)
            ui.await("the open section alone at 2.0 text again") { ui.prefsShown() && !ui.listShown() && ui.hasBack() }
            ui.size = 1280 to 800
            ui.await("the open section beside the list on a wider tablet") { ui.prefsShown() && ui.listShown() && !ui.hasBack() }
            ui.size = 1024 to 768
            ui.await("the open section alone back at 1024") { ui.prefsShown() && !ui.listShown() && ui.hasBack() }
            ui.size = 768 to 1024
            ui.await("the open section in portrait") { ui.prefsShown() }
            assertEquals(SettingsPage("Playback", subpage = true), ui.controller.state.value.settingsPage)
        }
    }
}
