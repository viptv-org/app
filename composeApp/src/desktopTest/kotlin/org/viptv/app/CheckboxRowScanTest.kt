package org.viptv.app

import java.io.File
import kotlin.test.*

class CheckboxRowScanTest {
    private val roots = listOf("commonMain", "desktopMain", "wasmJsMain", "androidMain", "iosMain")
        .map { File("src/$it/kotlin") }.filter { it.isDirectory }
    private val wrapper = "components/PointerMaterial.kt"
    private val call = Regex("""\bCheckbox\s*\(""")
    private val declaration = Regex("""\bfun\s+$""")

    @Test fun everyCheckboxPassesNullAsItsOwnClickHandlerOutsideTheWrapper() {
        assertTrue(roots.isNotEmpty(), "run from the composeApp module: ${File("src").absolutePath}")
        val sources = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
        val found = sources.flatMap { file ->
            val relative = file.relativeTo(File("src")).invariantSeparatorsPath.substringAfter("/org/viptv/app/", "")
            offenders(relative, file.readText()).map { "$relative: $it" }
        }.sorted()
        assertEquals(emptyList(), found,
            "a Checkbox beside a text uses CheckboxRow (components/CheckboxRow.kt); a Checkbox itself never takes clicks")
    }

    @Test fun theScanSeesKnownBadCalls() {
        val bad = listOf(
            "Checkbox(checked, { checked -> change(checked) })",
            "org.viptv.app.components.Checkbox(checked, onChange, enabled = !busy)",
            "material3.Checkbox(checked, onChange)",
            "Checkbox(checked, change)",
        )
        for (source in bad) assertEquals(1, offenders("features/Fixture.kt", source).size, source)
        val fine = listOf(
            "Checkbox(checked, null)",
            "Checkbox(checked, null, enabled = enabled)",
            "Checkbox(checked, null, colors = CheckboxDefaults.colors())",
            "fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier)",
            "// Checkbox(checked, onChange)",
            "\"Checkbox(checked, onChange)\"",
        )
        for (source in fine) assertEquals(emptyList(), offenders("features/Fixture.kt", source), source)
        assertEquals(emptyList(), offenders(wrapper, "androidx.compose.material3.Checkbox(checked, onCheckedChange, modifier, enabled)"))
    }

    private fun offenders(path: String, source: String): List<String> {
        if (path == wrapper) return emptyList()
        val code = masked(source)
        val found = mutableListOf<String>()
        var index = 0
        while (true) {
            val match = call.find(code, index) ?: break
            index = match.range.last + 1
            if (declaration.containsMatchIn(code.substring(0, match.range.first))) continue
            val close = closing(code, match.range.last)
            val args = arguments(code.substring(match.range.last + 1, close))
            val handler = args.getOrNull(1)?.trim()
            if (handler != null && handler != "null") found += "${match.value}$handler${if (args.size > 2) ", …" else ""})"
        }
        return found
    }

    private fun closing(code: String, open: Int): Int {
        var depth = 0
        for (index in open until code.length) when (code[index]) {
            '(', '[', '{' -> depth++
            ')', ']', '}' -> if (--depth == 0) return index
        }
        return code.length - 1
    }

    private fun arguments(text: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        for (index in text.indices) when (text[index]) {
            '(', '[', '{' -> depth++
            ')', ']', '}' -> depth--
            ',' -> if (depth == 0) { parts += text.substring(start, index); start = index + 1 }
        }
        parts += text.substring(start)
        return parts
    }

    private fun masked(source: String) =
        Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'|//[^\\n]*|/\\*[\\s\\S]*?\\*/")
            .replace(source) { " ".repeat(it.value.length) }
}
