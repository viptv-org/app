package org.viptv.app.state

import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.connection.firstPage
import org.viptv.app.features.library.sameList
import org.viptv.app.features.library.values
import org.viptv.app.features.search.answered
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LibrarySnapshot
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery

internal val BROWSE_LISTS = setOf(Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime)
private const val SHOWN_LISTS_PER_PROFILE = 8

internal sealed interface ShownList { val profile: String? }
internal data class ShownLive(override val profile: String?, val query: LiveQuery, val favoritesOnly: Boolean, val page: LivePage) : ShownList
internal data class ShownLibrary(override val profile: String?, val page: LibrarySnapshot) : ShownList
internal data class ShownBrowse(override val profile: String?, val screen: Screen, val query: BrowseQuery, val cards: List<Card>, val next: String?) : ShownList

private fun ShownList.sameList(other: ShownList): Boolean = profile == other.profile && when (this) {
    is ShownLive -> other is ShownLive && query == other.query && favoritesOnly == other.favoritesOnly
    is ShownLibrary -> other is ShownLibrary && page.query.sameList(other.page.query)
    is ShownBrowse -> other is ShownBrowse && screen == other.screen && query == other.query
}

internal class ShownLists {
    private data class Remembered(val list: ShownList, val rules: Revisions?)
    private val lists = atomic(emptyList<Remembered>())
    fun remember(list: ShownList, rules: Revisions?) = lists.update { all ->
        val (own, others) = all.filterNot { it.list.sameList(list) }.partition { it.list.profile == list.profile }
        listOf(Remembered(list, rules)) + own.take(SHOWN_LISTS_PER_PROFILE - 1) + others
    }
    fun of(profile: String?, rules: Revisions?): List<ShownList> =
        lists.value.filter { it.list.profile == profile && it.rules == rules }.map { it.list }
    fun clear() { lists.value = emptyList() }
}

internal fun ApplicationState.listAwaiting(screen: Screen): Boolean = outdated(screen) || when (screen) {
    Screen.Live -> liveAwaiting
    Screen.Library -> libraryPage?.query?.sameList(libraryQuery) != true
    in BROWSE_LISTS -> browseFor != screen
    Screen.Search -> searchTerm.isNotBlank() && (searchFor != searchTerm || !searchRows.all(SearchResultRow::answered))
    Screen.ContinueWatching -> continueWatching?.profile != selectedProfile
    else -> false
}

internal fun ApplicationState.asks(list: Screen): Any? = when (list) {
    Screen.Live -> liveQuery.copy(offset = 0) to liveFavoritesOnly
    Screen.Library -> libraryQuery.values()
    in BROWSE_LISTS -> askedBrowse(list).firstPage()
    Screen.Calendar -> listOf(calendarType, calendarWeek, calendarMonth, calendarUseWeek)
    Screen.Search -> searchTerm
    else -> null
}

private fun ApplicationState.stillAsks(list: Screen, asked: Any?): Boolean {
    fun resolved(question: Any?) = if (question is BrowseQuery) question.resolved(browseControls) else question
    return resolved(asks(list)) == resolved(asked)
}

private fun ApplicationState.emptyUntilAnswered(list: Screen): Boolean = when (list) {
    Screen.Live -> livePage?.channels.isNullOrEmpty()
    Screen.Library -> libraryPage?.cards.isNullOrEmpty()
    Screen.History -> history.isEmpty()
    Screen.Calendar -> true
    else -> false
}

internal fun ApplicationController.reading(list: Screen): Boolean =
    pageRead(list.name)?.let { it.job?.isActive == true && mutable.value.stillAsks(list, it.asked) } == true

private fun ApplicationController.awaits(list: Screen): Boolean = mutable.value.let { state ->
    state.listAwaiting(list) || pageRead(list.name)?.answered == false && state.emptyUntilAnswered(list)
}

