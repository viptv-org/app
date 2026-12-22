package org.viptv.app

import java.io.File
import kotlin.test.*

class MpvOptionScanTest {
    private val root = File("src/desktopMain/kotlin/org/viptv/app/player/mpv")

    @Test fun everyLibmpvOptionGoesThroughTheSharedHelpers() {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val direct = root.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") && it.name != "MpvNative.kt" }
            .filter { "mpv_set_option_string" in it.readText() }
            .map { it.path }.sorted().toList()
        assertEquals(emptyList(), direct,
            "Set options through MpvNative.setOption or setOptionalOption so a runtime built without that feature stays usable")
    }
}
