package org.viptv.app

import java.io.File
import kotlin.test.*

class ControllerRunScanTest {
    private val sources = File("src")
    private val bareRun = Regex("""(?<![\w.@])run\s*(?:\([^(){}]*\)\s*)?\{""")
    private val builder = Regex("""\b(?:launch|async)\b\s*(?:\((?:[^(){}]|\([^(){}]*\))*\)\s*)?$""")
    private val thrown = Regex("""(?<![\w.@])run\s*\{\s*throw\b""")

    @Test fun noCoroutineThrowsPastTheController() {
        val found = mainSources().flatMap { file ->
            val code = masked(file.readText())
            val inState = file.parentFile.name == "state"
            (thrown.findAll(code).map { it.range.first } +
                if (inState) bareRun.findAll(code).map { it.range.first }.filter { insideBuilder(code, it) } else emptySequence<Int>())
                .distinct().map { "${file.relativeTo(sources)}:${code.substring(0, it).count { char -> char == '\n' } + 1}" }
        }
        assertEquals(emptyList(), found, "inside launch { } a bare run { } is Kotlin's own, so what it throws ends the app: " +
            "call expireSession(…) for a session that ended, or this@function.run { } for a controller operation")
    }

    @Test fun theScanSeesTheControllerFunctionsThatLaunch() {
        assertTrue(mainSources().any { it.parentFile.name == "state" && "scope.launch {" in it.readText() }, "the controller's functions moved: follow them")
        for ((way, code) in mapOf(
            "a throw" to "scope.launch { try { load() } catch (e: Exception) { if (owns()) run { throw e } } }",
            "an operation" to "scope.launch(parent) { delay(wait)\n run { load() } }",
            "a lazy launch" to "val job = scope.launch(start = CoroutineStart.LAZY) { run(quiet = true) { load() } }",
            "an async" to "async { run { load() } }",
            "arguments on their own lines" to "scope.launch(\n    lane(),\n    CoroutineStart.LAZY,\n) {\n    run { load() }\n}",
        )) assertTrue(bareRun.findAll(code).any { insideBuilder(code, it.range.first) }, way)
        for ((way, code) in mapOf(
            "the controller's own run" to "fun ApplicationController.load() = run { fetch() }",
            "the controller named" to "scope.launch { this@load.run { fetch() } }",
            "a call after a launch" to "scope.launch(parent); quietly(parent) { run { fetch() } }",
            "a run after a launch" to "fun ApplicationController.load() { scope.launch { fetch() }; run { fetch() } }",
        )) assertFalse(bareRun.findAll(code).any { insideBuilder(code, it.range.first) }, way)
    }

    private fun mainSources(): List<File> {
        assertTrue(sources.isDirectory, "run from the composeApp module: ${File(".").absolutePath}")
        return sources.listFiles().orEmpty().filter { it.name.endsWith("Main") }
            .flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.toList() }.sorted()
    }

    private fun insideBuilder(code: String, at: Int): Boolean {
        var depth = 0
        for (index in at - 1 downTo 0) when (code[index]) {
            '}' -> depth++
            '{' -> if (depth > 0) depth-- else if (builder.containsMatchIn(code.substring((index - 200).coerceAtLeast(0), index))) return true
        }
        return false
    }

    private fun masked(source: String): String =
        Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])+'|//[^\\n]*|/\\*[\\s\\S]*?\\*/").replace(source) { match ->
            match.value.map { if (it == '\n') it else ' ' }.joinToString("")
        }
}
