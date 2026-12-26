package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.openSettingsSection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(120)
class TvNewAccountsAskedAgainTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    @Test fun theRowAsksAgainAndTheAnswerKeepsTheRemoteOnThePage() = RetryApp(Surfaces.tv, images, density = 1f).use { app ->
        with(app) {
            server.failing = { it == SETTING }
            controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), accountRole = "owner", manageAccount = true)
            controller.openSettingsSection("Account")
            until("the row") { !state.busy && shows("Could not load this setting.") }
            frames(20)
            focus(nodes().first { it.config.contains(SemanticsActions.OnClick) && label(it).startsWith("Allow new accounts") })
            assertTrue(focused().single().contains("Try again"), "the remote is on ${focused()}")
            val before = server.asked.size
            server.failing = { false }
            held {
                repeat(2) { key(Key.Enter); clock.settle() }
                frames()
                assertTrue(focused().single().contains("Loading…"), "the first frame says it asks: ${focused()}")
                frames(20)
                assertEquals(listOf(SETTING), server.asked.snapshot().drop(before).filter { it == SETTING })
            }
            until("the setting") { shows("Anyone who can reach this server can create an account.") }
            frames(30)
            assertTrue(focused().single().startsWith("Devices & sessions"), "the remote is on ${focused()}")
        }
    }

    private companion object {
        const val SETTING = "GET /api/auth/admin/settings?"
    }
}
