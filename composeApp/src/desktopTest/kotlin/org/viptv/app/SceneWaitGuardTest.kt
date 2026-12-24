package org.viptv.app

import java.io.File
import org.junit.Rule
import kotlin.test.*

class SceneWaitGuardTest {
    @get:Rule val uiThread = UiThreadRule()

    private val root = File("src/desktopTest/kotlin")
    private val hostRoots = listOf(root, File("src/androidHostTest/kotlin"))
    private val sleep = Regex("""(?:^|[;{])\s*(?:delay|Thread\.sleep)\(([\d_]+)L?\)""")
    private val fakeLatency = Regex("""MockEngine|createContext|= \{""")
    private val framesAfterCondition = Regex("""if \(\w+\(\)\)\s*\{\s*\w+\(\d+\)\s*;?\s*return""")
    private val pollLoop = Regex("""withTimeout\([^)]*\)\s*\{\s*while\s*\(""")
    private val literalTimeout = Regex("""withTimeout(?:OrNull)?\(\s*([\d_]+)L?\s*\)""")
    private val literalDeadline = Regex("""nanoTime\(\) \+ ([\d_]+)L?""")
    private val provesAbsence = Regex("""assertFailsWith|assertNull\(withTimeoutOrNull""")

    private fun sources(roots: List<File> = listOf(root)): List<File> {
        assertTrue(roots.all { it.isDirectory }, "run from composeApp: ${File(".").absolutePath}")
        return roots.asSequence().flatMap { it.walkTopDown() }
            .filter { it.extension == "kt" && it.name != "SceneWaitGuardTest.kt" && it.name != SceneHelperFile }.toList()
    }

    private fun offenders(files: List<File> = sources(), rule: (text: String, line: String) -> Boolean): List<String> =
        files.flatMap { file ->
            val text = file.readText()
            text.lines().mapIndexedNotNull { index, line -> "${file.path}:${index + 1}: ${line.trim()}".takeIf { rule(text, line) } }
        }.sorted()

    @Test fun sceneTestsWaitForWhatTheyAssertInsteadOfSleeping() {
        val sceneFiles = sources().filter { buildsScene(it.readText()) }
        val found = offenders(sceneFiles) { _, line ->
            !fakeLatency.containsMatchIn(line) &&
                sleep.findAll(line).any { it.groupValues[1].replace("_", "").toLong() >= 10 }
        }
        assertEquals(emptyList(), found, "Wait with scene.awaitRender/renderUntil on the condition the test asserts; " +
            "renderFor only holds a scene to prove something does not happen")
    }

    @Test fun waitHelpersReturnAsSoonAsTheirConditionHolds() {
        val found = offenders { _, line -> framesAfterCondition.containsMatchIn(line) }
        assertEquals(emptyList(), found, "Fixed frames after a condition race what renders next; wait for the visible state itself")
    }

    @Test fun waitsNeverUndercutTheSharedDeadline() {
        val limit = WAIT_TIMEOUT.inWholeMilliseconds
        val found = offenders(sources(hostRoots)) { _, line ->
            !provesAbsence.containsMatchIn(line) && (
                literalTimeout.findAll(line).any { it.groupValues[1].replace("_", "").toLong() < limit } ||
                    literalDeadline.findAll(line).any { it.groupValues[1].replace("_", "").toLong() / 1_000_000 in 1_000 until limit })
        }
        assertEquals(emptyList(), found, "A busy CI runner stalls for seconds: wait with WAIT_TIMEOUT, and assert a latency " +
            "claim on the measured time")
    }

    @Test fun pollingGoesThroughTheSharedDeadline() {
        val found = offenders(sources(hostRoots)) { _, line -> pollLoop.containsMatchIn(line) }
        assertEquals(emptyList(), found, "Poll with awaitState so every wait shares WAIT_TIMEOUT")
    }

    private fun clickHelpersThatDoNotWait(): List<String> {
        val files = root.walkTopDown().filter {
            it.extension == "kt" && it.name != "SceneWaitGuardTest.kt" && it.name != "RenderUntil.kt" && it.name != SceneHelperFile
        }
        return files.toList().flatMap { file ->
            val text = file.readText()
            val found = mutableListOf<String>()
            for (match in Regex("""\bfun\s+(?:<[^>]+>\s*)?(\w+)\s*\(""").findAll(text)) {
                val name = match.groupValues[1]
                if (!name.contains("click", ignoreCase = true) && !name.contains("tap", ignoreCase = true)) continue
                if (text.substring(maxOf(0, match.range.first - 160), match.range.first).contains("@Test")) continue
                val open = text.indexOf('(', match.range.first)
                var depth = 0
                var close = open
                while (close < text.length) {
                    if (text[close] == '(') depth++
                    if (text[close] == ')') { depth--; if (depth == 0) break }
                    close++
                }
                val params = text.substring(open + 1, close)
                if (Regex(""":\s*SemanticsNode\??\b""").containsMatchIn(params)) continue
                var brace = close + 1
                while (brace < text.length && text[brace] != '{' && text[brace] != '=' && text[brace] != '\n') brace++
                val body = if (brace < text.length && text[brace] == '{') {
                    var d = 1
                    var end = brace + 1
                    while (end < text.length && d > 0) {
                        if (text[end] == '{') d++
                        if (text[end] == '}') d--
                        end++
                    }
                    text.substring(brace, end)
                } else {
                    val end = text.indexOf('\n', close)
                    text.substring(close + 1, if (end == -1) text.length else end)
                }
                if ("OnClick" !in body) continue
                if (".invoke(" !in body && "sendPointerEvent" !in body) continue
                if ("clickWhenReady(" in body) continue
                val line = text.count { it == '\n' } - text.substring(match.range.first).count { it == '\n' } + 1
                found += "${file.path}:$line: $name"
            }
            found
        }.sorted()
    }

    @Test fun clickHelpersWaitForTheirTarget() {
        val found = clickHelpersThatDoNotWait()
        assertEquals(emptyList(), found,
            "A click helper must wait for its target with clickWhenReady; a single lookup fails before the frame composes it")
    }
}
