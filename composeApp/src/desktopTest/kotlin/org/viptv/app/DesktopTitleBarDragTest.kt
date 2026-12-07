package org.viptv.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.JPanel
import org.junit.Rule
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class DesktopTitleBarDragTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun unusedTitleBarPressReachesTheWindowDragHandler() {
        var dragPresses = 0
        val scene = ImageComposeScene(800, 200) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        dragPresses++
                    }
                }) {
                    DesktopTitleBar(ApplicationState(screen = Screen.Connect), false,
                        {}, {}, {}, {}, {}, {}, Modifier)
                }
            }
        }
        try {
            scene.render(0).close()
            scene.sendPointerEvent(PointerEventType.Press, Offset(300f, 20f))
            scene.sendPointerEvent(PointerEventType.Release, Offset(300f, 20f))
            assertEquals(1, dragPresses, "The draggable parent must receive an unconsumed title-bar press")
        } finally { scene.close() }
    }

    @Test fun titleBarPressBringsWindowToFrontBeforeDragStartsAndBeforeRelease() {
        val events = mutableListOf<String>()
        val scene = ImageComposeScene(800, 200, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        events += "drag"
                    }
                }) {
                    DesktopDragPressRegion(onDragPress = { events += "front" }) {
                        DesktopTitleBar(ApplicationState(screen = Screen.Connect), false,
                            {}, {}, {}, {}, {}, {}, Modifier)
                    }
                }
            }
        }
        try {
            scene.render(0).close()
            scene.sendPointerEvent(PointerEventType.Press, Offset(300f, 20f), button = PointerButton.Primary)
            assertEquals(
                listOf("front", "drag"),
                events,
                "Pressing the title bar must bring the window to front before dragging starts and without waiting for release",
            )
            scene.sendPointerEvent(PointerEventType.Move, Offset(360f, 35f))
            scene.sendPointerEvent(PointerEventType.Release, Offset(360f, 35f), button = PointerButton.Primary)
            assertEquals(listOf("front", "drag"), events, "Move and release must not trigger extra bring-to-front calls")
        } finally { scene.close() }
    }

    @Test fun titleBarDragPressRetainsDoubleClickMaximize() {
        var frontCalls = 0
        var dragPresses = 0
        var doubleClicks = 0
        val scene = ImageComposeScene(800, 200, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        dragPresses++
                    }
                }) {
                    DesktopDragPressRegion(onDragPress = { frontCalls++ }) {
                        DesktopTitleBar(ApplicationState(screen = Screen.Connect), false,
                            {}, {}, {}, {}, {}, {}, Modifier, onDoubleClick = { doubleClicks++ })
                    }
                }
            }
        }
        try {
            scene.render(0).close()
            val point = Offset(300f, 20f)
            val source = JPanel()
            scene.sendPointerEvent(PointerEventType.Press, point, button = PointerButton.Primary)
            scene.sendPointerEvent(
                PointerEventType.Release,
                point,
                button = PointerButton.Primary,
                nativeEvent = MouseEvent(source, MouseEvent.MOUSE_RELEASED, 1L, 0, 300, 20, 1, false, MouseEvent.BUTTON1),
            )
            scene.sendPointerEvent(PointerEventType.Press, point, button = PointerButton.Primary)
            scene.sendPointerEvent(
                PointerEventType.Release,
                point,
                button = PointerButton.Primary,
                nativeEvent = MouseEvent(source, MouseEvent.MOUSE_RELEASED, 2L, 0, 300, 20, 2, false, MouseEvent.BUTTON1),
            )
            assertEquals(2, frontCalls)
            assertEquals(2, dragPresses)
            assertEquals(1, doubleClicks, "Double-clicking the title bar must still fire maximize/fullscreen")
        } finally { scene.close() }
    }

    @Test fun titleBarButtonsAndSearchDoNotTriggerDragBringToFront() {
        var frontCalls = 0
        var dragPresses = 0
        var closes = 0
        var backs = 0
        val scene = ImageComposeScene(1280, 200, Density(1f)) {
            ViptvTheme(pointer = true) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        dragPresses++
                    }
                }) {
                    DesktopDragPressRegion(onDragPress = { frontCalls++ }) {
                        DesktopTitleBar(
                            ApplicationState(screen = Screen.Home),
                            mac = false,
                            navigate = {},
                            search = {},
                            menu = {},
                            minimize = {},
                            maximize = {},
                            close = { closes++ },
                            dragModifier = Modifier,
                            back = { backs++ },
                        )
                    }
                }
            }
        }
        try {
            scene.render(0).close()
            val closeCenter = nodeCenter(scene, "Close")
            scene.sendPointerEvent(PointerEventType.Press, closeCenter, button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, closeCenter, button = PointerButton.Primary)
            assertEquals(1, closes, "Close button must still work inside DesktopDragPressRegion")
            assertEquals(0, frontCalls, "Consumed button presses must not trigger drag bring-to-front")
            assertEquals(0, dragPresses, "Consumed button presses must not start window drag")

            val backCenter = nodeCenter(scene, "Back")
            scene.sendPointerEvent(PointerEventType.Press, backCenter, button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, backCenter, button = PointerButton.Primary)
            assertEquals(1, backs, "Back button must still work inside DesktopDragPressRegion")
            assertEquals(0, frontCalls)
            assertEquals(0, dragPresses)

            val searchCenter = Offset(640f, 24f)
            scene.sendPointerEvent(PointerEventType.Press, searchCenter, button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, searchCenter, button = PointerButton.Primary)
            assertEquals(0, frontCalls, "Search field press must not trigger drag bring-to-front")
            assertEquals(0, dragPresses, "Search field press must not start window drag")
        } finally { scene.close() }
    }

    @Test fun secondaryPressOnTitleBarDoesNotTriggerDragBringToFront() {
        var frontCalls = 0
        val scene = ImageComposeScene(800, 200, Density(1f)) {
            ViptvTheme(pointer = true) {
                DesktopDragPressRegion(onDragPress = { frontCalls++ }) {
                    DesktopTitleBar(ApplicationState(screen = Screen.Connect), false,
                        {}, {}, {}, {}, {}, {}, Modifier)
                }
            }
        }
        try {
            scene.render(0).close()
            scene.sendPointerEvent(PointerEventType.Press, Offset(300f, 20f), button = PointerButton.Secondary)
            scene.sendPointerEvent(PointerEventType.Release, Offset(300f, 20f), button = PointerButton.Secondary)
            assertEquals(0, frontCalls)
        } finally { scene.close() }
    }

    @Test fun bringWindowToFrontRequestsForegroundAndFocusOnlyWhenUnfocused() {
        val unfocusedCalls = mutableListOf<String>()
        bringWindowToFront(
            isFocused = { false },
            requestForeground = { unfocusedCalls += "foreground" },
            toFront = { unfocusedCalls += "toFront" },
            requestFocus = { unfocusedCalls += "focus" },
        )
        assertEquals(listOf("foreground", "toFront", "focus"), unfocusedCalls)

        val focusedCalls = mutableListOf<String>()
        bringWindowToFront(
            isFocused = { true },
            requestForeground = { focusedCalls += "foreground" },
            toFront = { focusedCalls += "toFront" },
            requestFocus = { focusedCalls += "focus" },
        )
        assertEquals(listOf("toFront"), focusedCalls)
    }

    @Test fun desktopMainUsesSharedDesktopWindowDraggableArea() {
        val root = File("src/desktopMain")
        assertTrue(root.isDirectory, "expected desktopMain directory at ${root.absolutePath}")
        val rawDraggable = Regex("\\bWindowDraggableArea\\b")
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "DesktopAppWindow.kt" }
            .filter { rawDraggable.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).path }
            .toList()
        assertEquals(
            emptyList(),
            offenders,
            "Desktop windows must use DesktopWindowDraggableArea so dragging raises the window on press",
        )
    }

    private fun nodeCenter(scene: ImageComposeScene, label: String): Offset {
        val found = collectNodes(scene.semanticsOwners.single().rootSemanticsNode).first { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == label } == true ||
                node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == label
        }
        return found.boundsInRoot.center
    }

    private fun collectNodes(node: SemanticsNode): List<SemanticsNode> =
        listOf(node) + node.children.flatMap(::collectNodes)
}
