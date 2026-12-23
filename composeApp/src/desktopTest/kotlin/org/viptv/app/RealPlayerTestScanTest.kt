package org.viptv.app

import java.io.File
import kotlin.test.*

class RealPlayerTestScanTest {
    private val root = File("src/desktopTest/kotlin")
    private val realPlayer = Regex("""\bMpvSession\(|\bMpvNative\.api\b|MpvLocale\.requireNumericCLocale\(""")
    private val marker = Regex("""^@RealPlayerTest\s*$""", RegexOption.MULTILINE)

    private fun tests() = root.walkTopDown().filter { it.name.endsWith("Test.kt") && it.name != "RealPlayerTestScanTest.kt" }

    @Test fun everyTestThatStartsLibmpvIsMarkedAsARealPlayerTest() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val unmarked = tests()
            .filter { file -> file.readText().let { realPlayer.containsMatchIn(it) && !marker.containsMatchIn(it) } }
            .map { it.path }.sorted().toList()
        assertEquals(emptyList(), unmarked,
            "Real libmpv tests run in the non-blocking real-player job; mark the class @RealPlayerTest and keep pure tests in another class")
    }

    @Test fun realPlayerTestsHoldOnlyRealPlayerCases() {
        val pure = tests()
            .filter { file -> file.readText().let { marker.containsMatchIn(it) && !realPlayer.containsMatchIn(it) } }
            .map { it.path }.sorted().toList()
        assertEquals(emptyList(), pure, "Tests that never start libmpv belong on the PR path")
    }
}
