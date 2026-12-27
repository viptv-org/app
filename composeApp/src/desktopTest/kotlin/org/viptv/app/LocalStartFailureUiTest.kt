package org.viptv.app

import org.junit.Rule
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.SECURE_STORAGE_UNAVAILABLE
import org.viptv.app.state.LOCAL_NOT_OPENED
import kotlin.test.*

class LocalStartFailureUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val choice = "Use without an account"
    private val failures = mapOf("secure-storage" to (LocalFailure(SECURE_STORAGE_UNAVAILABLE) to SECURE_STORAGE_UNAVAILABLE),
        "data" to (IllegalStateException("no engine") to LOCAL_NOT_OPENED))

    @Test fun everyLayoutSaysWhyThisDeviceDidNotStartWhereTheChoiceWasMade() {
        for ((name, failure) in failures) for (layout in EntryLayout.entries) for (signInOpen in listOf(false, true).take(if (layout.television) 2 else 1))
            EntryScene(EntryApp(), layout, deterministicImages).use { scene ->
                val what = "$layout, $name${if (signInOpen) ", from the sign-in page" else ""}"
                val (thrown, reason) = failure
                scene.app.launch()
                scene.frames(20)
                if (signInOpen) scene.press("Sign in")
                scene.app.localFailure = thrown
                scene.press(scene.localChoice())
                scene.until("the reason") { scene.shows(reason) }
                assertEquals(1, scene.count(reason), what)
                assertTrue(scene.inside(scene.text(reason)), what)
                assertTrue(scene.inside(assertNotNull(scene.control(scene.localChoice()))), "$what: the choice can be made again")
                scene.capture("local-start-$name${if (signInOpen) "-sign-in" else ""}")
                scene.app.localFailure = null
                scene.press(scene.localChoice())
                scene.until("this device") { scene.app.state.localMode }
                assertFalse(scene.shows(reason), what)
            }
    }

    private fun EntryScene.localChoice() = texts().first { it.startsWith(choice) && offers(it) }
}
