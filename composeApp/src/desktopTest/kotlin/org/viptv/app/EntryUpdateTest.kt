package org.viptv.app

import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.viptv.app.components.ServerMessages
import org.viptv.app.state.Screen
import org.viptv.app.state.disconnect
import org.viptv.app.state.useLocal
import org.viptv.app.updates.*
import kotlin.test.*

class EntryUpdateTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val ownFeed = "$ENTRY_SERVER/updates/android/update.json"
    private val check = "Check for updates"

    private fun everyLayout(saved: Boolean = false, build: BuildFeeds = BuildFeeds(builtIn = BUILT_IN_FEED), test: (EntryScene) -> Unit) {
        for (layout in EntryLayout.entries) EntryScene(EntryApp(saved = saved, build = build), layout, deterministicImages).use { scene ->
            scene.app.launch()
            scene.until("the first screen") { !scene.app.state.starting }
            scene.frames()
            test(scene)
        }
    }

    private fun EntryScene.serverIsAway() = feedOf(ownFeed) { error("no route to host") }

    @Test fun theSignInScreenUpdatesWithoutAServer() = everyLayout { scene ->
        val what = "${scene.layout}"
        assertTrue(scene.offers(check), "$what: ${scene.texts()}")
        assertTrue(scene.inside(scene.control(check)!!), what)
        assertFalse(scene.shows("Not checked yet"), "$what: a normal launch says nothing about updates")
        scene.capture("sign-in")
        val place = scene.control(check)!!.boundsInWindow
        scene.platform.fetchGate = CompletableDeferred()
        scene.press(check)
        assertTrue(scene.shows("Checking for updates…"), what)
        scene.capture("sign-in-checking")
        scene.platform.fetchGate!!.complete(Unit)
        scene.until("the answer") { scene.shows("Up to date") }
        assertEquals(listOf(BUILT_IN_FEED), scene.platform.fetched.toList(), what)
        assertEquals(place, scene.control(check)!!.boundsInWindow, "$what: the control stays where it was pressed")
        scene.capture("sign-in-up-to-date")
    }

    @Test fun anUpdateFoundOnTheSignInScreenDownloadsAndInstalls() = everyLayout { scene ->
        val what = "${scene.layout}"
        scene.platform.feed = feedJson(1301)
        scene.press(check)
        scene.until("the offer") { scene.shows("Update available") }
        scene.capture("sign-in-update-available")
        scene.platform.downloadGate = CompletableDeferred()
        scene.press("Update")
        scene.until("the download") { scene.shows("Downloading update") }
        scene.capture("sign-in-downloading")
        scene.platform.downloadGate!!.complete(Unit)
        scene.until("the install") { scene.platform.installs.isNotEmpty() }
        assertEquals(1301L, scene.platform.installs.single().versionCode, what)
        assertEquals("https://releases.example/latest/viptv-1301.apk", scene.platform.downloaded.single(), what)
    }

    @Test fun theStartupScreenUpdatesWhileItsServerIsAway() = everyLayout(saved = true) { scene ->
        val what = "${scene.layout}"
        scene.serverIsAway()
        assertTrue(scene.offers("Try again") && scene.offers("Change server"), "$what: ${scene.texts()}")
        assertTrue(scene.offers(check), what)
        assertTrue(scene.inside(scene.control(check)!!), what)
        scene.capture("startup")
        scene.press(check)
        scene.until("the answer") { scene.shows("Up to date") }
        assertEquals(listOf(ownFeed, BUILT_IN_FEED), scene.platform.fetched.toList(), what)
        scene.capture("startup-up-to-date")
        scene.platform.feed = feedJson(1301)
        scene.press(check)
        scene.until("the offer") { scene.shows("Update available") }
        scene.capture("startup-update-available")
        scene.press("Update")
        scene.until("the install") { scene.platform.installs.isNotEmpty() }
    }

    @Test fun theSignInScreenOfAnotherServerUpdatesToo() = everyLayout(saved = true) { scene ->
        val what = "${scene.layout}"
        scene.serverIsAway()
        scene.press("Change server")
        scene.frames(20)
        for (name in listOf("Back to watch.example", check)) {
            assertTrue(scene.offers(name), "$what: no '$name' in ${scene.texts()}")
            assertTrue(scene.inside(scene.control(name)!!), "$what: '$name' is cut off")
        }
        scene.capture("another-server")
        scene.platform.feed = feedJson(1301)
        scene.press(check)
        scene.until("the offer") { scene.shows("Update available") }
        assertEquals(listOf(ownFeed, BUILT_IN_FEED), scene.platform.fetched.toList(), what)
        scene.capture("another-server-update-available")
        scene.press("Update")
        scene.until("the install") { scene.platform.installs.isNotEmpty() }
    }

    @Test fun anUpdateFoundByItselfDoesNotCoverTheSignInScreen() = everyLayout { scene ->
        scene.platform.feed = feedJson(1301)
        scene.updater.connectionChanged()
        scene.until("the quiet offer") { scene.offers("Download update") }
        assertTrue(scene.shows("VIPTV 0.1.1301 is available"), "${scene.layout}: ${scene.texts()}")
        assertFalse(scene.shows("Update available"), "${scene.layout}: no card before the viewer asks")
        scene.capture("sign-in-quiet-offer")
        scene.platform.downloadGate = CompletableDeferred()
        scene.press("Download update")
        scene.until("the download") { scene.shows("Downloading update") }
    }

    @Test fun withoutInternetTheScreenSaysSo() = everyLayout { scene ->
        scene.platform.offline = true
        scene.feedOf(BUILT_IN_FEED) { error("no route to host") }
        scene.press(check)
        scene.until("the answer") { scene.shows("You're offline. Connect to the internet to check for updates.") }
        assertFalse(scene.shows("Sign in to a server"), "${scene.layout}")
        scene.capture("sign-in-offline")
    }

    @Test fun aBuildWithoutTheAddressLooksAsBefore() = everyLayout(build = BuildFeeds()) { scene ->
        assertNull(scene.control(check), "${scene.layout}")
        scene.updater.connectionChanged()
        scene.frames()
        assertNull(scene.control(check), "${scene.layout}")
        assertTrue(scene.platform.fetched.isEmpty())
    }

    @Test fun aBuildWithoutTheAddressAsksTheServerItCouldNotReach() = everyLayout(saved = true, build = BuildFeeds()) { scene ->
        scene.press(check)
        scene.until("the answer") { scene.shows("Up to date") }
        assertEquals(listOf(ownFeed), scene.platform.fetched.toList(), "${scene.layout}")
    }

    @Test fun updateRequiredOnTheSignInScreenLeadsToTheUpdate() = everyLayout { scene ->
        scene.app.serverRefusesThisApp()
        scene.serverIsAway()
        scene.platform.feed = feedJson(1301)
        scene.app.signIn()
        scene.frames()
        assertEquals(Screen.Connect, scene.app.state.screen)
        assertTrue(scene.shows("Update required") && scene.shows(ServerMessages.UPDATE_APP), "${scene.layout}: ${scene.texts()}")
        scene.capture("update-required")
        scene.platform.fetchGate = CompletableDeferred()
        scene.press("Update")
        assertTrue(scene.shows("Update required"), "${scene.layout}: ${scene.texts()}")
        assertEquals(1, scene.count("Checking for updates…"), "${scene.layout}: the notice answers the press, the page behind it says nothing")
        assertFalse(scene.offers("Update"))
        scene.capture("update-required-checking")
        scene.platform.downloadGate = CompletableDeferred()
        scene.platform.fetchGate!!.complete(Unit)
        scene.until("the download", step = 1) { scene.shows("Downloading update") }
        repeat(20) {
            assertFalse(scene.shows("Update required"), "${scene.layout}: ${scene.texts()}")
            assertFalse(scene.app.state.updateRequired && it > 1, "${scene.layout}: the notice is answered")
            scene.frames(1)
        }
        scene.platform.downloadGate!!.complete(Unit)
        scene.until("the install") { scene.platform.installs.isNotEmpty() }
    }

    @Test fun updateRequiredGoesOnToTheBuildsAddressWhenTheServersFeedIsOldToo() = everyLayout { scene ->
        scene.app.serverRefusesThisApp()
        scene.feedOf(ownFeed) { feedJson(1300) }
        scene.feedOf(BUILT_IN_FEED) { feedJson(1302) }
        scene.app.signIn()
        scene.frames()
        scene.press("Update")
        scene.until("the install") { scene.platform.installs.isNotEmpty() }
        assertEquals(1302L, scene.platform.installs.single().versionCode)
    }

    @Test fun updateRequiredInstallsABuildThatIsAlreadyDownloaded() = everyLayout { scene ->
        scene.app.serverRefusesThisApp()
        scene.platform.feed = feedJson(1301)
        scene.platform.verified += 1301L
        scene.app.signIn()
        scene.frames()
        scene.press("Update")
        scene.until("the install") { scene.platform.installs.isNotEmpty() }
        assertEquals(0, scene.platform.downloads, "${scene.layout}")
    }

    @Test fun anUpdateLeavesTheAccountBeingTypedAloneAndWaitsForInstall() = everyLayout { scene ->
        if (scene.layout.television) return@everyLayout
        val what = "${scene.layout}"
        scene.platform.feed = feedJson(1301)
        scene.press(check)
        scene.until("the offer") { scene.shows("Update available") }
        scene.platform.downloadGate = CompletableDeferred()
        scene.press("Update")
        scene.until("the download") { scene.shows("Downloading update") }
        scene.press("Use a password")
        scene.type("Livi")
        scene.platform.downloadGate!!.complete(Unit)
        scene.until("the finished download") { scene.updater.state.value.status is UpdateStatus.Ready }
        scene.frames(20)
        assertTrue(scene.platform.installs.isEmpty(), "$what: nothing installs while someone types")
        assertTrue(scene.typed("Livi") && scene.shows("Update ready"), "$what: ${scene.texts()}")
        scene.capture("password-update-ready")
        scene.press("Install")
        scene.until("the install") { scene.platform.installs.isNotEmpty() }
    }

    @Test fun updateRequiredSaysWhenThereIsNothingNewerOrNoAnswer() = everyLayout { scene ->
        scene.app.serverRefusesThisApp()
        scene.app.signIn()
        scene.frames()
        scene.press("Update")
        scene.until("the answer") { scene.shows("No newer version of VIPTV is available yet. Try again later.") }
        assertFalse(scene.shows("Up to date"), "${scene.layout}: ${scene.texts()}")
        scene.capture("update-required-nothing-newer")
        scene.platform.fetchFails = true
        scene.press("Try again")
        scene.until("the failure") { scene.shows("Couldn't check for updates. Check your connection and try again.") }
        assertEquals(1, scene.count("Couldn't check for updates."), "${scene.layout}: ${scene.texts()}")
        assertTrue(scene.offers("Try again") && scene.offers("Not now"), "${scene.layout}: ${scene.texts()}")
        scene.capture("update-required-no-answer")
        scene.press("Not now")
        assertFalse(scene.shows("Update required"))
    }

    @Test fun notNowWhileCheckingInstallsNothing() = everyLayout { scene ->
        scene.app.serverRefusesThisApp()
        scene.platform.feed = feedJson(1301)
        scene.app.signIn()
        scene.frames()
        scene.platform.fetchGate = CompletableDeferred()
        scene.press("Update")
        scene.press("Not now")
        assertFalse(scene.shows("Update required"), "${scene.layout}: ${scene.texts()}")
        scene.platform.fetchGate!!.complete(Unit)
        scene.until("the quiet offer") { scene.offers("Download update") }
        assertFalse(scene.shows("Update available"), "${scene.layout}: ${scene.texts()}")
        assertEquals(0, scene.platform.downloads)
        assertTrue(scene.platform.installs.isEmpty())
    }

    @Test fun aServerThatRefusesTheAppAtStartupStillLeadsToTheUpdate() {
        for (layout in EntryLayout.entries) EntryScene(EntryApp(saved = true), layout, deterministicImages).use { scene ->
            scene.app.serverRefusesThisApp()
            scene.platform.feed = feedJson(1301)
            scene.app.launch()
            scene.until("the notice") { scene.shows("Update required") }
            if (layout.television) scene.until("the remote on the notice") { scene.focused() == "Update" }
            scene.capture("startup-update-required")
            scene.press("Update")
            scene.until("the install") { scene.platform.installs.isNotEmpty() }
        }
    }

    @Test fun theRemoteReachesTheUpdateAndComesBack() {
        EntryScene(EntryApp(), EntryLayout.Tv, deterministicImages).use { scene ->
            scene.app.launch()
            scene.frames(20)
            assertEquals("Sign in", scene.focused())
            scene.key(Key.DirectionDown)
            assertEquals(check, scene.focused())
            scene.key(Key.Enter)
            scene.until("the answer") { scene.shows("Up to date") }
            assertEquals(check, scene.focused(), "The remote stays where it was")
            scene.key(Key.DirectionUp)
            assertTrue(scene.focused() in listOf("Sign in", "Use without an account"), scene.focused())
        }
        EntryScene(EntryApp(saved = true), EntryLayout.Tv, deterministicImages).use { scene ->
            scene.app.launch()
            scene.until("the reason") { scene.offers("Try again") }
            scene.frames(20)
            assertEquals("Try again", scene.focused())
            repeat(2) { scene.key(Key.DirectionRight) }
            assertEquals(check, scene.focused())
            scene.key(Key.DirectionLeft)
            scene.key(Key.Enter)
            scene.frames(20)
            val choice = scene.focused()
            assertTrue(choice.orEmpty().startsWith("Use your phone"), "$choice")
            scene.key(Key.DirectionRight)
            assertEquals(check, scene.focused())
            scene.key(Key.DirectionLeft)
            assertNotEquals(check, scene.focused())
        }
    }

    @Test fun leavingTheServerWhileItsUpdateDownloadsDropsIt() = everyLayout(saved = true) { scene ->
        scene.feedOf(BUILT_IN_FEED) { feedJson(1300) }
        scene.feedOf(ownFeed) { feedJson(1301) }
        scene.press(check)
        scene.until("the offer") { scene.shows("Update available") }
        scene.platform.downloadGate = CompletableDeferred()
        scene.press("Update")
        scene.until("the download") { scene.shows("Downloading update") }
        scene.app.controller.disconnect()
        scene.updater.connectionChanged()
        scene.until("the sign-in screen") { !scene.shows("Downloading update") && scene.offers(check) }
        assertFalse(scene.shows("1301"), "${scene.layout}: ${scene.texts()}")
    }

    @Test fun localModeAsksTheBuildsAddress() = EntryScene(EntryApp(), EntryLayout.Phone, deterministicImages).use { scene ->
        scene.app.launch()
        scene.app.controller.useLocal(scene.app.database)
        scene.until("local mode") { scene.app.state.localMode }
        scene.platform.feed = feedJson(1301)
        scene.updater.checkNow()
        scene.until("the offer") { scene.shows("Update available") }
        assertEquals(listOf(BUILT_IN_FEED), scene.platform.fetched.toList())
    }
}
