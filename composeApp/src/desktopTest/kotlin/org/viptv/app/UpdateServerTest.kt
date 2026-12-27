package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.state.*
import org.viptv.app.updates.*
import java.io.IOException
import kotlin.test.*

class UpdateServerTest {
    private val own = UpdateFeeds("$ENTRY_SERVER/updates/android/update.json", BUILT_IN_FEED)
    private val none = UpdateFeeds(null, BUILT_IN_FEED)
    private val otherServer = "https://other.example"
    private val others = UpdateFeeds("$otherServer/updates/android/update.json", BUILT_IN_FEED)

    @Test fun nothingIsKnownWhileTheAppStarts() = EntryApp(saved = true).use { h ->
        val answered = CompletableDeferred<Unit>()
        h.answer = { answered.await(); throw IOException("no route to host") }
        h.launch()
        assertTrue(h.state.starting)
        assertNull(h.feeds)
        answered.complete(Unit)
        h.clock.settle()
        assertEquals(own, h.feeds)
    }

    @Test fun aSavedServerThatCannotBeReachedIsStillAsked() = EntryApp(saved = true).use { h ->
        h.launch()
        assertTrue(startupUnreachable(h.state, browser = false))
        assertNull(h.controller.connection)
        assertEquals(own, h.feeds)
    }

    @Test fun withoutASessionOnlyTheBuildsAddressIsLeft() = EntryApp().use { h ->
        h.launch()
        assertEquals(none, h.feeds)
        assertEquals(UpdateFeeds(null), h.controller.updateFeeds(BuildFeeds()))
    }

    @Test fun aSignInThatFailedLeavesItsServersFeed() = EntryApp().use { h ->
        h.launch()
        h.signIn()
        assertNotNull(h.state.error)
        assertNull(h.controller.connection)
        assertEquals(own, h.feeds)
        h.signIn(otherServer)
        assertEquals(others, h.feeds, "The last address typed is the one")
    }

    @Test fun aServerThatRefusesThisAppLeavesItsFeed() = EntryApp().use { h ->
        h.launch()
        h.serverRefusesThisApp()
        h.signIn()
        assertTrue(h.state.updateRequired)
        assertEquals(Screen.Connect, h.state.screen)
        assertEquals(own, h.feeds)
        h.controller.dismissUpdateRequired()
        assertEquals(own, h.feeds)
    }

    @Test fun signingInWithACodeAsksThatServer() = EntryApp().use { h ->
        h.launch()
        h.serverIsBack()
        h.controller.startDevicePairing(ENTRY_SERVER)
        h.clock.settle()
        assertNotNull(h.state.devicePairing)
        assertEquals(own, h.feeds)
        h.controller.cancelDevicePairing()
        assertEquals(own, h.feeds)
    }

    @Test fun anExpiredSessionKeepsItsServersFeed() = EntryApp(saved = true).use { h ->
        h.serverIsBack()
        h.launch()
        assertEquals(Screen.Home, h.state.screen)
        h.controller.expireSession(h.controller.connection, null)
        assertEquals(Screen.Connect, h.state.screen)
        assertEquals(own, h.feeds)
    }

    @Test fun anOfflineStartKnowsItsServer() {
        for (network in DownloadNetwork.entries) EntryApp(saved = true, network = network).use { h ->
            h.launch()
            h.clock.until("the offline start") { h.state.offlineSession }
            assertEquals(own, h.feeds, "$network")
        }
    }

    @Test fun anOfflineStartWaitsForTheStoreToSayWhoseDownloadsTheseAre() {
        for (again in listOf(false, true)) EntryApp(saved = true, network = DownloadNetwork.None).use { h ->
            val read = CompletableDeferred<Unit>()
            h.storeAnswers = { read.await() }
            if (again) h.controller.updateState { it.copy(starting = false, startupRetryable = true) }
            h.launch()
            assertTrue(h.state.starting)
            assertEquals(emptyList(), h.state.downloads)
            assertNull(h.feeds)
            read.complete(Unit)
            h.clock.settle()
            assertEquals(Screen.Downloads, h.state.screen)
            assertTrue(h.state.offlineSession)
            assertEquals(1, h.state.downloads.size)
            assertEquals(own, h.feeds)
        }
    }

