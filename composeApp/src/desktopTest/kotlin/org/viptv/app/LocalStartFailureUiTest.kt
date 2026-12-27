package org.viptv.app

import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.SECURE_STORAGE_UNAVAILABLE
import org.viptv.app.state.LOCAL_NOT_OPENED
import kotlin.test.*

class LocalStartFailureUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val choice = "Use without an account"
    private class Failure(val name: String, val thrown: Exception, val reason: String)
    private val secureStorage = Failure("secure-storage", LocalFailure(SECURE_STORAGE_UNAVAILABLE), SECURE_STORAGE_UNAVAILABLE)
    private val data = Failure("data", IllegalStateException("no engine"), LOCAL_NOT_OPENED)

    private fun everyLayout(vararg failures: Failure, layouts: List<EntryLayout> = EntryLayout.entries, test: (EntryScene, Failure) -> Unit) {
        for (failure in failures) for (layout in layouts) EntryScene(EntryApp(), layout, deterministicImages).use { scene ->
            scene.app.launch()
            scene.until("the first screen") { !scene.app.state.starting }
            scene.frames(20)
            test(scene, failure)
        }
    }

    @Test fun theSignInScreenSaysWhatFailedAndTheChoiceCanBeMadeAgain() = everyLayout(secureStorage, data) { scene, failure ->
        scene.failsHere(failure, "local-start-${failure.name}")
        scene.opensThisDevice(failure)
    }

    @Test fun theTvPageBehindSignInSaysItToo() = everyLayout(secureStorage, data, layouts = listOf(EntryLayout.Tv)) { scene, failure ->
        scene.press("Sign in")
        scene.failsHere(failure, "local-start-${failure.name}-sign-in")
        scene.opensThisDevice(failure)
    }

    @Test fun aServerSignInAndTheUpdateCheckStillWorkFromThere() = everyLayout(secureStorage) { scene, failure ->
        val what = "${scene.layout}, ${failure.name}"
        scene.failsHere(failure, "local-start-${failure.name}")
        scene.checksForUpdates(failure)
        if (scene.layout.television) scene.press("Sign in")
        scene.press("Use a password")
        scene.frames(20)
        assertFalse(scene.shows(failure.reason), "$what, on the password form: ${scene.texts()}")
        scene.app.signIn()
        scene.until("the server's own error") { scene.shows("Could not reach your server.") }
        assertFalse(scene.shows(failure.reason), what)
        scene.app.serverIsBack()
        scene.app.signIn()
        scene.until("the server") { scene.app.state.selectedProfile == "1" }
        assertFalse(scene.app.state.localMode || scene.shows(failure.reason), what)
    }

    @Test fun theTvPageOfAnotherServerSaysWhatFailedAndThatTheOldSessionStays() =
        EntryScene(EntryApp(saved = true), EntryLayout.Tv, deterministicImages).use { scene ->
            scene.app.launch()
            scene.until("the failed start") { scene.offers("Change server") }
            scene.press("Change server")
            scene.press("Use a password")
            scene.app.signIn("https://other.example")
            scene.until("the reason") { scene.shows("Could not reach your server.") }
            scene.back()
            scene.until("the ways to sign in") { scene.offers("Back to watch.example") }
            for (line in listOf("Could not reach your server.", "You stay signed in to watch.example"))
                assertTrue(scene.shows(line) && scene.inside(scene.text(line)), "$line: ${scene.texts()}")
            scene.capture("another-server-failed")
        }

    private fun EntryScene.failsHere(failure: Failure, picture: String) {
        val what = "$layout, $picture"
        app.localFailure = failure.thrown
        choose()
        until("the reason") { shows(failure.reason) }
        assertEquals(1, count(failure.reason), what)
        assertTrue(inside(text(failure.reason)), what)
        assertTrue(inside(assertNotNull(control(localChoice()))), what)
        if (layout.television) assertEquals(localChoice(), focused(), "$what: the remote stays where it was")
        capture(picture)
    }

    private fun EntryScene.checksForUpdates(failure: Failure) {
        val check = "Check for updates"
        if (layout.television) {
            key(Key.DirectionDown)
            assertEquals(check, focused(), "$layout: ${texts()}")
            frames(20)
            assertTrue(inside(assertNotNull(control(check))), "$layout: the remote is on a button that is cut off")
            key(Key.Enter)
        } else press(check)
        until("the answer") { shows("Up to date") }
        assertTrue(shows(failure.reason), "$layout: a check leaves the reason")
        capture("local-start-${failure.name}-checked")
    }

    private fun EntryScene.opensThisDevice(failure: Failure) {
        app.localFailure = null
        choose()
        until("this device") { app.state.localMode }
        assertFalse(shows(failure.reason), "$layout, ${failure.name}")
    }

    private fun EntryScene.choose() {
        if (!layout.television) return press(localChoice())
        val towards = if (offers("Use a password")) Key.DirectionDown else Key.DirectionRight
        repeat(6) { if (focused() != localChoice()) key(towards) }
        assertEquals(localChoice(), focused(), "$layout: ${texts()}")
        key(Key.Enter)
    }

    private fun EntryScene.localChoice() = texts().first { it.startsWith(choice) && offers(it) }
}
