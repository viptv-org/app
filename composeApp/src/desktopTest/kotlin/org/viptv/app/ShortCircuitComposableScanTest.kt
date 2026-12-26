package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShortCircuitComposableScanTest {
    private val sourceSets = listOf("commonMain", "desktopMain", "wasmJsMain", "androidMain", "iosMain", "nativePlayerMain")
    private val noise = Regex("""\"\"\"[\s\S]*?\"\"\"|\"(?:\\.|[^\"\\\n])*\"|'(?:\\.|[^'\\\n])+'|//[^\n]*|/\*[\s\S]*?\*/""")
    private val declaration = Regex("""@Composable\s+(?:@\w+(?:\([^)]*\))?\s+)*(?:(?:internal|private|public|actual|expect|inline|override|suspend|operator|infix)\s+)*fun\s+(?:<[^>]*>\s*)?(?:([\w.<>?]+)\.)?(\w+)\s*\(""")
    private val shortCircuit = Regex("""&&|\|\||\?:""")
    private val selector = Regex("""([\w.]+)\s*$""")
    private val call = Regex("""(\.\s*)?\b(\w+)\s*(?:<[^>]*>)?\s*[({]""")

    private class Decl(val name: String, val receiver: Boolean, val ownFile: String?)

    private val steadyLocals = setOf("LocalTvDisplayState.current", "LocalWatchOnTv.current")

    @Test fun noComposableCallStandsRightOfAShortCircuit() {
        val root = File("src")
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val files = sourceSets.map { File(root, "$it/kotlin") }.filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.map { it.relativeTo(root).invariantSeparatorsPath to it.readText() } }
            .sortedBy { it.first }
        val declarations = files.flatMap { (path, source) -> declared(source, path) }
        val found = files.flatMap { (path, source) -> violations(source, path, declarations) }
        assertEquals(emptyList(), found,
            "a composable call behind &&, || or ?: is skipped when the left side turns false or null, and the remembered value beside it reads the wrong slot: read it into a val or key it first")
    }

    @Test fun everySteadyLocalIsStillRead() {
        val root = File("src")
        val files = sourceSets.map { File(root, "$it/kotlin") }.filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.map { it.readText() } }
        for (local in steadyLocals) assertTrue(files.any { "$local ?:" in masked(it) }, "$local no longer reads through ?:; take it out of steadyLocals")
    }

    @Test fun theScanCatchesAComposableBehindAShortCircuitAndLeavesAValueAlone() {
        val declarations = listOf(
            Decl("pointerHovered", receiver = true, ownFile = null),
            Decl("isKeyboardFocusVisible", receiver = false, ownFile = null),
            Decl("confirmation", receiver = false, ownFile = null),
            Decl("Progress", receiver = false, ownFile = "Elsewhere.kt"),
            Decl("Row", receiver = false, ownFile = null),
            Decl("rememberFocusLookInteractions", receiver = false, ownFile = null),
            Decl("rememberVizioSetupEngine", receiver = false, ownFile = null),
            Decl("rememberTvDisplayState", receiver = false, ownFile = null),
            Decl("rememberWatchOnTvState", receiver = false, ownFile = null),
        )
        fun found(source: String) = violations(source, "Ui.kt", declarations).map { it.substringAfterLast(": ") }

        assertEquals(listOf("pointerHovered"), found("""val active = enabled && (interaction.pointerHovered() || pressed)"""))
        assertEquals(listOf("pointerHovered"), found("""val reading = focused || (pointer && interaction.pointerHovered())"""))
        assertEquals(listOf("pointerHovered"), found("val active = enabled &&\n    interaction.pointerHovered()"))
        assertEquals(listOf("isKeyboardFocusVisible"), found("""val lit = state.focused && isKeyboardFocusVisible()"""))
        assertEquals(listOf("pointerHovered"), found("""val fill = if (focusVisible || interaction.pointerHovered()) raised else rest"""))
        assertEquals(listOf("Row"), found("""val body = enabled && Row { }"""))
        assertEquals(listOf("pointerHovered"), found("""val a = x && interaction.pointerHovered() || y && interaction.pointerHovered()"""))
        assertEquals(listOf("pointerHovered"), found("""val a = x && y || interaction.pointerHovered()"""))
        assertEquals(listOf("rememberFocusLookInteractions"), found("""val source = interactionSource ?: rememberFocusLookInteractions()"""))
        assertEquals(listOf("rememberVizioSetupEngine"), found("""val resolved = setupEngine ?: if (engineFactory == null) rememberVizioSetupEngine() else null"""))
        assertEquals(listOf("rememberTvDisplayState"), found("""val display = displayState ?: rememberTvDisplayState()"""))

        assertEquals(emptyList(), found("""
            val hovered = interaction.pointerHovered()
            val active = enabled && (hovered || pressed)
            val keyboardFocus = isKeyboardFocusVisible()
            val lit = state.focused && keyboardFocus
            if (enabled && hovered) PopoverMenuItem("Row") else Spacer()
            val mark = when { focused && keyboardFocus -> A; else -> B }
            val valid = CredentialRules.password(password).valid && CredentialRules.confirmation(password, confirmation).valid
            val fact = if (a) null else PlayerFact.Progress(1, 2)
            // enabled && pointerHovered()
            val label = "enabled && pointerHovered()"
            val row = Modifier.then(if (pointer && enabled) hoverFill(interaction, rest) else rest)
            val display = LocalTvDisplayState.current ?: rememberTvDisplayState()
            val watchOnTv = LocalWatchOnTv.current ?: rememberWatchOnTvState()
        """.trimIndent()))
    }

    private fun declared(source: String, file: String): List<Decl> =
        declaration.findAll(masked(source)).map { match ->
            val modifiers = match.value.substringBefore("fun ")
            Decl(match.groupValues[2], match.groupValues[1].isNotEmpty(), file.takeIf { "private " in modifiers })
        }.toList()

    private fun violations(source: String, file: String, declarations: List<Decl>): List<String> {
        val code = masked(source)
        val found = mutableListOf<String>()
        for (operator in shortCircuit.findAll(code)) {
            if (operator.value == "?:" && selector.find(code.take(operator.range.first))?.groupValues?.get(1) in steadyLocals) continue
            val start = skipSpace(code, operator.range.last + 1)
            val end = operandEnd(code, start)
            for (match in call.findAll(code.substring(start, end))) {
                val qualified = match.groupValues[1].isNotEmpty()
                val name = match.groupValues[2]
                val declared = declarations.any { decl ->
                    decl.name == name && (decl.receiver || !qualified) && (decl.ownFile == null || decl.ownFile == file)
                }
                if (declared) found += "$file:${line(code, start + match.range.first)}: $name"
            }
        }
        return found.distinct().sorted()
    }

    private fun masked(source: String): String = noise.replace(source) { "0".repeat(it.value.length) }

    private fun skipSpace(code: String, from: Int): Int {
        var index = from
        while (index < code.length && code[index].isWhitespace()) index++
        return index
    }

    private fun operandEnd(code: String, from: Int): Int {
        var depth = 0
        var braces = 0
        var end = from
        while (end < code.length) {
            val ch = code[end]
            when {
                ch == '(' || ch == '[' -> { depth++; end++ }
                ch == ')' || ch == ']' -> { if (depth == 0) break; depth--; end++ }
                depth > 0 -> end++
                ch == '{' -> { braces++; end++ }
                ch == '}' -> { if (braces == 0) break; braces--; end++ }
                ch == ';' || ch == ',' -> break
                code.startsWith("->", end) || code.startsWith("&&", end) || code.startsWith("||", end) -> break
                ch == '\n' -> {
                    val next = skipSpace(code, end + 1)
                    if (next < code.length && code[next] in ".&|?") end++ else break
                }
                else -> end++
            }
        }
        return end
    }

    private fun line(code: String, index: Int): Int = code.take(index).count { it == '\n' } + 1
}
