package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DangerInkScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app")
    private val shared = "components/DangerConfirmButton.kt"
    private val button = Regex("""(?<!\bfun )\b(\w*Button|TvAction)\s*\(""")
    private val function = Regex("""\bfun\s+(?:[\w.]+\.)?(\w+)\s*\(""")
    private val switchable = listOf(Regex("""\bdanger\s*:\s*Boolean\b"""), Regex("""\benabled\s*:\s*Boolean\b"""))
    private val ink = Regex("""\bPalette\.danger\b""")
    private val body = Regex("""\s*(?::\s*[\w.<>?]+\s*)?([{=])""")
    private val lambda = Regex("""\s*\{""")

    @Test fun onlyTheSharedColoursGiveAButtonItsDangerInk() {
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val found = root.walkTopDown().filter { it.extension == "kt" && it.relativeTo(root).invariantSeparatorsPath != shared }.sorted()
            .flatMap { file -> owners(file.readText()).map { "${file.relativeTo(root).invariantSeparatorsPath}: $it" } }.toList()
        assertEquals(emptyList(), found, "a button names Palette.danger itself and keeps it while it is switched off; use DangerConfirmButton, dangerButtonColors, dangerInk or tvSurfaceInk().danger")
    }

    @Test fun theScanCatchesAButtonThatColoursItself() {
        val label = """TextButton(remove, enabled = !busy) { Text("Remove", color = Palette.danger) }"""
        val colours = """OutlinedButton(remove, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = Palette.danger)) { Text("Remove") }"""
        val television = """TvAction(Modifier, scale, activate = remove) { Text("Remove", color = Palette.danger) }"""
        val row = """@Composable fun Row(label: String, danger: Boolean = false, enabled: Boolean = true) { Text(label, color = if (danger) Palette.danger else Palette.text) }"""
        assertEquals(listOf("TextButton", "OutlinedButton", "TvAction", "Row"), listOf(label, colours, television, row).flatMap(::owners))
        val fine = """TextButton(remove, colors = dangerButtonColors()) { Text("Palette.danger") }
            if (failed) Text("Could not remove it.", color = Palette.danger)"""
        assertEquals(emptyList(), owners(fine))
    }

    private fun owners(source: String): List<String> {
        if ("Palette.danger" !in source) return emptyList()
        val code = maskedSource(source)
        val buttons = button.findAll(code).filter { call ->
            val end = closing(code, call.range.last)
            val content = lambda.matchAt(code, end + 1)?.let { closing(code, it.range.last) } ?: end
            ink.containsMatchIn(code.substring(call.range.last, content + 1))
        }
        val functions = function.findAll(code).filter { declared ->
            val end = closing(code, declared.range.last)
            val parameters = code.substring(declared.range.last, end)
            switchable.all { it.containsMatchIn(parameters) } && ink.containsMatchIn(bodyAfter(code, end + 1))
        }
        return (buttons + functions).map { it.groupValues[1] }.toList()
    }

    private fun bodyAfter(code: String, from: Int): String {
        val start = body.matchAt(code, from) ?: return ""
        val end = if (start.groupValues[1] == "{") closing(code, start.range.last) else code.indexOf("\n\n", from).takeIf { it >= 0 } ?: code.length
        return code.substring(from, end)
    }

    private fun closing(code: String, open: Int): Int {
        val opens = code[open]
        val closes = if (opens == '(') ')' else '}'
        var depth = 0
        for (index in open until code.length) {
            if (code[index] == opens) depth++
            if (code[index] == closes && --depth == 0) return index
        }
        return code.length - 1
    }
}
