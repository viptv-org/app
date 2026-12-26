package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.settings.TvSourceIntegrations
import org.viptv.app.features.settings.TvXtreamConnections
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.MutationKind
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.Screen
import org.viptv.app.state.checkXtreamConnection
import org.viptv.app.state.deleteXtreamConnection
import org.viptv.app.state.retryMutation
import org.viptv.app.state.setXtreamDefaultLive
import org.viptv.app.state.syncXtreamConnection
import org.viptv.app.state.xtreamTarget
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.viptv.app.components.ServerMessages

private object TvFocusNoSession : RemoteSessionStore {
    override suspend fun read(): SavedRemoteSession? = null
    override suspend fun save(session: SavedRemoteSession) = Unit
    override suspend fun clear() = Unit
}

private val tvXtreamFailureTarget = MutationTarget(MutationKind.Xtream, xtreamTarget(1))
private const val tvScale = 0.5f

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(240)
class TvXtreamRemoteFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class ScreenKind { Connections, SourceIntegrations }

    private enum class Retried(val label: String, val running: String, val path: String, val failed: String) {
        Sync("Sync now", "Syncing…", "/api/iptv/connections/1/refresh", "Could not sync this connection."),
        Check("Check info", "Checking…", "/api/iptv/connections/1/check", "Could not check this connection."),
        Default("Use as default live playlist", "Setting default…", "/api/iptv/live-default", "Could not save this change."),
    }

    private val failureTarget get() = tvXtreamFailureTarget
    private val reason = "Could not remove this connection. ${ServerMessages.REQUEST_REFUSED}"

    private class Ui(val kind: ScreenKind, names: List<String> = listOf("Harbor TV", "Meadow TV"), defaultCatalog: Long = 2L,
        refuse: Boolean = false, unreachable: Boolean = false) : AutoCloseable {
        val server = SettingsReadsServer().apply {
            connections = names
            this.defaultCatalog = defaultCatalog
            refuseActions = refuse
            unreachableActions = unreachable
        }
        val clock = ControllerClock()
        private val remote = RemoteConnection("https://watch.example", TvFocusNoSession, clock.server { server.answer(this, it) })
        val controller = ApplicationController(clock.scope, TvFocusNoSession)
        val state get() = controller.state.value
        val first = FocusRequester()
        private val sidebar = FocusRequester()
        private var focusManager: FocusManager? = null
        private var frame = 0L
        private val scene: ImageComposeScene

        init {
            requireUiThread()
            controller.connection = remote
            controller.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "1",
                profiles = listOf(Profile("1", "Sam", null)), accountRole = "owner", manageAccount = true, manageIntegrations = true,
                xtreamConnections = names.withIndex().map { (index, name) ->
                    XtreamConnection(index + 1L, name, XtreamScopes(true, true, true, true), true, XtreamRefresh("succeeded", null))
                }, xtreamDefaultLive = defaultCatalog)
            scene = uiScene(Surfaces.tv.width, Surfaces.tv.height, Density(Surfaces.tv.density, Surfaces.tv.fontScale)) {
                focusManager = LocalFocusManager.current
                ViptvTheme(television = true) {
                    val shown by controller.state.collectAsState()
                    val pending = remember(shown.mutations) { PendingMutationUi(shown.mutations, controller::retryMutation) }
                    CompositionLocalProvider(LocalPendingMutation provides pending, LocalTvTextScale provides 1f) {
                        Surface(Modifier.fillMaxSize(), color = Palette.background) {
                            when (kind) {
                                ScreenKind.Connections -> TvXtreamConnections(shown.xtreamConnections, shown.xtreamDefaultLive, false, null, null,
                                    true, "", tvScale, first, sidebar, request = {}, create = { _, _, _, _, _, _ -> },
                                    update = { _, _, _, _ -> }, replacePassword = { _, _, _ -> },
                                    sync = { controller.syncXtreamConnection(it) }, setDefault = { controller.setXtreamDefaultLive(it) },
                                    remove = { controller.deleteXtreamConnection(it) }, check = { controller.checkXtreamConnection(it) })
                                ScreenKind.SourceIntegrations -> TvSourceIntegrations(SourceIntegrationSnapshot(), true, false, null,
                                    {}, { _, _, _ -> }, {}, tvScale, first, sidebar, "Sam", true, true,
                                    shown.xtreamConnections, null, shown.xtreamDefaultLive, shown.xtreamNotice, true, "",
                                    { _, _, _, _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> },
                                    { controller.syncXtreamConnection(it) }, { controller.checkXtreamConnection(it) },
                                    { controller.setXtreamDefaultLive(it) }, { controller.deleteXtreamConnection(it) })
                            }
                        }
                    }
                }
            }
            frames(12)
            runCatching { first.requestFocus() }
            waitFor("Harbor TV focused") { focusedLabel().orEmpty().contains("Harbor TV") }
        }

        fun frames(count: Int = 10) = repeat(count) {
            clock.settle()
            scene.renderFrame(frame++ * FRAME_NANOS)
            clock.pass(FRAME)
        }

        fun waitFor(what: String, condition: () -> Boolean) {
            var left = 120
            while (!condition()) {
                frames(2)
                assertTrue(--left > 0, "timed out waiting for $what; focus=${focusedLabel()} shown=${labels().take(35)}")
            }
        }

        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun labels(): List<String> = nodes().map(::text).filter(String::isNotBlank)
        fun shows(label: String) = labels().any { it == label || it.startsWith("$label ") }
        fun focusedLabel(): String? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::text)
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
            .ifEmpty { node.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }

        fun press(key: Key) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
            val direction = when (key) {
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                else -> null
            }
            if (!consumed && direction != null) requireNotNull(focusManager).moveFocus(direction)
            frames(8)
        }

        fun moveDownTo(label: String) {
            var steps = 0
            while (focusedLabel() != label && steps++ < 18) press(Key.DirectionDown)
            assertEquals(label, focusedLabel(), "the remote reaches $label")
        }

        fun openAccount(name: String) {
            if (name != "Harbor TV") {
                var steps = 0
                while (focusedLabel().orEmpty().contains(name).not() && steps++ < 4) press(Key.DirectionDown)
            }
            waitFor("$name focused") { focusedLabel().orEmpty().contains(name) }
            press(Key.Enter)
            waitFor("account actions") { shows("Sync now") && focusedLabel() == "Sync now" }
        }

        fun openRemoveConfirmation() {
            openAccount("Harbor TV")
            moveDownTo("Remove connection")
            press(Key.Enter)
            waitFor("Remove focused") { focusedLabel() == "Remove" }
        }

        fun mutationPending(id: Long = 1) = state.mutations.isPending(MutationTarget(MutationKind.Xtream, xtreamTarget(id)))
        fun mutationFailure(id: Long = 1) = state.mutations.failure(MutationTarget(MutationKind.Xtream, xtreamTarget(id)))

        override fun close() {
            server.held.values.forEach { it.complete(Unit) }
            scene.close()
            controller.job?.cancel()
            clock.close()
            remote.close()
        }
    }

    private fun both(block: (ScreenKind) -> Unit) {
        for (kind in ScreenKind.entries) block(kind)
    }

    @Test fun accountPageOrdersCheckAfterSyncAndRemoveLast() = both { kind ->
        Ui(kind, refuse = false).use { ui ->
            ui.openAccount("Harbor TV")
            assertEquals("Sync now", ui.focusedLabel())
            ui.press(Key.DirectionDown); assertEquals("Check info", ui.focusedLabel())
            ui.press(Key.DirectionDown); assertEquals("Use as default live playlist", ui.focusedLabel())
            ui.press(Key.DirectionDown); assertEquals("Edit name and content", ui.focusedLabel())
            ui.press(Key.DirectionDown); assertEquals("Replace password", ui.focusedLabel())
            ui.press(Key.DirectionDown); assertEquals("Remove connection", ui.focusedLabel())
            ui.press(Key.DirectionDown); assertEquals("Back", ui.focusedLabel())
        }
    }

    @Test fun removalPendingFocusesNextRowAndSuccessStaysThere() = both { kind ->
        Ui(kind, refuse = false).use { ui ->
            ui.openRemoveConfirmation()
            ui.server.hold("/api/iptv/connections/1")
            ui.press(Key.Enter)
            ui.waitFor("next row focused while the removal runs") {
                ui.mutationPending() && ui.focusedLabel().orEmpty().contains("Meadow TV") && !ui.shows("Harbor TV")
            }
            ui.server.release("/api/iptv/connections/1")
            ui.waitFor("removal settled") { !ui.mutationPending() }
            assertTrue(ui.focusedLabel().orEmpty().contains("Meadow TV"), "$kind kept focus on the next row after success: ${ui.focusedLabel()}")
        }
    }

    @Test fun removalOfLastRowFocusesPreviousRow() = both { kind ->
        Ui(kind, refuse = false).use { ui ->
            ui.openAccount("Meadow TV")
            ui.moveDownTo("Remove connection")
            ui.press(Key.Enter)
            ui.waitFor("Remove focused") { ui.focusedLabel() == "Remove" }
            ui.server.hold("/api/iptv/connections/2")
            ui.press(Key.Enter)
            ui.waitFor("previous row focused while the removal runs") {
                ui.mutationPending(2) && ui.focusedLabel().orEmpty().contains("Harbor TV") && !ui.shows("Meadow TV")
            }
            ui.server.release("/api/iptv/connections/2")
            ui.waitFor("removal settled") { !ui.mutationPending(2) }
            assertTrue(ui.focusedLabel().orEmpty().contains("Harbor TV"), "$kind focused the previous row: ${ui.focusedLabel()}")
        }
    }

    @Test fun removalOfOnlyRowFocusesAdd() = both { kind ->
        Ui(kind, names = listOf("Harbor TV"), refuse = false).use { ui ->
            ui.openRemoveConfirmation()
            ui.server.hold("/api/iptv/connections/1")
            ui.press(Key.Enter)
            ui.waitFor("Add focused while the removal runs") {
                ui.mutationPending() && ui.focusedLabel().orEmpty().contains("Add")
            }
            ui.server.release("/api/iptv/connections/1")
            ui.waitFor("removal settled") { !ui.mutationPending() }
            assertTrue(ui.focusedLabel().orEmpty().contains("Add"), "$kind focused Add: ${ui.focusedLabel()}")
        }
    }

    @Test fun removalRefusalReturnsToTheRowWhenTheRemoteStayed() = both { kind ->
        Ui(kind, refuse = true).use { ui ->
            ui.openRemoveConfirmation()
            ui.server.hold("/api/iptv/connections/1")
            ui.press(Key.Enter)
            ui.waitFor("next row focused while pending") {
                ui.mutationPending() && ui.focusedLabel().orEmpty().contains("Meadow TV")
            }
            ui.server.release("/api/iptv/connections/1")
            ui.waitFor("refusal returns the row and focus") {
                ui.mutationFailure() != null && ui.shows("Harbor TV") && ui.focusedLabel().orEmpty().contains("Harbor TV")
            }
            assertTrue(ui.shows(reason), "$kind shows the refusal")
        }
    }

    @Test fun removalRefusalLeavesTheRemoteWhereItMoved() = both { kind ->
        Ui(kind, refuse = true).use { ui ->
            ui.openRemoveConfirmation()
            ui.server.hold("/api/iptv/connections/1")
            ui.press(Key.Enter)
            ui.waitFor("next row focused while pending") {
                ui.mutationPending() && ui.focusedLabel().orEmpty().contains("Meadow TV")
            }
            ui.press(Key.DirectionDown)
            ui.waitFor("Add focused by the person") { ui.focusedLabel().orEmpty().contains("Add") }
            ui.server.release("/api/iptv/connections/1")
            ui.waitFor("refusal shows the returned row") {
                ui.mutationFailure() != null && ui.shows("Harbor TV") && ui.shows(reason)
            }
            ui.frames(8)
            assertTrue(ui.focusedLabel().orEmpty().contains("Add"), "$kind left the remote on Add: ${ui.focusedLabel()}")
        }
    }

    @Test fun removalSuccessDoesNotPullTheRemoteToFirst() = both { kind ->
        Ui(kind, refuse = false).use { ui ->
            ui.openRemoveConfirmation()
            ui.server.hold("/api/iptv/connections/1")
            ui.press(Key.Enter)
            ui.waitFor("next row focused while pending") {
                ui.mutationPending() && ui.focusedLabel().orEmpty().contains("Meadow TV")
            }
            ui.press(Key.DirectionDown)
            ui.waitFor("Add focused by the person") { ui.focusedLabel().orEmpty().contains("Add") }
            ui.server.release("/api/iptv/connections/1")
            ui.waitFor("removal settled") { !ui.mutationPending() }
            ui.frames(8)
            assertTrue(ui.focusedLabel().orEmpty().contains("Add"), "$kind did not pull focus to first: ${ui.focusedLabel()}")
        }
    }

    @Test fun retryOfRemovalFocusesTheNextRowWhilePending() = both { kind ->
        Ui(kind, unreachable = true).use { ui ->
            ui.openRemoveConfirmation()
            ui.server.hold("/api/iptv/connections/1")
            ui.press(Key.Enter)
            ui.waitFor("next row focused while pending") { ui.mutationPending() && ui.focusedLabel().orEmpty().contains("Meadow TV") }
            ui.server.release("/api/iptv/connections/1")
            ui.waitFor("the lost answer brought the row and its Retry back") {
                ui.mutationFailure() != null && ui.shows("Harbor TV") && ui.focusedLabel().orEmpty().contains("Harbor TV")
            }
            ui.waitFor("Retry is drawn") { ui.shows("Retry") }
            ui.moveDownTo("Retry")
            ui.server.unreachableActions = false
            ui.server.hold("/api/iptv/connections/1")
            ui.press(Key.Enter)
            ui.waitFor("next row focused after Retry while pending") {
                ui.mutationPending() && ui.focusedLabel().orEmpty().contains("Meadow TV") && !ui.shows("Harbor TV")
            }
            ui.server.release("/api/iptv/connections/1")
            ui.waitFor("retry settled") { !ui.mutationPending() }
            assertTrue(ui.focusedLabel().orEmpty().contains("Meadow TV"), "$kind stayed on the next row after Retry: ${ui.focusedLabel()}")
        }
    }

    private fun failOnPage(ui: Ui, action: Retried) {
        ui.openAccount("Harbor TV")
        if (action != Retried.Sync) ui.moveDownTo(action.label)
        ui.waitFor("${action.label} focused") { ui.focusedLabel() == action.label }
        ui.press(Key.Enter)
        ui.waitFor("${action.label} failed") { ui.mutationFailure() != null && ui.shows("${action.failed} Try again.") }
    }

    @Test fun retryOfSyncCheckAndDefaultFromTheListFocusesTheAccountRow() = both { kind ->
        for (action in Retried.entries) {
            Ui(kind, unreachable = true).use { ui ->
                failOnPage(ui, action)
                ui.moveDownTo("Back")
                ui.press(Key.Enter)
                ui.waitFor("the account row with its failure") {
                    ui.shows("Harbor TV") && ui.shows("Retry") && ui.focusedLabel().orEmpty().contains("Harbor TV")
                }
                ui.moveDownTo("Retry")
                ui.server.hold(action.path)
                ui.press(Key.Enter)
                ui.waitFor("${action.label} retried in the list") {
                    ui.mutationPending() && ui.focusedLabel().orEmpty().contains("Harbor TV")
                }
                ui.server.release(action.path)
                ui.waitFor("${action.label} retry settled") { !ui.mutationPending() }
                assertTrue(ui.focusedLabel().orEmpty().contains("Harbor TV"), "$kind $action kept focus on the account row: ${ui.focusedLabel()}")
            }
        }
    }

    @Test fun retryOnTheAccountPageFocusesTheRepeatedAction() = both { kind ->
        for (action in Retried.entries) {
            Ui(kind, unreachable = true).use { ui ->
                failOnPage(ui, action)
                assertTrue(ui.focusedLabel() == action.label, "$kind $action stayed on the action after refusal: ${ui.focusedLabel()}")
                ui.moveDownTo("Retry")
                ui.server.hold(action.path)
                if (action != Retried.Default) ui.server.unreachableActions = false
                ui.press(Key.Enter)
                ui.waitFor("${action.running} focused after Retry") {
                    ui.mutationPending() && ui.focusedLabel() == action.running
                }
                ui.server.release(action.path)
                ui.waitFor("${action.label} retry settled") { !ui.mutationPending() }
                assertEquals(action.label, ui.focusedLabel(), "$kind $action returned focus to the repeated action")
            }
        }
    }
}
