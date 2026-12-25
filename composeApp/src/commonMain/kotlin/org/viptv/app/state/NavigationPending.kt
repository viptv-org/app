package org.viptv.app.state

import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.CalendarWindow
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.calendarMonthWindow
import org.viptv.app.connection.calendarWindow
import org.viptv.app.connection.firstPage
import org.viptv.app.connection.withDefaultCatalog
import org.viptv.app.connection.withRequiredDefaults
import org.viptv.app.features.library.sameList
import org.viptv.engine.wire.LibraryQuery
import org.viptv.engine.wire.LiveQuery

internal fun ApplicationState.awaitingBrowse(): ApplicationState =
    copy(browseCards = emptyList(), browseNext = null, browseFailures = emptyList(), browsePageError = null)
        .unanswered(Screen.Discover)

internal fun ApplicationState.askedBrowse(page: Screen = screen): BrowseQuery =
    browseAsked?.takeIf { it.first == page }?.second ?: browseQuery

internal fun ApplicationState.askedList(page: Screen): BrowseQuery = if (page in listAnswers) browseQuery else askedBrowse(page)

internal fun ApplicationState.sharesControls(query: BrowseQuery): Boolean =
    browseQuery.type.equals(query.type, ignoreCase = true) && browseQuery.genre == query.genre

internal fun BrowseQuery.resolved(controls: DiscoveryControls?): BrowseQuery =
    if (controls == null) this else withDefaultCatalog(controls).withRequiredDefaults(controls)

internal fun ApplicationState.awaitingList(page: Screen, query: BrowseQuery): ApplicationState {
    val controls = browseControls?.takeIf { sharesControls(query) }
    val list = query.firstPage().resolved(controls)
    return if (page in listAnswers && browseQuery.firstPage() == list) this
    else awaitingBrowse().copy(browseQuery = list, browseControls = controls)
}

internal fun ApplicationState.awaitingBrowseTab(tab: Screen, query: BrowseQuery): ApplicationState =
    if (browseQuery.type.equals(query.type, ignoreCase = true)) awaitingList(tab, query) else awaitingBrowse()

internal fun ApplicationState.awaitingLive(query: LiveQuery): ApplicationState =
    copy(liveQuery = query, livePage = livePage?.copy(channels = emptyList(), next_cursor = null), livePageError = null)
        .unanswered(Screen.Live)

internal fun ApplicationState.awaitingLibrary(query: LibraryQuery): ApplicationState {
    val page = libraryPage
    if (page == null || page.query.sameList(query)) return copy(libraryQuery = query)
    return copy(libraryQuery = query, libraryPage = page.copy(cards = emptyList(), statistics = emptyList(), next_cursor = null),
        libraryPageError = null).unanswered(Screen.Library)
}

internal fun ApplicationState.askedCalendarWindow(): CalendarWindow =
    if (calendarUseWeek) calendarWindow(calendarWeek * 7) else calendarMonthWindow(calendarMonth)

internal fun ApplicationState.awaitingCalendar(): ApplicationState {
    val window = askedCalendarWindow()
    return copy(calendarDays = window.days, calendarMonthLabel = window.monthLabel, calendarEntries = emptyList(),
        calendarSources = null, calendarAvailable = true).unanswered(Screen.Calendar)
}

internal fun ApplicationState.enteringHome(profile: String): ApplicationState =
    copy(screen = Screen.Home, home = null, profileToOpen = profile, homeGenres = null, homeRowBusy = emptySet(),
        homeRowErrors = emptyMap(), wholeLists = emptySet(), error = null, addonsLoaded = false, addonTracking = emptyMap(),
        sourceIntegrationsLoaded = false)
