package org.viptv.app.state

import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DetailFocus
import org.viptv.app.connection.cardLookupKey
import org.viptv.engine.wire.LiveQuery
import org.viptv.app.features.calendar.CALENDAR_DEFAULT_FILTER
import org.viptv.app.features.calendar.CALENDAR_DEFAULT_TYPE
import org.viptv.app.features.calendar.CalendarFilter
import org.viptv.engine.wire.AddonFailure
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.LibraryQuery
import kotlin.random.Random

data class BackEntry(
    val screen: Screen,
    val browse: BrowseQuery? = null,
    val searchTerm: String = "",
    val searchFilters: Set<String> = emptySet(),
    val library: LibraryQuery? = null,
    val calendarType: String = CALENDAR_DEFAULT_TYPE,
    val calendarWeek: Int = 0,
    val calendarMonth: Int = 0,
    val calendarUseWeek: Boolean = false,
    val calendarFilter: CalendarFilter = CALENDAR_DEFAULT_FILTER,
    val liveQuery: LiveQuery = LiveQuery(offset = 0),
    val liveFavoritesOnly: Boolean = false,
    val detail: Card? = null,
    val season: Long? = null,
    val visit: Long? = null,
    val detailReturn: Screen? = null,
)

data class DetailVisit(
    val detail: DetailSnapshot,
    val shell: Boolean = false,
    val focus: DetailFocus? = null,
    val failures: List<AddonFailure> = emptyList(),
    val pickedSeason: Long? = null,
    val visit: Long = 0,
) {
    val landing: DetailFocus? get() = pickedSeason?.let { (focus ?: DetailFocus()).copy(season = it, episode = null, related = false) }
        ?: focus?.takeUnless { it.related }
}

internal fun pickedSeason(title: Card, season: Long?): Pair<String, Long>? = season?.let { cardLookupKey(title) to it }

internal val ApplicationState.pickedSeason: Long?
    get() = pickedDetailSeason?.takeIf { it.first == detail?.item?.let(::cardLookupKey) }?.second

internal fun ApplicationState.detailVisits(): List<DetailVisit> =
    detailHistory + listOfNotNull(detail?.let { DetailVisit(it, detailShell, detailFocus, detailFailures, pickedSeason, titleVisit) })

internal fun newTitleVisit(): Long = Random.nextLong()

internal fun ApplicationState.inNewTitleVisit(): ApplicationState =
    copy(titleVisit = newTitleVisit(), pickedDetailSeason = null, detailFocus = null)

internal fun ApplicationState.reachableTitleVisits(): Set<Long> =
    (detailHistory.map { it.visit } + (navBack + navForward).mapNotNull { it.visit } + titleVisit).toSet()

internal fun ApplicationState.captureBackEntry(screen: Screen): BackEntry {
    val title = detail?.item.takeIf { screen == Screen.Details }
    return BackEntry(
        screen = screen,
        browse = askedList(screen),
        searchTerm = searchTerm,
        searchFilters = searchFilters,
        library = libraryQuery,
        calendarType = calendarType,
        calendarWeek = calendarWeek,
        calendarMonth = calendarMonth,
        calendarUseWeek = calendarUseWeek,
        calendarFilter = calendarFilter,
        liveQuery = liveQuery,
        liveFavoritesOnly = liveFavoritesOnly,
        detail = title,
        season = title?.let { pickedSeason ?: detailFocus?.season },
        visit = titleVisit.takeIf { title != null },
        detailReturn = detailReturnScreen.takeIf { title != null },
    )
}

internal fun ApplicationState.restoreBackEntry(entry: BackEntry): ApplicationState = returningToList(entry).copy(
    searchTerm = entry.searchTerm,
    searchFilters = entry.searchFilters,
    libraryQuery = entry.library ?: libraryQuery,
    calendarType = entry.calendarType,
    calendarWeek = entry.calendarWeek,
    calendarMonth = entry.calendarMonth,
    calendarUseWeek = entry.calendarUseWeek,
    calendarFilter = entry.calendarFilter,
    liveQuery = entry.liveQuery,
    liveFavoritesOnly = entry.liveFavoritesOnly,
)

private fun ApplicationState.returningToList(entry: BackEntry): ApplicationState =
    (if (entry.screen in BROWSE_LISTS && entry.browse != null) awaitingList(entry.screen, entry.browse) else this).copy(browseAsked = null)

internal val restoredListScreens = setOf(
    Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime, Screen.Library,
    Screen.Calendar, Screen.Live, Screen.History, Screen.ContinueWatching,
)