package org.viptv.app

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.refreshAddons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestTimeout(180)
class AddonListRetryTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val failed = "The server did not answer."

    private fun onEveryLayout(server: SettingsReadsServer.() -> Unit = {}, check: SettingsReadsPage.() -> Unit) =
        onEverySettingsLayout { surface -> SettingsReadsPage(surface, images, "Add-ons", SettingsReadsServer().apply(server)).use(check) }

    private fun SettingsReadsPage.assertAddStays(state: String) =
        assertTrue(shows(if (surface.compact || surface.television) "Add an add-on" else "Install"), "$surface: no way to add an add-on while $state: ${labels()}")

    @Test fun aFailedListOffersRetryAndRetryAnswersAtOnce() = onEveryLayout({ failing += ADDONS }) {
        until("the failure") { !state.busy && shows(failed) }
        frames(10)
        capture("addons-failed")
        assertTrue(button("Retry") != null, "$surface: a failed list has no Retry: ${labels()}")
        assertFalse(shows("No add-ons installed.") || loading(), "$surface: a failure is neither empty nor loading: ${labels()}")
        assertAddStays("the list failed")
        if (surface.television) {
            until("the remote on Retry") { focused() == listOf("Retry") }
            move(Key.DirectionDown, FocusDirection.Down)
            assertEquals(listOf("Add an add-on"), focused(), "$surface: Down leaves Retry for the row below it")
            move(Key.DirectionUp, FocusDirection.Up)
            assertEquals(listOf("Retry"), focused(), "$surface: Up comes back to Retry")
        }

        server.hold(ADDONS)
        val before = server.count(ADDONS)
        press("Retry")
        frames(0)
        assertTrue(button("Retry") == null && loading() && !shows(failed), "$surface: Retry does not answer in the same frame: ${labels()}")
        assertAddStays("the list loads")
        until("the second read") { server.count(ADDONS) == before + 1 }
        frames(10)
        capture("addons-asked-again")
        if (surface.television) assertTrue(focused().isNotEmpty(), "$surface: the remote is on nothing while the list loads")

        server.release(ADDONS)
        until("the second failure") { shows(failed) && button("Retry") != null }
        if (surface.television) until("the remote on Retry again") { focused() == listOf("Retry") }

        server.failing.clear()
        press("Retry")
        until("the add-ons") { shows("Quiet Orbit") && shows("Paper Lantern") }
        assertFalse(shows(failed) || shows("Retry"), "$surface: ${labels()}")
        if (surface.television) until("the remote on the first add-on") { focused().any { it.contains("Quiet Orbit") } }
        assertEquals(before + 2, server.count(ADDONS), "$surface: every Retry asks once")
    }

    @Test fun aFailedReloadKeepsTheAddonsAndOffersRetry() = onEveryLayout {
        until("the add-ons") { !state.busy && shows("Quiet Orbit") }
        if (surface.television) until("the remote on the first add-on") { focused().any { it.contains("Quiet Orbit") } }
        server.failing += ADDONS
        controller.refreshAddons()
        until("the failure over the list") { shows(failed) && shows("Quiet Orbit") && shows("Paper Lantern") && button("Retry") != null }
        frames(10)
        if (surface.television) assertTrue(focused().any { it.contains("Quiet Orbit") }, "$surface: the failure took the remote: ${focused()}")
        capture("addons-reload-failed")
        server.failing.clear()
        press("Retry")
        until("the failure cleared") { !state.busy && !shows(failed) && !shows("Retry") && shows("Quiet Orbit") }
        if (surface.television) until("the remote on the first add-on again") { focused().any { it.contains("Quiet Orbit") } }
    }
}
