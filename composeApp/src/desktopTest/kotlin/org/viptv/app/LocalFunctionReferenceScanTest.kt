package org.viptv.app

import java.io.File
import kotlin.test.*

class LocalFunctionReferenceScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app/features/player")

    @Test fun thePlayerNeverHandsOnAReferenceToALocalFunction() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val found = root.walkTopDown().filter { it.extension == "kt" }.sorted()
            .flatMap { file -> handedOn(file.readText()).map { "${file.name}: $it" } }.toList()
        assertEquals(emptyList(), found,
            "two references to one local function are equal whatever playback they carry, so the control that gets one keeps the first playback: pass { seek(it) }")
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
    }

    private fun player(call: String) = "@Composable\nfun Player(commands: Commands) {\n    fun seek(to: Long) { commands.send(to) }\n    $call\n}\n"

    private fun handedOn(source: String): List<String> = topLevelFunction.findAll(maskedSource(source)).flatMap { function ->
        val local = localFunction.findAll(function.value).map { it.groupValues[1] }.toSet()
        reference.findAll(function.value).filter { it.groupValues[1] in local && !calledAtOnce.containsMatchIn(function.value.substring(0, it.range.first)) }
            .map { it.value }
    }.toList()

    private val topLevelFunction = Regex("""(?m)^(?:\w+ )*fun [\s\S]*?^\}""")
    private val localFunction = Regex("""(?m)^\s+(?:@\w+ )*(?:\w+ )*fun (?:<[^>]*> )?(?:[\w.]+\.)?(\w+)\(""")
    private val reference = Regex("""(?<![\w)\]>?}])::(\w+)""")
    private val calledAtOnce = Regex("""\.(?:let|also|forEach|map|filter|collect)\(\s*$""")
}
