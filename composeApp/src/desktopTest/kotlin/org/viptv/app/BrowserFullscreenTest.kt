package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.pointerControlsAutoHideMillis
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class BrowserFullscreenTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val movie = Card(
        MediaIdentity("web-fs-movie", "movie", emptyList()),
        provider_id = "addon:7",
        title = "Web Fullscreen Movie",
        badges = emptyList(),
    )

    private class FakeBackend(
        override var domSupported: Boolean = true,
        override var videoSupported: Boolean = false,
        private val asyncTransition: Boolean = false,
    ) : BrowserFullscreenBackend {
        var domActive = false
        var videoActive = false
        var domEnters = 0
        var domExits = 0
        var videoEnters = 0
        var videoExits = 0

        override fun isActive(): Boolean = domActive || videoActive

        override fun enterDom(): Boolean {
            if (!domSupported) return false
            domEnters++
            if (!asyncTransition) domActive = true
            return true
        }

        override fun exitDom(): Boolean {
            if (!domActive) return false
            domExits++
            if (!asyncTransition) domActive = false
            return true
        }

        override fun enterVideo(): Boolean {
            if (!videoSupported) return false
            videoEnters++
            if (!asyncTransition) videoActive = true
            return true
        }

        override fun exitVideo(): Boolean {
            if (!videoActive) return false
            videoExits++
            if (!asyncTransition) videoActive = false
            return true
        }
    }

    private fun testController(scope: CoroutineScope, screen: Screen = Screen.Player): ApplicationController =
        ApplicationController(scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }).also {
            it.mutable.value = ApplicationState(
                screen = screen,
                selectedProfile = "1",
                localMode = true,
                sourceTitle = movie,
                paused = true,
            )
        }

    @Test fun domFullscreenEntersExitsAndSyncsOnFullscreenChange() {
        val backend = FakeBackend(domSupported = true, videoSupported = true, asyncTransition = true)
        var clock = 1_000L
        val controller = BrowserFullscreenController(backend) { clock }

        assertTrue(controller.supported)
        assertNotNull(controller.toggle)
        assertFalse(controller.active)

        controller.toggle!!.invoke()
        assertEquals(1, backend.domEnters)
        assertEquals(0, backend.videoEnters)
        assertFalse(controller.active)

        backend.domActive = true
        controller.onFullscreenChange()
        assertTrue(controller.active)

        controller.toggle!!.invoke()
        assertEquals(1, backend.domExits)
        backend.domActive = false
        controller.onFullscreenChange()
        assertFalse(controller.active)
        assertFalse(controller.consumeExitEscapeKeyUp(), "programmatic exit must not swallow a later Escape")
    }

    @Test fun videoFallbackIsUsedWhenDomFullscreenIsUnavailableAndHiddenWhenNeitherWorks() {
        val iosBackend = FakeBackend(domSupported = false, videoSupported = true)
        val iosController = BrowserFullscreenController(iosBackend)
        assertNotNull(iosController.toggle)
        iosController.toggle!!.invoke()
        assertEquals(0, iosBackend.domEnters)
        assertEquals(1, iosBackend.videoEnters)
        assertTrue(iosController.active)

        iosController.exit()
        assertEquals(1, iosBackend.videoExits)
        assertFalse(iosController.active)

        val unsupportedBackend = FakeBackend(domSupported = false, videoSupported = false)
        val unsupported = BrowserFullscreenController(unsupportedBackend)
        assertFalse(unsupported.supported)
        assertNull(unsupported.toggle)
    }

    @Test fun browserEscapeExitingFullscreenSuppressesTrailingEscapeWithoutBlockingNextEscape() {
        val backend = FakeBackend(domSupported = true, asyncTransition = true)
        var clock = 1_000L
        val controller = BrowserFullscreenController(backend) { clock }

        backend.domActive = true
        controller.onFullscreenChange()
        assertTrue(controller.active)

        clock += 500L
        backend.domActive = false
        controller.onFullscreenChange()
        assertFalse(controller.active)

        assertTrue(controller.consumeExitEscapeKeyUp(), "trailing Escape keyup after browser fullscreen exit is suppressed")
        assertFalse(controller.consumeExitEscapeKeyUp(), "suppression is consumed once")

        clock += 400L
        assertFalse(controller.onEscapeKeyDown(), "a later Escape press closes the player normally")
        assertFalse(controller.consumeExitEscapeKeyUp())
    }

    @Test fun immediateDuplicateEscapeAfterExternalExitIsSuppressedWhileLaterEscapePasses() {
        val backend = FakeBackend(domSupported = true, asyncTransition = true)
        var clock = 1_000L
        val controller = BrowserFullscreenController(backend) { clock }

        backend.domActive = true
        controller.onFullscreenChange()

        backend.domActive = false
        controller.onFullscreenChange()

        clock += 20L
        assertTrue(controller.onEscapeKeyDown(), "immediate Escape keydown after external exit is suppressed")
        assertTrue(controller.consumeExitEscapeKeyUp())

        backend.domActive = true
        controller.onFullscreenChange()
        backend.domActive = false
        controller.onFullscreenChange()

        clock += 20L
        assertTrue(controller.consumeRecentExternalExit(), "immediate NavigationBackHandler after external exit is suppressed")
        assertFalse(controller.consumeRecentExternalExit())

        backend.domActive = true
        controller.onFullscreenChange()
        backend.domActive = false
        controller.onFullscreenChange()

        clock += ExternalFullscreenExitEscapeGraceMillis + 10L
        assertFalse(controller.onEscapeKeyDown(), "fresh Escape after grace window clears suppression")
        assertFalse(controller.consumeExitEscapeKeyUp())
    }

    @Test fun browserFullscreenHostDedupesComposeHandledShortcutFromWindowBubble() {
        var clock = 1_000L
        val host = BrowserPlayerFullscreenHost { clock }
        var toggles = 0
        host.toggleFromShortcut = { toggles++; true }

        host.markComposeHandled()
        assertFalse(host.dispatchWindowShortcut(), "window bubble ignores F just handled by Compose")
        assertEquals(0, toggles)

        clock += ComposeFullscreenShortcutDedupeMillis + 1L
        assertTrue(host.dispatchWindowShortcut(), "window fallback fires when Compose did not handle F")
        assertEquals(1, toggles)
    }

    @Test fun appInBrowserModeShowsAndTogglesFullscreenButtonWhenWiredOnWideAndCompactViewports() {
        for ((width, height) in listOf(1280 to 720, 390 to 844)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val appController = testController(scope)
            val backend = FakeBackend(domSupported = true)
            val fullscreen = BrowserFullscreenController(backend)
            val scene = ImageComposeScene(width, height, Density(1f)) {
                App(
                    browser = true,
                    providedController = appController,
                    manageControllerLifecycle = false,
                    browserFullscreen = fullscreen.active,
                    toggleBrowserFullscreen = fullscreen.toggle,
                )
            }
            try {
                frames(scene)
                assertEquals(ToggleableState.Off, toggleState(scene, "Enter fullscreen"), "$width×$height starts windowed")
                click(scene, "Enter fullscreen")
                frames(scene)
                assertTrue(fullscreen.active, "$width×$height enters browser fullscreen")
                assertEquals(ToggleableState.On, toggleState(scene, "Exit fullscreen"), "$width×$height flips button to Exit fullscreen")
                click(scene, "Exit fullscreen")
                frames(scene)
                assertFalse(fullscreen.active, "$width×$height exits browser fullscreen")
                assertNotNull(actionOrNull(scene, "Enter fullscreen"))
            } finally {
                scene.close()
                scope.cancel()
            }
        }
    }

    @Test fun appInBrowserModeHidesFullscreenButtonWhenToggleIsNull() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val appController = testController(scope)
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            App(
                browser = true,
                providedController = appController,
                manageControllerLifecycle = false,
                browserFullscreen = false,
                toggleBrowserFullscreen = null,
            )
        }
        try {
            frames(scene)
            assertNull(actionOrNull(scene, "Enter fullscreen"), "no Enter fullscreen button when unsupported")
            assertNull(actionOrNull(scene, "Exit fullscreen"), "no Exit fullscreen button when unsupported")
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test fun webPlayerFAndEscapeShortcutsToggleAndExitFullscreenBeforeClosing() {
        var fullscreen by mutableStateOf(false)
        var fullscreenToggles = 0
        var closes = 0
        var routeBack: (() -> Unit)? = null
        var fieldValue by mutableStateOf("")
        val fieldFocus = FocusRequester()
        val host = BrowserPlayerFullscreenHost()
        val facts = MutableSharedFlow<PlayerFact>(replay = 4, extraBufferCapacity = 16)
        var timeNanos = 0L

        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            CompositionLocalProvider(LocalBrowserPlayerFullscreenHost provides host) {
                ViptvTheme(television = false, pointer = true, activationKeys = true) {
                    Box(Modifier.fillMaxSize()) {
                        PlayerScreen(
                            input = null,
                            paused = false,
                            toggle = {},
                            observe = {},
                            close = { closes++ },
                            title = movie,
                            preview = PlayerFact.Progress(60_000, 300_000),
                            phone = false,
                            backChanged = { routeBack = it },
                            externalFacts = facts,
                            reduceMotion = true,
                            fullscreen = fullscreen,
                            toggleFullscreen = { fullscreenToggles++; fullscreen = !fullscreen },
                            desktopShortcuts = false,
                        )
                        BasicTextField(
                            value = fieldValue,
                            onValueChange = { fieldValue = it },
                            modifier = Modifier.size(160.dp, 32.dp).focusRequester(fieldFocus),
                        )
                    }
                }
            }
        }
        try {
            fun step(count: Int = 8, stepMillis: Long = 16L) = repeat(count) {
                timeNanos += stepMillis * 1_000_000L
                scene.render(timeNanos).close()
            }
            fun advance(millis: Long) {
                var remaining = millis
                while (remaining > 0) {
                    val delta = minOf(100L, remaining)
                    timeNanos += delta * 1_000_000L
                    scene.render(timeNanos).close()
                    remaining -= delta
                }
            }
            fun press(key: Key, ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false, shift: Boolean = false) {
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = ctrl, isAltPressed = alt, isMetaPressed = meta, isShiftPressed = shift))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isCtrlPressed = ctrl, isAltPressed = alt, isMetaPressed = meta, isShiftPressed = shift))
                step()
            }

            assertTrue(facts.tryEmit(PlayerFact.Tracks(PlaybackTracks(
                audio = listOf(PlaybackTrack(1, "English", selected = true, language = "en")),
                subtitles = listOf(PlaybackTrack(2, "English", selected = false, language = "en")),
            ))))
            assertTrue(facts.tryEmit(PlayerFact.Status("Playing")))
            step()

            focus(scene, "Pause")
            step()

            press(Key.F, ctrl = true)
            press(Key.F, meta = true)
            press(Key.F, alt = true)
            press(Key.F, shift = true)
            assertFalse(fullscreen, "modified F shortcuts must not toggle fullscreen")
            assertEquals(0, fullscreenToggles)

            press(Key.F)
            assertTrue(fullscreen, "F enters fullscreen in web player")
            assertEquals(1, fullscreenToggles)

            press(Key.Escape)
            assertFalse(fullscreen, "Escape exits fullscreen before closing player")
            assertEquals(0, closes)

            press(Key.F)
            assertTrue(fullscreen)
            assertNotNull(routeBack).invoke()
            step()
            assertFalse(fullscreen, "routeBack exits fullscreen before closing player")
            assertEquals(0, closes)

            fieldFocus.requestFocus()
            step()
            press(Key.F)
            assertFalse(fullscreen, "F while typing in a text field must not toggle fullscreen")

            focus(scene, "Audio and subtitles")
            click(scene, "Audio and subtitles")
            step()
            press(Key.F)
            assertFalse(host.dispatchWindowShortcut(), "window F fallback is blocked while track picker is open")
            assertFalse(fullscreen, "F while track picker is open must not toggle fullscreen")
            press(Key.Escape)
            step()

            advance(pointerControlsAutoHideMillis + 600L)
            assertFalse(controlsVisible(scene), "controls auto-hide while playing")
            assertTrue(host.dispatchWindowShortcut(), "window F fallback toggles fullscreen even when controls are hidden")
            step()
            assertTrue(fullscreen)
            assertTrue(controlsVisible(scene), "window F fallback reveals controls")

            focus(scene, "Pause")
            step()
            press(Key.F)
            assertFalse(fullscreen)
            press(Key.Escape)
            assertEquals(1, closes, "Escape closes the web player when windowed")
        } finally {
            scene.close()
        }
    }

    private fun frames(scene: ImageComposeScene, start: Int = 0) =
        repeat(16) { scene.render((start + it) * 16_666_667L).close() }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun controlsVisible(scene: ImageComposeScene): Boolean = nodes(scene).any {
        it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag
    }

    private fun action(scene: ImageComposeScene, label: String) = actionOrNull(scene, label) ?: fail("$label is not on screen")

    private fun actionOrNull(scene: ImageComposeScene, label: String) = nodes(scene).firstOrNull {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d == label } == true &&
            it.config.contains(SemanticsActions.OnClick)
    }

    private fun toggleState(scene: ImageComposeScene, label: String) =
        action(scene, label).config.getOrNull(SemanticsProperties.ToggleableState)

    private fun click(scene: ImageComposeScene, label: String) {
        assertTrue(action(scene, label).config[SemanticsActions.OnClick].action!!.invoke())
    }

    private fun focus(scene: ImageComposeScene, label: String) {
        assertTrue(action(scene, label).config[SemanticsActions.RequestFocus].action!!.invoke(), "focus $label")
    }
}
