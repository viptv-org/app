package org.viptv.app

import java.io.File
import kotlin.test.*

class RuleTestsCommandScanTest {
    private val root = File("src")
    private val sets = listOf("desktopTest", "commonTest", "androidHostTest", "iosSimulatorArm64Test")
    private val sourcePath = Regex("\"(src(?:/[^\"\\n]*)?|\\.\\./[^\"\\n]*)\"")
    private val fixtures = listOf("composeResources", "/resources/")
    private val testMethods = Regex("@Test[\\s\\S]{0,200}?\\bfun\\s+(\\w+)\\s*\\(")

    @Test fun everyTestClassThatReadsTheSourcesIsRunByTheRuleTestsCommand() {
        assertTrue(root.isDirectory, "run from the composeApp module: ${File(".").absolutePath}")
        val script = File("../tools/rule-tests.py").canonicalFile
        assertTrue(script.isFile, "missing ${script.path}")
        val process = ProcessBuilder("python3", script.path, "--list")
            .directory(File("."))
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, process.waitFor(), "tools/rule-tests.py --list failed:\n$output")
        val filters = output.lines().map(String::trim).filter(String::isNotEmpty)
        assertTrue(filters.isNotEmpty(), "no rule tests found")

        val readers = mutableMapOf<String, Set<String>>()
        for (set in sets) {
            val directory = File(root, "$set/kotlin")
            if (!directory.isDirectory) continue
            directory.walkTopDown().filter { it.isFile && it.name.endsWith("Test.kt") }.forEach { file ->
                val text = file.readText()
                val paths = sourcePath.findAll(text).map { it.groupValues[1] }.filter { path -> fixtures.none { it in path } }.toList()
                if (paths.isEmpty()) return@forEach
                val packageName = Regex("^package\\s+([\\w.]+)", RegexOption.MULTILINE).find(text)?.groupValues?.get(1) ?: return@forEach
                val methods = testMethods.findAll(text).map { it.groupValues[1] }.toSet()
                readers["$packageName.${file.nameWithoutExtension}"] = methods
            }
        }
        for (name in readers.keys.sorted()) {
            assertTrue(filters.any { it == name || it.startsWith("$name.") },
                "$name reads the repository's sources; tools/rule-tests.py must select it")
        }
        for (filter in filters) {
            if (filter in readers) continue
            val owner = filter.substringBeforeLast('.', "")
            val method = filter.substringAfterLast('.')
            val methods = readers[owner]
            assertTrue(methods != null && method in methods, "$filter does not name a test method that reads the repository's sources")
        }
    }
}
