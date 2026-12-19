package org.viptv.app

import java.io.File
import org.junit.Rule
import kotlin.test.*

class SceneWaitGuardTest {
    @get:Rule val uiThread = UiThreadRule()

    private val root = File("src/desktopTest/kotlin")
    private val sleep = Regex("""(?:^|[;{])\s*(?:delay|Thread\.sleep)\(([\d_]+)L?\)""")
    private val fakeLatency = Regex("""MockEngine|createContext|= \{""")
    private val framesAfterCondition = Regex("""if \(\w+\(\)\)\s*\{\s*\w+\(\d+\)\s*;?\s*return""")
    private val pollLoop = Regex("""withTimeout\([^)]*\)\s*\{\s*while\s*\(""")
    private val literalTimeout = Regex("""withTimeout(?:OrNull)?\(\s*([\d_]+)L?\s*\)""")
    private val literalDeadline = Regex("""nanoTime\(\) \+ ([\d_]+)L?""")
    private val provesAbsence = Regex("""assertFailsWith|assertNull\(withTimeoutOrNull""")

    private fun offenders(rule: (text: String, line: String) -> Boolean): List<String> {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        return root.walkTopDown().filter { it.extension == "kt" && it.name != "SceneWaitGuardTest.kt" }.flatMap { file ->
            val text = file.readText()
            text.lines().mapIndexedNotNull { index, line -> "${file.path}:${index + 1}: ${line.trim()}".takeIf { rule(text, line) } }
        }.sorted().toList()
    }

    @Test fun sceneTestsWaitForWhatTheyAssertInsteadOfSleeping() {
        val found = offenders { text, line ->
            ("ImageComposeScene" + "(") in text && !fakeLatency.containsMatchIn(line) &&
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
        val found = offenders { _, line ->
            !provesAbsence.containsMatchIn(line) && (
                literalTimeout.findAll(line).any { it.groupValues[1].replace("_", "").toLong() < limit } ||
                    literalDeadline.findAll(line).any { it.groupValues[1].replace("_", "").toLong() / 1_000_000 in 1_000 until limit })
        }
        assertEquals(emptyList(), found, "A busy CI runner stalls for seconds: wait with WAIT_TIMEOUT, and assert a latency " +
            "claim on the measured time")
    }

    @Test fun pollingGoesThroughTheSharedDeadline() {
        val found = offenders { _, line -> pollLoop.containsMatchIn(line) }
        assertEquals(emptyList(), found, "Poll with awaitState so every wait shares WAIT_TIMEOUT")
    }
}
