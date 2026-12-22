package org.viptv.app

import java.io.File
import kotlin.test.*

class DomListenerScanTest {
    private val sources = File("src/wasmJsMain/kotlin").walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }
    private val typedProperty = Regex("""\bon[a-z]{3,}\s*=(?!=)""")

    @Test fun webCodeListensForDomEventsThroughDomListeners() {
        assertTrue(sources.size > 30, "run from the composeApp module, found ${sources.size} files")
        val found = sources.mapValues { (_, text) -> typedProperty.findAll(text).map { it.value }.toList() }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap(), found, "a typed on… property throws on a plain Event: listen with DomListeners.on")
    }

    @Test fun theScanSeesATypedProperty() {
        for (line in listOf("video.onprogress = { null }", "onkeydown = { event ->", "input.oninput=null"))
            assertTrue(typedProperty.containsMatchIn(line), line)
        for (line in listOf("onSubmit = { }", "CredentialForm(onChange = change)", "event.type == \"progress\"", "val once = true"))
            assertFalse(typedProperty.containsMatchIn(line), line)
    }
}
