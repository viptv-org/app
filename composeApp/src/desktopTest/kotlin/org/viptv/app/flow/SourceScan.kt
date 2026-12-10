package org.viptv.app.flow

import java.io.File

internal object SourceScan {
    fun kotlinFiles(dir: File): List<File> =
        if (!dir.isDirectory) emptyList() else dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()

    fun matching(code: String, open: Int): Int {
        val close = when (code[open]) { '(' -> ')'; '{' -> '}'; else -> return open }
        var depth = 0
        for (index in open until code.length) {
            if (code[index] == code[open]) depth++
            else if (code[index] == close && --depth == 0) return index
        }
        return code.length - 1
    }

    fun nextBracket(code: String, from: Int): Int? {
        var at = from
        while (at < code.length && code[at].isWhitespace()) at++
        return at.takeIf { it < code.length && (code[it] == '(' || code[it] == '{') }
    }

    fun masked(source: String): String {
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
