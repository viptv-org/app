package org.viptv.app

import java.io.File
import kotlin.test.*

class LocalFunctionReferenceScanTest {
    private val roots = File("src").listFiles { folder -> folder.name.endsWith("Main") }.orEmpty().sorted()

    @Test fun noComposableHandsOnAReferenceToALocalFunction() {
        assertTrue(roots.map { it.name }.containsAll(listOf("commonMain", "androidMain", "wasmJsMain")), "run from composeApp: ${File(".").absolutePath}")
        val found = roots.flatMap { root -> root.walkTopDown().filter { it.extension == "kt" }.sorted() }
            .flatMap { file -> handedOn(file.readText()).map { "${file.name}: $it" } }
        assertEquals(emptyList(), found,
            "two references to one local function are equal whatever values they carry, so the control that gets one keeps the first values: pass { submit() }")
    }

    @Test fun theScanSeesEveryWayAReferenceIsHandedOn() {
        for ((way, call) in mapOf(
            "as an argument" to "Bar(position, ::seek)",
            "as a named argument" to "Bar(seek = ::seek)",
            "to remembered state" to "val latest by rememberUpdatedState(::seek)",
            "behind a condition" to "Bar(if (enabled) ::seek else null)",
            "on a line of its own" to "Bar(\n        ::seek,\n    )",
        )) assertEquals(listOf("::seek"), handedOn(player(call)), way)
        for ((way, call) in mapOf(
            "as a lambda" to "Bar(position, { seek(it) })",
            "called at once" to "target?.let(::seek)",
            "collected" to "LaunchedEffect(key) { targets.collect(::seek) }",
            "of an object" to "Bar(position, controller::seek)",
            "of a function outside" to "Bar(position, ::seekTo)",
            "in a comment" to "Bar(position) // ::seek",
        )) assertEquals(emptyList(), handedOn(player(call)), way)
        for ((way, before) in mapOf(
            "after a one-line function" to "fun half(whole: Int) = whole / 2\n\n",
            "after a class" to "class Commands {\n    fun send(to: Long) {}\n}\n\n",
            "with a second annotation" to "@OptIn(ExperimentalFoundationApi::class)\n",
        )) assertEquals(listOf("::seek"), handedOn(before + player("Bar(position, ::seek)")), way)
        for ((way, source) in mapOf(
            "outside a composable" to "fun open(commands: Commands) {\n    fun seek(to: Long) { commands.send(to) }\n    commands.each(::seek)\n}\n",
            "to a member" to "class Seeking {\n    fun seek(to: Long) {}\n    @Composable fun Bar() { Timeline(::seek) }\n}\n",
        )) assertEquals(emptyList(), handedOn(source), way)
    }

    private fun player(call: String) = "@Composable\nfun Player(commands: Commands) {\n    fun seek(to: Long) { commands.send(to) }\n    $call\n}\n"

    private fun handedOn(source: String): List<String> = composables(maskedSource(source)).flatMap { function ->
        val local = localFunction.findAll(function).map { it.groupValues[1] }.toSet()
        reference.findAll(function).filter { it.groupValues[1] in local && !calledAtOnce.containsMatchIn(function.substring(0, it.range.first)) }
            .map { it.value }
    }

    private fun composables(source: String): List<String> = source.split(closingLine).mapNotNull { piece ->
        val last = declaration.findAll(piece).lastOrNull() ?: return@mapNotNull null
        piece.substring(last.range.first).takeIf { last.groupValues[1] == "fun" && "@Composable" in it }
    }

    private val closingLine = Regex("""(?m)^\}""")
    private val declaration = Regex("""(?m)^(?:@.+\n)*(?:@[\w.]+(?:\([^)\n]*\))? )*(?:\w+ )*(fun|class|interface|object) """)
    private val localFunction = Regex("""(?m)^\s+(?:@\w+ )*(?:\w+ )*fun (?:<[^>]*> )?(?:[\w.]+\.)?(\w+)\(""")
    private val reference = Regex("""(?<![\w)\]>?}])::(\w+)""")
    private val calledAtOnce = Regex("""\.(?:let|also|forEach|map|filter|maxOfOrNull|collect)\(\s*$""")
}
