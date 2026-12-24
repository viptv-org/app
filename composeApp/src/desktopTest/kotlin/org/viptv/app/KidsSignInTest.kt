package org.viptv.app

import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.state.connect
import org.viptv.app.state.refresh
import org.viptv.app.state.registerAccount
import org.viptv.app.state.restore
import org.viptv.app.state.signOut
import org.viptv.app.state.useLocal
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(300)
class KidsSignInTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class WayOut { SignOut, SessionExpired, SessionExpiredWhileClosed }

    private val withoutLimits = setOf("Create account", "Use without an account")

    private fun app(layout: WalkLayout, store: OutageStore, use: ServerOutageApp.() -> Unit) =
        ServerOutageApp(layout, deterministicImages, density = if (layout.desktop) 1f else 2f, store = store).use { it.use() }

    private fun ServerOutageApp.start() {
        controller.restore(LOCAL)
        until("the first page") { !state.starting && !state.busy }
        frames(20)
    }

    private fun ServerOutageApp.signIn(profile: String?) {
        servers.outage = null
        servers.oldProfile = profile
        controller.connect(OLD_SERVER, "alex", "a long password")
        until("the old server") { state.screen == (if (profile == null) Screen.Profiles else Screen.Home) && !state.busy }
        assertEquals(profile, state.selectedProfile)
    }

    private fun ServerOutageApp.leave(way: WayOut) {
        when (way) {
            WayOut.SignOut -> controller.signOut()
            WayOut.SessionExpired -> { servers.outage = Outage.SessionEnded; controller.refresh() }
            WayOut.SessionExpiredWhileClosed -> return
        }
        until("the sign-in page after $way") { state.screen == Screen.Connect && !state.busy }
        assertNull(store.saved, "$way ends the session")
        frames(20)
    }

    private fun ServerOutageApp.offered(picture: String): Set<String> {
        assertEquals(Screen.Connect, state.screen)
        System.getenv("VIPTV_KIDS_SIGN_IN_CAPTURE_DIR")?.let { capture(File(it, "${layout.name.lowercase()}-$picture.png")) }
        val first = withoutLimits.filter { sign(it) != null }
        if (layout.television && sign("Use a password") == null) {
            assertTrue(press("Sign in"), "$layout: ${texts()}")
            System.getenv("VIPTV_KIDS_SIGN_IN_CAPTURE_DIR")?.let { capture(File(it, "tv-$picture-choice.png")) }
        }
        assertNotNull(sign("Use a password"), "$layout: signing in stays possible: ${texts()}")
        return (first + withoutLimits.filter { sign(it) != null }).toSet()
    }

    private fun ServerOutageApp.refusesBoth(why: String) {
        val message = state.error
        controller.useLocal(LOCAL); clock.settle()
        controller.registerAccount(NEW_SERVER, "robin", "Robin", "a long password"); clock.settle()
        assertEquals(Screen.Connect, state.screen, why)
        assertEquals(message, state.error, why)
        assertTrue(servers.requests.snapshot().none { it.startsWith("new.example") }, why)
    }

    private fun everyWayOut(layout: WalkLayout) {
        for (way in WayOut.entries) for ((profile, offers) in listOf("p3" to emptySet(), "p1" to withoutLimits)) {
            val store = OutageStore()
            val kids = profile == "p3"
            val what = "$layout, $way from ${if (kids) "a kids" else "another"} profile"
            app(layout, store) {
                start()
                signIn(profile)
                leave(way)
                if (way != WayOut.SessionExpiredWhileClosed) assertEquals(offers, offered("$way-$profile".lowercase()), what)
                if (kids && way != WayOut.SessionExpiredWhileClosed) refusesBoth(what)
            }
            app(layout, store) {
                if (way == WayOut.SessionExpiredWhileClosed) servers.outage = Outage.SessionEnded
                start()
                assertEquals(offers, offered("$way-$profile-restarted".lowercase()), "$what, after a restart")
                if (kids) refusesBoth("$what, after a restart")
                signIn(profile = null)
                leave(WayOut.SignOut)
                assertEquals(withoutLimits, offered("$way-$profile-signed-in".lowercase()), "$what, after somebody signed in")
            }
            app(layout, store) {
                start()
                assertEquals(withoutLimits, offered("$way-$profile-lifted".lowercase()), "$what, after a sign-in and a restart")
            }
        }
    }

    @Test fun phone() = everyWayOut(WalkLayout.Phone)
    @Test fun tablet() = everyWayOut(WalkLayout.Tablet)
    @Test fun desktop() = everyWayOut(WalkLayout.Desktop)
    @Test fun television() = everyWayOut(WalkLayout.Tv)

    @Test fun aSessionFromBeforeTheRecordCountsAsKidsUnlessTheAppKnowsBetter() {
        val robin = Profile("p3", "Robin", null)
        for ((last, offers) in listOf(robin.copy(kids = true) to emptySet(), robin to emptySet(), null to emptySet(), robin.copy(kids = false) to withoutLimits)) {
            val store = OutageStore()
            store.saved = SavedRemoteSession(OLD_SERVER, "refresh-0", "family-old.example")
            store.last = last
            repeat(2) { start ->
                app(WalkLayout.Desktop, store) {
                    servers.outage = Outage.SessionEnded
                    start()
                    assertEquals(offers, offered("earlier-$start"), "$last, start ${start + 1}")
                }
            }
        }
    }

    @Test fun aSessionThatEndsAfterAStartWithoutANetworkKeepsTheKidsLimit() {
        for ((kids, offers) in listOf(true to emptySet(), false to withoutLimits)) {
            val store = OutageStore()
            store.saved = SavedRemoteSession(OLD_SERVER, "refresh-0", "family-old.example")
            store.last = Profile("p1", "Robin", null, kids = kids)
            ServerOutageApp(WalkLayout.Phone, deterministicImages, downloaded = true, density = 2f, store = store).use { app ->
                with(app) {
                    network.value = DownloadNetwork.None
                    servers.outage = Outage.SessionEnded
                    controller.restore(LOCAL)
                    until("Downloads without a network") { state.screen == Screen.Downloads && state.offlineSession }
                    network.value = DownloadNetwork.Unmetered
                    until("the sign-in page") { state.screen == Screen.Connect && !state.busy }
                    frames(20)
                    assertEquals(offers, offered("offline-start-$kids"), "kids: $kids")
                }
            }
        }
    }

    @Test fun aNewInstallOffersEverything() = app(WalkLayout.Desktop, OutageStore()) {
        start()
        assertEquals(withoutLimits, offered("new"))
    }

    private companion object { const val LOCAL = "/memory/local.sqlite" }
}
