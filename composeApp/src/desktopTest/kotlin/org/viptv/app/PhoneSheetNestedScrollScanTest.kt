package org.viptv.app

import java.io.File
import kotlin.test.*

class PhoneSheetNestedScrollScanTest {
    private val root = File("src/commonMain/kotlin")
    private val call = Regex("""(?<!fun )\bPhoneSheet\(""")
    private val ownScroll = Regex("""\.verticalScroll\(|\bLazy(Column|VerticalGrid|VerticalStaggeredGrid)\b""")
    private val optOut = Regex("""\bscrollContent\s*=\s*false\b""")

    private fun closing(text: String, start: Int, open: Char, close: Char): Int {
        var depth = 0
        var i = start
        while (i < text.length) {
            when (text[i]) {
                '"' -> { i++; while (i < text.length && text[i] != '"') { if (text[i] == '\\') i++; i++ } }
                open -> depth++
                close -> if (--depth == 0) return i
            }
            i++
        }
        error("unbalanced $open at $start")
    }

    private fun sheetCall(text: String, at: Int): Pair<String, String> {
        val argsStart = at + "PhoneSheet".length
        val argsEnd = closing(text, argsStart, '(', ')')
        var i = argsEnd + 1
        while (i < text.length && text[i].isWhitespace()) i++
        val body = if (i < text.length && text[i] == '{') text.substring(i, closing(text, i, '{', '}') + 1) else ""
        return text.substring(argsStart, argsEnd + 1) to body
    }

    @Test fun phoneSheetBodiesNeverAddTheirOwnVerticalScroll() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val calls = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            call.findAll(text).map { match ->
                val (args, body) = sheetCall(text, match.range.first)
                Triple("${file.path}:${text.take(match.range.first).count { it == '\n' } + 1}", args, body)
            }
        }.toList()
        assertTrue(calls.any { it.first.contains("AddonTrackingUi.kt") }, "scan missed the add-on details sheet: ${calls.map { it.first }}")
        val nested = calls.filter { (_, args, body) -> ownScroll.containsMatchIn(args + body) && !optOut.containsMatchIn(args) }
            .map { it.first }
        assertEquals(emptyList(), nested,
            "PhoneSheet already scrolls its content; drop the inner verticalScroll, or pass scrollContent = false for a lazy list")
    }
}
