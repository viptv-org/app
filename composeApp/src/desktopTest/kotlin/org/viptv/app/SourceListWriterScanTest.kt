package org.viptv.app

import java.io.File
import kotlin.test.*

class SourceListWriterScanTest {
    private val state = File("src/commonMain/kotlin/org/viptv/app/state")
    private val write = Regex("""(?<!val )(?<![\w.])(sources|sourceGroups|sourceProducers|torrentOnlySources|sourceListOwner)\s*=(?!=)""")

    @Test fun onlyTheSourceListRuleWritesTheList() {
        assertTrue(state.isDirectory, "run from the composeApp module: ${File(".").absolutePath}")
        val writers = state.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "SourceList.kt" }.flatMap { file ->
            file.readLines().withIndex().filter { (_, line) -> write.containsMatchIn(line) }
                .map { (index, line) -> "${file.name}:${index + 1}: ${line.trim()}" }
        }.toList()
        assertEquals(emptyList(), writers, "write the source list with withSourceList(card, …) or withoutSourceList(), so it keeps the title it belongs to")
    }
}
