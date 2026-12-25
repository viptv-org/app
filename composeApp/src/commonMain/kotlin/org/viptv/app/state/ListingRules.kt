package org.viptv.app.state

import org.viptv.app.connection.firstPage
import org.viptv.engine.wire.DetailSnapshot

internal fun ApplicationState.outdated(list: Screen): Boolean = list in LISTS && (listedUnder[list] ?: 0L) != listingRules

internal fun ApplicationState.underRules(list: Screen, rules: Long): ApplicationState = copy(listedUnder = listedUnder + (list to rules))

internal fun ApplicationState.listed(list: Screen, rules: Long): ApplicationState = underRules(list, rules).answering(list)

internal fun listsOn(screen: Screen): Set<Screen> =
    if (screen == Screen.Library) setOf(Screen.Library, Screen.ContinueWatching) else setOf(screen)

internal fun ApplicationState.withoutRows(list: Screen): ApplicationState = when (list) {
    in BROWSE_LISTS -> awaitingBrowse().copy(browseControls = null)
    Screen.Library -> copy(libraryPage = null, libraryPageError = null)
    Screen.Live -> copy(livePage = null, livePageError = null, liveRecent = emptyList(), liveGuides = emptyMap(), liveGuideChannel = null)
    Screen.Calendar -> copy(calendarEntries = emptyList(), calendarSources = null)
    Screen.History -> copy(history = emptyList())
    Screen.ContinueWatching -> copy(continueWatchingRead = null, continueWatchingPageError = null)
    Screen.Search -> withoutSearchResults()
    else -> this
}.unanswered(list)

internal fun ApplicationState.withoutOutdatedRows(): ApplicationState =
    listsOn(screen).filter(::outdated).fold(this) { state, list -> state.withoutRows(list) }

private fun ApplicationState.underNewRules(): ApplicationState {
    val shown = when {
        screen in BROWSE_LISTS -> BROWSE_LISTS
        screen == Screen.Player && playback?.live == true -> setOf(Screen.Live)
        else -> listsOn(screen)
    }
    val titleOpen = screen in DETAIL_SCREENS || screen == Screen.Player || settingsReturnsToPlayer
    return (LISTS - shown).fold(this) { state, list -> state.withoutRows(list) }.copy(
        listingRules = listingRules + 1, library = emptyList(), trendingSearches = emptyList(),
        homeRowBusy = emptySet(), homeRowErrors = emptyMap(), wholeLists = emptySet(),
        detail = detail.takeIf { titleOpen }, detailShell = detailShell && titleOpen,
        detailHistory = detailHistory.map { it.copy(detail = DetailSnapshot(item = it.detail.item, episodes = emptyList()), shell = true) })
}

internal fun ApplicationController.dropListedTitles() {
    shownLists.clear()
    homeRowsBelow?.cancel(); homeRowsBelow = null
    resetLiveRecent()
    updateState { it.underNewRules() }
}

// Adopting the revisions first would leave nothing to compare them with.
internal fun ApplicationController.loadedTitlesStay(revisions: Revisions?): Boolean {
    if (local != null || freshness.titlesStay(revisions)) return true
    dropListedTitles()
    return false
}

internal suspend fun <T> ApplicationController.underCurrentRules(read: suspend () -> T): T {
    while (true) {
        val rules = mutable.value.listingRules
        val result = read()
        if (mutable.value.listingRules == rules) return result
    }
}

internal suspend fun ApplicationController.reloadListOnDisplay(owner: QuietOwner) {
    while (current(owner) && mutable.value.run { outdated(screen) && !(screen in BROWSE_LISTS && browseFailed()) }) {
        val viewers = job?.takeIf { it.isActive }
        if (viewers != null) { viewers.join(); continue }
        val screen = mutable.value.screen
        run(quiet = true) { reloadInPlace(screen) }
        val reload = job ?: return
        reload.join()
        if (job === reload) return
    }
}

internal suspend fun ApplicationController.reloadInPlace(screen: Screen) {
    try {
        when (screen) {
            in BROWSE_LISTS -> loadBrowse(mutable.value.askedBrowse().firstPage(), inPlace = true)
            Screen.Library -> {
                loadLibraryPage()
                if (mutable.value.continueWatching != null) readContinueWatching()
            }
            Screen.Live -> loadLive(mutable.value.liveQuery.copy(offset = 0))
            Screen.Calendar -> loadCalendar(inPlace = true)
            Screen.History -> readHistory()
            Screen.ContinueWatching -> readContinueWatching()
            Screen.Search -> { loadTrendingSearches(); readSearch(mutable.value.searchTerm, inPlace = true) }
            else -> Unit
        }
    } finally { updateState { it.withoutOutdatedRows() } }
}
