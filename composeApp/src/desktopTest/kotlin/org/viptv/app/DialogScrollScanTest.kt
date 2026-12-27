package org.viptv.app

import java.io.File
import kotlin.test.*

class DialogScrollScanTest {
    private val root = File("src")
    private val call = Regex("""(?<!fun )\bInputAlertDialog\s*\(""")
    private val scrolls = Regex("""\bverticalScroll\s*\(|\bLazy(?:Column|VerticalGrid|VerticalStaggeredGrid)\b""")
    private val stated = Regex("""\btextScrolls\s*=""")

    private fun dialogs(source: String): List<Pair<Int, String>> {
        val code = maskedSource(source)
        return call.findAll(code).map { match ->
            var depth = 0
            val end = (match.range.last until code.length).first { index ->
                when (code[index]) { '(' -> depth++; ')' -> depth-- }
                depth == 0
            }
            code.take(match.range.first).count { it == '\n' } + 1 to code.substring(match.range.last, end)
        }.toList()
    }

    private fun silent(source: String) = dialogs(source).filter { (_, call) -> scrolls.containsMatchIn(call) && !stated.containsMatchIn(call) }.map { it.first }

    @Test fun aDialogWithAScrollerInItsTextStatesWhetherTheTextScrolls() {
        val files = root.listFiles().orEmpty().filter { it.isDirectory && it.name.endsWith("Main") }
            .flatMap { set -> set.walkTopDown().filter { it.isFile && it.extension == "kt" } }
        assertTrue(files.sumOf { dialogs(it.readText()).size } > 20, "run from the composeApp module: ${root.absolutePath}")
        val found = files.flatMap { file -> silent(file.readText()).map { "${file.invariantSeparatorsPath}:$it" } }.sorted()
        assertEquals(emptyList(), found,
            "InputAlertDialog scrolls its text: pass textScrolls = true when the text scrolls by itself, or textScrolls = false when only a part of it does")
    }

    @Test fun theScanCatchesAScrollerThatIsNotStated() = assertEquals(listOf(1, 2), silent("""
        InputAlertDialog(close, text = { Column(Modifier.verticalScroll(rememberScrollState())) { } }, confirmButton = { })
        InputAlertDialog(close, text = { LazyColumn { items(rows) { Text(it) } } }, confirmButton = { })
        InputAlertDialog(close, textScrolls = true, text = { Column(Modifier.verticalScroll(rememberScrollState())) { } }, confirmButton = { })
        InputAlertDialog(close, textScrolls = false, text = { Column { Preview(); LazyColumn { } } }, confirmButton = { })
        InputAlertDialog(close, text = { Text("verticalScroll(") }, confirmButton = { })
        Column(Modifier.verticalScroll(rememberScrollState())) { InputAlertDialog(close, text = { Text(name) }, confirmButton = { }) }
    """.trimIndent()))
}
