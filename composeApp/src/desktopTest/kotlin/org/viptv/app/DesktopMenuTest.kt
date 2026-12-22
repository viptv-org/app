package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.JPanel
import org.viptv.app.state.Screen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopMenuTest {
    private fun items(screen: Screen, fullscreen: Boolean = false) =
        desktopApplicationMenus(screen, fullscreen).flatMap { it.entries }.filterIsInstance<DesktopMenuEntry.Item>()

    private fun item(screen: Screen, label: String, fullscreen: Boolean = false) =
        items(screen, fullscreen).single { it.label == label }

    @Test fun menusExposeTheMacShortcuts() {
        val menus = desktopApplicationMenus(Screen.Home, fullscreen = false)
        assertEquals(listOf("File", "Edit", "View", "Playback", "Window"), menus.map { it.title })
        assertEquals(KeyShortcut(Key.W, meta = true), item(Screen.Home, "Close Window").shortcut)
        assertEquals(KeyShortcut(Key.Z, meta = true), item(Screen.Home, "Undo").shortcut)
        assertEquals(KeyShortcut(Key.Z, meta = true, shift = true), item(Screen.Home, "Redo").shortcut)
        assertEquals(KeyShortcut(Key.X, meta = true), item(Screen.Home, "Cut").shortcut)
        assertEquals(KeyShortcut(Key.C, meta = true), item(Screen.Home, "Copy").shortcut)
        assertEquals(KeyShortcut(Key.V, meta = true), item(Screen.Home, "Paste").shortcut)
        assertEquals(KeyShortcut(Key.A, meta = true), item(Screen.Home, "Select All").shortcut)
        assertEquals(KeyShortcut(Key.F, meta = true), item(Screen.Home, "Search").shortcut)
        assertEquals(KeyShortcut(Key.F, ctrl = true, meta = true), item(Screen.Home, "Enter Full Screen").shortcut)
        assertEquals(KeyShortcut(Key.M, meta = true), item(Screen.Home, "Minimize").shortcut)
    }

    @Test fun fullscreenTitleFollowsTheWindowPlacement() {
        assertEquals(DesktopMenuAction.ToggleFullscreen, item(Screen.Home, "Enter Full Screen", fullscreen = false).action)
        assertEquals(DesktopMenuAction.ToggleFullscreen, item(Screen.Home, "Exit Full Screen", fullscreen = true).action)
        assertTrue(items(Screen.Home, fullscreen = true).none { it.label == "Enter Full Screen" })
    }

    @Test fun playbackItemsEnableOnlyOnThePlayer() {
        val player = items(Screen.Player)
        listOf("Play/Pause", "Back 10 seconds", "Forward 10 seconds").forEach { label ->
            assertTrue(player.single { it.label == label }.enabled, "$label is enabled on the player")
        }
        listOf(Screen.Home, Screen.Details, Screen.Search, Screen.Settings).forEach { screen ->
            listOf("Play/Pause", "Back 10 seconds", "Forward 10 seconds").forEach { label ->
                assertFalse(item(screen, label).enabled, "$label is disabled on $screen")
            }
        }
    }

    @Test fun searchEnablesWhereTheTitleBarShowsIt() {
        assertTrue(item(Screen.Home, "Search").enabled)
        assertTrue(item(Screen.Details, "Search").enabled)
        assertTrue(item(Screen.Search, "Search").enabled)
        assertTrue(item(Screen.RecoveryCodes, "Search").enabled)
        listOf(Screen.Connect, Screen.Profiles, Screen.ProfilePin, Screen.ProfileEdit, Screen.Player).forEach { screen ->
            assertFalse(item(screen, "Search").enabled, "Search is disabled on $screen")
        }
    }

    @Test fun everyMenuEntryHasACommandAndEveryCommandHasAMenuItem() {
        val menuActions = items(Screen.Home).map { it.action }.toSet()
        assertTrue(menuActions.containsAll(DesktopMenuAction.entries - setOf(DesktopMenuAction.About, DesktopMenuAction.Settings)))
    }

    @Test fun menuActionsRunTheirCallbacks() {
        val calls = mutableListOf<String>()
        val actions = DesktopMenuActions(
            requestClose = { calls += "close" },
            minimize = { calls += "minimize" },
            zoom = { calls += "zoom" },
            toggleFullscreen = { calls += "fullscreen" },
            focusSearch = { calls += "search" },
            openAbout = { calls += "about" },
            openSettings = { calls += "settings" },
            playPause = { calls += "play" },
            skipBackward = { calls += "back" },
            skipForward = { calls += "forward" },
            textCommand = { calls += it.name },
        )
        DesktopMenuAction.entries.forEach(actions::perform)
        assertEquals(listOf("about", "settings", "close", "minimize", "zoom", "fullscreen", "search",
            "Undo", "Redo", "Cut", "Copy", "Paste", "SelectAll", "play", "back", "forward"), calls)
    }

    @Test fun editCommandsMapToAwtTextShortcuts() {
        assertEquals(KeyEvent.VK_Z, DesktopTextCommand.Undo.keyCode)
        assertEquals(KeyEvent.VK_Z, DesktopTextCommand.Redo.keyCode)
        assertEquals(KeyEvent.VK_X, DesktopTextCommand.Cut.keyCode)
        assertEquals(KeyEvent.VK_C, DesktopTextCommand.Copy.keyCode)
        assertEquals(KeyEvent.VK_V, DesktopTextCommand.Paste.keyCode)
        assertEquals(KeyEvent.VK_A, DesktopTextCommand.SelectAll.keyCode)
        assertEquals(InputEvent.META_DOWN_MASK, DesktopTextCommand.Copy.modifiers)
        assertEquals(InputEvent.META_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK, DesktopTextCommand.Redo.modifiers)
    }

    @Test fun editCommandsReachTheTextInputWithoutReenteringAwtDispatch() {
        val received = mutableListOf<Int>()
        val dispatched = mutableListOf<Int>()
        val input = object : JPanel() {
            override fun processKeyEvent(event: KeyEvent) { dispatched += event.id }
        }
        input.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(event: KeyEvent) { received += event.id }
            override fun keyReleased(event: KeyEvent) { received += event.id }
        })
        val redispatch = KeyEventDispatcher { event -> dispatched += event.id; true }
        val focus = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        focus.addKeyEventDispatcher(redispatch)
        try { sendDesktopTextCommand(input, DesktopTextCommand.Copy) } finally { focus.removeKeyEventDispatcher(redispatch) }
        assertEquals(listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED), received)
        assertEquals(emptyList(), dispatched, "a redispatched key hits the menu accelerator again")
    }
}
