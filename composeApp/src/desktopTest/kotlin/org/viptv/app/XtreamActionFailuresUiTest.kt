package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.MutationKind
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.xtreamTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.viptv.app.components.ServerMessages

@OptIn(ExperimentalComposeUiApi::class)
@TestTimeout(240)
class XtreamActionFailuresUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class Action(val phone: String, val tv: String, val running: String?, val request: String, val path: String,
        val failed: String) {
        Sync("Sync", "Sync now", "Syncing…", "POST /api/iptv/connections/2/refresh", "/api/iptv/connections/2/refresh", "Could not sync this connection."),
        Check("Check info", "Check info", "Checking…", "POST /api/iptv/connections/2/check", "/api/iptv/connections/2/check", "Could not check this connection."),
        Default("Set default", "Use as default live playlist", "Setting default…", "PUT /api/iptv/live-default", "/api/iptv/live-default", "Could not save this change."),
        Remove("Remove", "Remove connection", null, "DELETE /api/iptv/connections/2", "/api/iptv/connections/2", "Could not remove this connection."),
    }

    private val target = MutationTarget(MutationKind.Xtream, xtreamTarget(2))
    private val phoneTarget = MutationTarget(MutationKind.Xtream, xtreamTarget(1))
    private fun Action.reason(outOfReach: Boolean) = "$failed ${if (outOfReach) "Try again." else ServerMessages.REQUEST_REFUSED}"

    @Test fun phoneActionsSayTheyAreRunningThenShowRefusalsBesideTheirAccountWithoutRetry() = phoneCheck(false)
    @Test fun phoneActionsShowAnUnreachableServerBesideTheirAccountAndRetry() = phoneCheck(true)
    @Test fun tvActionsSayTheyAreRunningThenShowRefusalsAndKeepTheRemoteOnTheAccountRow() = tvCheck(false)
    @Test fun tvActionsShowAnUnreachableServerAndKeepTheRemoteOnTheAccountRow() = tvCheck(true)

    private fun phoneCheck(outOfReach: Boolean) {
        val phoneRequest = mapOf(
            Action.Sync to "POST /api/iptv/connections/1/refresh",
            Action.Check to "POST /api/iptv/connections/1/check",
            Action.Default to "PUT /api/iptv/live-default",
            Action.Remove to "DELETE /api/iptv/connections/1",
        )
        for (action in Action.entries) {
            val reason = action.reason(outOfReach)
            val server = SettingsReadsServer().apply {
                defaultCatalog = 2L
                if (outOfReach) unreachableActions = true else refuseActions = true
            }
            val request = phoneRequest.getValue(action)
            val path = request.substringAfter(' ')
            SettingsReadsPage(Surfaces.phone, deterministicImages, "Source integrations", server).use { page -> with(page) {
                until("the accounts") { shows("Harbor TV") && shows("Meadow TV") && !loading() }
                server.hold(path)
                pressAction(page, action.phone, last = false)
                if (action == Action.Remove) {
                    until("the confirmation") { shows("Remove Harbor TV?") }
                    pressAction(page, "Remove")
                }
                frames(2)
                when (action) {
                    Action.Sync, Action.Check -> {
                        assertTrue(shows(action.running!!), "$action running label missing: ${labels()}")
                        assertTrue(state.mutations.isPending(phoneTarget), "$action did not start in the same frame")
                    }
                    Action.Default -> assertEquals(1L, state.xtreamDefaultLive, "set default is shown at once")
                    Action.Remove -> {
                        assertTrue(state.xtreamConnections?.none { it.id == 1L } == true, "remove shows its result at once")
                        assertFalse(shows("Harbor TV"), "the removed account row is gone before the answer")
                    }
                }
                server.release(path)
                until("the failure beside Harbor TV") { shows(reason) && (button("Retry") != null) == outOfReach }
                assertTrue(shows("Harbor TV"), "$action: the account row is still here: ${labels()}")
                assertTrue(state.mutations.failure(phoneTarget) != null, "$action: failure is stored on the account")
                if (action == Action.Default) assertEquals(2L, state.xtreamDefaultLive, "a refused default reverts")
                if (action == Action.Remove) assertTrue(state.xtreamConnections?.any { it.id == 1L } == true, "a refused removal comes back")
                if (!outOfReach) return@with
                server.unreachableActions = false
                pressAction(page, "Retry")
                until("$action retrying") {
                    server.asked.snapshot().count { it == request } == 2 && !shows(reason) && button("Retry") == null
                }
                assertTrue(server.asked.snapshot().count { it == request } == 2, "$action retry asks once more")
                when (action) {
                    Action.Sync -> until("the sync notice") { shows("Sync requested. Refresh the list to check progress.") }
                    Action.Check -> until("the check notice") { shows("Connection info checked.") }
                    Action.Default -> assertEquals(1L, state.xtreamDefaultLive)
                    Action.Remove -> until("the row gone") { !shows("Harbor TV") }
                }
            } }
        }
    }

    private fun tvCheck(outOfReach: Boolean) {
        for (action in Action.entries) {
            val reason = action.reason(outOfReach)
            val server = SettingsReadsServer().apply { if (outOfReach) unreachableActions = true else refuseActions = true }
            SettingsReadsPage(Surfaces.tv, deterministicImages, "Source integrations", server).use { page -> with(page) {
                until("the accounts") { shows("Harbor TV") && shows("Meadow TV") && !loading() }
                openAccount(page, "Meadow TV")
                server.hold(action.path)
                if (action == Action.Remove) {
                    pressAction(page, action.tv)
                    until("the confirmation") { button("Remove") != null }
                    pressAction(page, "Remove", last = false)
                    frames(2)
                    assertTrue(state.xtreamConnections?.none { it.id == 2L } == true, "remove shows its result at once")
                    assertFalse(shows("Meadow TV"), "the removed account row is gone before the answer")
                } else {
                    pressAction(page, action.tv)
                    frames(2)
                    assertTrue(shows(action.running!!), "$action running label missing: ${labels()}")
                    if (action == Action.Default) assertEquals(2L, state.xtreamDefaultLive, "set default is shown at once")
                    assertTrue(focused().any { it.contains(action.running!!) }, "the remote left $action: ${focused()}")
                }
                server.release(action.path)
                until("the failure on the account") { shows(reason) && (button("Retry") != null) == outOfReach }
                if (action == Action.Remove) {
                    until("the remote back on Meadow TV") { focused().any { it.contains("Meadow TV") } }
                    assertTrue(focused().none { it == "Retry" }, "the remote stays on the account row, not Retry: ${focused()}")
                } else {
                    assertTrue(focused().any { it.contains(action.tv) }, "$action lost the remote: ${focused()}")
                    if (action == Action.Default) assertEquals(1L, state.xtreamDefaultLive, "a refused default reverts")
                    pressAction(page, "Back")
                    until("the account row again") { shows("Meadow TV") && focused().any { it.contains("Meadow TV") } }
                    assertTrue(shows(reason), "$action reason stays under the account row: ${labels()}")
                }
                assertTrue(state.mutations.failure(target) != null, "$action: failure is stored on the account")
                if (!outOfReach) return@with
                server.unreachableActions = false
                pressAction(page, "Retry")
                until("$action retrying") {
                    server.asked.snapshot().count { it == action.request } == 2 && !shows(reason) && button("Retry") == null
                }
                when (action) {
                    Action.Sync -> until("the sync notice") { shows("Sync requested. Refresh the list to check progress.") }
                    Action.Check -> until("the check notice") { shows("Connection info checked.") }
                    Action.Default -> until("the new default") { state.xtreamDefaultLive == 2L && shows("Default live") }
                    Action.Remove -> until("the row gone") { !shows("Meadow TV") }
                }
            } }
        }
    }

    private fun openAccount(page: SettingsReadsPage, name: String) {
        page.until("the first account focused") { page.focused().any { it.contains("Harbor TV") } }
        var steps = 0
        while (page.focused().none { it.contains(name) } && steps++ < 8) page.move(Key.DirectionDown, FocusDirection.Down)
        page.until("focus on $name") { page.focused().any { it.contains(name) } }
        page.key(Key.Enter)
        page.until("the $name actions") { page.shows("Sync now") && page.shows("Remove connection") }
    }

    private fun pressAction(page: SettingsReadsPage, label: String, last: Boolean = true) {
        page.until("a $label to press") { actionNodes(page, label).isNotEmpty() }
        val nodes = actionNodes(page, label)
        pressNode(page, if (last) nodes.last() else nodes.first())
    }

    private fun actionNodes(page: SettingsReadsPage, label: String): List<SemanticsNode> =
        page.nodes().filter { page.label(it) == label && it.config.contains(SemanticsActions.OnClick) &&
            !it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) }

    private fun pressNode(page: SettingsReadsPage, node: SemanticsNode) {
        if (page.surface.television) {
            focusNode(page, node)
            page.key(Key.Enter)
        } else node.config[SemanticsActions.OnClick].action!!.invoke()
    }

    private fun focusNode(page: SettingsReadsPage, node: SemanticsNode) {
        val label = page.label(node)
        node.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
        page.until("focus on $label") { page.focused().any { it == label || it.contains(label) } }
    }
}
