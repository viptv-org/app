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
    private val failures = listOf(Failure("secure-storage", LocalFailure(SECURE_STORAGE_UNAVAILABLE), SECURE_STORAGE_UNAVAILABLE),
        Failure("data", IllegalStateException("no engine"), LOCAL_NOT_OPENED))

    private fun everyLayout(saved: Boolean = false, test: (EntryScene, Failure) -> Unit) {
        for (failure in failures) for (layout in EntryLayout.entries) EntryScene(EntryApp(saved = saved), layout, deterministicImages).use { scene ->
            scene.app.launch()
            scene.until("the first screen") { !scene.app.state.starting }
            scene.frames(20)
            test(scene, failure)
        }
    }

    @Test fun theSignInScreenSaysWhatFailedAndTheChoiceCanBeMadeAgain() = everyLayout { scene, failure ->
        scene.failsHere(failure, "local-start-${failure.name}")
        scene.opensThisDevice(failure)
    }

    @Test fun theTvPageBehindSignInSaysItToo() = everyLayout { scene, failure ->
        if (!scene.layout.television) return@everyLayout
        scene.press("Sign in")
        scene.failsHere(failure, "local-start-${failure.name}-sign-in")
        scene.opensThisDevice(failure)
    }

    @Test fun afterChangeServerTheOldServerAndTheWayBackStay() = everyLayout(saved = true) { scene, failure ->
        scene.press("Change server")
        val wayBack = scene.texts().first { it.startsWith("Back to ") && scene.offers(it) }
        scene.failsHere(failure, "local-start-${failure.name}-change-server")
        assertTrue(scene.inside(scene.text("You stay signed in to")), "${scene.layout}: ${scene.texts()}")
        assertTrue(scene.offers(wayBack), "${scene.layout}, $wayBack")
        scene.press(wayBack)
        assertTrue(scene.offers("Change server"), "${scene.layout}: ${scene.texts()}")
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
