package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TvFocusLookScanTest {
    private val drawsTvFocus = Regex("""\btv(?:Card)?FocusOutline\(""")
    private val ownState = Regex("""\bvar (\w*[fF]ocused) by remember\b""")
    private val rawFocus = Regex("""\bonFocusChanged\s*\{[^}]*?(?<![.\w])(\w*[fF]ocused)\s*=\s*it\.isFocused""")

    @Test fun everyTvControlDrawsItsFocusThroughTheSharedLook() {
        val sources = File("src/commonMain/kotlin").walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }
            .filter { (name, text) -> name.startsWith("Tv") || drawsTvFocus.containsMatchIn(text) }
        assertTrue(sources.values.count { ".onFocusLook {" in it } >= 20, "the shared look is gone from the TV controls")
        val raw = sources.filterValues { text ->
            val states = ownState.findAll(text).map { it.groupValues[1] }.toSet()
            rawFocus.findAll(text).any { it.groupValues[1] in states }
        }.keys.sorted()
        assertEquals(emptyList(), raw, "a page behind a card or popup must not look focused: use onFocusLook for what the control draws")
    }
}
