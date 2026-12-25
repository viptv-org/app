package org.viptv.app

import org.junit.Rule
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.createXtreamConnection
import org.viptv.app.state.refreshPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@TestTimeout(180)
class SourceIntegrationStatesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val none = "No Xtream connections yet. Add one to browse its catalogues."
    private val failed = "Could not load connections."
    private val notLoaded = "Connections are not loaded."
    private val noSources = listOf("No playlists or sources available on this connection.", "Unavailable on this connection.")

    private fun onEveryLayout(server: SettingsReadsServer.() -> Unit = {}, check: SettingsReadsPage.() -> Unit) =
        onEverySettingsLayout { surface ->
            SettingsReadsPage(surface, deterministicImages, "Source integrations", SettingsReadsServer().apply(server)).use(check)
        }

    private fun SettingsReadsPage.assertOnly(state: String?) = listOf("No Xtream", failed, notLoaded).forEach { text ->
        if (state == null || !state.startsWith(text)) assertFalse(shows(text), "$surface says '$text' while it should say '$state': ${labels()}")
    }

    @Test fun aFailedReadSaysSoAndRetryAsksAgain() = onEveryLayout({ failing += XTREAM }) {
        until("the failure") { shows(failed) && button("Retry") != null }
        assertOnly(failed)
        assertFalse(loading(), "$surface: ${labels()}")
        if (surface.television) until("the remote on Retry") { focused() == listOf("Retry") }
        capture("sources-failed")
        val before = server.count(XTREAM)
        server.failing.clear()
        press("Retry")
        until("the accounts") { shows("Harbor TV") && shows("Meadow TV") }
        assertOnly(null)
        assertEquals(before + 1, server.count(XTREAM), "$surface: Retry asks once")
        if (surface.television) until("the remote on the first account") { focused().any { it.contains("Harbor TV") } }
        capture("sources-loaded")
    }

    @Test fun anOpenReadIsNotAnEmptyList() = onEveryLayout({ hold(XTREAM) }) {
        until("a loading list") { server.count(XTREAM) == 1 && loading() }
        assertOnly(null)
        capture("sources-loading")
        server.release(XTREAM)
        until("the accounts") { shows("Harbor TV") && !loading() }
        if (surface.television) until("the remote on the first account") { focused().any { it.contains("Harbor TV") } }
    }

    @Test fun anEmptyAnswerReadsAsNone() = onEveryLayout({ connections = emptyList() }) {
        until("the empty list") { shows(none) }
        assertOnly(none)
        assertFalse(shows("Retry") || loading(), "$surface: ${labels()}")
        if (surface.television) until("the remote on Add") { focused() == listOf("Add Xtream account") }
        capture("sources-none")
    }

    @Test fun aReadThatWasReplacedCanBeAskedAgain() = onEveryLayout({ hold(XTREAM) }) {
        until("the open read") { server.count(XTREAM) == 1 && loading() }
        controller.refreshPreferences()
        until("the list that never loaded") { shows(notLoaded) && button("Retry") != null }
        assertOnly(notLoaded)
        capture("sources-not-loaded")
        server.release(XTREAM)
        press("Retry")
        until("the accounts") { shows("Harbor TV") }
        assertOnly(null)
    }

    @Test fun aFailedReloadKeepsTheAccountsItHad() = onEveryLayout {
        until("the accounts") { shows("Harbor TV") && !state.busy }
        server.failing += XTREAM
        open("Add-ons")
        until("the add-ons") { shows("Quiet Orbit") && !state.busy }
        open("Source integrations")
        until("the failure over the accounts") { shows(failed) && shows("Harbor TV") && button("Retry") != null }
        assertOnly(failed)
    }

    @Test fun anAnswerOnTheTvLeavesTheRemoteOnTheRowItWasMovedTo() =
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Source integrations", SettingsReadsServer().apply { hold(XTREAM) })
            .use { it.assertTheRemoteStaysOnAnotherRow(XTREAM, "Harbor TV") }

    @Test fun theRemoteWaitsOnTheSectionRowWhileTheTvListLoads() =
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Source integrations", SettingsReadsServer().apply { hold(XTREAM) })
            .use { it.assertTheRemoteWaitsOnTheSectionRow(XTREAM, "Harbor TV") }

    @Test fun failedSourcesDoNotReadAsNone() = onEveryLayout({ failing += SOURCES }) {
        until("the failure") { shows("Could not load source integrations. Try again.") && button("Retry") != null && !state.busy }
        noSources.forEach { assertFalse(shows(it), "$surface says '$it' after a failure: ${labels()}") }
        server.failing.clear()
        press("Retry")
        until("the sources") { shows("VIPTV Sources") && !shows("Could not load source integrations. Try again.") && button("Retry") == null }
    }

    @Test fun sourcesThatAreStillLoadingDoNotReadAsNone() = onEveryLayout({ hold(SOURCES) }) {
        until("the accounts") { shows("Harbor TV") && server.count(SOURCES) > 0 }
        noSources.forEach { assertFalse(shows(it), "$surface says '$it' while the read is open: ${labels()}") }
        server.release(SOURCES)
        until("the sources") { nodes().any { label(it).contains("Movies and series") || label(it) == "VIPTV Sources" } && !state.busy }
    }

    @Test fun addingAnAccountToAListThatNeverLoadedReadsTheWholeList() = onEveryLayout({ failing += XTREAM }) {
        until("the failure") { shows(failed) && !state.busy }
        server.failing.clear()
        controller.createXtreamConnection("Willow TV", "https://tv.example", "sam", "a phrase", XtreamScopes())
        until("every account") { listOf("Harbor TV", "Meadow TV", "Willow TV").all(::shows) }
        assertOnly(null)
        until("the word that it was added") { shows("Connection added.") }
    }
}
