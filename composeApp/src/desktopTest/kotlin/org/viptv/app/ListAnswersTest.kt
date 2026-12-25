package org.viptv.app

import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.RemoteAddons
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.connection.defaultLibraryQuery
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.BROWSE_LISTS
import org.viptv.app.state.BackEntry
import org.viptv.app.state.ContinueWatchingList
import org.viptv.app.state.ContinueWatchingRead
import org.viptv.app.state.LISTS
import org.viptv.app.state.Screen
import org.viptv.app.state.asks
import org.viptv.app.state.browseType
import org.viptv.app.state.captureBackEntry
import org.viptv.app.state.hasRows
import org.viptv.app.state.listAwaiting
import org.viptv.app.state.listed
import org.viptv.app.state.publishAddons
import org.viptv.app.state.restoreBackEntry
import org.viptv.app.state.withOwnRows
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ListAnswersTest {
    private class Filter(val field: String, val lists: Set<Screen>, val before: BackEntry.() -> BackEntry = { this }, val change: BackEntry.() -> BackEntry)

    private fun live(change: LiveQuery.() -> LiveQuery) = Filter("liveQuery", setOf(Screen.Live)) { copy(liveQuery = liveQuery.change()) }

    private val filters = listOf(
        Filter("browse", BROWSE_LISTS) { copy(browse = browse!!.copy(genre = "Drama")) },
        Filter("browse", BROWSE_LISTS) { copy(browse = browse!!.copy(catalog = "popular", addon_id = 7)) },
        Filter("library", setOf(Screen.Library)) { copy(library = library!!.copy(show = "watched")) },
        Filter("library", setOf(Screen.Library)) { copy(library = library!!.copy(sort = "title")) },
        Filter("searchTerm", setOf(Screen.Search)) { copy(searchTerm = "orbit") },
        live { copy(group_id = "news") }, live { copy(search = "harbor") }, live { copy(connection_id = "iptv:1") },
        Filter("liveFavoritesOnly", setOf(Screen.Live)) { copy(liveFavoritesOnly = true) },
        Filter("calendarType", setOf(Screen.Calendar)) { copy(calendarType = "movie") },
        Filter("calendarMonth", setOf(Screen.Calendar)) { copy(calendarMonth = 1) },
        Filter("calendarUseWeek", setOf(Screen.Calendar)) { copy(calendarUseWeek = true) },
        Filter("calendarWeek", setOf(Screen.Calendar), before = { copy(calendarUseWeek = true) }) { copy(calendarWeek = 1) })

    private val sortsRowsAlreadyRead = setOf("searchFilters", "calendarFilter")
    private val titlePage = setOf("screen", "detail", "season", "visit", "detailReturn")

    private fun on(list: Screen) = ApplicationState(screen = list, selectedProfile = "1", searchTerm = "harbor",
        browseQuery = BrowseQuery(list.browseType ?: "movie"))

    @Test fun aListWaitsUntilItsOwnQuestionIsAnswered() {
        for (list in LISTS) {
            assertTrue(on(list).listAwaiting(list), "$list was never answered")
            val answered = on(list).listed(list, 0)
            assertFalse(answered.listAwaiting(list), "$list has its answer")
            assertFalse(answered.restoreBackEntry(answered.captureBackEntry(list)).listAwaiting(list), "$list comes back as it was left")
            assertTrue(answered.copy(selectedProfile = "2").listAwaiting(list), "$list was answered for another profile")
        }
    }

    @Test fun everyFilterThatComesBackIsPartOfItsListsQuestion() {
        for (filter in filters) for (list in filter.lists) {
            val open = on(list)
            val answered = open.restoreBackEntry(filter.before(open.captureBackEntry(list))).listed(list, 0)
            val other = filter.change(answered.captureBackEntry(list))
            assertTrue(answered.restoreBackEntry(other).listAwaiting(list), "$list, ${filter.field}: the rows on hand answer another filter")
        }
        val comesBack = BackEntry::class.java.declaredFields.filterNot { it.isSynthetic || Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(comesBack, filters.map { it.field }.toSet() + sortsRowsAlreadyRead + titlePage, "what an entry brings back")
        assertEquals(LISTS.filter { on(it).asks(it)?.filter != null }.toSet(), filters.flatMap { it.lists }.toSet(), "the lists a filter can change")
    }

    private fun full(list: Screen) = on(list).copy(browseCards = PreviewData.posters, libraryPage = PreviewData.longLibrary.copy(query = defaultLibraryQuery()),
        livePage = LivePage(PreviewData.posters.map { LiveChannel(it.identity.id, "iptv:1", it) }, emptyList(), emptyList(), complete = true, availability = Availability.AVAILABLE),
        calendarEntries = PreviewData.posters.map { CalendarEntry(it.identity.id, "2026-10-14", "20:40", it) },
        searchRows = listOf(SearchResultRow("addon:7", "Add-on 7", "addon:7", cards = PreviewData.posters)),
        history = PreviewData.posters.map { HistoryDisplay(HistoryEntry(it, 1_780_000_000_000L), "Today") },
        continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList("1", PreviewData.posters, next = null)))

    @Test fun aListKeepsNoRowsThatAnswerAnotherQuestion() {
        for (list in LISTS) {
            val answered = full(list).listed(list, 0)
            assertTrue(answered.withOwnRows().hasRows(list), "$list keeps the rows it asked for")
            assertFalse(answered.copy(selectedProfile = "2").withOwnRows().hasRows(list), "$list shows the rows of another profile")
        }
        for (filter in filters) for (list in filter.lists) {
            val open = full(list)
            val answered = open.restoreBackEntry(filter.before(open.captureBackEntry(list))).copy(browseCards = open.browseCards).listed(list, 0)
            assertTrue(answered.hasRows(list))
            val back = answered.restoreBackEntry(filter.change(answered.captureBackEntry(list))).withOwnRows()
            assertFalse(back.hasRows(list), "$list, ${filter.field}: the rows on hand answer another filter")
        }
    }

    @Test fun anAnswerForOneBrowseTabIsNoneForAnother() {
        for (tab in BROWSE_LISTS) for (other in BROWSE_LISTS - tab) {
            val left = on(tab).listed(tab, 0).copy(screen = other).listed(other, 0)
            assertTrue(left.listAwaiting(tab), "$other was drawn over the rows of $tab")
            assertFalse(left.listAwaiting(other))
        }
    }

    @Test fun titlesDroppedWithTheirAddonsAreReadAgain() = runBlocking<Unit> {
        val controller = ApplicationController(this, object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = Unit
            override suspend fun clear() = Unit
        })
        controller.mutable.value = on(Screen.Movies).copy(browseCards = PreviewData.posters).listed(Screen.Movies, 0).copy(screen = Screen.Settings)
        controller.publishAddons(RemoteAddons(emptyList(), emptySet()), refreshDiscovery = false)
        val state = controller.state.value
        assertTrue(state.browseCards.isEmpty())
        assertTrue(state.listAwaiting(Screen.Movies), "Movies has no rows, so nothing answers it")
    }
}
