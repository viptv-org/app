package org.viptv.app.state

import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DetailFocus
import org.viptv.engine.wire.LiveQuery
import org.viptv.app.features.calendar.CALENDAR_DEFAULT_FILTER
import org.viptv.app.features.calendar.CALENDAR_DEFAULT_TYPE
import org.viptv.app.features.calendar.CalendarFilter
import org.viptv.engine.wire.AddonFailure
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.LibraryQuery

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
    val detailReturn: Screen? = null,
)

data class DetailVisit(val detail: DetailSnapshot, val shell: Boolean = false, val focus: DetailFocus? = null, val failures: List<AddonFailure> = emptyList())

internal fun ApplicationState.detailVisits(): List<DetailVisit> =
    detailHistory + listOfNotNull(detail?.let { DetailVisit(it, detailShell, detailFocus, detailFailures) })

internal fun ApplicationState.captureBackEntry(screen: Screen, season: Long? = null): BackEntry {
    val title = detail?.item.takeIf { screen == Screen.Details }
    return BackEntry(
        screen = screen,
        browse = browseQuery,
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
        season = title?.let { season ?: detailFocus?.season },
        detailReturn = detailReturnScreen.takeIf { title != null },
    )
}

internal fun ApplicationState.restoreBackEntry(entry: BackEntry): ApplicationState = copy(
    browseQuery = entry.browse ?: browseQuery,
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

internal val restoredListScreens = setOf(
    Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime, Screen.Library,
    Screen.Calendar, Screen.Live, Screen.History, Screen.ContinueWatching,
)