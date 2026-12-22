package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.MenuBarScope
import java.awt.Component
import java.awt.Container
import java.awt.KeyboardFocusManager
import java.awt.Window as AwtWindow
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import org.viptv.app.state.Screen

internal enum class DesktopMenuAction {
    About,
    Settings,
    CloseWindow,
    Minimize,
    Zoom,
    ToggleFullscreen,
    FocusSearch,
    Undo,
    Redo,
    Cut,
    Copy,
    Paste,
    SelectAll,
    TogglePlayPause,
    SkipBackward,
    SkipForward,
}

internal sealed interface DesktopMenuEntry {
    data object Separator : DesktopMenuEntry
    data class Item(
        val label: String,
        val action: DesktopMenuAction,
        val shortcut: KeyShortcut? = null,
        val enabled: Boolean = true,
    ) : DesktopMenuEntry
}

internal data class DesktopMenu(val title: String, val entries: List<DesktopMenuEntry>)

internal enum class DesktopTextCommand(val keyCode: Int, val shift: Boolean = false) {
    Undo(AwtKeyEvent.VK_Z),
    Redo(AwtKeyEvent.VK_Z, shift = true),
    Cut(AwtKeyEvent.VK_X),
    Copy(AwtKeyEvent.VK_C),
    Paste(AwtKeyEvent.VK_V),
    SelectAll(AwtKeyEvent.VK_A);

    val modifiers: Int
        get() = InputEvent.META_DOWN_MASK or (if (shift) InputEvent.SHIFT_DOWN_MASK else 0)
}

private val desktopTitleBarScreens = setOf(Screen.Connect, Screen.Profiles, Screen.ProfilePin, Screen.ProfileEdit)

internal fun desktopApplicationMenus(screen: Screen, fullscreen: Boolean): List<DesktopMenu> {
    val searchEnabled = screen !in desktopTitleBarScreens && screen != Screen.Player
    val playbackEnabled = screen == Screen.Player
    return listOf(
        DesktopMenu("File", listOf(
            DesktopMenuEntry.Item("Close Window", DesktopMenuAction.CloseWindow, KeyShortcut(Key.W, meta = true)),
        )),
        DesktopMenu("Edit", listOf(
            DesktopMenuEntry.Item("Undo", DesktopMenuAction.Undo, KeyShortcut(Key.Z, meta = true)),
            DesktopMenuEntry.Item("Redo", DesktopMenuAction.Redo, KeyShortcut(Key.Z, meta = true, shift = true)),
            DesktopMenuEntry.Separator,
            DesktopMenuEntry.Item("Cut", DesktopMenuAction.Cut, KeyShortcut(Key.X, meta = true)),
            DesktopMenuEntry.Item("Copy", DesktopMenuAction.Copy, KeyShortcut(Key.C, meta = true)),
            DesktopMenuEntry.Item("Paste", DesktopMenuAction.Paste, KeyShortcut(Key.V, meta = true)),
            DesktopMenuEntry.Item("Select All", DesktopMenuAction.SelectAll, KeyShortcut(Key.A, meta = true)),
            DesktopMenuEntry.Separator,
            DesktopMenuEntry.Item("Search", DesktopMenuAction.FocusSearch, KeyShortcut(Key.F, meta = true), enabled = searchEnabled),
        )),
        DesktopMenu("View", listOf(
            DesktopMenuEntry.Item(
                if (fullscreen) "Exit Full Screen" else "Enter Full Screen",
                DesktopMenuAction.ToggleFullscreen,
                KeyShortcut(Key.F, ctrl = true, meta = true),
            ),
        )),
        DesktopMenu("Playback", listOf(
            DesktopMenuEntry.Item("Play/Pause", DesktopMenuAction.TogglePlayPause, enabled = playbackEnabled),
            DesktopMenuEntry.Item("Back 10 seconds", DesktopMenuAction.SkipBackward, enabled = playbackEnabled),
            DesktopMenuEntry.Item("Forward 10 seconds", DesktopMenuAction.SkipForward, enabled = playbackEnabled),
        )),
        DesktopMenu("Window", listOf(
            DesktopMenuEntry.Item("Minimize", DesktopMenuAction.Minimize, KeyShortcut(Key.M, meta = true)),
            DesktopMenuEntry.Item("Zoom", DesktopMenuAction.Zoom),
        )),
    )
}

