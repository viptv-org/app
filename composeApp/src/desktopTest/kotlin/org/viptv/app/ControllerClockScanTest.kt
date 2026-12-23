package org.viptv.app

import java.io.File
import kotlin.test.*

class ControllerClockScanTest {
    private val roots = listOf(File("src/desktopTest/kotlin"), File("src/androidHostTest/kotlin"))
    private val threads = """\bDispatchers\.(?:Default|Unconfined|IO)\b"""
    private val scopeOnThreads = Regex("""\bCoroutineScope\s*\(""")
    private val blockOnThreads = Regex("""\b(?:runBlocking|withContext)\s*(?:<[^>]*>)?\s*\(\s*(?:[\w.]*\.)?$threads[^)]*\)\s*\{""")
    private val collectorOnly = Regex("""^\s*\.(?:launch|async)\b""")
    private val name = Regex("""\b(?:val|var)\s+(\w+)\s*(?::\s*(?:[\w.]*\.)?CoroutineScope\s*)?(?:=|by\s+lazy\s*\{)\s*(?:[\w.]*\.)?$""")
    private val callee = Regex("""([A-Za-z_]\w*)\s*(?:<[^<>]*>)?\s*$""")
    private val declaration = Regex("""\b(?:class|fun)\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""")
    private val controller = Regex("""(?<![\w:])(?<!: )ApplicationController\s*\(""")
    private val fixtureDefault = Regex("""\bfixture\.(?:scope\b|controller\s*(?:\(\s*\)|\{))""")

    @Test fun everyTestRunsTheControllerOnOneClock() {
        assertEquals(emptyList(), (onThreads().map { it.nameWithoutExtension } - notOnTheControllerClock).sorted(),
            "no client runs the controller on several threads: give it ControllerClock().scope, or LocalSetupFixture's own scope")
    }

    @Test fun everyClassOnTheListStillNeedsIt() {
        val waiting = (onThreads() + sources().filter { "LocalSetupFixture(" in it.readText() && fixtureDefault.containsMatchIn(it.readText()) })
            .map { it.nameWithoutExtension }.toSet()
        assertEquals(emptyList(), notOnTheControllerClock.filter { it !in waiting }, "take the classes that left the thread pool off the list")
        assertEquals(notOnTheControllerClock.sorted(), notOnTheControllerClock.toList(), "keep the list sorted")
    }

    @Test fun theScanSeesEveryWayIntoTheController() {
        val pool = "CoroutineScope(SupervisorJob() + Dispatchers.Default)"
        for ((way, code) in mapOf(
            "straight in" to "val c = ApplicationController($pool, store)",
            "on Unconfined" to "val c = ApplicationController(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), store)",
            "through a name" to "private val scope: CoroutineScope = $pool\nval c = ApplicationController(\n    scope, store)",
            "through a named argument" to "val lane = $pool\nval c = ApplicationController(sessionStore = store, scope = lane)",
            "through the fixture" to "val lane = $pool\nval c = fixture.controller(lane) { device }",
            "through the file's own class" to "class Home(scope: CoroutineScope) { val c = ApplicationController(scope, store) }\nval home = Home($pool)",
            "as the block's own scope" to "runBlocking(Dispatchers.Default) { val c = ApplicationController(this, store) }",
        )) assertTrue(reachesController(code), way)
        for ((way, code) in mapOf(
            "a clock" to "val c = ApplicationController(ControllerClock().scope, store)",
            "a collector" to "val c = ApplicationController(clock.scope, store)\nCoroutineScope(Dispatchers.Unconfined).launch { c.state.collect { } }",
            "another object's scope" to "val c = ApplicationController(clock.scope, store)\nval scope = $pool\nval updater = AppUpdater(scope)",
            "a comment" to "// ApplicationController($pool)\nval c = ApplicationController(clock.scope, store)",
        )) assertFalse(reachesController(code), way)
    }

    private fun onThreads() = sources().filter { reachesController(it.readText()) }

    private fun sources(): List<File> {
        assertTrue(roots.all { it.isDirectory }, "run from the composeApp module: ${File(".").absolutePath}")
        return roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" && it.name != "ControllerClockScanTest.kt" }.toList() }
    }

    private fun reachesController(source: String): Boolean {
        val code = masked(source)
        val builds = controller.containsMatchIn(code)
        val takers = setOf("ApplicationController", "controller") +
            if (builds) declaration.findAll(code).map { it.groupValues[1] }.toSet() else emptySet()
        if (blockOnThreads.findAll(code).any { block ->
                Regex("""ApplicationController\s*\(\s*this\b""").containsMatchIn(code.substring(block.range.last, matching(code, block.range.last))) }) return true
        return scopeOnThreads.findAll(code).any { scope ->
            val end = matching(code, scope.range.last)
            if (!Regex(threads).containsMatchIn(code.substring(scope.range.first, end)) || collectorOnly.containsMatchIn(code.substring(end + 1))) return@any false
            val named = name.find(code.substring(0, scope.range.first))?.groupValues?.get(1) ?: return@any takes(code, scope.range.first, takers)
            Regex("""(?<![\w.])$named\b(?!\s*[.(:]|\s*=[^=])""").findAll(code).any { takes(code, it.range.first, takers) }
        }
    }

    private fun takes(code: String, argument: Int, takers: Set<String>): Boolean {
        var depth = 0
        for (index in argument - 1 downTo 0) when (code[index]) {
            ')' -> depth++
            '(' -> if (depth-- == 0) return callee.find(code.substring(0, index))?.groupValues?.get(1) in takers
            '{', '}', ';' -> if (depth == 0) return false
        }
        return false
    }

    private fun matching(code: String, open: Int): Int {
        val close = if (code[open] == '(') ')' else '}'
        var depth = 0
        for (index in open until code.length) {
            if (code[index] == code[open]) depth++
            else if (code[index] == close && --depth == 0) return index
        }
        return code.length - 1
    }

    private fun masked(source: String): String =
        Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'|//[^\\n]*|/\\*[\\s\\S]*?\\*/").replace(source) { " ".repeat(it.value.length) }
}
