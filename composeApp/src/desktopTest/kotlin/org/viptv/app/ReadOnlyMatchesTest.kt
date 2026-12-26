package org.viptv.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.features.settings.vodMatchesReadOnly
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.parentLockedNote
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class ReadOnlyMatchesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()
    private val layouts = settingsLayouts
    private val notes = listOf(vodMatchesReadOnly, parentLockedNote)

    private fun account(role: String, capabilities: String) =
        """{"account":{"id":"1","username":"sam","name":"Sam","role":"$role"},"role":"$role"$capabilities}"""

    private fun matches(surface: TestSurface, account: String?, name: String, check: SettingsReadsPage.() -> Unit) {
        val server = SettingsReadsServer().apply { account?.let { answers += ACCOUNT to it } }
        SettingsReadsPage(surface, images, "VOD matches", server).use { page -> with(page) {
            controller.mutable.value = state.copy(accountRole = "member", manageAccount = false, manageIntegrations = null)
            settled()
            until("the titles") { shows("The Glass Harbour") }
            until("what this session may change") { state.accountAccess != null }
            frames(20)
            capture("matches-$name")
            check()
        } }
    }

    private fun SettingsReadsPage.said() = notes.associateWith { note -> labels().count { note in it } }.filterValues { it > 0 }

    private fun SettingsReadsPage.offers() = nodes().any {
        it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsProperties.Disabled) && "Match title" in label(it)
    }

    @Test @Each("layouts") fun aMemberReadsOnceWhoMayMatchTitles(surface: TestSurface) =
        matches(surface, account("member", ""), "member") {
            assertEquals(mapOf(vodMatchesReadOnly to 1), said(), "$surface: ${labels()}")
            assertFalse(offers(), "$surface: a match is offered that the server refuses")
        }

    @Test @Each("layouts") fun aLockedProfileReadsOnceHowToUnlock(surface: TestSurface) =
        matches(surface, account("owner", ""","capabilities":{"manage_account":true,"manage_integrations":false}"""), "locked") {
            assertEquals(mapOf(parentLockedNote to 1), said(), "$surface: ${labels()}")
            assertFalse(offers(), "$surface: a match is offered that the server refuses")
        }

    @Test @Each("layouts") fun whoeverMayMatchReadsNoNote(surface: TestSurface) =
        matches(surface, null, "owner") {
            assertEquals(emptyMap(), said(), "$surface: ${labels()}")
            assertTrue(offers(), "$surface: no title can be matched: ${labels()}")
        }
}
