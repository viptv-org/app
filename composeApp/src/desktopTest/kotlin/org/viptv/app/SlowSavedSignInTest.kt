package org.viptv.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.viptv.app.downloads.DownloadNetwork
import org.viptv.app.state.*
import java.io.IOException
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SlowSavedSignInTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val otherServer = "https://other.example"
    private val check = "Check for updates"

    private fun everyLayout(test: (EntryScene) -> Unit) {
        for (layout in EntryLayout.entries) EntryScene(EntryApp(saved = true, network = DownloadNetwork.None), layout, deterministicImages).use(test)
    }

    private fun EntryScene.has(vararg names: String) = names.forEach { name ->
        assertTrue(offers(name), "$layout: no '$name' in ${texts()}")
        assertTrue(inside(control(name)!!), "$layout: '$name' is cut off")
    }

    @Test fun anotherServerCanBeChosenWhileTheDeviceNeverOpensItsSavedSignIn() {
        for (waited in listOf(false, true)) everyLayout { scene ->
            scene.app.storeAnswers = { awaitCancellation() }
            scene.app.launch()
            scene.frames()
            if (waited) scene.until("the reason") { scene.offers("Try again") }
            else assertTrue(scene.app.state.starting && !scene.offers("Try again"), "${scene.layout}: ${scene.texts()}")
            assertEquals(emptyList(), scene.app.state.downloads, "nobody knows whose downloads these are")
            scene.has(CHANGE_SERVER)
            scene.press(CHANGE_SERVER)
            scene.frames(20)
            scene.has("Back to your server", check)
            scene.app.serverIsBack()
            scene.app.signIn(otherServer)
            assertEquals(otherServer, scene.app.controller.connection?.origin, "${scene.layout}: ${scene.app.state.error}")
            assertEquals(Screen.Home, scene.app.state.screen, "${scene.layout}")
        }
    }

    @Test fun aLongWaitSaysSoAndALateAnswerOpensDownloadsByItself() = everyLayout { scene ->
        val read = CompletableDeferred<Unit>()
        scene.app.storeAnswers = { read.await() }
        scene.app.launch()
        scene.until("the reason") { scene.shows(SAVED_SIGN_IN_SLOW) }
        assertTrue(scene.app.clock.now >= 4.seconds, "${scene.layout}: ${scene.app.clock.now}")
        scene.has("Try again", CHANGE_SERVER, check)
        if (scene.layout.television) scene.until("the remote on Try again") { scene.focused() == "Try again" }
        scene.capture("startup-slow-sign-in")
        scene.press(check)
        scene.until("the answer") { scene.shows("Up to date") }
        assertEquals(listOf(BUILT_IN_FEED), scene.platform.fetched.toList(), "${scene.layout}")
        scene.press("Try again")
        assertTrue(scene.app.state.starting && !scene.shows(SAVED_SIGN_IN_SLOW), "${scene.layout}: ${scene.texts()}")
        scene.until("the reason again") { scene.shows(SAVED_SIGN_IN_SLOW) }
        read.complete(Unit)
        scene.until("the downloads") { scene.app.state.screen == Screen.Downloads }
        assertTrue(scene.app.state.offlineSession && !scene.app.state.busy)
        assertNull(scene.app.state.error)
        assertEquals(1, scene.app.state.downloads.size)
    }

    private fun waiting(saved: Boolean = true, read: CompletableDeferred<Unit>, test: (EntryApp) -> Unit) = EntryApp(saved = saved).use { h ->
        h.storeAnswers = { read.await() }
        h.serverIsBack()
        h.launch()
        h.clock.holds(3_900.milliseconds, "the start-up screen") { h.state.starting && h.state.error == null }
        test(h)
    }

    private fun EntryApp.waitLonger() {
        clock.pass(200.milliseconds)
        assertTrue(startupUnreachable(state, browser = false) && !state.starting && !state.busy)
        assertEquals(SAVED_SIGN_IN_SLOW, state.error)
    }

    @Test fun anAnswerInTimeShowsNoReason() {
        val read = CompletableDeferred<Unit>()
        waiting(read = read) { h ->
            read.complete(Unit)
            h.clock.settle()
            assertEquals(Screen.Home, h.state.screen)
            h.clock.holds(5.seconds, "Home without an error") { h.state.screen == Screen.Home && h.state.error == null }
        }
    }

    @Test fun aLateAnswerSignsInByItself() {
        val read = CompletableDeferred<Unit>()
        waiting(read = read) { h ->
            h.waitLonger()
            read.complete(Unit)
            h.clock.settle()
            assertEquals(Screen.Home, h.state.screen)
            assertTrue(h.state.error == null && !h.state.busy && !h.state.startupRetryable)
        }
    }

    @Test fun aLateAnswerWithoutASavedSignInOpensTheSignInPage() {
        val read = CompletableDeferred<Unit>()
        waiting(saved = false, read = read) { h ->
            h.waitLonger()
            read.complete(Unit)
            h.clock.settle()
            assertEquals(Screen.Connect, h.state.screen)
            assertFalse(h.state.starting || h.state.busy || h.state.startupRetryable)
            assertNull(h.state.error)
        }
    }

    @Test fun aLateFailureLeadsToTheSignInPageWithItsReason() {
        val read = CompletableDeferred<Unit>()
        waiting(read = read) { h ->
            h.waitLonger()
            read.completeExceptionally(IOException("locked"))
            h.clock.settle()
            assertFalse(startupUnreachable(h.state, browser = false))
            assertTrue(h.state.error.orEmpty().startsWith("Your saved connection could not be read"), h.state.error)
        }
    }

    @Test fun goingBackAfterTheWaitReadsTheSavedSignInAgain() {
        val read = CompletableDeferred<Unit>()
        waiting(read = read) { h ->
            h.waitLonger()
            h.controller.changeServer()
            read.complete(Unit)
            h.clock.settle()
            assertEquals(Screen.Connect, h.state.screen)
            assertNull(h.state.error)
            h.controller.returnToServer()
            h.clock.until("Home") { h.state.screen == Screen.Home }
            assertEquals(ENTRY_SERVER, h.controller.connection?.origin)
        }
    }

    @Test fun aReadThatCannotBeEndedHoldsUpNeitherTryAgainNorChangeServer() = EntryApp(saved = true).use { h ->
        val read = CompletableDeferred<Unit>()
        h.storeAnswers = { withContext(NonCancellable) { read.await() } }
        h.serverIsBack()
        h.launch()
        h.clock.pass(4_100.milliseconds)
        h.controller.retryStartup()
        h.clock.settle()
        assertTrue(h.state.starting)
        h.clock.pass(4_100.milliseconds)
        assertEquals(SAVED_SIGN_IN_SLOW, h.state.error)
        h.controller.changeServer()
        h.signIn(otherServer)
        assertEquals(otherServer, h.controller.connection?.origin)
        read.complete(Unit)
        h.clock.holds(5.seconds, "the other server") { h.state.screen == Screen.Home && h.controller.connection?.origin == otherServer }
    }
}
