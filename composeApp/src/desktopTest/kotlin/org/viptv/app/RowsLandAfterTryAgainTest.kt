package org.viptv.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.navigate
import org.viptv.app.state.search
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.QueryControl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

@TestTimeout(300)
class RowsLandAfterTryAgainTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    @Test fun movies() = rowsLand("movies", "GET /api/discover?", "Harbor Lights 1", lands = "Play") { controller.navigate(Screen.Movies) }

    @Test fun search() = rowsLand("search", "GET /api/search?", "Harbor Lights 1") { controller.navigate(Screen.Search); controller.search("harbor") }

    @Test fun myList() = rowsLand("my-list", "GET /api/profiles/1/library?", "Harbor Lights 1", lands = "Play") {
        server.libraryControls = listOf(QueryControl("type", "Type", ControlKind.SINGLECHOICE, false, listOf(Choice("movie", "Movies"), Choice("series", "Series"))))
        controller.navigate(Screen.Library)
    }

    @Test fun continueWatching() = rowsLand("continue", "GET /api/profiles/1/continue?", "Harbor Lights 1") {
        controller.navigate(Screen.ContinueWatching)
    }

    @Test fun history() = rowsLand("history", "GET /api/profiles/1/history?", "Harbor Lights 1") { controller.navigate(Screen.History) }

    @Test fun vodMatches() = settingsRowsLand(VOD_MATCHES, "The Glass Harbour") { "VOD matches" }

    @Test fun addons() = settingsRowsLand(ADDONS, "Quiet Orbit") { "Add-ons" }

    @Test fun addonsFailsAgain() = onEverySettingsLayout { surface ->
        val server = SettingsReadsServer().apply { connections = listOf("Harbor TV"); addonCapabilities = listOf("Discovery", "Sources"); failing += ADDONS }
        SettingsReadsPage(surface, images, "Add-ons", server).use { page -> with(page) {
            settled()
            server.failing.clear()
            server.hold(ADDONS)
            press("Retry")
            frames(30)
            if (surface.television) assertTrue(focused().singleOrNull().orEmpty().startsWith("Loading"), "the remote waits on ${focused()}")
            assertNotNull(everyNode().loadingStart(), "no placeholders after Retry")
            capture("addons-again-1-waiting")
            server.failing += ADDONS
            server.release(ADDONS)
            until("the failure again") { state.error != null && !state.busy && button("Retry") != null }
            frames(30)
            capture("addons-again-2-failed")
            if (surface.television) assertTrue(focused().singleOrNull().orEmpty().startsWith("Retry"), "the remote goes back to Retry on ${focused()}")
        } }
    }

    @Test fun addonsEmpty() = onEverySettingsLayout { surface ->
        val server = SettingsReadsServer().apply { connections = listOf("Harbor TV"); addonCapabilities = listOf("Discovery", "Sources"); addons = emptyList(); failing += ADDONS }
        SettingsReadsPage(surface, images, "Add-ons", server).use { page -> with(page) {
            settled()
            server.failing.clear()
            server.hold(ADDONS)
            press("Retry")
            frames(30)
            if (surface.television) assertTrue(focused().singleOrNull().orEmpty().startsWith("Loading"), "the remote waits on ${focused()}")
            assertNotNull(everyNode().loadingStart(), "no placeholders after Retry")
            capture("addons-empty-1-waiting")
            server.release(ADDONS)
            until("the empty answer") { !state.busy && state.addonsLoaded && !loading() }
            frames(30)
            capture("addons-empty-2-landed")
            assertFalse(shows("The server did not answer."), "$surface: an empty list reads as a failure")
            if (surface.television) assertTrue(focused().singleOrNull().orEmpty().contains("Add an add-on"), "the remote lands on ${focused()}")
        } }
    }

    @Test fun addonsRetryAnswerLeavesTheRemoteWhereItWasMoved() {
        val server = SettingsReadsServer().apply { connections = listOf("Harbor TV"); addonCapabilities = listOf("Discovery", "Sources"); failing += ADDONS }
        SettingsReadsPage(Surfaces.tv, images, "Add-ons", server).use { page -> with(page) {
            settled()
            server.failing.clear()
            server.hold(ADDONS)
            press("Retry")
            frames(30)
            assertTrue(focused().singleOrNull().orEmpty().startsWith("Loading"), "the remote waits on the placeholder: ${focused()}")
            toSidebar("About")
            server.release(ADDONS)
            until("the add-ons") { !state.busy && shows("Quiet Orbit") }
            frames(10)
            assertEquals(listOf("About"), focused(), "the answer took the remote from the row it was moved to")
        } }
    }

    @Test fun gateways() = settingsRowsLand(GATEWAYS, "Harbor transcoder", tvKeepsTheButton = true) {
        if (it.television) TvSettingsSection.Gateways.label else "Gateways"
    }

    @Test fun devices() = settingsRowsLand(DEVICES, "Kitchen tablet", opened = {
        if (surface.television) {
            until("the devices row") { button { it.startsWith(TV_DEVICES) } != null }
            button { it.startsWith(TV_DEVICES) }!!.config[SemanticsActions.OnClick].action!!.invoke()
        }
    }) { if (it.television) "Account" else "Devices" }

    private fun rowsLand(name: String, read: String, first: String, lands: String = first, open: RetryApp.() -> Unit) = onEverySettingsLayout { surface ->
        RetryApp(surface, images).use { app -> with(app) {
            frames(10)
            server.failing = { it.startsWith(read) }
            open()
            until("Try again") { retry() != null && !state.busy }
            frames(30)
            reachRetry()
            server.failing = { false }
            var loading: Offset? = null
            held {
                press()
                frames(30)
                if (surface.television) assertTrue(focused().singleOrNull().orEmpty().startsWith("Loading"), "the remote waits on ${focused()}")
                loading = assertNotNull(scene.everyNode().loadingStart(), "no placeholders after Try again")
                capture("$name-1-waiting")
            }
            until("$first on the page") { !state.busy && scene.everyNode().loadedStart(first) != null }
            frames(60)
            capture("$name-2-landed")
            if (surface.television) assertTrue(focused().singleOrNull().orEmpty().contains(lands), "the remote lands on ${focused()}")
            misplaced(surface, loading!!, scene.everyNode().loadedStart(first)!!)?.let { fail(it) }
        } }
    }

    private fun settingsRowsLand(path: String, first: String, tvKeepsTheButton: Boolean = false,
        opened: SettingsReadsPage.() -> Unit = {}, section: (TestSurface) -> String) = onEverySettingsLayout { surface ->
        val server = SettingsReadsServer().apply { connections = listOf("Harbor TV"); addonCapabilities = listOf("Discovery", "Sources"); failing += path }
        SettingsReadsPage(surface, images, section(surface), server).use { page -> with(page) {
            opened()
            settled()
            server.failing -= path
            server.hold(path)
            val asked = server.count(path)
            press("Retry")
            until("the second request for $path") { server.count(path) > asked }
            frames(30)
            val remote = focused()
            val loading = everyNode().loadingStart()
            if (surface.television) assertTrue(remote.singleOrNull().orEmpty().startsWith("Loading"), "the remote waits on $remote")
            if (surface.television && tvKeepsTheButton) assertEquals(null, loading, "placeholders under the pressed button")
            else assertNotNull(loading, "no placeholders after Retry")
            server.release(path)
            until("$first on the page") { !state.busy && everyNode().loadedStart(first) != null }
            frames(30)
            if (surface.television) assertTrue(focused().singleOrNull().orEmpty().contains(first), "the remote lands on ${focused()}")
            if (loading != null) misplaced(surface, loading, everyNode().loadedStart(first)!!)?.let { fail(it) }
        } }
    }

    private companion object { const val TV_DEVICES = "Devices & sessions" }
}
