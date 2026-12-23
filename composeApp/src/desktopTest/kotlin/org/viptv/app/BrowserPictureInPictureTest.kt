package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.player.BrowserPictureInPictureBackend
import org.viptv.app.player.BrowserPictureInPictureController
import org.viptv.app.player.browserPictureInPictureSupported
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class BrowserPictureInPictureTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val movie = Card(
        MediaIdentity("web-pip-movie", "movie", emptyList()),
        provider_id = "addon:7",
        title = "Web Picture Movie",
        badges = emptyList(),
    )

    private class FakeBackend(override var supported: Boolean = true, private val asyncTransition: Boolean = false) : BrowserPictureInPictureBackend {
        var active = false
        var enters = 0
        var exits = 0

        override fun isActive(): Boolean = active

        override fun enter(): Boolean {
            if (!supported) return false
            enters++
            if (!asyncTransition) active = true
            return true
        }

        override fun exit(): Boolean {
            if (!active) return false
            exits++
            if (!asyncTransition) active = false
            return true
        }
    }

    private fun testController(scope: CoroutineScope): ApplicationController =
        ApplicationController(scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }).also {
            it.mutable.value = ApplicationState(
                screen = Screen.Player,
                selectedProfile = "1",
                localMode = true,
                sourceTitle = movie,
                paused = true,
            )
        }

    @Test fun standardOrWebkitSupportEnablesTheControlOnlyWhenSupported() {
        assertTrue(browserPictureInPictureSupported(standard = true, webkit = false))
        assertTrue(browserPictureInPictureSupported(standard = false, webkit = true))
        assertFalse(browserPictureInPictureSupported(standard = false, webkit = false))

        val unsupported = BrowserPictureInPictureController(FakeBackend(supported = false))
        assertFalse(unsupported.supported)
        assertNull(unsupported.toggle)
        unsupported.togglePictureInPicture()
        assertFalse(unsupported.active)
    }

    @Test fun enterLeaveAndExternalBrowserChangesKeepTheStateInSync() {
        val backend = FakeBackend(supported = true, asyncTransition = true)
        val controller = BrowserPictureInPictureController(backend)
        assertTrue(controller.supported)
        assertNotNull(controller.toggle)
        assertFalse(controller.active)

        controller.toggle!!.invoke()
        assertEquals(1, backend.enters)
        assertFalse(controller.active, "the browser opens PiP asynchronously")

        backend.active = true
        controller.onPictureInPictureChange()
        assertTrue(controller.active, "the enter event turns the control on")

        controller.toggle!!.invoke()
        assertEquals(1, backend.exits)
        backend.active = false
        controller.onPictureInPictureChange()
        assertFalse(controller.active, "the leave event turns the control off")

        backend.active = true
        controller.onPictureInPictureChange()
        assertTrue(controller.active, "PiP opened from the browser UI turns the control on")

        backend.active = false
        controller.onPictureInPictureChange()
        assertFalse(controller.active, "PiP closed from the browser UI turns the control off")

        controller.exit()
        assertEquals(1, backend.exits, "exit is a no-op while PiP is closed")
    }

    @Test fun browserPlayerShowsTheControlOnlyWhenSupportedAndSyncsWithBrowserEvents() {
        for ((width, height) in listOf(320 to 568, 360 to 740, 390 to 844, 1280 to 720, 1440 to 900)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val appController = testController(scope)
            val backend = FakeBackend(supported = true, asyncTransition = true)
            val controller = BrowserPictureInPictureController(backend)
            val scene = ImageComposeScene(width, height, Density(1f)) {
                App(
                    browser = true,
                    providedController = appController,
                    manageControllerLifecycle = false,
                    browserPictureInPicture = controller.active,
                    toggleBrowserPictureInPicture = controller.toggle,
                )
            }
            try {
                frames(scene)
                val pip = action(scene, "Enter picture in picture").boundsInRoot
                assertTrue(pip.left >= -1f && pip.right <= width + 1f && pip.top >= -1f && pip.bottom <= height + 1f && pip.width >= 44f,
                    "$width×$height: the PiP control at $pip leaves the usable area")
                assertEquals(ToggleableState.Off, toggleState(scene, "Enter picture in picture"), "$width×$height starts inline")
                click(scene, "Enter picture in picture")
                assertEquals(1, backend.enters, "$width×$height enters PiP")
                backend.active = true
                controller.onPictureInPictureChange()
                frames(scene)
                assertEquals(ToggleableState.On, toggleState(scene, "Exit picture in picture"), "$width×$height flips to Exit")

                backend.active = false
                controller.onPictureInPictureChange()
                frames(scene)
                assertEquals(ToggleableState.Off, toggleState(scene, "Enter picture in picture"), "$width×$height follows a browser-side exit")

                backend.active = true
                controller.onPictureInPictureChange()
                frames(scene)
                assertEquals(ToggleableState.On, toggleState(scene, "Exit picture in picture"), "$width×$height follows a browser-side entry")

                click(scene, "Exit picture in picture")
                assertEquals(1, backend.exits, "$width×$height exits PiP")
                backend.active = false
                controller.onPictureInPictureChange()
                frames(scene)
                assertEquals(ToggleableState.Off, toggleState(scene, "Enter picture in picture"), "$width×$height restores the entry action")
            } finally {
                scene.close()
                scope.cancel()
            }
        }
    }

    @Test fun browserPlayerHidesTheControlWhenUnsupportedAndOutsideBrowserMode() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val appController = testController(scope)
        val unsupported = BrowserPictureInPictureController(FakeBackend(supported = false))
        val browserScene = ImageComposeScene(1280, 720, Density(1f)) {
            App(
                browser = true,
                providedController = appController,
                manageControllerLifecycle = false,
                browserPictureInPicture = unsupported.active,
                toggleBrowserPictureInPicture = unsupported.toggle,
            )
        }
        val desktopScene = ImageComposeScene(1280, 720, Density(1f)) {
            App(
                browser = false,
                providedController = appController,
                manageControllerLifecycle = false,
                browserPictureInPicture = true,
                toggleBrowserPictureInPicture = {},
            )
        }
        try {
            frames(browserScene)
            assertNull(actionOrNull(browserScene, "Enter picture in picture"), "no PiP control when the browser lacks support")
            assertNull(actionOrNull(browserScene, "Exit picture in picture"))
            frames(desktopScene)
            assertNull(actionOrNull(desktopScene, "Enter picture in picture"), "no PiP control outside the browser")
            assertNull(actionOrNull(desktopScene, "Exit picture in picture"))
        } finally {
            browserScene.close()
            desktopScene.close()
            scope.cancel()
        }
    }

    @Test fun playerHidesTheControlWhenThePlatformProvidesNoToggle() {
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            ViptvTheme {
                org.viptv.app.features.player.PlayerScreen(null, true, {}, {}, {}, title = movie, toggleFullscreen = {})
            }
        }
        try {
            frames(scene)
            assertNull(actionOrNull(scene, "Enter picture in picture"))
            assertNull(actionOrNull(scene, "Exit picture in picture"))
        } finally {
            scene.close()
        }
    }

    private fun frames(scene: ImageComposeScene, start: Int = 0) =
        repeat(16) { scene.render((start + it) * 16_666_667L).close() }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun actionOrNull(scene: ImageComposeScene, label: String) = nodes(scene).firstOrNull {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d == label } == true &&
            it.config.contains(SemanticsActions.OnClick)
    }

    private fun action(scene: ImageComposeScene, label: String) = actionOrNull(scene, label) ?: fail("$label is not on screen")

    private fun toggleState(scene: ImageComposeScene, label: String) =
        action(scene, label).config.getOrNull(SemanticsProperties.ToggleableState)

    private fun click(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "a clickable '$label'") { actionOrNull(scene, label) }
    }
}
