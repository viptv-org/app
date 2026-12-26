package org.viptv.app

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

@TestTimeout(180)
class TvSettingsAnswerFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Answered(val section: String, val path: String, val waiting: String, val retry: String, val firstControl: String)

    private val pages = listOf(
        Answered("Playback", PREFERENCES, "Loading settings…", "Retry settings", "Next episode button"),
        Answered("Subtitles & audio", PREFERENCES, "Loading settings…", "Retry settings", "Preferred audio"),
        Answered("Account", ACCOUNT, "Loading account…", "Retry account", "Devices & sessions"))

    @Test fun aSlowAnswerLeavesTheRemoteOnTheRowItWasMovedTo() = onEveryPage { page ->
        assertTheRemoteStaysOnAnotherRow(page.path, page.firstControl, page.waiting)
    }

    @Test fun theRemoteWaitsOnTheSectionRowAndGoesToTheFirstControlWithTheAnswer() = onEveryPage { page ->
        until("the loading row") { page.waiting in labels() }
        frames(10)
        capture("waiting-$slug")
        assertEquals(listOf(page.section), focused())
        server.release(page.path)
        until("the remote on the first control") { focused().singleOrNull()?.startsWith(page.firstControl) == true }
    }

    @Test fun aSlowAnswerMovesTheRemoteFromTheLoadingRowToTheFirstControl() = onEveryPage { page ->
        toTheLoadingRow(page.waiting)
        server.release(page.path)
        until("the remote on the first control") { focused().singleOrNull()?.startsWith(page.firstControl) == true }
    }

    @Test fun retryKeepsTheRemoteInThePageUntilTheFirstControlIsThere() = onEveryPage { page ->
        server.failing += page.path
        server.release(page.path)
        until("the remote on Retry") { focused() == listOf(page.retry) }
        server.failing -= page.path
        server.hold(page.path)
        key(Key.Enter)
        until("the remote on the loading row") { focused() == listOf(page.waiting) }
        server.release(page.path)
        until("the remote on the first control") { focused().singleOrNull()?.startsWith(page.firstControl) == true }
    }

    @Test fun theAccountAnswerLeavesTheRemoteOnSignOut() =
        SettingsReadsPage(Surfaces.tv, deterministicImages, "Account", SettingsReadsServer().apply { hold(ACCOUNT) }).use { page -> with(page) {
            toTheLoadingRow("Loading account…")
            repeat(3) { if (focused() != listOf("Sign out")) move(Key.DirectionDown, FocusDirection.Down) }
            assertEquals(listOf("Sign out"), focused())
            server.release(ACCOUNT)
            until("the account") { shows("@sam") }
            frames(10)
            assertEquals(listOf("Sign out"), focused())
        } }

    private fun SettingsReadsPage.toTheLoadingRow(waiting: String) {
        until("the loading row") { waiting in labels() }
        frames(10)
        move(Key.DirectionRight, FocusDirection.Right)
        assertEquals(listOf(waiting), focused())
    }

    private fun onEveryPage(check: SettingsReadsPage.(Answered) -> Unit) {
        val failures = pages.mapNotNull { page ->
            runCatching {
                SettingsReadsPage(Surfaces.tv, deterministicImages, page.section, SettingsReadsServer().apply { hold(page.path) }).use { it.check(page) }
            }.exceptionOrNull()?.let { "${page.section}: ${it.message}" }
        }
        assertEquals(emptyList(), failures)
    }
}
