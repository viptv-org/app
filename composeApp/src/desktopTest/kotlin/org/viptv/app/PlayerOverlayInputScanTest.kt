package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerOverlayInputScanTest {
    @Test fun everyPlayerAndSourceOverlayReportsInput() {
        val roots = listOf("features/player", "features/sources").map { File("src/commonMain/kotlin/org/viptv/app/$it") }
        val shared = listOf("components/PopoverMenu.kt", "components/SearchableSelect.kt", "features/settings/PhonePreferenceDialog.kt")
            .map { File("src/commonMain/kotlin/org/viptv/app/$it") }
        val files = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() } + shared
        assertTrue(files.size > 20)
        val raw = Regex("(?<![A-Za-z.])(Popup|Dialog|AlertDialog)\\(")
        val material = Regex("(?<![A-Za-z.])(DropdownMenu|ModalBottomSheet)\\(")
        files.forEach { file ->
            val text = file.readText()
            assertNull(raw.find(text), "${file.name} opens a window the input root can't see: use InputPopup, InputDialog or InputAlertDialog")
            assertEquals(material.findAll(text).count(), Regex("reportsUserInput\\(\\)").findAll(text).count(),
                "${file.name}: each DropdownMenu needs modifier = Modifier.reportsUserInput()")
        }
    }
}
