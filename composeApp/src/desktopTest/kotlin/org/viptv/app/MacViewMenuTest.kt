package org.viptv.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.sun.jna.Pointer
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import org.junit.Assume.assumeTrue
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import kotlin.test.*

@TestTimeout(120)
class MacViewMenuTest {
    @Test fun theNativeViewMenuHasOneFullscreenItem() {
        assumeTrue("set VIPTV_DESKTOP_WINDOW_TEST=1 on macOS",
            System.getenv("VIPTV_DESKTOP_WINDOW_TEST") == "1" && desktopIsMac() && !GraphicsEnvironment.isHeadless())
        // The default is saved for the process name, so the untouched run goes first.
        val untouched = nativeViewMenu("untouched")
        val disabled = nativeViewMenu("disabled")
        println("View menu untouched=$untouched disabled=$disabled")
        assertEquals(listOf("Enter Full Screen"), disabled, "AppKit's own item was: $untouched")
    }

    private fun nativeViewMenu(mode: String): List<String> {
        val output = File.createTempFile("view-menu", ".txt")
        try {
            val process = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path, "-cp",
                System.getProperty("java.class.path"), "org.viptv.app.MacViewMenuProbe", mode)
                .redirectErrorStream(true).redirectOutput(output).start()
            val finished = process.waitFor(50, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            val lines = output.readLines()
            assertTrue(finished && "VIEW-MENU-READ" in lines, "the $mode window reported no View menu: $lines")
            return lines.filter { it.startsWith("VIEW-ITEM ") }.map { it.removePrefix("VIEW-ITEM ") }
        } finally { output.delete() }
    }
}

object MacViewMenuProbe {
    @JvmStatic fun main(args: Array<String>) {
        if (args.single() == "disabled") disableAppKitFullscreenMenuItem()
        application {
            DesktopAppWindow(::exitApplication, "View menu", rememberWindowState(size = DpSize(600.dp, 300.dp)), framed = false) {
                DesktopWindowMenuBar(desktopApplicationMenus(Screen.Home, fullscreen = false)) {}
                LaunchedEffect(window) {
                    while (!window.isFocused) delay(50)
                    delay(3_000)
                    viewMenuTitles()?.let { titles ->
                        titles.forEach { println("VIEW-ITEM $it") }
                        println("VIEW-MENU-READ")
                    }
                    exitApplication()
                }
            }
        }
    }

    private fun viewMenuTitles(): List<String>? {
        val app = ObjectiveC.call(ObjectiveC.type("NSApplication"), "sharedApplication") ?: return null
        val view = ObjectiveC.call(app, "mainMenu")?.let(::items).orEmpty().firstOrNull { title(it) == "View" } ?: return null
        return ObjectiveC.call(view, "submenu")?.let(::items)?.map(::title)?.filter(String::isNotEmpty)
    }

    private fun items(menu: Pointer): List<Pointer> {
        val count = Pointer.nativeValue(ObjectiveC.call(menu, "numberOfItems"))
        return (0 until count).mapNotNull { ObjectiveC.call(menu, "itemAtIndex:", it) }
    }

    private fun title(item: Pointer): String =
        ObjectiveC.call(item, "title")?.let { ObjectiveC.call(it, "UTF8String") }?.getString(0, "UTF-8").orEmpty()
}
