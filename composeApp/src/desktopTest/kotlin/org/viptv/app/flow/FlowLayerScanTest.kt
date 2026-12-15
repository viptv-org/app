package org.viptv.app.flow

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlowLayerScanTest {
    private val layer = File("src/commonMain/kotlin/org/viptv/app/flow")

    private val forbidden = listOf(
        Regex("""^\s*import\s+androidx\.compose\.ui\.""", RegexOption.MULTILINE) to "imports androidx.compose.ui",
        Regex("""^\s*import\s+androidx\.compose\.foundation\.""", RegexOption.MULTILINE) to "imports androidx.compose.foundation",
        Regex("""^\s*import\s+org\.viptv\.app\.features\.""", RegexOption.MULTILINE) to "imports org.viptv.app.features",
        Regex("""\bApplicationController\b""") to "names ApplicationController",
        Regex("""\bmutable(Int|Long|Float|Double)?State(Of|ListOf|MapOf)\b""") to "holds Compose snapshot state",
        Regex("""\bGlobalScope\b""") to "uses GlobalScope",
        Regex("""\bwithFrame(Nanos|Millis)\b|\bframeDelay\(""") to "reads the frame clock",
    )
    private val delayCall = Regex("""(?<![A-Za-z0-9_])delay\(""")

    private fun violations(name: String, source: String): List<String> {
        val code = SourceScan.masked(source)
        val rules = forbidden.filter { (pattern, _) -> pattern.containsMatchIn(code) }.map { "$name ${it.second}" }
        val delays = if (name != "FlowClock.kt" && delayCall.containsMatchIn(code)) listOf("$name calls delay( outside FlowClock") else emptyList()
        return rules + delays
    }

    @Test fun theFlowLayerStaysFreeOfUiControllerAndHiddenTime() {
        val files = SourceScan.kotlinFiles(layer)
        assertTrue(files.isNotEmpty(), "run from the composeApp module: ${layer.absolutePath}")
        assertEquals(emptyList(), files.flatMap { violations(it.name, it.readText()) },
            "a flow takes time from FlowClock, state from StateFlow and its scope from its owner")
    }

    @Test fun theScanCatchesEachRule() {
        val source = """
            import androidx.compose.ui.Modifier
            import androidx.compose.foundation.layout.Box
            import org.viptv.app.features.player.PlayerScreen
            class Leak(val controller: ApplicationController) {
                val shown = mutableStateOf(false)
                suspend fun wait() { delay(10); withFrameNanos { it }; GlobalScope.toString() }
            }
        """.trimIndent()
        assertEquals(forbidden.size + 1, violations("Leak.kt", source).size)
        assertEquals(emptyList(), violations("Quiet.kt", "// delay(10) mutableStateOf\nval text = \"ApplicationController\""))
    }
}
