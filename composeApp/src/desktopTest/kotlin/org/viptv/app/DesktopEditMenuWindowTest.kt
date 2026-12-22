package org.viptv.app

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JFrame
import kotlinx.coroutines.delay
import org.junit.Assume.assumeTrue
import org.viptv.app.state.Screen
import kotlin.test.*

class DesktopEditMenuWindowTest {
    private class Session(val window: JFrame, val runs: MutableList<DesktopMenuAction>, val text: () -> String, val focusText: () -> Unit) {
        fun press(keyCode: Int, modifiers: Int = InputEvent.META_DOWN_MASK) {
            val owner = checkNotNull(KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner)
            val queue = Toolkit.getDefaultToolkit().systemEventQueue
            listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED).forEach {
                queue.postEvent(KeyEvent(owner, it, System.currentTimeMillis(), modifiers, keyCode, KeyEvent.CHAR_UNDEFINED))
            }
        }

        fun click(label: String) {
            val bar = window.jMenuBar
            val item = (0 until bar.menuCount).flatMap { bar.getMenu(it).menuComponents.toList() }
                .filterIsInstance<javax.swing.JMenuItem>().single { it.text == label }
            EventQueue.invokeLater { item.doClick(0) }
        }
    }

    private fun useMacKeyMapping(): () -> Unit {
        val desktop = Class.forName("androidx.compose.foundation.text.KeyMapping_desktopKt")
        val mapping = Class.forName("androidx.compose.foundation.text.KeyMapping")
        val set = desktop.getMethod("setKeyMappingOverride", mapping)
        set.invoke(null, Class.forName("androidx.compose.foundation.text.KeyMapping_skikoKt").getMethod("createMacOsDefaultKeyMapping").invoke(null))
        return { set.invoke(null, null) }
    }

    private fun inWindow(block: suspend Session.() -> Unit) {
        assumeTrue("set VIPTV_DESKTOP_WINDOW_TEST=1 with a display",
            System.getenv("VIPTV_DESKTOP_WINDOW_TEST") == "1" && !GraphicsEnvironment.isHeadless())
        val restore = useMacKeyMapping()
        val runs = mutableListOf<DesktopMenuAction>()
        try {
            application(exitProcessOnExit = false) {
                val state = rememberWindowState(position = WindowPosition(40.dp, 40.dp), size = DpSize(600.dp, 300.dp))
                DesktopAppWindow(::exitApplication, "edit menu", state, framed = true) {
                    var text by remember { mutableStateOf("") }
                    val button = remember { FocusRequester() }
                    val field = remember { FocusRequester() }
                    DesktopWindowMenuBar(desktopApplicationMenus(Screen.Home, false)) { action ->
                        runs += action
                        if (runs.size < 50) DesktopTextCommand.entries.firstOrNull { it.name == action.name }
                            ?.let { dispatchDesktopTextCommand(window, it) }
                    }
                    Column {
                        Box(Modifier.size(40.dp).focusRequester(button).focusable())
                        BasicTextField(text, { text = it }, Modifier.focusRequester(field))
                    }
                    LaunchedEffect(Unit) {
                        while (!window.isFocused) delay(20)
                        button.requestFocus()
                        delay(200)
                        Session(window, runs, { text }, { field.requestFocus() }).block()
                        exitApplication()
                    }
                }
            }
        } finally { restore() }
    }

    @Test fun editCommandsRunOnceWithNoTextFieldFocused() = inWindow {
        listOf(KeyEvent.VK_C, KeyEvent.VK_X, KeyEvent.VK_V, KeyEvent.VK_Z, KeyEvent.VK_A).forEach { key ->
            runs.clear()
            press(key)
            delay(150)
            assertEquals(1, runs.size, "${KeyEvent.getKeyText(key)} ran $runs")
        }
        runs.clear()
        click("Copy")
        delay(150)
        assertEquals(listOf(DesktopMenuAction.Copy), runs.toList())
        assertEquals("", text())
    }

    @Test fun pasteInsertsOnceFromTheKeyAndFromTheMenu() = inWindow {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection("abc"), null)
        focusText()
        delay(200)
        press(KeyEvent.VK_V)
        delay(300)
        assertEquals("abc", text())
        click("Paste")
        delay(300)
        assertEquals("abcabc", text())
    }
}
