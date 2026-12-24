package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The shared rows and grids leave room for a focused card's ring; a bare scroller cuts it at its edge.
class TvRowSharedPieceScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app")
    private val sources by lazy {
        assertTrue(root.isDirectory, "run from composeApp: ${root.absolutePath}")
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(root).invariantSeparatorsPath to maskedSource(it.readText()) }
            .minus("components/FocusCollections.kt")
    }

    private val bareScrollers = mapOf(
        "components/EdgeToEdge.kt" to "the touch and pointer scroll row",
        "components/TvNavigation.kt" to "pads its own ring room inside the fade",
        "features/entry/AvatarPicker.kt" to "chips draw their focus inside their bounds",
        "features/home/TvHomeLoading.kt" to "a skeleton nothing can focus",
        "features/live/PhoneLiveScreen.kt" to "phone only",
        "features/remote/TvRemoteSheet.kt" to "phone only",
        "features/settings/ParentControlDialogs.kt" to "TV draws TvKidsPolicyDialog",
    )

    private val tvRows = mapOf(
        "components/FilterBar.kt" to "browse-filters",
        "features/calendar/TvCalendarScreen.kt" to "calendar-days",
        "features/details/TvEpisodeShelf.kt" to "episodes",
        "features/details/TvRecommendationShelf.kt" to "related",
        "features/details/TvSeasonSelector.kt" to "seasons",
        "features/entry/TvProfiles.kt" to "profiles",
        "features/home/TvHomeShelf.kt" to "continue-watching",
        "features/live/TvLiveOrganizeScreen.kt" to "organizer-tabs",
        "features/player/TvPlayerEpisodePicker.kt" to "player-episodes",
        "features/search/TvSearchLoading.kt" to null,
        "features/search/TvSearchScreen.kt" to "search-titles",
        "features/settings/TvAddonSettings.kt" to "addon-filters",
        "features/settings/TvVodMatchesSettings.kt" to "vod-filters",
    )

    private val tvGrids = mapOf(
        "features/browse/TvBrowseLoading.kt" to null,
        "features/browse/TvBrowseScreen.kt" to "browse",
        "features/library/TvLibraryScreen.kt" to "my-list",
    )

    private fun shares(code: String, piece: String) = "import org.viptv.app.components.Focus$piece as $piece" in code
    private fun draws(code: String, piece: String) = Regex("""(?<![A-Za-z])$piece\(""").containsMatchIn(code)
    private fun isTv(path: String) = path.substringAfterLast('/').startsWith("Tv")

    @Test fun everyScrollingRowGoesThroughTheSharedPiece() {
        val bare = sources.filterValues { code ->
            listOf("LazyRow", "LazyVerticalGrid").any { draws(code, it) && !shares(code, it) } ||
                Regex("""\.horizontalScroll\(|(?<![A-Za-z])(LazyHorizontalGrid|LazyHorizontalStaggeredGrid)\(""").containsMatchIn(code)
        }.keys
        assertEquals(bareScrollers.keys.sorted(), bare.sorted(),
            "draw the row with FocusLazyRow or FocusScrollRow and the grid with FocusLazyVerticalGrid, or list here why its focus can't be cut")
    }

    @Test fun everyTvRowAndGridHasARingCase() {
        val rows = sources.filter { (path, code) ->
            (isTv(path) || "FocusLazyRow(" in code) && (draws(code, "LazyRow") || draws(code, "FocusLazyRow") || draws(code, "FocusScrollRow"))
        }.keys
        assertEquals(tvRows.keys.sorted(), rows.sorted(), "add the row to TvFocusRingRoomTest and name its case here")
        val grids = sources.filter { (path, code) -> isTv(path) && draws(code, "LazyVerticalGrid") }.keys
        assertEquals(tvGrids.keys.sorted(), grids.sorted(), "add the grid to TvFocusRingRoomTest and name its case here")
        val cases = File("src/desktopTest/kotlin/org/viptv/app/TvFocusRingRoomTest.kt").readText()
        assertEquals(emptyList(), (tvRows.values + tvGrids.values).filterNotNull().filter { "Case(\"$it\"" !in cases })
    }

    @Test fun noRowAddsItsOwnRingRoom() {
        val found = sources.filterValues { code ->
            Regex("""tvRingRoom\((?![^\n]*horizontal = false)""").containsMatchIn(code)
        }.keys - setOf("components/TvFocusTreatment.kt", "features/home/TvContentArrival.kt")
        assertEquals(emptySet(), found, "FocusLazyRow already adds it")
    }
}
