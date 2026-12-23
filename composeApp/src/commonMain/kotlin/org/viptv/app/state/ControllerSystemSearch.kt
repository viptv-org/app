package org.viptv.app.state

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.viptv.engine.wire.Card

internal const val SYSTEM_SEARCH_QUERY_LIMIT = 128

class SystemSearchRequest internal constructor(val query: String, val play: Boolean, val fromLaunch: Boolean) {
    override fun toString() = "SystemSearchRequest(play=$play, query=<redacted>)"
}

fun ApplicationController.offerSystemSearch(query: String, play: Boolean) {
    val fromLaunch = mutable.value.starting
    cancelSystemSearch()
    systemSearchRequest.value = SystemSearchRequest(query.trim().take(SYSTEM_SEARCH_QUERY_LIMIT), play, fromLaunch)
    deliverSystemSearch()
}

fun ApplicationController.deliverSystemSearch() {
    val request = systemSearchRequest.value ?: return
    val current = mutable.value
    if (current.starting || current.selectedProfile == null || current.profileToOpen != null ||
        current.profileSetup != null || current.householdPinTitle != null || current.screen in beforeProfile) return
    systemSearchRequest.value = null
    if (request.fromLaunch) {
        navigationRestoreJob?.cancel()
        navigationRestoreJob = null
        updateState { it.copy(navBack = emptyList(), navForward = emptyList(), detailHistory = emptyList()) }
    }
    if (request.play) playSystemSearch(request.query, request.fromLaunch) else openSystemSearch(request.query, request.fromLaunch)
}

internal fun ApplicationController.cancelSystemSearch() {
    systemSearchRequest.value = null
    playFromSearchJob?.cancel()
    playFromSearchJob = null
    resumeFromSearchJob?.cancel()
    resumeFromSearchJob = null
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

private fun ApplicationController.openSystemSearch(query: String, fromLaunch: Boolean) {
    cancelDetailSourcePreview()
    cancelSourceDetail()
    lastSearchedTerm = null
    val focusResults = query.isNotEmpty()
    val serial = ++systemSearchSerial
    updateState { state ->
        state.copy(detail = null, detailFocus = null, detailHistory = emptyList(), sourceTitle = null, systemSearch = serial,
            searchTerm = query, searchFilters = emptySet(), pendingDetailSeason = null, searchFocusResults = focusResults,
            results = emptyList(), searchRows = emptyList(),
            navBack = if (fromLaunch) emptyList() else state.navBack,
            navForward = if (fromLaunch) emptyList() else state.navForward).withoutSourceList()
    }
    navigate(Screen.Search, record = !fromLaunch)
    if (query.isEmpty()) run(quiet = true) {} else search(query, retry = true)
}

private fun ApplicationController.playSystemSearch(query: String, fromLaunch: Boolean) {
    if (query.isEmpty()) {
        val current = mutable.value
        if (current.home != null) {
            resumeFirstContinueOrHome()
            return
        }
        if (current.offlineSession || current.offline || offlineStart) {
            navigate(Screen.Home, record = false)
            return
        }
        if (fromLaunch && current.screen != Screen.Home) navigate(Screen.Home, record = false)
        waitForHomeToResume()
        return
    }
    openSystemSearch(query, fromLaunch)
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

private fun ApplicationController.waitForHomeToResume() {
    val profile = mutable.value.selectedProfile ?: return
    val remote = connection
    val device = local
    resumeFromSearchJob?.cancel()
    resumeFromSearchJob = scope.launch {
        val settled = mutable.first { state ->
            connection !== remote || local !== device || state.selectedProfile != profile ||
                state.offlineSession || state.offline || offlineStart ||
                state.screen != Screen.Home || state.home != null ||
                (state.error != null && !state.busy)
        }
        if (connection !== remote || local !== device || settled.selectedProfile != profile) return@launch
        val offline = settled.offlineSession || settled.offline || offlineStart
        if (settled.screen != Screen.Home && !offline) return@launch
        if (offline) {
            navigate(Screen.Home, record = false)
            return@launch
        }
        if (settled.home != null) resumeFirstContinueOrHome() else navigate(Screen.Home, record = false)
    }
}

private fun ApplicationController.resumeFirstContinueOrHome() {
    val first = mutable.value.continuingCards().firstOrNull()
    if (first == null || first.isFinished()) navigate(Screen.Home, record = false)
    if (first != null) continueTitle(first)
}
