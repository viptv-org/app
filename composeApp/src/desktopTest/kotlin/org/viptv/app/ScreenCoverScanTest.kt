package org.viptv.app

import java.io.File
import kotlin.test.*

class ScreenCoverScanTest {
    private val sources = listOf("commonMain", "desktopMain", "wasmJsMain").associateWith { set ->
        File("src/$set/kotlin").walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }
    }
    private val composable = Regex("""@Composable\s+(?:(?:internal|private|public|actual|expect)\s+)*fun\s+(?:\w+\.)?([A-Z]\w*)\s*\(""")
    private val call = Regex("""\b([A-Z]\w*)\s*\(""")

    private class Host(val set: String, val file: String, val covers: Set<String>, val leavesThePage: Set<String>)

    private val hosts = listOf(
        Host("commonMain", "App.kt", covers = setOf("CastExpandedController", "TvRemoteOverlay"),
            leavesThePage = setOf("SourcesScreen", "BrowserSourceDrawer", "CastNoticeToast", "SourceReuseNotice", "CrashReportNotice",
                "AppUpdateRequiredNotice", "TvHouseholdPinDialog", "HouseholdPinDialog")),
        Host("commonMain", "AppUpdatePrompt.kt", covers = setOf("AppUpdating"), leavesThePage = setOf("AppUpdatePrompt", "AppUpdateNotice")),
        Host("desktopMain", "DesktopShell.kt", covers = setOf("TvRemoteOverlay"), leavesThePage = emptySet()),
    )

    private fun closing(text: String, from: Int, open: Char, close: Char): Int {
        var depth = 0
        for (index in from until text.length) when (text[index]) {
            open -> depth++
            close -> if (--depth == 0) return index
        }
        fail("no $close closes the $open at $from")
    }

    private fun drawnOver(text: String): String {
        val start = Regex("""\bBehindCovers\(""").find(text)?.range?.last ?: fail("the page is not in BehindCovers")
        var end = closing(text, start, '(', ')') + 1
        val block = Regex("""\s*\{""").matchAt(text, end)
        if (block != null) end = closing(text, block.range.last, '{', '}') + 1
        var depth = 0
        for (index in end until text.length) when (text[index]) {
            '{' -> depth++
            '}' -> if (--depth < 0) return text.substring(end, index)
        }
        fail("BehindCovers stands outside every block")
    }

    private fun body(name: String): String {
        val text = sources.values.flatMap { it.values }.firstNotNullOfOrNull { text ->
            Regex("""\bfun\s+$name\s*\(""").find(text)?.let { text.substring(it.range.last) }
        } ?: fail("no source declares $name")
        val block = text.indexOf('{', closing(text, 0, '(', ')'))
        return text.substring(block, closing(text, block, '{', '}'))
    }

    @Test fun whateverIsDrawnOverThePageIsACoverOrLeavesThePageInUse() {
        val composables = sources.values.flatMap { it.values }.flatMap { text -> composable.findAll(text).map { it.groupValues[1] } }.toSet()
        for (host in hosts) {
            val drawn = call.findAll(drawnOver(sources.getValue(host.set).getValue(host.file))).map { it.groupValues[1] }
                .filter { it in composables }.toSortedSet()
            assertEquals((host.covers + host.leavesThePage).toSortedSet(), drawn,
                "${host.file}: name what is drawn over the page here; a full-screen cover calls CoversScreen()")
        }
    }

    @Test fun everyCoverTakesThePagesKeyboard() {
        for (cover in hosts.flatMap { it.covers }.toSortedSet())
            assertTrue(Regex("""\bCoversScreen\(\)""").containsMatchIn(body(cover)), "$cover hides the page: call CoversScreen()")
    }

    @Test fun everyFocusTargetOfAPageGetsTheFocusBack() {
        val target = Regex("""(?<!getsFocusBack\(\))\.focus(?:able|Target)\(\)""")
        val pages = (sources.getValue("commonMain") + sources.getValue("desktopMain")) - "AppUpdatingScreen.kt"
        assertEquals(emptyList(), pages.filterValues { target.containsMatchIn(it) }.keys.sorted(),
            "a cover takes this control's focus: put getsFocusBack() in front of it")
        val field = Regex("""\b(?:Basic|Outlined)TextField\(""")
        val fields = pages.mapValues { (_, text) -> field.findAll(text).count() }.filterValues { it > 0 }
        assertTrue(fields.size >= 3, "found ${fields.keys}")
        assertEquals(emptyMap(), fields.filter { (file, count) -> pages.getValue(file).split(".fieldGetsFocusBack()").size - 1 != count },
            "a field on desktop gets the focus back, on touch it doesn't: call fieldGetsFocusBack()")
    }

    @Test fun everyNativeWebInputStandsBehindACover() {
        val native = sources.getValue("wasmJsMain").filterValues { "HtmlElementView(" in it && """createElement("input")""" in it }
        assertTrue(native.size >= 3, "found ${native.keys}")
        assertEquals(emptyList(), native.filterValues { ".standsBehind(" !in it }.keys.sorted(),
            "the browser keeps a native input focused behind a cover: call standsBehind(covers) in update")
    }
}
