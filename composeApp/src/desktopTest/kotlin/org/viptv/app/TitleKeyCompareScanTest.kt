package org.viptv.app

import java.io.File
import kotlin.test.*

class TitleKeyCompareScanTest {
    private val state = File("src/commonMain/kotlin/org/viptv/app/state")
    private val lookupKey = Regex("""sourceTitle.*cardLookupKey|cardLookupKey.*sourceTitle""")
    private val identityCompare = Regex("""sourceTitle\?\.(identity|metadata_origin|provider_id|parent_identity)\s*[!=]=""")

    @Test fun noTitleCheckComparesTheLookupKeyOrIdentity() {
        assertTrue(state.isDirectory, "run from the composeApp module: ${File(".").absolutePath}")
        val offenders = state.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
            file.readLines().withIndex().filter { (_, line) -> lookupKey.containsMatchIn(line) || identityCompare.containsMatchIn(line) }
                .map { (index, line) -> "${file.name}:${index + 1}: ${line.trim()}" }
        }.toList()
        assertEquals(emptyList(), offenders, "check the viewer's title with sameTitle(...) / viewerMovedOn(...)")
    }
}
