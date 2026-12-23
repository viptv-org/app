package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DrawerKeyboardScanTest {
    @Test fun everyDrawerContainerUsesTheSharedKeyboardRule() {
        val root = File("src/commonMain/kotlin")
        val drawers = root.walk().filter { it.isFile && it.extension == "kt" && it.name != "SheetDrag.kt" }
            .filter { "SheetHandle(" in it.readText() }.toList()
        assertTrue(drawers.size >= 3, "drawer scan found ${drawers.map { it.name }}")
        val missing = drawers.filterNot { "AboveKeyboard" in it.readText() }.map { it.name }
        assertEquals(emptyList(), missing, "drawers that ignore the keyboard; lay them out in AboveKeyboard")
        val popupBack = drawers.filter { "Popup(" in it.readText() }.filterNot { "DrawerPopup(" in it.readText() }.map { it.name }
        assertEquals(emptyList(), popupBack, "popup drawers must use DrawerPopup so Back keys and gestures reach them")
    }
}
