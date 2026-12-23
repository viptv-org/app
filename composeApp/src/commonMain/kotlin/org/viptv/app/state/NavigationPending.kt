package org.viptv.app.state

import org.viptv.app.features.library.sameList
import org.viptv.engine.wire.LibraryQuery
import org.viptv.engine.wire.LiveQuery

internal fun ApplicationState.awaitingBrowse(): ApplicationState =
    copy(browseCards = emptyList(), browseNext = null, browseFailures = emptyList(), browsePageError = null, browseFor = null)

internal fun ApplicationState.awaitingBrowseTab(tab: Screen, type: String): ApplicationState =
    if (browseFor == tab && browseQuery.type.equals(type, ignoreCase = true)) this else awaitingBrowse()

internal fun ApplicationState.awaitingLive(query: LiveQuery): ApplicationState =
    copy(liveQuery = query, livePage = livePage?.copy(channels = emptyList(), next_cursor = null), livePageError = null, liveAwaiting = true)

internal fun ApplicationState.awaitingLibrary(query: LibraryQuery): ApplicationState {
    val page = libraryPage
    if (page == null || page.query.sameList(query)) return copy(libraryQuery = query)
    return copy(libraryQuery = query, libraryPage = page.copy(cards = emptyList(), statistics = emptyList(), next_cursor = null),
        libraryPageError = null)
}

internal fun ApplicationState.enteringHome(profile: String): ApplicationState =
    copy(screen = Screen.Home, home = null, profileToOpen = profile, homeGenres = null, homeRowBusy = emptySet(),
        homeRowErrors = emptyMap(), error = null, addonsLoaded = false, addonTracking = emptyMap())
