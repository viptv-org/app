package org.viptv.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DetailsListStateScanTest {
    @Test fun everyDetailsListRemembersTheTitleOnScreen() {
        val pages = java.io.File("src/commonMain/kotlin/org/viptv/app/features/details")
        assertTrue(pages.isDirectory, "run from the composeApp module")
        val keepsItsOwn = setOf("DetailPageState.kt", "TvEpisodeShelf.kt")
        val found = pages.listFiles().orEmpty()
            .filter { it.isFile && it.extension == "kt" && it.name !in keepsItsOwn }
            .filter { file -> file.readLines().any { "rememberLazyListState" in it || "LazyListState.Saver" in it } }
            .map { it.name }
        assertEquals(emptyList(), found, "details lists scroll through rememberDetailListState()")
    }
}
