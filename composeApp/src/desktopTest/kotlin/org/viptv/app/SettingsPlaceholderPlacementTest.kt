package org.viptv.app

import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.fail

@TestTimeout(120)
class SettingsPlaceholderPlacementTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    @Test fun vodMatches() = rowsLandOnTheirPlaceholders("vod-matches", VOD_MATCHES, "The Glass Harbour") { "VOD matches" }

    @Test fun addons() = rowsLandOnTheirPlaceholders("add-ons", ADDONS, "Quiet Orbit") { "Add-ons" }

    @Test fun gateways() = rowsLandOnTheirPlaceholders("gateways", GATEWAYS, "Harbor transcoder") {
        if (it.television) TvSettingsSection.Gateways.label else "Gateways"
    }

    @Test fun xtreamConnections() = rowsLandOnTheirPlaceholders("xtream", XTREAM, "Harbor TV",
        connections = listOf("Harbor TV")) { "Source integrations" }

    @Test fun sources() = rowsLandOnTheirPlaceholders("sources", SOURCES, "VIPTV Sources",
        connections = listOf("Harbor TV")) { "Source integrations" }

    @Test fun devices() = rowsLandOnTheirPlaceholders("devices", DEVICES, "Kitchen tablet", opened = { page ->
        if (page.surface.television) {
            page.until("the devices row") { page.button { it.startsWith(TV_DEVICES) } != null }
            page.button { it.startsWith(TV_DEVICES) }!!.config[SemanticsActions.OnClick].action!!.invoke()
        }
    }) { if (it.television) "Account" else "Devices" }

    private fun rowsLandOnTheirPlaceholders(name: String, path: String, first: String,
        connections: List<String> = listOf("Harbor TV", "Meadow TV"), opened: (SettingsReadsPage) -> Unit = {}, section: (TestSurface) -> String) = onEverySettingsLayout { surface ->
        val server = SettingsReadsServer().apply { this.connections = connections; addonCapabilities = listOf("Discovery", "Sources"); hold(path) }
        SettingsReadsPage(surface, images, section(surface), server).use { page ->
            opened(page)
            page.until("the request for $path") { server.count(path) > 0 }
            page.frames(10)
            page.capture("$name-loading")
            val loading = assertNotNull(page.everyNode().loadingStart(), "no placeholder rows while $path is unanswered")
            server.release(path)
            page.until("$first on the page") { page.everyNode().loadedStart(first) != null }
            page.frames(30)
            page.capture("$name-loaded")
            misplaced(surface, loading, page.everyNode().loadedStart(first)!!)?.let { fail(it) }
        }
    }

    private companion object { const val TV_DEVICES = "Devices & sessions" }
}
