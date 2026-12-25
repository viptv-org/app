package org.viptv.app.state

import org.viptv.app.connection.SearchResultRow
import org.viptv.app.connection.firstPage
import org.viptv.app.features.library.values
import org.viptv.app.features.search.answered

internal val LISTS = restoredListScreens + Screen.Search

data class ListQuestion(val profile: String?, val filter: Any? = null)

internal fun ApplicationState.asks(list: Screen): ListQuestion? = when (list) {
    in BROWSE_LISTS -> ListQuestion(selectedProfile, askedList(list).firstPage())
    Screen.Live -> ListQuestion(selectedProfile, liveQuery.copy(offset = 0) to liveFavoritesOnly)
    Screen.Library -> ListQuestion(selectedProfile, libraryQuery.values())
    Screen.Calendar -> ListQuestion(selectedProfile, listOf(calendarType, calendarUseWeek, if (calendarUseWeek) calendarWeek else calendarMonth))
    Screen.Search -> searchTerm.takeIf(String::isNotBlank)?.let { ListQuestion(selectedProfile, it) }
    Screen.History, Screen.ContinueWatching -> ListQuestion(selectedProfile)
    else -> null
}

// The browse tabs draw the same rows, so an answer for one of them is never an answer for another.
private fun sharingRows(list: Screen): Set<Screen> = if (list in BROWSE_LISTS) BROWSE_LISTS else setOf(list)

internal fun ApplicationState.unanswered(list: Screen): ApplicationState = copy(listAnswers = listAnswers - sharingRows(list))

internal fun ApplicationState.answering(list: Screen): ApplicationState {
    val question = if (list in BROWSE_LISTS) ListQuestion(selectedProfile, browseQuery.firstPage()) else asks(list)
    return unanswered(list).let { if (question == null) it else it.copy(listAnswers = it.listAnswers + (list to question)) }
}

internal fun ApplicationState.listAwaiting(list: Screen): Boolean = outdated(list) || asks(list)?.let { question ->
    listAnswers[list] != question || list == Screen.Search && !searchRows.all(SearchResultRow::answered)
} == true

private fun ApplicationState.answersAnother(list: Screen): Boolean = listAnswers.any { (answered, question) ->
    answered in sharingRows(list) && (answered != list || question != asks(list))
}

private fun ApplicationState.awaiting(list: Screen): ApplicationState = when (list) {
    in BROWSE_LISTS -> awaitingBrowse()
    Screen.Live -> awaitingLive(liveQuery)
    Screen.Library -> awaitingLibrary(libraryQuery)
    Screen.Calendar -> awaitingCalendar()
    else -> this
}.let { if (it.hasRows(list)) it.withoutRows(list) else it }

internal fun ApplicationState.withOwnRows(): ApplicationState = listsOn(screen).fold(withoutOutdatedRows()) { state, list ->
    if (state.answersAnother(list)) state.awaiting(list) else state
}

internal fun ApplicationState.hasRows(list: Screen): Boolean = when (list) {
    in BROWSE_LISTS -> browseCards.isNotEmpty()
    Screen.Live -> livePage?.channels?.isNotEmpty() == true
    Screen.Library -> libraryPage?.cards?.isNotEmpty() == true
    Screen.Calendar -> calendarEntries.isNotEmpty()
    Screen.Search -> searchRows.isNotEmpty()
    Screen.History -> history.isNotEmpty()
    Screen.ContinueWatching -> continueWatching?.cards?.isNotEmpty() == true
    else -> false
}

internal fun ApplicationState.askingAgain(list: Screen): ApplicationState = if (hasRows(list)) this else unanswered(list)