private fun ApplicationState.shownList(): ShownList? {
    if (listAwaiting(screen)) return null
    return when (screen) {
        Screen.Live -> livePage?.takeIf { it.channels.isNotEmpty() }?.let { ShownLive(selectedProfile, liveQuery.copy(offset = 0), liveFavoritesOnly, it) }
        Screen.Library -> libraryPage?.takeIf { it.cards.isNotEmpty() }?.let { ShownLibrary(selectedProfile, it) }
        in BROWSE_LISTS -> browseCards.takeIf { it.isNotEmpty() }?.let { ShownBrowse(selectedProfile, screen, browseQuery.firstPage(), it, browseNext) }
        else -> null
    }
}

private fun ApplicationState.matchesLiveFilter(channel: LiveChannel): Boolean {
    val query = liveQuery
    return (query.group_id == null || channel.group_id == query.group_id || query.group_id in channel.group_ids) &&
        (query.connection_id == null || channel.connection_id == query.connection_id) &&
        (query.search == null || channel.card.title.contains(query.search, ignoreCase = true)) &&
        (!liveFavoritesOnly || isLiveFavorite(channel.id))
}

// Rows drawn under a filter always belong to it: the query's own rows, else remembered rows it keeps, else placeholders.
private fun ApplicationState.withShownRows(shown: List<ShownList>): ApplicationState = when (screen) {
    Screen.Live -> {
        val lives = shown.filterIsInstance<ShownLive>()
        val exact = lives.firstOrNull { it.query == liveQuery.copy(offset = 0) && it.favoritesOnly == liveFavoritesOnly }
        val latest = lives.firstOrNull()
        when {
            livePage?.channels?.isNotEmpty() == true -> this
            exact != null -> copy(livePage = exact.page)
            latest != null -> copy(livePage = (livePage ?: latest.page).copy(
                channels = latest.page.channels.filter(::matchesLiveFilter), next_cursor = null))
            else -> this
        }
    }
    Screen.Library -> shown.filterIsInstance<ShownLibrary>().firstOrNull { it.page.query.sameList(libraryQuery) }
        ?.takeIf { libraryPage?.cards.isNullOrEmpty() }?.let { copy(libraryPage = it.page) } ?: this
    in BROWSE_LISTS -> shown.filterIsInstance<ShownBrowse>().firstOrNull { it.screen == screen && it.query == browseQuery.firstPage() }
        ?.takeIf { browseCards.isEmpty() }?.let { copy(browseCards = it.cards, browseNext = it.next) } ?: this
    else -> this
}

internal fun ApplicationController.rememberShownList() {
    mutable.value.shownList()?.let { shownLists.remember(it, freshness.listingRules()) }
}

// A list whose load was cancelled by leaving it shows rows that match its filter and reloads in place on every way back.
internal fun ApplicationController.resumeAwaitingList() {
    val state = mutable.value
    val screen = state.screen
    if (!awaits(screen) || (reading(screen) && !state.outdated(screen))) return
    val shown = shownLists.of(state.selectedProfile, freshness.listingRules())
    updateState { if (it.screen == screen) it.withoutOutdatedRows().withShownRows(shown) else it }
    when (screen) {
        Screen.Live -> readList(screen) { loadLive(mutable.value.liveQuery.copy(offset = 0)) }
        Screen.Library -> readList(screen) { loadLibraryPage() }
        in BROWSE_LISTS -> readBrowse(mutable.value.browseQuery) { it }
        Screen.Calendar -> if (connection != null) {
            val part = mutable.value.let { it.calendarEntries.isNotEmpty() && it.stillAsks(screen, pageRead(screen.name)?.asked) }
            readList(screen) { loadCalendar(inPlace = part) }
        }
        Screen.History -> loadHistory()
        Screen.ContinueWatching -> loadContinueWatching()
        Screen.Search -> { loadTrendingSearches(); search(mutable.value.searchTerm, retry = true) }
        else -> Unit
    }
}
