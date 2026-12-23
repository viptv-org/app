package org.viptv.app

import java.io.File
import kotlin.test.*

class RuleTestsCommandScanTest {
    private val root = File("src")
    private val sourcePath = Regex("\"(src(?:/[^\"\\n]*)?|\\.\\./[^\"\\n]*)\"")
    private val fixtures = listOf("composeResources", "/resources/")
    private val topLevelClass = Regex("^(?:(?:internal|public|open|abstract|data|sealed|private)\\s+)*class\\s+(\\w+)", RegexOption.MULTILINE)

    @Test fun everyTestClassThatReadsTheSourcesIsRunByTheRuleTestsCommand() {
        assertTrue(root.isDirectory, "run from the composeApp module: ${File(".").absolutePath}")
        val script = File("../tools/rule-tests.sh").canonicalFile
        assertTrue(script.isFile, "missing ${script.path}")
        val process = ProcessBuilder("bash", script.path, "--list")
            .directory(File("."))
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(0, process.waitFor(), "tools/rule-tests.sh --list failed:\n$output")
        val listed = output.lines().map(String::trim).filter(String::isNotEmpty).toSortedSet()

        val readers = sortedSetOf<String>()
        val testSets = root.listFiles().orEmpty().filter { it.isDirectory && it.name.endsWith("Test") }
        for (set in testSets) {
            val directory = File(set, "kotlin")
            if (!directory.isDirectory) continue
            directory.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
                val text = file.readText()
                val paths = sourcePath.findAll(text).map { it.groupValues[1] }.filter { path -> fixtures.none { it in path } }.toList()
                if (paths.isEmpty()) return@forEach
                val packageName = Regex("^package\\s+([\\w.]+)", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)
                assertNotNull(packageName, "${file.path} reads the repository's sources without a package")
                val classes = topLevelClass.findAll(text).map { it.groupValues[1] }.toList()
                assertEquals(listOf(file.nameWithoutExtension), classes,
                    "${file.path} reads the repository's sources; keep one class named after the file")
                readers += "$packageName.${file.nameWithoutExtension}"
            }
        }
        val missing = readers - listed
        val extra = listed - readers
        assertTrue(missing.isEmpty(), "source-reading test classes missing from rule-tests.sh (move androidHostTest and iOS rules to desktopTest): $missing")
        assertTrue(extra.isEmpty(), "rule-tests.sh selects test classes that do not read the repository's sources: $extra")
    }
}
