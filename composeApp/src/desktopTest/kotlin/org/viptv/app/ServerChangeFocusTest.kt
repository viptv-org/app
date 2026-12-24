package org.viptv.app

import org.junit.Rule
import org.viptv.app.state.CHANGE_SERVER
import org.viptv.app.state.OFFLINE_RETRY
import org.viptv.app.state.Screen
import org.viptv.app.state.connect
import org.viptv.app.state.refresh
import org.viptv.app.state.restore
import org.viptv.app.state.retryConnection
import org.viptv.app.state.selectProfile
import org.viptv.app.state.submitProfilePin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ServerChangeFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun ServerOutageApp.homeWithoutServer() {
        controller.restore("/memory/local.sqlite"); frames()
        controller.connect(OLD_SERVER, "alex", "a long password")
        until("Home") { state.screen == Screen.Home && !state.busy }
        frames(20)
        lose(Outage.Unreachable)
        controller.refresh()
        until("the banner") { shows(CHANGE_SERVER) }
    }

    private fun ServerOutageApp.focusedLabel() = focused()?.let(::label).orEmpty()

    @Test fun focusIsBackOnThePageWhenTheServerAnswersWhileTheRemoteIsOnChangeServer() = ServerOutageApp(WalkLayout.Tv, deterministicImages).use { app ->
        app.homeWithoutServer()
        val page = app.focusedLabel()
        assertTrue(page.isNotEmpty() && page != OFFLINE_RETRY && page != CHANGE_SERVER, "the banner does not take the focus: $page")
        assertTrue(app.reaches(CHANGE_SERVER))
        app.servers.outage = null
        app.controller.refresh()
        app.until("the banner to leave") { !app.shows(CHANGE_SERVER) }
        app.frames(20)
        assertNotNull(app.focused(), "the page has the focus again")
        assertEquals(Screen.Home, app.state.screen)
    }

    @Test fun thePinHasTheFocusAgainWhenTheServerAnswersWhileTheRemoteIsOnChangeServer() = ServerOutageApp(WalkLayout.Tv, deterministicImages).use { app ->
        app.servers.oldProfile = null
        app.controller.restore("/memory/local.sqlite"); app.frames()
        app.controller.connect(OLD_SERVER, "alex", "a long password")
        app.until("the profiles") { app.state.screen == Screen.Profiles && !app.state.busy }
        app.controller.selectProfile("p2"); app.frames(20)
        app.lose(Outage.Unreachable)
        app.controller.submitProfilePin("1234")
        app.until("the way to another server") { app.shows(CHANGE_SERVER) }
        assertTrue(app.focusedLabel().startsWith("PIN"), "the button does not take the focus: ${app.focusedLabel()}")
        assertTrue(app.reaches(CHANGE_SERVER))
        app.servers.outage = null
        app.controller.retryConnection()
        app.until("the button to leave") { !app.shows(CHANGE_SERVER) }
        app.frames(20)
        assertNotNull(app.focused(), "the page has the focus again")
        assertEquals(Screen.ProfilePin, app.state.screen)
    }

    @Test fun changeServerAndTheWayBackAnswerInTheFrameOfThePress() {
        for (layout in WalkLayout.entries) ServerOutageApp(layout, deterministicImages).use { app ->
            app.homeWithoutServer()
            if (!layout.touch) assertTrue(app.reaches(CHANGE_SERVER), "$layout")
            app.pressForOneFrame(CHANGE_SERVER)
            assertTrue(app.shows("Sign in to another server"), "$layout: ${app.texts()}")
            app.frames(20)
            assertTrue(app.sign("Back to old.example") != null, "$layout: ${app.texts()}")
            if (!layout.touch) assertTrue(app.reaches("Back to old.example"), "$layout")
            app.pressForOneFrame("Back to old.example")
            assertEquals(Screen.Home, app.state.screen)
            assertTrue(!app.shows("Sign in to another server") && app.shows("Popular"), "$layout: ${app.texts()}")
            app.frames(20)
            if (layout.television) assertNotNull(app.focused(), "Home has the focus after the way back")
        }
    }

    @Test fun backOnTheSignInPageReturnsToThePageItWasOpenedFrom() {
        for (layout in WalkLayout.entries) ServerOutageApp(layout, deterministicImages).use { app ->
            app.homeWithoutServer()
            assertTrue(app.press(CHANGE_SERVER), "$layout")
            assertTrue(app.press("Use a password"), "$layout")
            assertNotNull(app.systemBack)(); app.frames()
            assertTrue(app.shows("Sign in to another server"), "$layout: the first Back returns to the ways to sign in")
            assertNotNull(app.systemBack)(); app.wait(1.seconds)
            assertEquals("Home as Alex", app.place(), "$layout")
        }
    }
}
