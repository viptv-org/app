package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.LOAD_RETRY
import org.viptv.app.features.live.LiveMemberWho
import org.viptv.app.features.live.LiveNoSourceHeadline
import org.viptv.app.features.live.LiveSetUp
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.navigate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class LiveAccessTryAgainTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()
    private val layouts = settingsLayouts

    @Test @Each("layouts") fun theGuideSaysWhyItOffersNoOrganizer(surface: TestSurface) {
        RetryApp(surface, images, density = 1f).use { app -> with(app) {
            openLive()
            capture("live-access-1-unread")
            assertFalse(shows("Organize"), "$surface: an unread answer offers the organizer")
            asksAgain("live-access")
            assertTrue(shows("Organize"), "$surface: the answer does not bring the organizer: ${labels()}")
        } }
    }

    @Test @Each("layouts") fun theEmptyPageSaysWhyItOffersNoSetup(surface: TestSurface) {
        RetryApp(surface, images, density = 1f).use { app -> with(app) {
            openLive()
            controller.mutable.value = state.copy(livePage = state.livePage!!.copy(channels = emptyList(), groups = emptyList(), connections = emptyList()))
            until("the empty page") { shows(LiveNoSourceHeadline) }
            frames(30)
            until("the failed read") { !shows(ASKING) }
            capture("live-empty-1-unread")
            assertFalse(shows(LiveSetUp) || shows(LiveMemberWho), "$surface: an unread answer is shown as an answer: ${labels()}")
            asksAgain("live-empty")
            assertTrue(shows(LiveSetUp), "$surface: the answer does not bring the setup: ${labels()}")
            if (surface.television) assertTrue(focused().single().contains(LiveSetUp), "the remote lands on ${focused()}")
        } }
    }

    private fun RetryApp.openLive() {
        frames(10)
        server.failing = { it == ACCESS }
        controller.navigate(Screen.Live)
        until("the guide") { !state.busy && shows("Harbor News 1") && server.asked.snapshot().any { "/live/guides" in it } }
        frames(30)
    }

    private fun RetryApp.asksAgain(name: String) {
        val button = assertNotNull(tryAgain(), "$surface: no $LOAD_RETRY in ${labels()}")
        server.failing = { false }
        val before = server.asked.size
        held {
            if (surface.television) {
                repeat(2) { focus(tryAgain()!!) }
                assertTrue(focused().single().contains(LOAD_RETRY), "$surface: the remote is on ${focused()}")
                key(Key.Enter)
            } else button.config[SemanticsActions.OnClick].action!!.invoke()
            frames()
            assertTrue(if (surface.television) focused().single().contains(ASKING) else shows(ASKING), "$surface: the frame of the press shows ${labels()}")
            if (surface.television) key(Key.Enter)
            until("the request") { server.asked.size > before }
            frames(20)
            capture("$name-2-asking")
            assertNull(tryAgain(), "$surface: $LOAD_RETRY can be pressed while it asks")
            assertEquals(listOf(ACCESS), server.asked.snapshot().drop(before), "$surface: only this part is asked for, once")
            if (surface.television) assertTrue(focused().single().contains(ASKING), "$surface: the remote waits on ${focused()}")
        }
        until("the answer") { labels().none { ASKING in it } }
        frames(30)
        capture("$name-3-answered")
        assertNull(tryAgain(), "$surface: $LOAD_RETRY stays after the answer")
        if (surface.television) assertTrue(focused().singleOrNull().orEmpty().isNotBlank(), "the remote is nowhere: ${focused()}")
    }

    private fun RetryApp.tryAgain(): SemanticsNode? = nodes().firstOrNull {
        it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsProperties.Disabled) && LOAD_RETRY in label(it)
    }

    private companion object {
        const val ASKING = "Loading…"
        const val ACCESS = "GET /api/auth/me?"
    }
}
