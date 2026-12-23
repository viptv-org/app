package org.viptv.app.state

import kotlinx.coroutines.launch
import org.viptv.engine.wire.Card

internal const val SYSTEM_SEARCH_QUERY_LIMIT = 128

class SystemSearchRequest internal constructor(val query: String, val play: Boolean) {
    override fun toString() = "SystemSearchRequest(play=$play, query=<redacted>)"
}

fun ApplicationController.offerSystemSearch(query: String, play: Boolean) {
    cancelSystemSearch()
    systemSearchRequest.value = SystemSearchRequest(query.trim().take(SYSTEM_SEARCH_QUERY_LIMIT), play)
    deliverSystemSearch()
}

fun ApplicationController.deliverSystemSearch() {
    val request = systemSearchRequest.value ?: return
    val current = mutable.value
    if (current.starting || current.selectedProfile == null || current.profileToOpen != null ||
        current.profileSetup != null || current.householdPinTitle != null || current.screen in beforeProfile) return
    systemSearchRequest.value = null
    if (request.play) playSystemSearch(request.query) else openSystemSearch(request.query)
}

internal fun ApplicationController.cancelSystemSearch() {
    systemSearchRequest.value = null
    playFromSearchJob?.cancel()
    playFromSearchJob = null
}

internal fun unambiguousSearchMatch(query: String, results: List<Card>): Card? {
    val wanted = searchTitleKey(query)
    if (wanted.isEmpty()) return null
    return results.filter { searchTitleKey(it.title) == wanted }.distinctBy { it.identity }.singleOrNull()
}

private val searchTitleSpaces = Regex("\\s+")

private fun searchTitleKey(title: String) = title.lowercase()
    .map { if (it.isLetterOrDigit()) it else ' ' }
    .joinToString("")
    .trim()
    .replace(searchTitleSpaces, " ")

private fun ApplicationController.openSystemSearch(query: String) {
    cancelDetailSourcePreview()
    cancelSourceDetail()
    lastSearchedTerm = null
    updateState { state ->
        state.copy(detail = null, detailFocus = null, detailHistory = emptyList(), sourceTitle = null,
            searchTerm = query, searchFilters = emptySet(), pendingDetailSeason = null, searchFocusResults = false,
            results = emptyList(), searchRows = emptyList()).withoutSourceList()
    }
    navigate(Screen.Search)
    if (query.isEmpty()) run(quiet = true) {}
    else search(query, retry = true)
}

private fun ApplicationController.playSystemSearch(query: String) {
    if (query.isEmpty()) {
        val first = mutable.value.continuingCards().firstOrNull()
        if (first != null) playTitle(first) else navigate(Screen.Home, record = false)
        return
    }
    openSystemSearch(query)
    val search = job
    val operation = generation
    val profile = mutable.value.selectedProfile
    val remote = connection
    val device = local
    playFromSearchJob = scope.launch {
        search?.join()
        val current = mutable.value
        if (generation != operation || current.screen != Screen.Search || current.searchTerm != query ||
            current.selectedProfile != profile || connection !== remote || local !== device) return@launch
        val match = unambiguousSearchMatch(query, current.results) ?: return@launch
        playTitle(match)
    }
}
