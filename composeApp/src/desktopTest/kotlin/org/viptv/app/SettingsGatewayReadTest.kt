package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@TestTimeout(180)
class SettingsGatewayReadTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val none = "No gateways are configured for your account."
    private val failed = "Could not load gateways. Try again."
    private fun section(surface: TestSurface) = if (surface.television) "Playback gateways" else "Gateways"

    private fun onEveryLayout(server: SettingsReadsServer.() -> Unit = {}, check: SettingsReadsPage.() -> Unit) =
        onEverySettingsLayout { surface -> SettingsReadsPage(surface, deterministicImages, section(surface), SettingsReadsServer().apply(server)).use(check) }

    @Test fun openingThePageAsksForTheGateways() = onEveryLayout({ hold(GATEWAYS) }) {
        until("the gateway read") { server.count(GATEWAYS) == 1 }
        until("a loading list") { loading() }
        capture("gateways-loading")
        assertFalse(shows(none), "$surface: an unanswered read is not an empty list")
        assertFalse(shows("Retry"), "$surface: nothing failed yet")
        server.release(GATEWAYS)
        until("the gateways") { shows("Harbor transcoder") && shows("Lighthouse edge") }
        assertFalse(loading(), "$surface: ${labels()}")
        if (surface.television) until("the remote on the first gateway") { focused().any { it.contains("Harbor transcoder") } }
        capture("gateways-loaded")
        assertEquals(1, server.count(GATEWAYS), "$surface asks once")
    }

    @Test fun aFailedReadOffersRetryAndRetryAsksAgain() = onEveryLayout({ failing += GATEWAYS }) {
        until("the failure") { shows(failed) && button("Retry") != null }
        assertFalse(shows(none) || loading(), "$surface: a failure is neither empty nor loading: ${labels()}")
        if (surface.television) until("the remote on Retry") { focused() == listOf("Retry") }
        capture("gateways-failed")
        val before = server.count(GATEWAYS)
        server.failing.clear()
        press("Retry")
        until("the gateways") { shows("Harbor transcoder") }
        assertEquals(before + 1, server.count(GATEWAYS), "$surface: Retry asks once")
        assertFalse(shows(failed) || shows("Retry"), "$surface: ${labels()}")
        if (surface.television) until("the remote on the first gateway") { focused().any { it.contains("Harbor transcoder") } }
    }

    @Test fun anEmptyAnswerReadsAsNone() = onEveryLayout({ gateways = emptyList() }) {
        until("the empty list") { shows(none) }
        assertFalse(shows("Retry") || loading(), "$surface: ${labels()}")
        if (surface.television) until("the remote in the settings list") { focused() == listOf("Playback gateways") }
        capture("gateways-none")
    }

    @Test fun aFailedReloadOnTheTvKeepsTheGatewaysAndOffersRetry() =
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Playback gateways").use { page -> with(page) {
            until("the gateways") { focused().any { it.contains("Harbor transcoder") } }
            server.failing += GATEWAYS
            open("Playback")
            until("the playback page") { focused().none { it == "Playback" } }
            open("Playback gateways")
            until("the failure over the gateways") { shows(failed) && shows("Harbor transcoder") && button("Retry") != null }
            until("the remote on a gateway") { focused().any { it.contains("Harbor transcoder") } }
            server.failing.clear()
            press("Retry")
            until("the failure cleared") { !shows(failed) && shows("Harbor transcoder") }
            until("the remote back on the first gateway") { focused().any { it.contains("Harbor transcoder") } }
        } }

    @Test fun theAddOnsStillLoadAfterTheGatewayPageReplacedTheirRead() = onEveryLayout({ hold(ADDONS) }) {
        until("the gateways") { shows("Harbor transcoder") }
        server.release(ADDONS)
        open("Add-ons")
        until("the add-ons") { shows("Quiet Orbit") && shows("Paper Lantern") }
    }

    @Test fun theTvAddOnsPageTellsLoadingFailedAndNoneApart() {
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Add-ons", SettingsReadsServer().apply { hold(ADDONS) }).use { page -> with(page) {
            until("a loading list") { loading() }
            capture("addons-loading")
            server.release(ADDONS)
            until("the add-ons") { shows("Quiet Orbit") && !loading() }
            until("the remote on the first add-on") { focused().any { it.contains("Quiet Orbit") } }
        } }
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Add-ons", SettingsReadsServer().apply { failing += ADDONS }).use { page -> with(page) {
            until("the failure") { state.error != null && shows(state.error!!) }
            assertFalse(loading(), "${labels()}")
            capture("addons-failed")
        } }
    }

    @Test fun anAnswerOnTheTvLeavesTheRemoteOnTheRowItWasMovedTo() {
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Playback gateways", SettingsReadsServer().apply { hold(GATEWAYS) })
            .use { it.assertTheRemoteStaysOnAnotherRow(GATEWAYS, "Harbor transcoder") }
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Add-ons", SettingsReadsServer().apply { hold(ADDONS) })
            .use { it.assertTheRemoteStaysOnAnotherRow(ADDONS, "Quiet Orbit") }
    }

    @Test fun theRemoteWaitsOnTheSectionRowWhileTheTvListLoads() {
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Playback gateways", SettingsReadsServer().apply { hold(GATEWAYS) })
            .use { it.assertTheRemoteWaitsOnTheSectionRow(GATEWAYS, "Harbor transcoder") }
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Add-ons", SettingsReadsServer().apply { hold(ADDONS) })
            .use { it.assertTheRemoteWaitsOnTheSectionRow(ADDONS, "Quiet Orbit") }
    }

    @Test fun everySettingsPageOnTheTvReadsTheAccountAccessAgain() =
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Playback gateways").use { page -> with(page) {
            until("the account access") { server.count(ACCOUNT) == 1 }
            open("Add-ons")
            until("the account access again") { server.count(ACCOUNT) == 2 }
            assertTrue(nodes().any { label(it) == "Add-ons" && it.config.getOrNull(SemanticsProperties.Focused) != null })
        } }

    @Test fun everyLayoutOpensTheLeaveDialogItIsAskedFor() = onEverySettingsLayout { surface ->
        val scene = uiScene(surface.width, surface.height, Density(surface.density)) {
            surface.Themed {
                SettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, {}, television = surface.television,
                    browser = surface.browser, desktop = surface.desktop, initialLeave = true)
            }
        }
        try {
            scene.renderUntil(what = "the question") {
                scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.any { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.startsWith("Sign out of ") } }
            }
        } finally { scene.close() }
    }
}
