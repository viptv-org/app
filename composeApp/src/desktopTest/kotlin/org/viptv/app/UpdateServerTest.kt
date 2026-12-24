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
        h.signIn("https://other.example")
        assertEquals("https://other.example/updates/android/update.json", h.feeds?.server, "The last address typed is the one")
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

    @Test fun anOfflineStartOpensDownloadsBeforeItKnowsItsServer() = EntryApp(saved = true, network = DownloadNetwork.None).use { h ->
        val read = CompletableDeferred<Unit>()
        h.storeAnswers = { read.await() }
        h.launch()
        assertEquals(Screen.Downloads, h.state.screen)
        assertTrue(h.state.offlineSession)
        assertEquals(none, h.feeds)
        read.complete(Unit)
        h.clock.settle()
        assertEquals(own, h.feeds)
    }

    @Test fun leavingAServerForgetsItsFeed() {
        val leaves = mapOf<String, (EntryApp) -> Unit>(
            "sign out" to { it.controller.signOut() },
            "Change connection" to { it.controller.disconnect() },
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
            assertEquals(none, h.feeds, "Change connection on the startup screen")
        }
    }

    @Test fun aDeletedAccountForgetsItsServersFeed() = EntryApp(saved = true).use { h ->
        h.serverIsBack()
        h.launch()
        h.controller.deleteAccount("viewer", "password", null)
        h.clock.settle()
        assertEquals("Your account was deleted.", h.state.error)
        assertEquals(none, h.feeds)
    }
}
