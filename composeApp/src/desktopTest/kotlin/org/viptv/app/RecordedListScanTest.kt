package org.viptv.app

import java.io.File
import kotlin.test.*

class RecordedListScanTest {
    private val roots = listOf(File("src/desktopTest/kotlin"), File("src/androidHostTest/kotlin"))
    private val typeArguments = """<(?:[^<>]|<(?:[^<>]|<[^<>]*>)*>)*>"""
    private val plainList = Regex(
        """(?:val|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*(?:MutableList|ArrayList)[^=\n]*)?=\s*""" +
            """(?:mutableListOf|arrayListOf|ArrayList)\s*$typeArguments?\s*\(""")
    private val overrideFunction = Regex("""\boverride\s+(?:suspend\s+)?fun\b""")
    private val expressionBody = Regex("""\)\s*(?::\s*[^=\n]+)?=""")
    private val synchronizedList = Regex("Collections" + """\.synchronized""" + """(?:List|Set)\s*\(""")

    @Test fun noTestProtectsItsRecorderWithCollectionsSynchronized() {
        assertTrue(roots.all { it.isDirectory }, "run from the composeApp module: ${File(".").absolutePath}")
        val offenders = sources().flatMap { file ->
            masked(file.readText()).let { code ->
                synchronizedList.findAll(code).map { "${file.name}: ${it.value}" }.toList()
            }
        }
        assertEquals(emptyList(), offenders,
            "Collections.synchronizedList guards writes but not iteration; record in RecordedList<…>")
    }

    @Test fun everyCallbackRecorderIsSafeToReadWhileItAppends() {
        assertTrue(roots.all { it.isDirectory }, "run from the composeApp module: ${File(".").absolutePath}")
        val offenders = sources().flatMap { file ->
            val code = masked(file.readText())
            val declared = plainList.findAll(code).map { it.groupValues[1] }.toSet()
            if (declared.isEmpty()) return@flatMap emptyList()
            callbackBodies(code).flatMap { body ->
                declared.filter { name -> appends(body, name) }.map { name -> "${file.name}: $name" }
            }
        }.distinct()
        assertEquals(emptyList(), offenders,
            "a callback on another thread can append while the test iterates; record in RecordedList<…>")
    }

    private fun sources(): List<File> = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private fun callbackBodies(code: String): List<String> = overrideFunction.findAll(code).mapNotNull { function ->
        val open = code.indexOf('{', function.range.last)
        if (open < 0) return@mapNotNull null
        val head = code.substring(function.range.first, open)
        if (expressionBody.containsMatchIn(head) || head.split("fun").size > 2) return@mapNotNull null
        code.substring(open, matching(code, open) + 1)
    }.toList()

    private fun appends(body: String, name: String): Boolean =
        Regex("""(?<![A-Za-z0-9_.])${Regex.escape(name)}\s*\+=""").containsMatchIn(body) ||
            Regex("""(?<![A-Za-z0-9_.])${Regex.escape(name)}\.(?:add|addAll)\s*\(""").containsMatchIn(body)

    private fun matching(code: String, open: Int): Int {
        val close = when (code[open]) { '(' -> ')'; '{' -> '}'; '[' -> ']'; else -> return open }
        var depth = 0
        for (index in open until code.length) {
            if (code[index] == code[open]) depth++
            else if (code[index] == close && --depth == 0) return index
        }
        return code.length - 1
    }

    private fun masked(source: String): String {
        val code = source.toCharArray()
        fun blank(from: Int, to: Int) { for (at in from until to) if (code[at] != '\n') code[at] = ' ' }
        var at = 0
        while (at < source.length) {
            if (source.startsWith("//", at)) {
                val end = source.indexOf('\n', at).let { if (it < 0) source.length else it }
                blank(at, end); at = end
            } else if (source.startsWith("/*", at)) {
                val end = source.indexOf("*/", at).let { if (it < 0) source.length else it + 2 }
                blank(at, end); at = end
            } else if (source.startsWith("\"\"\"", at)) {
                val end = source.indexOf("\"\"\"", at + 3).let { if (it < 0) source.length else it + 3 }
                blank(at, end); at = end
            } else if (source[at] == '"' || source[at] == '\'') {
                val quote = source[at]
                var end = at + 1
                while (end < source.length && source[end] != quote) end += if (source[end] == '\\') 2 else 1
                blank(at, (end + 1).coerceAtMost(source.length)); at = end + 1
            } else at++
        }
        return String(code)
    }
}