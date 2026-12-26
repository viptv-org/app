package org.viptv.app

import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.features.live.HEALTH_NOT_REFRESHED
import org.viptv.app.features.live.HEALTH_REFRESH
import org.viptv.app.features.live.HEALTH_REFRESHING
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class StreamHealthRefreshUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()
    private val layouts = settingsLayouts

    private fun health(surface: TestSurface, check: SettingsReadsPage.() -> Unit) {
        val server = SettingsReadsServer().apply { answers += organizerAnswers }
        SettingsReadsPage(surface, images, "Source integrations", server).use { page -> with(page) {
            openOrganizer("Health & EPG")
            until("the numbers") { shows("92") }
            frames(20)
            reveal(HEALTH_REFRESH)
            check()
        } }
    }

    @Test @Each("layouts") fun aPressShowsAtOnceAndAFailureKeepsTheNumbers(surface: TestSurface) = health(surface) {
        capture("refresh-1-known")
        server.failing += LIVE_HEALTH
        server.hold(LIVE_HEALTH)
        val asked = server.count(LIVE_HEALTH)
        press(HEALTH_REFRESH)
        frames(1)
        assertTrue(shows(HEALTH_REFRESHING), "$surface: the frame of the press shows ${labels()}")
        assertTrue(shows("92"), "$surface: the numbers are gone while it asks")
        if (surface.television) key(Key.Enter)
        until("the request") { server.count(LIVE_HEALTH) > asked }
        frames(20)
        capture("refresh-2-asking")
        assertNull(button(HEALTH_REFRESHING), "$surface: it can be pressed while it asks")
        assertEquals(asked + 1, server.count(LIVE_HEALTH), "$surface: one press asks once")
        if (surface.television) assertEquals(listOf(HEALTH_REFRESHING), focused(), "the remote waits on the button")

        server.release(LIVE_HEALTH)
        until("the failure") { shows(HEALTH_NOT_REFRESHED) }
        frames(30)
        capture("refresh-3-failed")
        assertEquals(1, labels().count { HEALTH_NOT_REFRESHED in it }, "$surface: ${labels()}")
        assertTrue(shows("92"), "$surface: the failure took the numbers away")
        if (surface.television) assertEquals(listOf(HEALTH_REFRESH), focused(), "the remote stays on the button")

        server.failing -= LIVE_HEALTH
        server.answers += LIVE_HEALTH to """{"state":"completed","checked":100,"total":100,"alive":95,"dead":2,"skipped":3}"""
        press(HEALTH_REFRESH)
        until("the new numbers") { shows("95") }
        frames(30)
        capture("refresh-4-answered")
        assertFalse(shows(HEALTH_NOT_REFRESHED), "$surface: the failure outlives the answer")
        if (surface.television) assertEquals(listOf(HEALTH_REFRESH), focused(), "the remote stays on the button")
    }

    @Test @Each("layouts") fun aRunningCheckIsFollowedQuietly(surface: TestSurface) = health(surface) {
        server.answers += LIVE_HEALTH to """{"state":"running","checked":40,"total":100,"alive":38,"dead":1,"skipped":1}"""
        press(HEALTH_REFRESH)
        until("the running check") { state.liveOrganize.healthStatus?.running == true }
        frames(20)
        server.failing += LIVE_HEALTH
        val asked = server.count(LIVE_HEALTH)
        until("two polls that fail") {
            assertFalse(shows(HEALTH_REFRESHING) || shows(HEALTH_NOT_REFRESHED), "$surface: a poll shows on the card: ${labels()}")
            server.count(LIVE_HEALTH) >= asked + 2
        }
        frames(20)
        assertFalse(shows(HEALTH_NOT_REFRESHED), "$surface: a poll that fails is told: ${labels()}")
        server.failing -= LIVE_HEALTH
        server.answers += LIVE_HEALTH to organizerAnswers.getValue(LIVE_HEALTH)
        until("the end of the check") { shows("92") }
    }
}
