package org.viptv.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.viptv.app.components.dangerConfirmDisabledInk
import org.viptv.app.theme.Palette
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DangerConfirmScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app")
    private val destructiveLabel = Regex("\"(?:\\\\.|[^\"\\\\])*(?:Delete|Remove|Clear)[^\"]*\"")
    private val shared = Regex("""\bDangerConfirmButton\s*\(""")
    private val declaration = Regex("""\bfun\s+\z""")

    @Test fun everyDestructiveInputDialogUsesTheSharedConfirmButton() {
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val found = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.forEach { file ->
            val source = file.readText()
            val masked = mask(source)
            val code = maskComments(source)
            var index = masked.indexOf("InputAlertDialog(")
            while (index >= 0) {
                if (!declaration.containsMatchIn(masked.substring(maxOf(0, index - 16), index))) {
                    val open = index + "InputAlertDialog".length
                    val close = matching(masked, open)
                    val block = confirmButtonBlock(masked, code, open, close)
                    if (block != null && !shared.containsMatchIn(block.masked) && destructiveLabel.containsMatchIn(block.code)) {
                        val line = source.substring(0, index).count { it == '\n' } + 1
                        found += "${file.relativeTo(root).invariantSeparatorsPath}:$line"
                    }
                }
                index = masked.indexOf("InputAlertDialog(", index + 1)
            }
        }
        assertTrue(found.isEmpty(), found.joinToString("\n", prefix = "Destructive InputAlertDialog buttons must use DangerConfirmButton:\n"))
    }

    @Test fun theScanCatchesALiteralDestructiveLabel() {
        val bad = """InputAlertDialog(onDismissRequest = {}, title = { Text("Delete profile?") }, text = { Text("gone") },
            confirmButton = { TextButton(onClick = {}) { Text("Delete") } })"""
        assertTrue(flagged(bad), "a Delete button without DangerConfirmButton is flagged")
        val good = """InputAlertDialog(onDismissRequest = {}, title = { Text("Delete profile?") },
            confirmButton = { DangerConfirmButton("Delete", onClick = {}) })"""
        assertFalse(flagged(good), "a Delete button through DangerConfirmButton passes")
        val fromConstant = """InputAlertDialog(onDismissRequest = {}, confirmButton = { TextButton({}) { Text(label) } })"""
        assertFalse(flagged(fromConstant), "a label held in a variable is not judged by this scan")
    }

    @Test fun disabledConfirmButtonStaysReadable() {
        val ink = dangerConfirmDisabledInk
        for (background in listOf(Palette.surface, Palette.dialog, Palette.background)) {
            val contrast = contrast(blend(ink, background), background)
            assertTrue(contrast >= 4.5, "disabled danger confirm ink reads at $contrast:1 on $background")
        }
    }

    private data class Block(val masked: String, val code: String)

    private fun flagged(source: String): Boolean {
        val masked = mask(source)
        val code = maskComments(source)
        val open = masked.indexOf("InputAlertDialog(") + "InputAlertDialog".length
        val close = matching(masked, open)
        val block = confirmButtonBlock(masked, code, open, close) ?: return false
        return !shared.containsMatchIn(block.masked) && destructiveLabel.containsMatchIn(block.code)
    }

    private fun confirmButtonBlock(masked: String, code: String, open: Int, close: Int): Block? {
        val key = Regex("""\bconfirmButton\s*=""")
        val found = key.find(masked, open + 1) ?: return null
        if (found.range.first >= close) return null
        var start = found.range.last + 1
        while (start < close && masked[start].isWhitespace()) start++
        if (start >= close) return null
        val end = if (masked[start] == '{') matchingBrace(masked, start) else nextTopLevelComma(masked, start, close)
        if (end <= start) return null
        val from = if (masked[start] == '{') start + 1 else start
        val to = min(end, code.length)
        return Block(masked.substring(from, to), code.substring(from, to))
    }

    private fun nextTopLevelComma(masked: String, start: Int, close: Int): Int {
        var depth = 0
        for (i in start until close) {
            when (masked[i]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> depth--
                ',' -> if (depth == 0) return i
            }
        }
        return close
    }

    private fun matching(masked: String, open: Int): Int {
        var depth = 0
        for (i in open until masked.length) {
            when (masked[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return i
            }
        }
        return masked.length - 1
    }

    private fun matchingBrace(masked: String, open: Int): Int {
        var depth = 0
        for (i in open until masked.length) {
            when (masked[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return masked.length - 1
    }

    private fun mask(source: String): String {
        val out = StringBuilder(source)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            when {
                c == '"' -> {
                    val end = if (source.startsWith("\"\"\"", i)) source.indexOf("\"\"\"", i + 3).let { if (it < 0) source.length else it + 3 }
                    else stringEnd(source, i)
                    for (j in i until end) if (out[j] != '\n') out[j] = ' '
                    i = end
                }
                c == '\'' -> {
                    val end = charEnd(source, i)
                    for (j in i until end) if (out[j] != '\n') out[j] = ' '
                    i = end
                }
                source.startsWith("//", i) -> {
                    val end = source.indexOf('\n', i).let { if (it < 0) source.length else it }
                    for (j in i until end) out[j] = ' '
                    i = end
                }
                source.startsWith("/*", i) -> {
                    val end = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
                    for (j in i until end) if (out[j] != '\n') out[j] = ' '
                    i = end
                }
                else -> i++
            }
        }
        return out.toString()
    }

    private fun maskComments(source: String): String {
        val out = StringBuilder(source)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            when {
                c == '"' -> i = if (source.startsWith("\"\"\"", i)) source.indexOf("\"\"\"", i + 3).let { if (it < 0) source.length else it + 3 }
                else stringEnd(source, i)
                c == '\'' -> i = charEnd(source, i)
                source.startsWith("//", i) -> {
                    val end = source.indexOf('\n', i).let { if (it < 0) source.length else it }
                    for (j in i until end) out[j] = ' '
                    i = end
                }
                source.startsWith("/*", i) -> {
                    val end = source.indexOf("*/", i + 2).let { if (it < 0) source.length else it + 2 }
                    for (j in i until end) if (out[j] != '\n') out[j] = ' '
                    i = end
                }
                else -> i++
            }
        }
        return out.toString()
    }

    private fun stringEnd(source: String, start: Int): Int {
        var i = start + 1
        while (i < source.length) {
            when {
                source[i] == '\\' -> i += 2
                source[i] == '"' -> return i + 1
                else -> i++
            }
        }
        return source.length
    }

    private fun charEnd(source: String, start: Int): Int {
        var i = start + 1
        while (i < source.length) {
            when {
                source[i] == '\\' -> i += 2
                source[i] == '\'' -> return i + 1
                else -> i++
            }
        }
        return source.length
    }

    private fun blend(ink: Color, background: Color): Color = Color(
        red = ink.red * ink.alpha + background.red * (1 - ink.alpha),
        green = ink.green * ink.alpha + background.green * (1 - ink.alpha),
        blue = ink.blue * ink.alpha + background.blue * (1 - ink.alpha),
        alpha = 1f,
    )

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}
