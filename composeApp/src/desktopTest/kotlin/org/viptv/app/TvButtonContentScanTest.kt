package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TvButtonContentScanTest {
    private val button = Regex("""(?<!fun )\bTvAction\(""")
    private val spansItsColumn = Regex("""\bfillMaxWidth\(\)|\.weight\(|\.width\(\d""")
    private val sizedByTheCaller = Regex("""^\(\s*modifier\b""")

    @Test fun onlyARowThatSpansItsColumnStartsItsContentAtTheLeft() {
        val rows = File("src/commonMain/kotlin").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val source = maskedSource(file.readText())
            button.findAll(source).map { call -> file.name to arguments(source, call.range.last) }
        }.filter { (_, arguments) -> "Arrangement.Start" in arguments }.toList()
        assertTrue(rows.size >= 20, "only ${rows.size} TV rows start their content at the left")
        val narrow = rows.filterNot { (_, arguments) -> spansItsColumn.containsMatchIn(arguments) || sizedByTheCaller.containsMatchIn(arguments) }
            .map { (file, arguments) -> "$file: ${arguments.replace(Regex("\\s+"), " ").take(120)}" }
        assertEquals(emptyList(), narrow, "a button that can be wider than its content centres it: leave out Arrangement.Start")
    }

    private fun arguments(source: String, open: Int): String {
        var depth = 0
        for (index in open until source.length) {
            if (source[index] == '(') depth++
            if (source[index] == ')' && --depth == 0) return source.substring(open, index + 1)
        }
        return source.substring(open)
    }
}