    @Test fun leavingAServerForgetsItsFeed() {
        val leaves = mapOf<String, (EntryApp) -> Unit>(
            "sign out" to { it.controller.signOut() },
            "the end of the connection" to { it.controller.disconnect() },
            "local mode" to { it.controller.useLocal("local.sqlite") })
        for ((what, leave) in leaves) EntryApp(saved = true).use { h ->
            h.serverIsBack()
            h.launch()
            assertEquals(own, h.feeds)
            leave(h)
            h.clock.settle()
            assertEquals(none, h.feeds, what)
        }
        EntryApp(saved = true).use { h ->
            h.launch()
            h.controller.disconnect()
            assertEquals(none, h.feeds, "the end of the connection on the startup screen")
        }
    }

    @Test fun changingServersAsksTheNewOne() = EntryApp(saved = true).use { h ->
        h.serverIsBack()
        h.launch()
        h.controller.changeServer()
        assertEquals(Screen.Connect, h.state.screen)
        assertEquals(own, h.feeds, "No other server was tried yet")
        h.signIn(otherServer)
        assertEquals(otherServer, h.controller.connection?.origin)
        assertNull(h.controller.heldSession.value)
        assertEquals(others, h.feeds)
    }

    @Test fun goingBackAsksTheOldServerAgain() {
        val starts = mapOf<String, () -> EntryApp>(
            "signed in" to { EntryApp(saved = true).apply { serverIsBack(only = ENTRY_SERVER) } },
            "startup screen" to { EntryApp(saved = true) },
            "offline start" to { EntryApp(saved = true, network = DownloadNetwork.None) })
        val tries = mapOf<String, (EntryApp) -> Unit>(
            "password" to { it.signIn(otherServer) },
            "code" to { it.controller.startDevicePairing(otherServer); it.clock.settle() })
        for ((start, open) in starts) for ((way, attempt) in tries) open().use { h ->
            val what = "$start, $way"
            h.launch()
            assertEquals(own, h.feeds, what)
            h.controller.changeServer()
            assertEquals(own, h.feeds, what)
            attempt(h)
            assertNotNull(h.state.error, what)
            assertEquals(others, h.feeds, what)
            h.controller.returnToServer()
            h.clock.settle()
            assertNull(h.controller.heldSession.value, what)
            assertEquals(own, h.feeds, what)
        }
    }

    @Test fun aServerGivenUpForThisDeviceIsForgotten() = EntryApp(saved = true).use { h ->
        h.serverIsBack(only = ENTRY_SERVER)
        h.launch()
        h.controller.changeServer()
        h.controller.useLocal(h.database)
        h.clock.until("local mode") { h.state.localMode }
        assertEquals(none, h.feeds)
        h.controller.changeServer()
        assertEquals(none, h.feeds)
        h.signIn(otherServer)
        assertEquals(others, h.feeds)
        h.controller.returnToServer()
        h.clock.settle()
        assertTrue(h.state.localMode)
        assertEquals(none, h.feeds)
        h.controller.changeServer()
        assertEquals(none, h.feeds)
    }

    @Test fun aDeletedAccountForgetsItsServersFeed() = EntryApp(saved = true).use { h ->
        h.serverIsBack()
        h.launch()
        h.controller.deleteAccount("viewer", "password", null)
        h.clock.settle()
        assertEquals("Your account was deleted.", h.state.error)
        assertEquals(none, h.feeds)
    }

    @Test fun theLocalEngineOpensWhereTheClockWaitsForIt() {
        val caller = Thread.currentThread()
        var openedOn: Thread? = null
        val fixture = LocalSetupFixture()
        val controller = ApplicationController(fixture.clock.scope, fixture.store, localFactory = {
            openedOn = Thread.currentThread()
            fixture.local
        })
        try {
            controller.useLocal(fixture.path)
            fixture.clock.settle()
            assertEquals(caller, openedOn, "the local engine opens on the controller's dispatcher, not on a thread the clock cannot wait for")
            fixture.clock.until("local mode") { controller.state.value.localMode }
        } finally { fixture.close(controller) }
    }
}
