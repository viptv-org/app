package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.WindowPlacement
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.features.player.DesktopArrowSeekMillis
import org.viptv.app.features.player.DesktopJumpSeekMillis
import org.viptv.app.features.player.DesktopPlayerAction
import org.viptv.app.features.player.DesktopPlayerKeyHost
import org.viptv.app.features.player.DesktopVolumeStep
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.adjustDesktopVolume
import org.viptv.app.features.player.desktopPlayerShortcut
import org.viptv.app.features.player.toggleMuteVolume
import org.viptv.app.player.PlaybackInput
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
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopPlayerShortcutsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private var savedPlaybackRecord: String? = null

    @BeforeTest
    fun resetDevicePlaybackVolume() {
        val store = org.viptv.app.features.settings.deviceRecordStore(
            coil3.PlatformContext.INSTANCE,
            org.viptv.app.features.settings.DeviceRecord.Playback,
        )
        savedPlaybackRecord = store.read()
        store.write("{}")
    }

    @AfterTest
    fun restoreDevicePlaybackVolume() {
        val store = org.viptv.app.features.settings.deviceRecordStore(
            coil3.PlatformContext.INSTANCE,
            org.viptv.app.features.settings.DeviceRecord.Playback,
        )
        store.write(savedPlaybackRecord ?: "{}")
    }

    private val movie = Card(
        MediaIdentity("shortcut-movie", "movie", emptyList()),
        provider_id = "addon:7",
        title = "Keybind Movie",
        subtitle = "2026 · 1h 52m",
        badges = emptyList(),
    )

    private inner class DesktopPlayerHarness(
        initialPaused: Boolean = false,
        initialFullscreen: Boolean = false,
        initialPositionMillis: Long = 120_000L,
        initialDurationMillis: Long = 600_000L,
        private val phone: Boolean = false,
        private val television: Boolean = false,
        private val desktopShortcuts: Boolean = !phone && !television,
        private val pointer: Boolean = !phone && !television,
        private val activationKeys: Boolean = !desktopShortcuts,
        private val withTextField: Boolean = false,
        private val mini: FakeMiniPlayer? = null,
        private val width: Int = if (mini != null) 480 else if (phone) 390 else 1280,
        private val height: Int = if (mini != null) 270 else if (phone) 844 else 720,
    ) : AutoCloseable {
        var paused by mutableStateOf(initialPaused)
        var fullscreen by mutableStateOf(initialFullscreen)
        var dialogOpen by mutableStateOf(false)
        var fieldValue by mutableStateOf("")
        var toggles = 0
        var fullscreenToggles = 0
        var closes = 0
        var routeBack: (() -> Unit)? = null
        val fieldFocus = FocusRequester()
        val keyHost = DesktopPlayerKeyHost()
        val backInput = DirectNavigationEventInput()
        val facts = MutableSharedFlow<PlayerFact>(replay = 4, extraBufferCapacity = 16)
        private var timeNanos = 0L

        val scene = ImageComposeScene(width, height, Density(1f)) {
            val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
            DisposableEffect(dispatcher) {
                dispatcher.addInput(backInput)
                onDispose { dispatcher.removeInput(backInput) }
            }
            CompositionLocalProvider(LocalDesktopPlayerKeyHost provides keyHost) {
                ViptvTheme(television = television, pointer = pointer, activationKeys = activationKeys) {
                    Box(Modifier.fillMaxSize()) {
                        PlayerScreen(
                            input = null,
                            paused = paused,
                            toggle = { toggles++; paused = !paused },
                            observe = {},
                            close = { closes++ },
                            title = movie,
                            preview = PlayerFact.Progress(initialPositionMillis, initialDurationMillis),
                            phone = phone,
                            television = television,
                            backChanged = { routeBack = it },
                            externalFacts = facts,
                            reduceMotion = true,
                            fullscreen = fullscreen,
                            toggleFullscreen = if (desktopShortcuts) ({ fullscreenToggles++; fullscreen = !fullscreen }) else null,
                            desktopShortcuts = desktopShortcuts,
                            mini = mini,
                        )
                        if (withTextField) {
                            BasicTextField(
                                value = fieldValue,
                                onValueChange = { fieldValue = it },
                                modifier = Modifier.size(160.dp, 32.dp).focusRequester(fieldFocus),
                            )
                        }
                        if (dialogOpen) {
                            Dialog(onDismissRequest = { dialogOpen = false }) {
                                Text("Modal dialog")
                            }
                        }
                    }
                }
            }
        }

        fun startPlaying() {
            assertTrue(facts.tryEmit(PlayerFact.Status("Playing")))
            stepFrames(6)
        }

        fun stepFrames(count: Int = 6, stepMillis: Long = 16) {
            repeat(count) {
                timeNanos += stepMillis * 1_000_000L
                scene.render(timeNanos).close()
            }
        }

        fun advance(millis: Long, stepMillis: Long = 100) {
            var remaining = millis
            while (remaining > 0) {
                val step = minOf(stepMillis, remaining)
                timeNanos += step * 1_000_000L
                scene.render(timeNanos).close()
                remaining -= step
            }
        }

        fun press(key: Key, isCtrlPressed: Boolean = false, isAltPressed: Boolean = false, isMetaPressed: Boolean = false, isShiftPressed: Boolean = false) {
            val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = isCtrlPressed, isAltPressed = isAltPressed, isMetaPressed = isMetaPressed, isShiftPressed = isShiftPressed))
            if (key == Key.Escape && !consumed && !isCtrlPressed && !isAltPressed && !isMetaPressed) {
                backInput.backCompleted()
            }
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isCtrlPressed = isCtrlPressed, isAltPressed = isAltPressed, isMetaPressed = isMetaPressed, isShiftPressed = isShiftPressed))
            stepFrames(6)
        }

        fun move(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Move, at, type = PointerType.Mouse, timeMillis = timeNanos / 1_000_000L)
            stepFrames(2)
        }

        fun click(at: Offset) {
            scene.sendPointerEvent(PointerEventType.Press, at, type = PointerType.Mouse, timeMillis = timeNanos / 1_000_000L)
            stepFrames(1)
            scene.sendPointerEvent(PointerEventType.Release, at, type = PointerType.Mouse, timeMillis = timeNanos / 1_000_000L)
            stepFrames(6)
        }

        fun doubleClick(at: Offset) {
            scene.doubleClick(at, timeNanos / 1_000_000L)
            timeNanos += DOUBLE_CLICK_MILLIS * 1_000_000L
            stepFrames(6)
        }

        // combinedClickable delays onClick by the real double-tap timeout to distinguish a
        // double-click; keep rendering real frames until the click settles.
        fun awaitUntil(millis: Long = 1_000, condition: () -> Boolean): Boolean {
            val deadline = System.nanoTime() + millis * 1_000_000L
            while (System.nanoTime() < deadline) {
                stepFrames(1)
                if (condition()) return true
                Thread.sleep(5)
            }
            stepFrames(1)
            return condition()
        }

        fun controlsVisible(): Boolean = nodes().any {
            it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag
        }

        fun hasText(value: String): Boolean = nodes().any { text(it) == value }

        fun hasContentDescription(label: String): Boolean = nodes().any {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
        }

        fun hasClickLabel(label: String): Boolean = nodes().any {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == label
        }

        fun controlBounds(label: String) = control(label).boundsInRoot

        fun bottomChromeControls(): List<SemanticsNode> {
            val chrome = assertNotNull(
                nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag },
                "No player chrome found",
            )
            return flatten(chrome).filter { it.config.contains(SemanticsActions.OnClick) }
        }

        fun controlCenter(label: String): Offset = control(label).boundsInWindow.center

        fun volumeValue(): Float {
            val slider = assertNotNull(
                nodes().firstOrNull {
                    it.config.contains(SemanticsActions.SetProgress) &&
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Volume") == true
                },
                "No Volume slider found",
            )
            return slider.config[SemanticsProperties.ProgressBarRangeInfo].current
        }

        private fun control(label: String): SemanticsNode = assertNotNull(
            nodes().firstOrNull { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    (text(node) == label || node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true)
            },
            "No clickable control \"$label\"",
        )

        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun text(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

        override fun close() = scene.close()
    }

    @Test fun shortcutMapperMapsIndustryStandardKeysAndIgnoresModifiedOrKeyUpEvents() {
        assertEquals(DesktopPlayerAction.TogglePlayPause, desktopPlayerShortcut(KeyEvent(Key.Spacebar, KeyEventType.KeyDown), controlsFocused = false))
        assertNull(desktopPlayerShortcut(KeyEvent(Key.Spacebar, KeyEventType.KeyDown), controlsFocused = true))
        assertEquals(DesktopPlayerAction.TogglePlayPause, desktopPlayerShortcut(KeyEvent(Key.K, KeyEventType.KeyDown), controlsFocused = true))
        assertEquals(DesktopPlayerAction.SeekBy(-DesktopArrowSeekMillis), desktopPlayerShortcut(KeyEvent(Key.DirectionLeft, KeyEventType.KeyDown), controlsFocused = false))
        assertEquals(DesktopPlayerAction.SeekBy(DesktopArrowSeekMillis), desktopPlayerShortcut(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown), controlsFocused = false))
        assertEquals(DesktopPlayerAction.SeekBy(-DesktopJumpSeekMillis), desktopPlayerShortcut(KeyEvent(Key.J, KeyEventType.KeyDown), controlsFocused = false))
        assertEquals(DesktopPlayerAction.SeekBy(DesktopJumpSeekMillis), desktopPlayerShortcut(KeyEvent(Key.L, KeyEventType.KeyDown), controlsFocused = false))
        assertEquals(DesktopPlayerAction.VolumeBy(DesktopVolumeStep), desktopPlayerShortcut(KeyEvent(Key.DirectionUp, KeyEventType.KeyDown), controlsFocused = false))
        assertEquals(DesktopPlayerAction.VolumeBy(-DesktopVolumeStep), desktopPlayerShortcut(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown), controlsFocused = false))
        assertEquals(DesktopPlayerAction.ToggleMute, desktopPlayerShortcut(KeyEvent(Key.M, KeyEventType.KeyDown), controlsFocused = false))
        assertEquals(DesktopPlayerAction.ToggleFullscreen, desktopPlayerShortcut(KeyEvent(Key.F, KeyEventType.KeyDown), controlsFocused = false))
        assertEquals(DesktopPlayerAction.BackOrExitFullscreen, desktopPlayerShortcut(KeyEvent(Key.Escape, KeyEventType.KeyDown), controlsFocused = false))

        assertNull(desktopPlayerShortcut(KeyEvent(Key.K, KeyEventType.KeyUp), controlsFocused = false))
        assertNull(desktopPlayerShortcut(KeyEvent(Key.F, KeyEventType.KeyDown, isCtrlPressed = true), controlsFocused = false))
        assertNull(desktopPlayerShortcut(KeyEvent(Key.K, KeyEventType.KeyDown, isMetaPressed = true), controlsFocused = false))
        assertNull(desktopPlayerShortcut(KeyEvent(Key.DirectionLeft, KeyEventType.KeyDown, isAltPressed = true), controlsFocused = false))
        assertNull(desktopPlayerShortcut(KeyEvent(Key.M, KeyEventType.KeyDown, isShiftPressed = true), controlsFocused = false))
    }

    @Test fun theSmallWindowTakesThePlayerKeysAndReturnsOnFAndEscape() {
        val mini = FakeMiniPlayer()
        DesktopPlayerHarness(mini = mini).use { player ->
            player.startPlaying()
            assertFalse(player.hasContentDescription("Pause"))
            player.press(Key.Spacebar)
            assertEquals(1, player.toggles)
            assertTrue(player.hasContentDescription("Play"), "a key shows the controls")
            assertFalse(player.controlsVisible(), "the full player's controls stay away")
            player.press(Key.DirectionDown)
            assertTrue(player.hasText("Volume 95%"))
            player.press(Key.F)
            player.press(Key.Escape)
            assertEquals(listOf("open", "open"), mini.calls)
            assertEquals(0, player.fullscreenToggles)
            assertEquals(0, player.closes)
        }
    }

    @Test fun volumeStepAndMuteHelpersClampAndRestorePreviousLevel() {
        assertEquals(0.95f, adjustDesktopVolume(1.0f, -DesktopVolumeStep))
        assertEquals(1.0f, adjustDesktopVolume(1.0f, DesktopVolumeStep))
        assertEquals(0.0f, adjustDesktopVolume(0.0f, -DesktopVolumeStep))
        assertEquals(0.6f, adjustDesktopVolume(0.55f, DesktopVolumeStep))

        assertEquals(0.0f, toggleMuteVolume(0.75f, 0.75f))
        assertEquals(0.75f, toggleMuteVolume(0.0f, 0.75f))
        assertEquals(1.0f, toggleMuteVolume(0.0f, 0.0f))
    }

    @Test fun spaceAndKTogglePlayPauseAndBottomRightCloseIsAbsent() {
        DesktopPlayerHarness(initialPaused = false).use { player ->
            player.startPlaying()
            assertFalse(player.hasContentDescription("Close playback"), "bottom-right Close button is absent on desktop")

            player.press(Key.Spacebar)
            assertTrue(player.paused, "Space pauses playback")
            assertEquals(1, player.toggles)

            player.press(Key.K)
            assertFalse(player.paused, "K resumes playback")
            assertEquals(2, player.toggles)

            player.advance(pointerControlsAutoHideMillis + 600)
            assertFalse(player.controlsVisible(), "controls auto-hide while playing")

            player.press(Key.Spacebar)
            assertTrue(player.paused, "Space still pauses after controls auto-hide")
            assertTrue(player.controlsVisible(), "pausing via Space reveals controls")

            player.press(Key.K)
            assertFalse(player.paused, "K resumes again")
            assertEquals(4, player.toggles)

            player.click(player.controlCenter("Mute or unmute"))
            assertVolume(0.0f, player.volumeValue())
            player.press(Key.DirectionRight)
            player.press(Key.Spacebar)
            assertTrue(player.paused, "Space still toggles playback after clicking a transport button")
            assertEquals(5, player.toggles)
        }
    }

    @Test fun desktopPlayerOverlayOmitsBottomRightCloseButtonWhileBackAndEscapeClosePlayback() {
        DesktopPlayerHarness(initialPaused = false, width = 1280, height = 720).use { player ->
            player.startPlaying()
            assertFalse(player.hasContentDescription("Close playback"), "wide desktop overlay omits Close playback button")
            assertTrue(player.hasContentDescription("Back"), "top-left Back button stays present")
            val fullscreen = player.controlBounds("Enter fullscreen")
            val toTheRight = player.bottomChromeControls().filter { it.boundsInRoot.left >= fullscreen.right - 1f }
            assertTrue(toTheRight.isEmpty(), "Fullscreen is the rightmost bottom-bar button; found $toTheRight")

            player.click(player.controlCenter("Back"))
            assertEquals(1, player.closes, "top-left Back button closes playback")

            player.press(Key.Escape)
            assertEquals(2, player.closes, "Escape closes windowed playback")
        }

        DesktopPlayerHarness(initialPaused = false, width = 900, height = 700).use { compact ->
            compact.startPlaying()
            assertFalse(compact.hasContentDescription("Close playback"), "compact desktop overlay omits Close playback button")
            assertTrue(compact.hasContentDescription("Back"), "compact desktop overlay keeps top-left Back button")
            compact.click(compact.controlCenter("Back"))
            assertEquals(1, compact.closes, "top-left Back closes compact desktop playback")
        }

        DesktopPlayerHarness(initialPaused = false, phone = true, desktopShortcuts = false, pointer = false, activationKeys = true).use { phone ->
            phone.startPlaying()
            assertFalse(phone.hasContentDescription("Close playback"))
            assertTrue(phone.hasContentDescription("Back"), "phone overlay keeps top-left Back button")
            phone.click(phone.controlCenter("Back"))
            assertEquals(1, phone.closes, "phone Back closes playback")
        }

        DesktopPlayerHarness(initialPaused = false, phone = false, desktopShortcuts = false, pointer = true, activationKeys = true).use { web ->
            web.startPlaying()
            assertFalse(web.hasContentDescription("Close playback"))
            assertTrue(web.hasContentDescription("Back"), "web overlay keeps top-left Back button")
            web.click(web.controlCenter("Back"))
            assertEquals(1, web.closes, "web Back closes playback")
            web.press(Key.Escape)
            assertEquals(2, web.closes, "web Escape closes playback")
        }
    }

    @Test fun arrowAndJLKeysSeekFiveAndTenSecondsAndClampBounds() {
        DesktopPlayerHarness(initialPaused = false, initialPositionMillis = 120_000L, initialDurationMillis = 600_000L).use { player ->
            player.startPlaying()
            assertTrue(player.hasText("2:00"))

            player.press(Key.DirectionRight)
            assertTrue(player.hasText("2:05"), "Right seeks forward 5s")

            player.press(Key.DirectionLeft)
            assertTrue(player.hasText("2:00"), "Left seeks backward 5s")

            player.press(Key.L)
            assertTrue(player.hasText("2:10"), "L seeks forward 10s")

            player.press(Key.J)
            assertTrue(player.hasText("2:00"), "J seeks backward 10s")
        }

        DesktopPlayerHarness(initialPaused = true, initialPositionMillis = 3_000L, initialDurationMillis = 12_000L).use { player ->
            player.startPlaying()
            player.press(Key.DirectionLeft)
            assertTrue(player.hasText("0:00"), "Left clamps at 0:00")

            player.press(Key.L)
            assertTrue(player.hasText("0:10"), "L advances 10s from 0:00")

            player.press(Key.DirectionRight)
            assertTrue(player.hasText("0:12"), "Right clamps at duration")
        }
    }

    @Test fun upDownAdjustVolumeAndMTogglesMuteRestoringPreviousVolume() {
        DesktopPlayerHarness(initialPaused = false).use { player ->
            player.startPlaying()
            assertVolume(1.0f, player.volumeValue())

            player.press(Key.DirectionUp)
            assertVolume(1.0f, player.volumeValue())

            repeat(5) { player.press(Key.DirectionDown) }
            assertVolume(0.75f, player.volumeValue())

            player.press(Key.DirectionUp)
            assertVolume(0.80f, player.volumeValue())

            player.press(Key.M)
            assertVolume(0.0f, player.volumeValue())

            player.press(Key.M)
            assertVolume(0.80f, player.volumeValue())

            repeat(20) { player.press(Key.DirectionDown) }
            assertVolume(0.0f, player.volumeValue())

            player.press(Key.DirectionUp)
            assertVolume(0.05f, player.volumeValue())
        }
    }

    @Test fun fTogglesFullscreenAndEscapeExitsFullscreenBeforeClosingPlayer() {
        val placement = DesktopWindowPlacement()
        val bounds = DpSize(1280.dp, 720.dp) to DpOffset(40.dp, 40.dp)
        var closes = 0
        var timeNanos = 0L
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            ViptvTheme(television = false, pointer = true, activationKeys = false) {
                PlayerScreen(
                    input = null,
                    paused = false,
                    toggle = {},
                    observe = {},
                    close = { closes++ },
                    title = movie,
                    preview = PlayerFact.Progress(60_000, 300_000),
                    reduceMotion = true,
                    fullscreen = placement.fullscreen,
                    toggleFullscreen = { placement.toggleFullscreen(bounds) },
                    desktopShortcuts = true,
                )
            }
        }
        try {
            fun step() = repeat(6) { timeNanos += 16_000_000L; scene.render(timeNanos).close() }
            fun send(key: Key) {
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                step()
            }
            step()
            assertFalse(placement.fullscreen)

            send(Key.F)
            assertTrue(placement.fullscreen, "F enters fullscreen")
            assertEquals(WindowPlacement.Fullscreen, placement.placement)

            send(Key.Escape)
            assertFalse(placement.fullscreen, "Esc exits fullscreen first")
            assertEquals(WindowPlacement.Floating, placement.placement)
            assertEquals(0, closes, "Esc in fullscreen does not close the player")

            send(Key.F)
            assertTrue(placement.fullscreen, "F re-enters fullscreen")
            send(Key.F)
            assertFalse(placement.fullscreen, "F exits fullscreen")
            assertEquals(0, closes)

            send(Key.Escape)
            assertEquals(1, closes, "Esc closes the player when not fullscreen")
        } finally {
            scene.close()
        }
    }

    @Test fun routeBackCallbackAlsoExitsFullscreenBeforeClosingPlayer() {
        DesktopPlayerHarness(initialFullscreen = true).use { player ->
            player.startPlaying()
            assertNotNull(player.routeBack).invoke()
            player.stepFrames()
            assertFalse(player.fullscreen, "routeBack exits fullscreen first")
            assertEquals(0, player.closes)

            assertNotNull(player.routeBack).invoke()
            player.stepFrames()
            assertEquals(1, player.closes, "routeBack closes player when not fullscreen")
        }
    }

    @Test fun keybindsRevealHiddenControlsAndRespectDesktopIdleAutoHideAndHover() {
        DesktopPlayerHarness(initialPaused = false).use { player ->
            player.startPlaying()
            player.advance(pointerControlsAutoHideMillis + 600)
            assertFalse(player.controlsVisible(), "controls auto-hide when idle")

            player.press(Key.DirectionRight)
            assertTrue(player.controlsVisible(), "Right shortcut reveals hidden controls")
            assertTrue(player.hasText("2:05"))

            player.advance(pointerControlsAutoHideMillis - 800)
            assertTrue(player.controlsVisible(), "controls stay visible before idle timeout")

            player.press(Key.DirectionDown)
            player.advance(pointerControlsAutoHideMillis - 800)
            assertTrue(player.controlsVisible(), "another keybind resets the idle auto-hide timer")

            player.advance(1_400)
            assertFalse(player.controlsVisible(), "controls auto-hide again after keyboard activity stops")

            player.press(Key.M)
            assertTrue(player.controlsVisible(), "M reveals hidden controls")
            val pauseCenter = player.controlCenter("Pause")
            player.move(pauseCenter)
            player.advance(pointerControlsAutoHideMillis * 2)
            assertTrue(player.controlsVisible(), "hovering controls still prevents auto-hide after keybinds")

            player.move(Offset(640f, 360f))
            player.advance(pointerControlsAutoHideMillis + 600)
            assertFalse(player.controlsVisible(), "moving off controls lets them auto-hide again")
        }
    }

    @Test fun openSpeedDropdownMenuBlocksPlayerShortcutsAndEscapeClosesMenuOnly() {
        DesktopPlayerHarness(initialPaused = false, initialFullscreen = true).use { player ->
            player.startPlaying()
            player.click(player.controlCenter("1×"))
            assertTrue(player.hasText("1.5×"), "speed menu opens")

            player.press(Key.K)
            player.press(Key.J)
            player.press(Key.L)
            player.press(Key.M)
            player.press(Key.F)
            player.press(Key.DirectionLeft)
            player.press(Key.DirectionRight)
            player.press(Key.DirectionUp)
            player.press(Key.DirectionDown)

            assertEquals(0, player.toggles, "K must not toggle playback while speed menu is open")
            assertEquals(0, player.fullscreenToggles, "F must not toggle fullscreen while speed menu is open")
            assertTrue(player.hasText("2:00"), "seek keys must not seek while speed menu is open")
            assertVolume(1.0f, player.volumeValue())

            player.press(Key.Escape)
            player.advance(300)
            assertFalse(player.hasText("1.5×"), "Esc closes speed menu")
            assertTrue(player.fullscreen, "Esc closing speed menu does not exit fullscreen")
            assertEquals(0, player.closes, "Esc closing speed menu does not close player")

            player.press(Key.K)
            assertEquals(1, player.toggles, "player shortcuts resume after speed menu closes")
        }
    }

    @Test fun openTrackPickerBlocksPlayerShortcutsAndEscapeClosesTrackPickerOnly() {
        DesktopPlayerHarness(initialPaused = false, initialFullscreen = true).use { player ->
            player.facts.tryEmit(PlayerFact.Tracks(PlaybackTracks(
                audio = listOf(PlaybackTrack(1, "English", selected = true, language = "en")),
                subtitles = listOf(PlaybackTrack(2, "English", selected = false, language = "en")),
            )))
            player.startPlaying()
            player.click(player.controlCenter("Audio and subtitles"))
            assertTrue(player.hasText("Audio & subtitles"), "track picker opens")

            player.press(Key.K)
            player.press(Key.J)
            player.press(Key.L)
            player.press(Key.M)
            player.press(Key.F)
            player.press(Key.DirectionLeft)
            player.press(Key.DirectionRight)
            player.press(Key.DirectionUp)
            player.press(Key.DirectionDown)

            assertTrue(player.hasText("Audio & subtitles"), "track picker stays open during blocked shortcuts")
            assertEquals(0, player.toggles, "K must not toggle playback while track picker is open")
            assertEquals(0, player.fullscreenToggles, "F must not toggle fullscreen while track picker is open")
            assertTrue(player.hasText("2:00"), "seek shortcuts must not seek while track picker is open")
            assertVolume(1.0f, player.volumeValue())

            player.press(Key.Escape)
            assertFalse(player.hasText("Audio & subtitles"), "Esc closes track picker")
            assertTrue(player.fullscreen, "Esc closing track picker does not exit fullscreen")
            assertEquals(0, player.closes)

            player.press(Key.K)
            assertEquals(1, player.toggles, "player shortcuts resume after track picker closes")
        }
    }

    @Test fun focusedTextFieldAndModalDialogPreventPlayerShortcutsFromHijackingInput() {
        DesktopPlayerHarness(initialPaused = false, initialFullscreen = false, withTextField = true).use { player ->
            player.startPlaying()
            player.fieldFocus.requestFocus()
            player.stepFrames()

            for (key in listOf(Key.Spacebar, Key.K, Key.J, Key.L, Key.M, Key.F, Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)) {
                player.press(key)
            }
            assertEquals(0, player.toggles, "focused text field prevents Space/K from toggling playback")
            assertEquals(0, player.fullscreenToggles, "focused text field prevents F from toggling fullscreen")
            assertTrue(player.hasText("2:00"), "focused text field prevents seek shortcuts")
            assertVolume(1.0f, player.volumeValue())
        }

        DesktopPlayerHarness(initialPaused = false, initialFullscreen = true).use { player ->
            player.startPlaying()
            player.dialogOpen = true
            player.stepFrames()
            assertTrue(player.hasText("Modal dialog"))

            for (key in listOf(Key.Spacebar, Key.K, Key.J, Key.L, Key.M, Key.F, Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)) {
                player.press(key)
            }
            assertEquals(0, player.toggles, "modal dialog blocks play/pause shortcuts")
            assertEquals(0, player.fullscreenToggles, "modal dialog blocks fullscreen shortcut")
            assertEquals(0, player.closes)

            player.press(Key.Escape)
            assertFalse(player.dialogOpen, "Esc dismisses modal dialog")
            assertTrue(player.fullscreen, "Esc dismissing dialog does not exit fullscreen")
            assertEquals(0, player.closes)
        }
    }

    @Test fun desktopPlayerHidesTitleBarSearchAndKeepsPlayerShortcuts() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(scope, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        }).also {
            it.mutable.value = ApplicationState(
                screen = Screen.Player,
                selectedProfile = "1",
                localMode = true,
                sourceTitle = movie,
                paused = false,
            )
        }
        val placement = DesktopWindowPlacement()
        val bounds = DpSize(1280.dp, 720.dp) to DpOffset(0.dp, 0.dp)
        val keyHost = DesktopPlayerKeyHost()
        var timeNanos = 0L
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            CompositionLocalProvider(LocalDesktopPlayerKeyHost provides keyHost) {
                DesktopShell(
                    controller = controller,
                    globalBack = GlobalBack(controller),
                    mac = false,
                    controls = DesktopWindowControls(
                        minimize = {},
                        maximize = {},
                        close = {},
                        fullscreen = placement.fullscreen,
                        toggleFullscreen = { placement.toggleFullscreen(bounds) },
                    ),
                    manageControllerLifecycle = false,
                )
            }
        }
        try {
            fun step() = repeat(8) { timeNanos += 16_000_000L; scene.render(timeNanos).close() }
            fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { root ->
                fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::walk)
                walk(root.rootSemanticsNode)
            }
            fun send(key: Key) {
                val down = KeyEvent(key, KeyEventType.KeyDown)
                if (!scene.sendKeyEvent(down)) keyHost.dispatchFallback(down)
                scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                step()
            }
            step()

            assertTrue(
                nodes().none { it.config.contains(SemanticsActions.SetText) },
                "playback hides the title-bar search field so typing does not compete with player input",
            )
            assertFalse(keyHost.textInputFocused, "playback must not mark a title-bar text input as focused")

            send(Key.K)
            assertTrue(controller.state.value.paused, "K pauses playback on the player screen")
            send(Key.Spacebar)
            assertFalse(controller.state.value.paused, "Space toggles playback on the player screen")
            send(Key.F)
            assertTrue(placement.fullscreen, "F toggles fullscreen on the player screen")
        } finally {
            scene.close()
            scope.cancel()
        }
    }

    @Test fun desktopSingleClickTogglesPlaybackAndDoubleClickTogglesFullscreen() {
        DesktopPlayerHarness(initialPaused = false).use { player ->
            player.startPlaying()
            val surface = Offset(640f, 360f)
            assertTrue(player.hasClickLabel("Pause"),
                "the desktop video surface exposes its play/pause click action")

            player.click(surface)
            assertTrue(player.awaitUntil { player.paused }, "a single click on the video pauses playback")
            assertEquals(1, player.toggles)
            assertTrue(player.controlsVisible(), "pausing keeps controls visible")
            player.advance(pointerControlsAutoHideMillis * 2)
            assertTrue(player.controlsVisible(), "paused playback keeps controls visible past the idle timeout")

            player.click(surface)
            assertTrue(player.awaitUntil { !player.paused }, "a second single click resumes playback")
            assertEquals(2, player.toggles)

            player.doubleClick(surface)
            player.advance(350)
            assertTrue(player.fullscreen, "double-clicking the video toggles fullscreen")
            assertEquals(1, player.fullscreenToggles)
            assertEquals(2, player.toggles, "double-clicking the video does not also toggle playback")
            assertFalse(player.paused)
        }
    }

    @Test fun tvModeAndNonDesktopModesKeepTheirOwnKeyHandling() {
        DesktopPlayerHarness(initialPaused = false, television = true, desktopShortcuts = false, pointer = false, activationKeys = true).use { tv ->
            tv.startPlaying()
            tv.press(Key.K)
            tv.press(Key.J)
            tv.press(Key.L)
            tv.press(Key.M)
            tv.press(Key.F)
            assertEquals(0, tv.toggles, "desktop K shortcut does not toggle TV playback")
            assertEquals(0, tv.fullscreenToggles, "desktop F shortcut does not fire on TV")
        }

        DesktopPlayerHarness(initialPaused = false, phone = true, desktopShortcuts = false, pointer = false, activationKeys = true).use { phone ->
            phone.startPlaying()
            phone.press(Key.K)
            phone.press(Key.J)
            phone.press(Key.L)
            phone.press(Key.M)
            phone.press(Key.F)
            phone.press(Key.DirectionRight)
            assertEquals(0, phone.toggles, "desktop K shortcut does not trigger on phone")
            assertEquals(0, phone.fullscreenToggles)
            assertTrue(phone.hasText("2:00"), "desktop seek shortcuts do not trigger on phone")
        }

        DesktopPlayerHarness(initialPaused = false, phone = false, desktopShortcuts = false, pointer = true, activationKeys = true).use { web ->
            web.startPlaying()
            web.press(Key.K)
            web.press(Key.J)
            web.press(Key.L)
            web.press(Key.M)
            web.press(Key.F)
            web.press(Key.DirectionRight)
            web.press(Key.DirectionDown)
            assertEquals(0, web.toggles, "desktop K shortcut does not trigger on Wasm web")
            assertEquals(0, web.fullscreenToggles)
            assertTrue(web.hasText("2:00"), "desktop seek shortcuts do not trigger on Wasm web")
            assertVolume(1.0f, web.volumeValue())
        }
    }

    @Test fun livePlaybackIgnoresSeekShortcutsWithoutCrashing() {
        var timeNanos = 0L
        var paused by mutableStateOf(false)
        val liveInput = PlaybackInput("live-1", "http://127.0.0.1:1/live.m3u8", live = true)
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            ViptvTheme(television = false, pointer = true, activationKeys = false) {
                PlayerScreen(
                    input = null,
                    paused = paused,
                    toggle = { paused = !paused },
                    observe = {},
                    close = {},
                    title = movie.copy(identity = MediaIdentity("ch-1", "channel", emptyList())),
                    preview = PlayerFact.Progress(0, null),
                    reduceMotion = true,
                    desktopShortcuts = true,
                )
            }
        }
        try {
            assertTrue(liveInput.live)
            fun step() = repeat(6) { timeNanos += 16_000_000L; scene.render(timeNanos).close() }
            step()
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyUp))
            scene.sendKeyEvent(KeyEvent(Key.K, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.K, KeyEventType.KeyUp))
            step()
            assertTrue(paused, "K still pauses live playback")
        } finally {
            scene.close()
        }
    }

    private fun assertVolume(expected: Float, actual: Float) {
        assertTrue(abs(expected - actual) <= 0.001f, "Expected volume $expected but was $actual")
    }
}
