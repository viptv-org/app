package org.viptv.app

import java.io.File
import kotlin.test.*

class RankingContextScanTest {
    private val sources = File("src").listFiles().orEmpty().filter { it.name.endsWith("Main") }
        .flatMap { set -> set.walkTopDown().filter { it.isFile && it.extension == "kt" } }
    private val built = Regex("""(?<!class )\bRankingContext\(""")
    private val builders = mapOf("ControllerRankingContext.kt" to 1, "NativeLocalConnection.kt" to 1)

    @Test fun onlyTheSharedFunctionBuildsARankingContext() {
        assertTrue(sources.size > 100, "run from the composeApp module: ${File(".").absolutePath}")
        val found = sources.associate { it.name to built.findAll(it.readText()).count() }.filterValues { it > 0 }
        assertEquals(builders, found, "take the context from rankingContext(profile, card), which knows the device, " +
            "or pass on the one the first ranking used; never build one or default to an empty one")
    }

    @Test fun everySourceSearchCarriesTheDevice() {
        val offenders = sources.filter { it.parentFile.name == "state" }.flatMap { file ->
            file.readLines().withIndex().filter { (_, line) -> ".sources(" in line && "context.device" !in line }
                .map { (index, line) -> "${file.name}:${index + 1}: ${line.trim()}" }
        }
        assertEquals(emptyList(), offenders, "search with discoverSources(profile, card, context) or sources(card, context.reuse, context.device)")
    }
}