@Composable
internal fun FrameWindowScope.DesktopWindowMenuBar(menus: List<DesktopMenu>, onAction: (DesktopMenuAction) -> Unit) {
    val currentMenus = rememberUpdatedState(menus)
    val currentOnAction = rememberUpdatedState(onAction)
    val content: @Composable MenuBarScope.() -> Unit = remember {
        {
            currentMenus.value.forEach { menu ->
                Menu(menu.title) {
                    menu.entries.forEach { entry ->
                        when (entry) {
                            DesktopMenuEntry.Separator -> Separator()
                            is DesktopMenuEntry.Item -> Item(entry.label, enabled = entry.enabled, shortcut = entry.shortcut,
                                onClick = { currentOnAction.value(entry.action) })
                        }
                    }
                }
            }
        }
    }
    MenuBar(content)
}

internal class DesktopMenuActions(
    private val requestClose: () -> Unit,
    private val minimize: () -> Unit,
    private val zoom: () -> Unit,
    private val toggleFullscreen: () -> Unit,
    private val focusSearch: () -> Unit,
    private val openAbout: () -> Unit,
    private val openSettings: () -> Unit,
    private val playPause: () -> Unit,
    private val skipBackward: () -> Unit,
    private val skipForward: () -> Unit,
    private val textCommand: (DesktopTextCommand) -> Unit,
) {
    fun perform(action: DesktopMenuAction) {
        when (action) {
            DesktopMenuAction.About -> openAbout()
            DesktopMenuAction.Settings -> openSettings()
            DesktopMenuAction.CloseWindow -> requestClose()
            DesktopMenuAction.Minimize -> minimize()
            DesktopMenuAction.Zoom -> zoom()
            DesktopMenuAction.ToggleFullscreen -> toggleFullscreen()
            DesktopMenuAction.FocusSearch -> focusSearch()
            DesktopMenuAction.TogglePlayPause -> playPause()
            DesktopMenuAction.SkipBackward -> skipBackward()
            DesktopMenuAction.SkipForward -> skipForward()
            DesktopMenuAction.Undo -> textCommand(DesktopTextCommand.Undo)
            DesktopMenuAction.Redo -> textCommand(DesktopTextCommand.Redo)
            DesktopMenuAction.Cut -> textCommand(DesktopTextCommand.Cut)
            DesktopMenuAction.Copy -> textCommand(DesktopTextCommand.Copy)
            DesktopMenuAction.Paste -> textCommand(DesktopTextCommand.Paste)
            DesktopMenuAction.SelectAll -> textCommand(DesktopTextCommand.SelectAll)
        }
    }
}

internal fun dispatchDesktopTextCommand(window: AwtWindow, command: DesktopTextCommand) {
    val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
    val target = keyTarget(focusOwner) ?: keyTarget(window) ?: return
    sendDesktopTextCommand(target, command)
}

internal fun sendDesktopTextCommand(target: Component, command: DesktopTextCommand) {
    // Through dispatchEvent an unconsumed key reaches the menu accelerator again and recurses.
    val now = System.currentTimeMillis()
    val pressed = AwtKeyEvent(target, AwtKeyEvent.KEY_PRESSED, now, command.modifiers, command.keyCode, AwtKeyEvent.CHAR_UNDEFINED)
    val released = AwtKeyEvent(target, AwtKeyEvent.KEY_RELEASED, now, command.modifiers, command.keyCode, AwtKeyEvent.CHAR_UNDEFINED)
    target.keyListeners.forEach { it.keyPressed(pressed) }
    target.keyListeners.forEach { it.keyReleased(released) }
}

private fun keyTarget(component: Component?): Component? {
    var current = component
    while (current != null) {
        if (current.keyListeners.isNotEmpty()) return current
        descendants(current).firstOrNull { it.isShowing && it.keyListeners.isNotEmpty() }?.let { return it }
        if (current is AwtWindow) break
        current = current.parent
    }
    return null
}

private fun descendants(component: Component): Sequence<Component> = sequence {
    if (component is Container) {
        component.components.forEach { child ->
            yield(child)
            yieldAll(descendants(child))
        }
    }
}
