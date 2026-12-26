@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.components.BottomBarHeight
import org.viptv.app.components.LocalBottomClearance
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.connection.defaultLibraryQuery
import org.viptv.app.features.browse.BrowseScreen
import org.viptv.app.features.browse.BrowserBrowseScreen
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.CalendarScreen
import org.viptv.app.features.continuewatching.ContinueWatchingPage
import org.viptv.app.features.history.HistoryScreen
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.features.home.HomeScreen
import org.viptv.app.features.library.ContinueWatchingSection
import org.viptv.app.features.library.LibraryScreen
import org.viptv.app.features.library.MyListSegment
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveScreen
import org.viptv.app.features.live.LiveSpread
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewLive
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.state.RowSeeAll
import org.viptv.app.state.Screen
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.LibrarySnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.QueryControl
import org.viptv.engine.wire.Scope
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestTimeout(120)
class PagePlaceholderPlacementTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val movies = TvCardFixtures.posters().mapIndexed { index, card -> card.copy(title = titles[index], poster = "$ART/poster-$index.png") }
    private val first = movies.first().title
    private val watching = TvCardFixtures.wide().mapIndexed { index, card -> card.copy(title = titles.reversed()[index], landscape = "$ART/wide-$index.png", logo = null) }
    private val home = TvCardFixtures.home(blank = false, shelfFirst = false).let { home ->
        home.copy(featured = watching.takeLast(3).map { it.copy(logo = TvCardFixtures.PENDING, description = SYNOPSIS, metadata = movies.first().metadata, badges = emptyList()) },
            rows = home.rows.map { it.copy(cards = if (it.id == "continue") watching else movies) }) }
    private val found = listOf(SearchResultRow("addon:1", "Movies", "preview", 1, cards = movies))
    private val channels = listOf("Harbour One", "North News", "Lantern Films", "Meadow Kids", "Tidewater Sport", "Quiet Hour", "Orchard Music",
        "Signal Two", "Copper Drama", "Fern Nature", "Night Bus", "Old Town Local").mapIndexed { index, name ->
        LiveChannel(Card(MediaIdentity("live-$index", "channel", emptyList()), provider_id = "fixture", title = name, badges = emptyList()),
            number = "${index + 1}", category = groups[index % groups.size]) }
    private val kinds = QueryControl("type", "Type", ControlKind.SINGLECHOICE, false, listOf(Choice("movie", "Movies"), Choice("series", "Series")))
    private val continuing = (1..12).map(ContinueWatchingHost::card)

    @Test fun home() = rowsLandOnTheirPlaceholders("home", watching.first().title) { surface, loading ->
        HomeScreen(if (loading) null else home, surface.television, {}, {}, surface.desktop,
            tablet = surface === Surfaces.tablet, browser = surface.browser, busy = loading, heroRotates = false,
            seeAllFor = { row -> RowSeeAll(Screen.Movies, row.title, "Browse and filter").takeIf { row.id == "new" } })
    }

    @Test fun browse() = rowsLandOnTheirPlaceholders("browse", first) { surface, loading -> Browse(surface, loading, controls = !loading) }

    @Test fun browseWithItsFilters() = rowsLandOnTheirPlaceholders("browse-filters", first) { surface, loading -> Browse(surface, loading, controls = true) }

    @Test fun myList() = rowsLandOnTheirPlaceholders("my-list", first) { surface, loading ->
        val cards = if (loading) emptyList() else movies
        LibraryScreen(cards, available = true, television = surface.television, open = {}, history = {}, home = {}, busy = loading,
            snapshot = LibrarySnapshot(Scope("server", "owner", "12", 1), 1, defaultLibraryQuery(), cards, next_cursor = null,
                complete = true, availability = Availability.AVAILABLE, controls = listOf(kinds)).takeIf { !loading })
    }

    @Test fun continueWatching() = rowsLandOnTheirPlaceholders("continue", continuing.first().title) { surface, loading ->
        val page = if (loading) ContinueWatchingPage(emptyList(), loaded = false, busy = true) else ContinueWatchingPage(continuing, loaded = true)
        if (surface.television) TvLibraryScreen(emptyList(), true, {}, {}, segment = MyListSegment.Continue,
            continueWatching = ContinueWatchingSection(page, {}, null, {}, null, {}))
        else ContinueWatchingSegment(page)
    }

    @Test fun history() = rowsLandOnTheirPlaceholders("history", first) { surface, loading ->
        val entries = if (loading) emptyList() else movies.mapIndexed { index, card ->
            HistoryDisplay(HistoryEntry(card, 1_791_982_800_000L - index * 60_000L), "Today") }
        if (surface.television) TvHistoryScreen(entries, loading, null, {}, {}) else HistoryScreen(entries, loading, null, {}, {})
    }

    @Test fun search() = rowsLandOnTheirPlaceholders("search", first) { surface, loading ->
        SearchScreen("ma", if (loading) emptyList() else movies, emptyList(), loading, null, surface.desktop, {}, {}, surface.television,
            editQuery = {}, searchRows = if (loading) emptyList() else found, browser = surface.browser, tablet = surface === Surfaces.tablet)
    }

    @Test fun calendar() = rowsLandOnTheirPlaceholders("calendar", first) { surface, loading ->
        val days = listOf(CalendarDay("d1", "Thu", "24", "Today", "Thursday 24 December"), CalendarDay("d2", "Fri", "25", "Fri", "Friday 25 December"))
        val entries = if (loading) emptyList() else movies.take(4).mapIndexed { index, card ->
            CalendarEntry("release-$index", "d1", "9:00 PM", card.copy(identity = MediaIdentity("s$index", "series", emptyList())), "S1 E$index") }
        CalendarScreen(days, entries, surface.television, {}, {}, busy = loading, controls = true, browser = surface.browser,
            monthLabel = "December 2026", monthChanged = {})
    }

    @Test fun live() = rowsLandOnTheirPlaceholders("live", channels.first().name) { surface, loading ->
        LiveScreen(if (loading) emptyList() else channels, surface.television, if (loading) null else 0, PreviewLive.now, {},
            groupLabels = if (loading) emptyMap() else groups.associateWith { it }, groupChanged = {}, busy = loading,
            favoriteChanged = {}, favoritesFilter = {}, spread = if (loading) LiveSpread.Loading else LiveSpread.Channels, searchChanged = {},
            chooseSources = {})
    }

    @Composable private fun Browse(surface: TestSurface, loading: Boolean, controls: Boolean) {
        val cards = if (loading) emptyList() else movies
        val filters = if (controls) TvCardFixtures.controls else null
        if (surface.browser) BrowserBrowseScreen(Screen.Movies, cards, filters, BrowseQuery("movie"), loading, null, null, {}, { _, _ -> }, { _, _ -> }, {})
        else BrowseScreen(Screen.Movies, null, surface.television, {}, cards, filters, busy = loading)
    }

    private fun rowsLandOnTheirPlaceholders(name: String, first: String,
        page: @Composable (TestSurface, Boolean) -> Unit) {
        val failures = everyLayout.mapNotNull { surface -> runCatching { land(surface, name, first, page) }.fold({ it }, { "$surface: ${it.message}" }) }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "$name on ${failures.size} of ${everyLayout.size} layouts:\n"))
    }

    private fun land(surface: TestSurface, name: String, first: String, page: @Composable (TestSurface, Boolean) -> Unit): String? {
        var loading by mutableStateOf(true)
        val scene = surface.scene(images) { surface.Themed {
            CompositionLocalProvider(LocalBottomClearance provides if (surface === Surfaces.phone) BottomBarHeight else 0.dp) { page(surface, loading) }
        } }
        try {
            var frame = 0L
            fun frames(count: Int) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
            frames(12)
            scene.capture("VIPTV_SETTINGS_RENDERS", surface, "$name-loading", frame * FRAME_NANOS)
            val placeholder = assertNotNull(scene.everyNode().loadingStart(), "no placeholders while the page loads")
            loading = false
            frame = scene.renderUntil(from = frame, what = "$first on $surface") { scene.everyNode().loadedStart(first) != null }
            frames(60)
            scene.capture("VIPTV_SETTINGS_RENDERS", surface, "$name-loaded", frame * FRAME_NANOS)
            return misplaced(surface, placeholder, scene.everyNode().loadedStart(first)!!)
        } finally { scene.close() }
    }

    private companion object {
        const val ART = "https://images.example"
        const val SYNOPSIS = "A lighthouse keeper finds a second set of footprints on an island nobody else can reach, and follows them " +
            "through one long winter of fog, borrowed radios and letters that arrive before they are written, until the ferry comes back."
        val groups = listOf("News", "Films", "Kids", "Sport")
        val titles = listOf("Harbour Lights", "Paper Tides", "The Glass Orchard", "Low Water", "A Map of Small Rooms", "Signal Hill Road",
            "The Last Ferry Home", "Copper Sky", "Nightjar", "The Long Field", "Salt and Cinder", "Winter Postcards", "Fog Bank", "Two Lamps")
        val everyLayout = listOf(Surfaces.phone, Surfaces.tablet, Surfaces.desktop1280, Surfaces.tv, Surfaces.web, Surfaces.webPhone)
    }
}
