package org.viptv.app

import org.viptv.app.connection.Profile
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.Screen
import org.viptv.app.state.changeServer
import org.viptv.app.state.connect
import org.viptv.app.state.disconnect
import org.viptv.app.state.navigate
import org.viptv.app.state.registerAccount
import org.viptv.app.state.restore
import org.viptv.app.state.returnToServer
import org.viptv.app.state.selectProfile
import org.viptv.app.state.startDevicePairing
import org.viptv.app.state.useLocal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ServerChangeTest {
    private class Viewer : AutoCloseable {
        val clock = ControllerClock()
        val servers = OutageServers()
        val store = OutageStore()
        var controller = open()
        val state get() = controller.state.value
        val asked get() = servers.requests.snapshot()

        private fun open() = ApplicationController(clock.scope, store, startupRetryDelays = emptyList(),
            remoteFactory = { origin, storage -> RemoteConnection(origin, storage, clock.server { servers.answer(this, it) }, browserMode = false) },
            localFactory = { error("this device's own engine did not open") })

        fun reopen() { controller.disconnect(); clock.settle(); controller = open() }
        fun signIn(server: String) { controller.connect(server, "alex", "a long password"); answered() }
        fun answered() = clock.until("the answer") { !state.busy }
        override fun close() { controller.disconnect(); clock.close() }
    }

    private fun viewer(profile: String? = "p1", test: Viewer.() -> Unit) = Viewer().use {
        it.servers.oldProfile = profile
        it.controller.restore(); it.answered()
        it.signIn(OLD_SERVER)
        it.test()
    }

    @Test fun theSignInPageAndTheWayBackOpenAtOnceAndKeepTheSession() = viewer {
        controller.navigate(Screen.Settings); answered()
        val before = state; val remote = controller.connection; val saved = store.saved

        controller.changeServer()
        assertEquals(Screen.Connect, state.screen)
        assertNull(state.selectedProfile); assertNull(state.home); assertNull(controller.connection)
        assertEquals("old.example", controller.heldSession.value?.server?.name)

        controller.returnToServer()
        assertEquals(Screen.Settings, state.screen)
        assertEquals("p1", state.selectedProfile); assertEquals(before.home, state.home)
        assertSame(remote, controller.connection); assertNull(controller.heldSession.value)
        clock.settle()
        assertEquals(saved, store.saved)
    }

    @Test fun aServerThatDoesNotSignTheViewerInChangesNothing() {
        for (trouble in Outage.entries - Outage.NoNetwork) viewer {
            servers.newOutage = trouble
            controller.changeServer()
            controller.connect(NEW_SERVER, "alex", "a long password")
            clock.until("$trouble: the refusal", 90.seconds) { !state.busy }
            assertNotNull(state.error, "$trouble says what went wrong")
            assertEquals(Screen.Connect, state.screen)
            assertEquals(OLD_SERVER, store.saved?.origin, "$trouble keeps the saved session")
            controller.returnToServer(); clock.settle()
            assertEquals("p1", state.selectedProfile, "$trouble"); assertNull(state.error)
        }
    }

    @Test fun theViewerCanGoBackWhileTheNewServerIsStillSilent() = viewer {
        servers.newOutage = Outage.NoAnswer
        controller.changeServer()
        controller.connect(NEW_SERVER, "alex", "a long password"); clock.settle()
        assertTrue(state.busy)
        controller.returnToServer()
        assertFalse(state.busy); assertEquals("p1", state.selectedProfile)
        clock.pass(60.seconds)
        assertEquals("p1", state.selectedProfile); assertNull(state.error)
        assertEquals(OLD_SERVER, controller.connection?.origin); assertEquals(OLD_SERVER, store.saved?.origin)
    }

    @Test fun aNewServerTakesOverOnceItSignedTheViewerIn() = viewer {
        controller.changeServer()
        signIn(TYPO_SERVER)
        signIn(NEW_SERVER)
        assertEquals("n1", state.selectedProfile)
        assertEquals(NEW_SERVER, controller.connection?.origin); assertEquals(NEW_SERVER, store.saved?.origin)
        assertNull(controller.heldSession.value)
        reopen()
        controller.restore(); answered()
        assertEquals("n1", state.selectedProfile)
    }

    @Test fun aNewAccountTakesOverOnceItWasMade() = viewer {
        controller.changeServer()
        controller.registerAccount(TYPO_SERVER, "alex", "Alex", "a long password"); answered()
        assertEquals(OLD_SERVER, store.saved?.origin)
        controller.registerAccount(NEW_SERVER, "alex", "Alex", "a long password"); answered()
        assertEquals(Screen.RecoveryCodes, state.screen)
        assertEquals(NEW_SERVER, store.saved?.origin); assertNull(controller.heldSession.value)
    }

    @Test fun aCodeApprovedOnAnotherDeviceTakesOverOnlyThen() = viewer {
        controller.changeServer()
        controller.startDevicePairing(NEW_SERVER)
        clock.until("the code") { state.devicePairing != null }
        assertEquals(OLD_SERVER, store.saved?.origin)
        controller.returnToServer()
        assertEquals("p1", state.selectedProfile); assertNull(state.devicePairing)

        controller.changeServer()
        servers.approves = true
        controller.startDevicePairing(NEW_SERVER)
        clock.until("the code") { state.devicePairing != null }
        Thread.sleep(1_100)
        clock.until("the approval") { state.selectedProfile == "n1" }
        assertEquals(NEW_SERVER, store.saved?.origin); assertNull(controller.heldSession.value)
    }

    @Test fun closingTheAppHalfwayOpensTheOldServerAgain() = viewer {
        controller.changeServer()
        signIn(TYPO_SERVER)
        reopen()
        controller.restore(); answered()
        assertEquals("p1", state.selectedProfile); assertEquals(OLD_SERVER, controller.connection?.origin)
    }

    @Test fun aServerThatNeverStartedCanBeLeftAndChosenAgain() = Viewer().use { app ->
        app.store.saved = SavedRemoteSession(OLD_SERVER, "refresh-0", "family-old.example")
        app.servers.outage = Outage.Unreachable
        app.controller.restore(); app.answered()
        assertTrue(app.state.startupRetryable)
        app.controller.changeServer()
        assertFalse(app.state.startupRetryable); assertNull(app.state.error)
        app.servers.outage = null
        app.controller.returnToServer()
        assertTrue(app.state.startupRetryable)
        app.clock.until("the old server", 90.seconds) { app.state.selectedProfile == "p1" }
        assertEquals(OLD_SERVER, app.controller.connection?.origin)
    }

    @Test fun aKidsProfileReachesNothingItCouldNotReachBefore() = viewer(profile = "p3") {
        controller.changeServer()
        assertEquals(true, controller.heldSession.value?.server?.restricted)
        controller.useLocal("/memory/local.sqlite"); clock.settle()
        assertEquals(Screen.Connect, state.screen); assertFalse(state.localMode); assertNull(state.error)
        controller.registerAccount(NEW_SERVER, "robin", "Robin", "a long password"); clock.settle()
        assertTrue(asked.none { it.startsWith("new.example") }, "no account without a grown-up: $asked")
        controller.returnToServer()
        assertEquals("p3", state.selectedProfile, "the way back opens the kids profile, not the picker")
        assertNotEquals(Screen.Profiles, state.screen)
    }

    @Test fun theStartupScreenRemembersWhetherAKidsProfileWasLast() {
        val robin = Profile("p3", "Robin", null)
        for ((last, restricted) in listOf(robin.copy(kids = true) to true, robin.copy(kids = false) to false, robin to true, null to true)) Viewer().use { app ->
            app.store.saved = SavedRemoteSession(OLD_SERVER, "refresh-0", "family-old.example")
            app.store.last = last
            app.servers.outage = Outage.Unreachable
            app.controller.restore(); app.answered()
            app.controller.changeServer()
            assertEquals(restricted, app.controller.heldSession.value?.server?.restricted, "$last")
        }
    }

    @Test fun aProfileThatWasPlayedIsRememberedWithItsLimits() = viewer(profile = null) {
        controller.changeServer()
        assertEquals(false, controller.heldSession.value?.server?.restricted, "a first sign-in has no kids profile to guard")
        controller.returnToServer()
        servers.oldProfile = "p3"
        controller.selectProfile("p3"); clock.settle()
        assertEquals("p3" to true, store.last?.id to store.last?.kids)
    }
}
