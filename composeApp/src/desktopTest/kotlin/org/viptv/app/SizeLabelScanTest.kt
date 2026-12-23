package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SizeLabelScanTest {
    private val root = File("src/commonMain/kotlin")
    private val allowed = "/format/ByteSize.kt"
    private val literal = Regex("\"\"\"(?:[^\"]|\"(?!\"\"))*\"\"\"|\"(?:[^\"\\\\]|\\\\.)*\"")
    private val unitEnding = Regex("""\s[KMG]B$""")
    private val rawBinary = Regex("""1_?048_?576|1_?073_?741_?824""")

    @Test fun oneSizeFormatterForTheWholeApp() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val files = root.walkTopDown().filter { it.extension == "kt" && "/preview/" !in it.path }.toList()
        val offenders = files.filter { file ->
            val name = file.path.replace('\\', '/').substringAfter("commonMain/kotlin/")
            if (name.endsWith(allowed)) false
            else {
                val text = file.readText()
                literal.findAll(text).any { unitEnding.containsMatchIn(it.value.removeSurrounding("\"").removeSuffix("\"").removePrefix("\"\"\"")) } ||
                    rawBinary.containsMatchIn(text)
            }
        }.map { it.path }
        assertEquals(emptyList(), offenders, "format bytes with org.viptv.app.format.sizeLabel instead of a second formatter")
        val shared = files.first { it.path.replace('\\', '/').endsWith(allowed) }
        assertTrue(literal.findAll(shared.readText()).any { unitEnding.containsMatchIn(it.value.removeSurrounding("\"").removeSuffix("\"")) },
            "the scan missed the shared formatter")
    }
}
