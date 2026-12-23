package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class TitleLogoCallersScanTest {
    @Test fun everyScreenThatDrawsATitleLogoIsWalked() {
        val callers = File("src/commonMain/kotlin").walkTopDown().filter { it.extension == "kt" && it.name != "TitleLogo.kt" && "TitleLogo(" in it.readText() }
            .map { it.nameWithoutExtension }.toSortedSet()
        assertEquals(callers, surfaces.map { it.file }.toSortedSet())
    }
}
