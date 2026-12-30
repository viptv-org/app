package org.viptv.app.state

import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.*
import org.viptv.app.components.ShowBackgrounds
import org.viptv.app.connection.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.SourceCandidate
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.home.MY_LIST_ROW
import org.viptv.app.features.search.answered
import org.viptv.app.features.search.offersRetry

fun ApplicationController.retryHome() = askOnce("Home") { refresh(); job }

fun ApplicationController.refresh() = run {
    val pending = mutable.value.profileToOpen?.takeIf { mutable.value.screen == Screen.Home && mutable.value.home == null }
    if (pending != null) { openProfile(pending); return@run }
    if (mutable.value.policyRefreshNeeded) {
        joinWrites(MutationKind.Preference, MutationKind.Profile)
        if (!mutable.value.policyRefreshNeeded) return@run
    }
    progressJob?.join()
    val profile = mutable.value.selectedProfile
    val device = local
    val start = readStart()
    val result = device?.bootstrap(profile) ?: requireNotNull(connection).bootstrapWholeHome()
    val refreshed = if (profile != null && result.selected == profile && device != null)
        result.copy(home = device.refreshHome(profile), continuation = continuationShown(device, profile)) else result
    currentCoroutineContext().ensureActive()
    if (refreshed.selected != profile) accept(refreshed, busy = true)
    else if (mutable.value.screen == Screen.Home) refreshSnapshot(start, refreshed, refreshDiscovery = true)
    else {
        publishHomeRead(start, refreshed.home, refreshed.homeWhole, loadedTitlesStay(refreshed.revisions)) { state, home ->
            state.withSettings(refreshed.preferences, refreshed.profileManagement)
                .copy(home = home, homeRowBusy = emptySet(), homeRowErrors = emptyMap())
        }
        adoptContinuation(start, refreshed.continuation)
        freshness.homeBuilt(refreshed.revisions)
        mutable.value.screen.let { if (mutable.value.outdated(it)) reloadInPlace(it) }
    }
}

private const val HOME_ROW_LIMIT = 60

fun ApplicationController.homeRowPage(rowId: String) {
    val home = mutable.value.home ?: return
    val row = home.rows.find { it.id == rowId } ?: return
    val cursor = row.next_cursor ?: return
    if (row.state != RowState.READY || rowId in mutable.value.homeRowBusy) return
    val profile = mutable.value.selectedProfile ?: return
    val query = row.pageQuery() ?: return
    if (row.cards.size >= HOME_ROW_LIMIT) {
        updateState { state ->
            val shown = state.home ?: return@updateState state
            state.copy(home = shown.copy(rows = shown.rows.map { row -> if (row.id == rowId) row.copy(next_cursor = null) else row }))
        }
        return
    }
    val remote = connection
    val device = local
    val homeScope = home.scope.owner()
    val operation = generation
    val rules = mutable.value.listingRules
    fun current() = generation == operation && mutable.value.listingRules == rules && mutable.value.screen == Screen.Home &&
        mutable.value.selectedProfile == profile && mutable.value.home?.scope?.owner() == homeScope &&
        connection === remote && local === device
    updateState { it.copy(homeRowBusy = it.homeRowBusy + rowId, homeRowErrors = it.homeRowErrors - rowId) }
    scope.launch {
        try {
            val page = when {
                device != null -> device.browse(profile, query.browseQuery(cursor.toIntOrNull() ?: return@launch))
                remote != null -> remote.homeRowPage(row, cursor)
                else -> return@launch
            }
            if (!current()) return@launch
            val loaded = mutable.value.home ?: return@launch
            val target = loaded.rows.find { it.id == rowId } ?: return@launch
            val known = (target.cards + page.cards).distinctBy(::cardLookupKey)
            val merged = known.take(HOME_ROW_LIMIT)
            val more = known.size > target.cards.size && known.size < HOME_ROW_LIMIT
            val next = if (more) advancedCursor(page.next_cursor, cursor) else null
            val whole = page.next_cursor == null && known.size == merged.size
            updateState { state ->
                val home = state.home?.takeIf { state.listingRules == rules } ?: return@updateState state
                state.copy(wholeLists = if (whole) state.wholeLists + listOfNotNull(target.browse) else state.wholeLists,
                    home = home.copy(rows = home.rows.map { row ->
                    if (row.id == rowId) row.copy(cards = merged, next_cursor = next,
                        state = if (merged.isEmpty()) RowState.EMPTY else RowState.READY) else row }))
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (current()) {
                if (error is RemoteFailure && error.sessionExpired && device == null) {
                    releaseRemotePlayback(); remote?.close(); connection = null
                    mutable.value = ApplicationState(error = "Session expired. Sign in again.")
                } else updateState { it.copy(
                    homeRowErrors = it.homeRowErrors + (rowId to "Could not load more titles. Try again.")) }
            }
        } finally {
            updateState { state ->
                if (rowId in state.homeRowBusy && state.listingRules == rules && state.home?.scope?.owner() == homeScope)
                    state.copy(homeRowBusy = state.homeRowBusy - rowId) else state
            }
        }
    }
}

private fun advancedCursor(next: String?, current: String): String? {
    next ?: return null
    if (next == current) return null
    val candidate = next.toIntOrNull()
    val from = current.toIntOrNull()
    return if (candidate != null && from != null && candidate <= from) null else next
}

fun ApplicationController.editSearch(edit: (String) -> String) = search(edit(mutable.value.searchTerm))

fun ApplicationController.searchFilters(filters: Set<String>) = updateState { it.copy(searchFilters = filters) }

fun ApplicationController.retrySearch() {
    val state = mutable.value
    val failed = state.error != null || state.searchRows.any(SearchResultRow::offersRetry)
    if (failed || !reading(Screen.Search)) search(state.searchTerm, retry = true)
}

fun ApplicationController.submitSearch() {
    if (mutable.value.screen == Screen.Search) recordSearch(mutable.value.searchTerm)
}

fun ApplicationController.openSearchResult(card: Card) {
    if (mutable.value.screen == Screen.Search) recordSearch(mutable.value.searchTerm)
    open(card)
}

private const val MAX_RECENT_SEARCHES = 8
private const val MAX_TRENDING_SEARCHES = 5

private fun ApplicationController.recordSearch(term: String) {
    val normalized = term.trim()
    if (normalized.isBlank()) return
    val profile = mutable.value.selectedProfile ?: return
    val recent = (listOf(normalized) + mutable.value.recentSearches.filterNot { it.equals(normalized, ignoreCase = true) })
        .take(MAX_RECENT_SEARCHES)
    updateState { it.copy(recentSearches = recent) }
    scope.launch {
        try { sessionStore.saveRecentSearches(profile, recent) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
}

fun ApplicationController.loadRecentSearches(profile: String) {
    scope.launch {
        val recent = try { sessionStore.recentSearches(profile) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { emptyList() }
        if (mutable.value.selectedProfile == profile && recent.isNotEmpty())
            updateState { it.copy(recentSearches = recent) }
    }
}

fun ApplicationController.clearRecentSearches() {
    val profile = mutable.value.selectedProfile ?: return
    updateState { it.copy(recentSearches = emptyList()) }
    scope.launch {
        try { sessionStore.saveRecentSearches(profile, emptyList()) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
}

private fun HomeRow.isPersonalRail(): Boolean =
    id == CONTINUE_ROW || id == MY_LIST_ROW || provider_id == "library"

fun ApplicationController.loadTrendingSearches() {
    if (mutable.value.trendingSearches.isNotEmpty()) return
    val titles = mutable.value.home?.rows.orEmpty()
        .filter { it.state == RowState.READY && !it.isPersonalRail() }
        .flatMap { row -> row.cards.asSequence().mapNotNull { it.title.takeIf(String::isNotBlank) } }
        .distinctBy { it.lowercase() }
        .take(MAX_TRENDING_SEARCHES)
        .toList()
    if (titles.isNotEmpty()) updateState { it.copy(trendingSearches = titles) }
}

fun ApplicationController.search(term: String, retry: Boolean = false) {
    val unchanged = term == mutable.value.searchTerm
    if (!retry && unchanged && term == lastSearchedTerm) return
    if (!unchanged) updateState { state ->
        val asked = state.copy(searchFocusResults = false, systemSearch = 0, pendingDetailSeason = null, searchTerm = term)
        if (term.isBlank()) asked.withoutSearchResults() else asked
    }
    rememberNavigation()
    readList(Screen.Search, pending = { state -> if (retry) state.askingFailedGroupsAgain() else state }) { readSearch(term) }
}

internal fun ApplicationState.withoutSearchResults(): ApplicationState = copy(results = emptyList(), searchRows = emptyList()).unanswered(Screen.Search)

private fun ApplicationState.askingFailedGroupsAgain(): ApplicationState = copy(searchRows = searchRows.map { row ->
    if (row.offersRetry()) row.copy(state = "Loading", message = null, error_code = null) else row
})

private fun ApplicationState.failingUnansweredGroups(): ApplicationState =
    copy(searchRows = searchRows.map { if (it.answered()) it else it.copy(state = "Failed") })

internal suspend fun ApplicationController.readSearch(term: String, inPlace: Boolean = false) {
    val operation = generation
    val rules = mutable.value.listingRules
    val profile = mutable.value.selectedProfile
    val remote = connection
    val device = local
    fun session() = generation == operation && mutable.value.searchTerm == term &&
        mutable.value.selectedProfile == profile && connection === remote && local === device
    fun onSearch() = session() && mutable.value.screen == Screen.Search
    if (!inPlace) delay(300)
    lastSearchedTerm = term
    val failure = try {
        when {
            term.isBlank() -> if (session()) updateState { it.withoutSearchResults() }
            remote != null -> if (session()) searchRemote(remote, term, inPlace, ::session)
            device != null -> if (session()) searchLocal(device, requireNotNull(profile), term, ::session)
        }
        if (session()) updateState { it.listed(Screen.Search, rules) }
        null
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) { error }
    if (onSearch()) updateState { it.failingUnansweredGroups() }
    if (failure is RemoteFailure && failure.status == 401 && device == null) throw failure
    if (failure != null && onSearch()) updateState { it.copy(error = searchFailure(failure), errorCode = (failure as? RemoteFailure)?.code) }
}

private suspend fun ApplicationController.searchRemote(remote: RemoteConnection, term: String, inPlace: Boolean, session: () -> Boolean) {
    var found = emptyList<SearchResultRow>()
    val streamed = withTimeoutOrNull(searchStreamTimeoutMillis) {
        remote.searchStreamResults(term) { event ->
            if (!session()) return@searchStreamResults
            when (event) {
                is SearchStreamEvent.Plan -> {
                    val shown = mutable.value.takeIf { !inPlace && it.listAnswers[Screen.Search] == it.asks(Screen.Search) }?.searchRows.orEmpty().associateBy { it.id }
                    found = event.rows.map { shown[it.id] ?: it }
                    if (!inPlace) updateState { it.copy(searchRows = found).answering(Screen.Search) }
                }
                is SearchStreamEvent.Row -> {
                    found = found.map { if (it.id == event.row.id) event.row else it }
                    if (!inPlace) updateState { state -> state.copy(searchRows = found, results = found.flatMap { it.cards }) }
                }
            }
        }
    }
    if (streamed == null) throw LocalFailure(SEARCH_TIMEOUT_MESSAGE)
    if (streamed) {
        if (inPlace && session()) updateState { state -> state.copy(searchRows = found, results = found.flatMap { it.cards }) }
        return
    }
    val grouped = remote.searchResults(term)
    val cards = if (grouped != null) grouped.rows.flatMap { it.cards } else remote.search(term).cards
    if (session()) updateState { it.copy(results = cards, searchRows = grouped?.rows.orEmpty()) }
}

private suspend fun ApplicationController.searchLocal(device: LocalConnection, profile: String, term: String, session: () -> Boolean) {
    val grouped = device.searchResults(profile, term)
    val cards = if (grouped != null) grouped.rows.flatMap { it.cards } else device.search(profile, term).cards
    if (session()) updateState { it.copy(results = cards, searchRows = grouped?.rows.orEmpty()) }
}

private const val SEARCH_TIMEOUT_MESSAGE = "Your server took too long to answer this search. Try again."

private fun ApplicationController.searchFailure(error: Exception): String = when {
    error is HttpRequestTimeoutException || error is SocketTimeoutException -> SEARCH_TIMEOUT_MESSAGE
    else -> failureMessage(error) ?: "Something went wrong. Try again."
}

data class SummaryCardsRead(val cards: Map<String, Card> = emptyMap(), val asked: Set<String> = emptySet())

val ApplicationState.summaryCards: Map<String, Card> get() = summaryCardsRead.cards

private suspend fun RemoteConnection.summaryDetail(card: Card): DetailSnapshot {
    try {
        return detail(card)
    } catch (failure: RemoteFailure) {
        if (!failure.metadataNotFound || card.provider_id != "simkl") throw failure
        if (card.metadata_origin != null && card.metadata_origin != MetadataOrigin("simkl")) throw failure
        val title = card.parent_identity ?: card.identity
        if (!title.id.startsWith("simkl:") || title.episode != null || title.edition != null) throw failure
        val imdb = title.imdbId() ?: throw failure
        if (title.ids.any { it.namespace == "imdb" && it.value != imdb }) throw failure
        val expected = title.copy(id = imdb, ids = emptyList())
        if (!publicImdbIdentity(expected)) throw failure
        val resolved = detail(title.kind, imdb, limit = 1)
        if (!compatiblePublicIdentity(expected, resolved.item.identity)) throw failure
        return resolved
    }
}

fun ApplicationController.enrichSummary(card: Card) {
    val key = card.identity.id
    val sparse = card.logo.isNullOrBlank() || card.description.isNullOrBlank()
    if (!sparse) return
    val profile = mutable.value.selectedProfile ?: return
    if (key in mutable.value.summaryCardsRead.asked) return
    val device = local
    val remote = connection
    if (device == null && remote == null) return
    updateState { it.copy(summaryCardsRead = it.summaryCardsRead.copy(asked = it.summaryCardsRead.asked + key)) }
    scope.launch {
        val detail = try {
            device?.detail(profile, card) ?: remote?.summaryDetail(card)
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
        if (mutable.value.selectedProfile != profile || local !== device || connection !== remote) return@launch
        if (detail == null) {
            updateState { it.copy(summaryCardsRead = it.summaryCardsRead.copy(asked = it.summaryCardsRead.asked - key)) }
            return@launch
        }
        val richer = detail.item
        val merged = card.copy(
            logo = card.logo?.takeIf { it.isNotBlank() } ?: richer.logo,
            description = if ((richer.description?.length ?: 0) > (card.description?.length ?: 0)) richer.description else card.description,
            landscape = card.landscape ?: richer.landscape,
            poster = card.poster ?: richer.poster,
            metadata = card.metadata ?: richer.metadata,
        )
        if (merged != card) updateState { it.copy(summaryCardsRead = it.summaryCardsRead.copy(cards = it.summaryCardsRead.cards + (key to merged))) }
    }
}

fun ApplicationController.open(card: Card, focus: DetailFocus? = null) {
    beginDetails()
    val navigation = navigationGeneration
    updateState { it.copy(detail = DetailSnapshot(item = card, episodes = emptyList()), detailShell = true, detailFocus = focus, detailFailures = emptyList()) }
    runPage { readDetail(card, navigation, focus) }
}

internal suspend fun ApplicationController.readDetail(card: Card, navigation: Long, focus: DetailFocus? = null) {
    val profile = requireNotNull(mutable.value.selectedProfile)
    val device = local
    val remote = connection
    var deferredRecs = false
    val read = try {
        readCurrentPage(navigation) { underCurrentRules {
            val onDevice = device?.detail(profile, card)
            if (onDevice != null) DetailRead(onDevice)
            else if (remote != null && remote.v4Supported) {
                val res = remote.detailV4(profile, card)
                deferredRecs = res.recommendationsDeferred
                res.detail
            } else requireNotNull(remote).detailRead(card)
        } } ?: return
    } catch (error: RemoteFailure) {
        checkAfterRefusal(error)
        val unresolved = error.titleNeedsSearch ?: throw error
        if (navigationGeneration == navigation) openTitleSearch(unresolved, after = job)
        return
    }
    val pendingSeason = mutable.value.pendingDetailSeason
    ShowBackgrounds.learn(read.detail.item)
    updateState { it.copy(detail = read.detail.withCardPresentation(card).withOpenedProgress(card),
        detailFocus = pendingSeason?.let { season -> DetailFocus(season) } ?: focus ?: read.focus
            ?: card.identity.episode?.let { coordinates -> DetailFocus(coordinates.season, coordinates.episode) },
        pendingDetailSeason = null, detailShell = false, detailFailures = read.detail.failures) }
    rememberNavigation()
    // Load external recommendations asynchronously so opening a movie/show never blocks on Simkl/discovery.
    if (deferredRecs && device == null && remote != null) {
        val rules = mutable.value.listingRules
        scope.launch {
            try {
                val recs = remote.detailRecommendationsV4(profile, card)
                if (navigationGeneration != navigation || connection !== remote || mutable.value.listingRules != rules || recs.isEmpty()) return@launch
                updateState { state ->
                    val current = state.detail ?: return@updateState state
                    if (current.recommendations.isNotEmpty()) state
                    else state.copy(detail = current.copy(recommendations = recs))
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { }
        }
    }
}

internal fun org.viptv.engine.wire.DetailSnapshot.withOpenedProgress(card: Card): org.viptv.engine.wire.DetailSnapshot {
    val progress = card.resumeProgress() ?: return this
    val coordinates = card.identity.episode
    if (coordinates == null && card.identity.kind != "series") {
        val item = this.item
        if (item.identity.kind == card.identity.kind && item.identity.id == card.identity.id &&
            !item.isFinished() && !item.isResuming())
            return copy(item = item.copy(progress = progress))
        return this
    }
    if (coordinates == null) return this
    val marked = episodes.map { existing ->
        val same = existing.identity.episode?.let {
            it.seasonNumber() == coordinates.seasonNumber() && it.episode == coordinates.episode
        } == true
        if (same && !existing.isFinished() && !existing.isResuming()) existing.copy(progress = progress) else existing
    }
    return if (marked == episodes) this else copy(episodes = marked)
}

fun ApplicationController.playTitle(card: Card) = playTitle(card, manualSelection = false)

private fun ApplicationController.automaticBestMatch(card: Card, manualSelection: Boolean): Boolean =
    !manualSelection && (card.direct_play || mutable.value.preferences?.preferences?.source_selection == "best")

private fun ApplicationController.playTitle(card: Card, manualSelection: Boolean, startOver: Boolean = false, forDownload: Boolean = false) {
    if (card.unnumberedEpisode()) {
        updateState { it.copy(error = UNNUMBERED_EPISODE) }
        return
    }
    val download = if (!manualSelection && !forDownload) completedDownloadFor(card) else null
    if (download != null && !catalogOnline()) { playDownload(download, startOver); return }
    if (offlineWithoutCopy()) return
    if (!beginPendingPlayback(card)) return
    cancelSourceDetail()
    sourcesManualSelection = manualSelection
    val navigation = navigationGeneration
    val before = mutable.value
    val origin = before.flowOrigin()
    val loadedDetail = before.detail?.takeIf { !before.detailShell && it.ownsCard(card) }
    val stagedDetail = if (loadedDetail == null) before.detail?.takeIf { before.detailShell && it.ownsCard(card) } else null
    val keptDetail = loadedDetail ?: stagedDetail
    val resolvedTarget = try { loadedDetail?.let { sourceTarget(card, it) } } catch (_: LocalFailure) { null }
    val directPlay = !forDownload && (card.direct_play || resolvedTarget?.direct_play == true || keptDetail?.item?.direct_play == true)
    val remembered = if (download == null && !manualSelection && !directPlay && before.preferences.rememberedSourceReuseEnabled())
        before.selectedProfile?.let { profile -> resolvedTarget?.let { sourceMemory.choice(profile, it) } ?: sourceMemory.choice(profile, card) } else null
    val quiet = download == null && (directPlay || remembered != null || automaticBestMatch(resolvedTarget ?: card, manualSelection))
    val seed = if (remembered == null && !forDownload && !directPlay) resolvedTarget?.let(::detailSourceSeed) else null
    releaseRemotePlayback()
    updateState { it.copy(detail = keptDetail, detailReturnScreen = origin, calendarEpisode = null, detailShell = stagedDetail != null) }
    openSources(resolvedTarget ?: card, returnTo = Screen.Details, playTap = card.takeIf { loadedDetail == null }, quiet = quiet, seed = seed?.preview, manualSelection = manualSelection, startOver = startOver,
        forDownload = forDownload)
    if (download != null) offerDownload(download, startOver)
    if (loadedDetail != null) {
        val target = try { sourceTarget(card, loadedDetail) } catch (error: LocalFailure) {
            updateState { state ->
                val screen = if (state.screen == Screen.Player && state.playback == null) Screen.Sources else state.screen
                state.copy(screen = screen, error = error.message, findingSources = false, pendingAction = null)
            }
            return
        }
        run { discoverSources(target, remembered, seed) }
        return
    }
    if (card.identity.episode != null && card.metadata_origin != null) {
        loadSourceDetail(card, navigation, remembered)
        run { discoverSources(card, remembered) }
        return
    }
    resolveSourceTarget(card, navigation, remembered)
}

private fun ApplicationController.showSourceDetail(detail: org.viptv.engine.wire.DetailSnapshot, card: Card, target: Card) {
    updateState { it.copy(detail = detail.withCardPresentation(card).withOpenedProgress(card), sourceReturnScreen = Screen.Details, sourceTitle = target, detailShell = false, detailFailures = emptyList()) }
}

private fun ApplicationController.resolveSourceTarget(card: Card, navigation: Long, reuse: RememberedSource? = null) {
    cancelSourceDetail()
    val profile = mutable.value.selectedProfile ?: return
    val remote = connection
    val device = local
    val entryScreen = mutable.value.screen
    fun current() = navigationGeneration == navigation &&
        connection === remote && local === device &&
        (mutable.value.screen in listOf(Screen.Sources, Screen.Details, Screen.Player) || mutable.value.screen == entryScreen) &&
        !mutable.value.viewerMovedOn(profile, card)
    sourceDetailJob = scope.launch {
        job?.let { retired -> retired.cancel(); retired.join() }
        val detail = try { device?.detail(profile, card) ?: requireNotNull(remote).detail(card) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { if (current()) resolveFailed(error, remote, device, onSelector = true); return@launch }
        if (!current()) return@launch
        val target = try { sourceTarget(card, detail) } catch (error: LocalFailure) {
            if (current()) resolveFailed(error, remote, device, onSelector = true)
            return@launch
        }
        showSourceDetail(detail, card, target)
        val activeReuse = reuse ?: if (!sourcesManualSelection && !target.direct_play && mutable.value.preferences.rememberedSourceReuseEnabled())
            sourceMemory.choice(profile, target) else null
        val autoStart = target.direct_play || activeReuse != null || automaticBestMatch(target, sourcesManualSelection)
        if (mutable.value.screen != Screen.Sources && !autoStart) return@launch
        // The controller's run, not the scope function: it cancels the job and sets `busy`.
        this@resolveSourceTarget.run { discoverSources(target, activeReuse) }
    }
}

private const val DETAILS_TIMEOUT = "Your server took too long to show this title. Try again."

private fun ApplicationController.resolveFailed(error: Exception, remote: RemoteConnection?, device: LocalConnection?, onSelector: Boolean) {
    clearPendingAction()
    if (error is RemoteFailure && error.sessionExpired && device == null) { expireSession(remote, device); return }
    checkAfterRefusal(error)
    val unresolved = (error as? RemoteFailure)?.titleNeedsSearch
    if (unresolved != null) { openTitleSearch(unresolved); return }
    val message = failureMessage(error)
    val retryable = error !is RemoteFailure || !error.metadataNotFound
    updateState { state ->
        when {
            state.screen == Screen.Details -> state.copy(error = message, findingSources = false, busy = false, detailRetryable = retryable)
            onSelector && state.screen == Screen.Sources -> state.copy(error = message, findingSources = false, busy = false, detailRetryable = retryable)
            onSelector && state.screen == Screen.Player && state.playback == null ->
                state.copy(screen = Screen.Sources, error = message, findingSources = false, busy = false, detailRetryable = retryable)
            state.playTapTitle != null -> state.copy(detailFailure = message, detailRetryable = retryable)
            else -> state
        }
    }
}

fun ApplicationController.retrySources() {
    if (mutable.value.screen == Screen.Sources) askOnce("Sources") { findSourcesAgain(); job }
}

private fun ApplicationController.findSourcesAgain() {
    val state = mutable.value
    val channel = livePlaybackChannel
    if (channel != null) {
        chooseLiveSources(channel, forCast = state.sourcesForCast, fallbackCard = state.sourceTitle)
        return
    }
    val card = state.sourceTitle ?: return
    sourcesScrolled = false
    updateState { it.copy(findingSources = true, openFailure = null) }
    run { discoverSources(card) }
}

fun ApplicationController.retryDetails() {
    if (mutable.value.screen == Screen.Details) askOnce("Details") { readDetailsAgain(); if (mutable.value.playTapTitle != null) sourceDetailJob else job }
}

private fun ApplicationController.readDetailsAgain() {
    val state = mutable.value
    val card = state.playTapTitle ?: state.detail?.item ?: return
    val navigation = navigationGeneration
    updateState { it.copy(error = null, detailFailure = null, detailPageError = null, detailPageRetryOffset = null, detailRetryable = true) }
    if (state.playTapTitle != null) {
        if (card.identity.episode != null && card.metadata_origin != null) loadSourceDetail(card, navigation)
        else resolveSourceTarget(card, navigation)
    } else {
        updateState { it.copy(detailShell = true) }
        runPage { readDetail(card, navigation, state.detailFocus) }
    }
}

private fun ApplicationController.loadSourceDetail(card: Card, navigation: Long, reuse: RememberedSource? = null) {
    cancelSourceDetail()
    val profile = mutable.value.selectedProfile ?: return
    val remote = connection
    val device = local
    val entryScreen = mutable.value.screen
    fun current() = navigationGeneration == navigation &&
        connection === remote && local === device &&
        (mutable.value.screen in listOf(Screen.Sources, Screen.Details, Screen.Player) || mutable.value.screen == entryScreen) &&
        !mutable.value.viewerMovedOn(profile, card)
    sourceDetailJob = scope.launch {
        val detail = try {
            withTimeoutOrNull(12_000) { device?.detail(profile, card) ?: requireNotNull(remote).detail(card) }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) { if (current()) resolveFailed(error, remote, device, onSelector = false); return@launch }
        if (detail == null) { if (current()) resolveFailed(LocalFailure(DETAILS_TIMEOUT), remote, device, onSelector = false); return@launch }
        if (!current()) return@launch
        val target = try { sourceTarget(card, detail) } catch (error: LocalFailure) {
            if (current()) resolveFailed(error, remote, device, onSelector = true)
            return@launch
        }
        showSourceDetail(detail, card, target)
        when {
            mutable.value.screen == Screen.Player && mutable.value.playback != null -> { loadNextEpisode(); loadPlaybackSeason() }
            card.metadata_origin != detail.item.metadata_origin &&
                (mutable.value.screen == Screen.Sources || reuse != null || target.direct_play || automaticBestMatch(target, sourcesManualSelection)) -> {
                val activeReuse = reuse ?: if (!sourcesManualSelection && !target.direct_play && mutable.value.preferences.rememberedSourceReuseEnabled())
                    sourceMemory.choice(profile, target) else null
                val quiet = target.direct_play || activeReuse != null || automaticBestMatch(target, sourcesManualSelection)
                openSources(target, returnTo = Screen.Details, playTap = mutable.value.playTapTitle, quiet = quiet, manualSelection = sourcesManualSelection,
                    startOver = mutable.value.sourcesStartOver, forDownload = mutable.value.sourcesForDownload, forCast = mutable.value.sourcesForCast)
                // The controller's run, not the scope function: it cancels the job and sets `busy`.
                this@loadSourceDetail.run { discoverSources(target, activeReuse) }
            }
        }
    }
}

internal fun ApplicationController.cancelSourceDetail() {
    sourceDetailJob?.cancel(); sourceDetailJob = null
}

private const val UNNUMBERED_EPISODE = "Choose a numbered episode from this title’s details."

private fun Card.unnumberedEpisode() = identity.episode?.episode?.let { it <= 0L } == true

fun ApplicationController.playTitleFromStart(card: Card) = playTitle(card, manualSelection = false, startOver = true)

internal fun ApplicationController.takeStartOver(): Boolean {
    val startOver = mutable.value.sourcesStartOver
    if (startOver) updateState { it.copy(sourcesStartOver = false) }
    return startOver
}

internal fun ApplicationController.takeRestart(): Boolean =
    takeStartOver() || mutable.value.bestMatch?.let { it.exhausted && it.startOver } == true

fun ApplicationController.openRemoteIdentity(kind: String, id: String) {
    beginDetails()
    val navigation = navigationGeneration
    runPage {
        val detail = readCurrentPage(navigation) { requireNotNull(connection).detail(kind, id) } ?: return@runPage
        updateState { it.copy(detail = detail, detailFailures = emptyList()) }
    }
}

fun ApplicationController.chooseSource(card: Card) = chooseSource(card, startPlayback = false)

internal fun ApplicationController.chooseSource(card: Card, startPlayback: Boolean, forDownload: Boolean = false, forCast: Boolean = false) {
    if (card.unnumberedEpisode()) {
        updateState { it.copy(error = UNNUMBERED_EPISODE) }
        return
    }
    val detailOwner = mutable.value.detail?.takeIf { !mutable.value.detailShell && it.ownsCard(card) }
    val effective = if (detailOwner?.item?.direct_play == true && !card.direct_play) card.copy(direct_play = true) else card
    if (effective.direct_play && !forDownload && !forCast) {
        playTitle(effective, manualSelection = false)
        return
    }
    // A title-level series must never reach stream providers as S0E0.
    if (effective.identity.kind == "series" && effective.identity.episode == null) {
        val detail = mutable.value.detail?.takeIf { !mutable.value.detailShell &&
            (it.item.identity == effective.identity && it.item.provider_id == effective.provider_id && it.item.metadata_origin == effective.metadata_origin || it.ownsCard(effective)) }
        if (detail == null) { playTitle(effective, manualSelection = !startPlayback, forDownload = forDownload); return }
        val target = try { sourceTarget(effective, detail) } catch (error: LocalFailure) {
            updateState { it.copy(error = error.message) }; return
        }
        chooseSource(target, startPlayback, forDownload, forCast); return
    }
    if (!beginPendingPlayback(effective)) return
    cancelSourceDetail()
    if (!forCast) releaseRemotePlayback()
    val preview = if (startPlayback) null else adoptDetailSourcePreview(effective)
    val returnTo = if (forCast) mutable.value.screen.castReturn(mutable.value)
        else if (mutable.value.screen == Screen.Downloads) Screen.Downloads
        else if (mutable.value.detail != null) Screen.Details else mutable.value.screen
    openSources(effective, returnTo = returnTo, startPlayback = startPlayback, seed = preview, manualSelection = !startPlayback,
        forDownload = forDownload, forCast = forCast)
    if (preview == null) run { discoverSources(effective) }
}

private fun ApplicationController.openSources(card: Card, returnTo: Screen, playTap: Card? = null, startPlayback: Boolean = false, quiet: Boolean = false,
    seed: DetailSourcePreview? = null, manualSelection: Boolean = false, startOver: Boolean = false, forDownload: Boolean = false, forCast: Boolean = false) {
    sourcesScrolled = false
    cancelLiveRecovery()
    livePlaybackChannel = null
    liveAutoFailover = false
    liveFailoverTried.clear()
    liveGatewayFallback.clear()
    clearBestMatchSession()
    sourcesStartPlayback = startPlayback
    sourcesManualSelection = manualSelection || quiet && sourcesManualSelection
    val download = pickerDownloadFor(card, mutable.value.pickerDownload)
    if (download == null) cancelDownloadGrace()
    val enterPlayer = (quiet || startPlayback) && !forDownload && !forCast && !castFollowsPlayback()
    updateState {
        val screen = when {
            enterPlayer -> Screen.Player
            quiet || startPlayback -> it.screen
            else -> Screen.Sources
        }
        it.copy(
            screen = screen, sourceReturnScreen = returnTo, sourceTitle = card, sourcesStartOver = startOver,
            findingSources = enterPlayer || seed?.settled != true, navForward = emptyList(),
            sourcesForDownload = forDownload, sourcesForCast = forCast, downloadableSources = emptyMap(), downloadedSources = emptyMap(),
            playTapTitle = playTap, detailFailure = null, detailRetryable = true, openFailure = null, failedOpens = emptyList(),
            playback = if (enterPlayer) null else it.playback,
            playingSource = if (enterPlayer) null else it.playingSource,
            openingSource = if (enterPlayer) null else it.openingSource,
            openingStage = if (enterPlayer) null else it.openingStage,
            presentation = if (enterPlayer) null else it.presentation,
            playbackFailure = if (enterPlayer) null else it.playbackFailure,
            playbackEnded = if (enterPlayer) false else it.playbackEnded,
            playbackSegments = if (enterPlayer) PlaybackSegments() else it.playbackSegments,
        ).withSourceList(card, rows = withPickerDownload(seed?.rows.orEmpty(), download), groups = seed?.groups ?: SourceGroups(),
            producers = seed?.producers.orEmpty(), torrentOnly = seed?.torrentOnly ?: 0, complete = seed?.settled == true)
            .copy(pickerDownload = download)
    }
}

internal suspend fun ApplicationController.discoverSources(card: Card, reuse: RememberedSource? = null, seed: SourceStartSeed? = null,
    listing: (() -> Boolean)? = null) {
    val directPlay = card.direct_play && !mutable.value.sourcesForDownload && !mutable.value.sourcesForCast
    val startPlayback = sourcesStartPlayback || directPlay
    if (!sourcesManualSelection && !mutable.value.sourcesForDownload && !mutable.value.sourcesForCast && catalogOnline())
        completedDownloadFor(card)?.let { offerDownload(it, mutable.value.sourcesStartOver) }
    var pickerHidden = reuse != null || startPlayback || automaticBestMatch(card, sourcesManualSelection)
    val memoryRevision = sourceMemory.revision
    val operation = generation
    val kept = mutable.value.let { state -> if (state.sourceTitle?.let { sameTitle(it, card) } == true) state.sources else emptyList() }
    val protectedSource = mutable.value.let { state -> state.playingSource?.takeIf { state.sourceTitle?.let { sameTitle(it, card) } == true } }
    fun listed() = listing?.invoke() ?: (generation == operation)
    try {
        if (mutable.value.preferences == null) loadPreferences()
        val activeReuse = if (directPlay) null else reuse.takeIf { mutable.value.preferences.rememberedSourceReuseEnabled() }
        val profile = requireNotNull(mutable.value.selectedProfile)
        val device = local
        val remote = connection
        val context = rankingContext(profile, card,
            reuse = if (activeReuse != null) sourceMemory.context(profile, card) else SourceReuseContext())
        val preferences = mutable.value.preferences?.preferences
        pickerHidden = activeReuse != null || startPlayback || (!sourcesManualSelection && preferences?.source_selection == "best")
        val preferredDiscovery = device is PreferredSourceDiscovery || remote?.preferredSourceDiscoverySupported == true
        var preferredWaitElapsed = false
        coroutineScope {
            var started = false
            var latest: RankedSources? = null
            val activeSeed = seed.takeIf { activeReuse == null && !directPlay }
            val preview = activeSeed?.session?.takeIf { activeSeed.preview.settled || it.ranksWith(context) }
            val clock = preview?.clock?.copy() ?: BestMatchClock(freshness.time)
            var phase: String? = null
            lateinit var ranking: ProgressiveSourceRanking

            fun targetFor(ranked: RankedSources): SourceCandidate? {
                if (directPlay) return ranked.autoplayTarget() ?: ranked.rows.firstOrNull()
                val remembered = activeReuse?.let {
                    if (ranked.reuseSupported) ranked.orderedStartCandidates(memory = true).firstOrNull()
                    else if (device != null) ranked.matchingSource(it)
                    else null
                }
                if (remembered != null || activeReuse != null) return remembered
                val autoplay = startPlayback || !sourcesManualSelection && preferences?.source_selection == "best"
                return if (autoplay) ranked.autoplayTarget() else null
            }

            var discoveryComplete = activeSeed?.preview?.settled == true
            fun consider(ranked: RankedSources) {
                latest = ranked
                if (started || generation != operation || sourcesScrolled || (!directPlay && sourcesManualSelection) || sourceMemory.revision != memoryRevision) return
                val target = if (directPlay) {
                    targetFor(ranked) ?: return
                } else if (activeReuse != null) {
                    val ready = if (ranked.reuseSupported) ranked.sourcePageReady(memory = true, preferredOnly = !preferredWaitElapsed)
                        else device != null && ranked.matchingSource(activeReuse)?.let { preferredWaitElapsed || it.matchesPreferred(activeReuse) } == true
                    if (!ready && !discoveryComplete) return
                    targetFor(ranked) ?: return
                } else {
                    if (targetFor(ranked) == null) return
                    clock.observe(ranked)
                    clock.due(ranked, preferences?.max_quality_height, discoveryComplete) ?: return
                }
                started = true
                clock.cancel()
                startBestMatch(ranked, target, context.takeIf { activeReuse != null }, startOver = takeStartOver())
            }

            fun show(ranked: RankedSources) {
                if (!listed()) return
                updateState { state ->
                    val merged = mergeSourceRows(kept, ranked.rows)
                    val rows = state.playerSourceRows(withPickerDownload(merged, state.pickerDownload))
                    val next = state.replacingSourceIds(rows)
                    val session = if (generation != operation) next.bestMatch else next.bestMatch?.takeIf { started }?.let { current ->
                        current.copy(ranked = ranked.orderedStartCandidates(current.reuseContext != null && ranked.reuseSupported), reuseAudioLanguages = ranked.reuseAudioLanguages)
                    }
                    next.withSourceList(card, rows = rows, groups = ranked.groups).copy(bestMatch = session)
                }
                if (!ranking.failed) consider(ranked)
            }
            ranking = ProgressiveSourceRanking(this,
                rank = { rows -> (device?.rankSources(profile, rows, context) ?: requireNotNull(remote).rankSources(profile, rows, context)).copy(discoveryPhase = phase) },
                show = ::show)
            clock.arm(BestMatchClock.Timers(this, bestMatchGraceMillis, bestMatchCapMillis) { if (!ranking.failed) latest?.let(::consider) })
            val preferredWait = if (activeReuse != null && !preferredDiscovery) launch {
                delay(PREFERRED_SOURCE_WAIT_MILLIS)
                preferredWaitElapsed = true
                if (!ranking.failed) latest?.let(::consider)
            } else null
            fun listProducers(producers: List<SourceProducerOutcome>) {
                if (listed()) updateState { it.withSourceList(card, producers = producers) }
            }
            val found = if (discoveryComplete) preview?.search?.value
                else preview?.follow { search -> listProducers(search.producers); search.ranked?.let(::show) }
            val foundRanking = found?.ranked?.takeUnless { found.unranked }
            if (found != null) discoveryComplete = true
            val seeded = activeSeed?.session?.search?.value?.ranked?.rows.orEmpty()
            fun withSeed(rows: List<SourceCandidate>): List<SourceCandidate> =
                if (seeded.isEmpty()) rows else rows + seeded.filter { seed -> rows.none { it.id == seed.id } }
            val observed: (SourcesOutcome) -> Unit = { outcome ->
                phase = outcome.discoveryPhase ?: phase
                listProducers(producersLabelled(outcome.producers))
                ranking.arrived(withSeed(outcome.candidates))
            }
            val outcome = found?.let { SourcesOutcome(it.ranked?.rows.orEmpty(), it.torrentOnly, it.producers) } ?: try {
                device?.discoverSources(profile, card, context, observed) ?: requireNotNull(remote).sources(card, context.reuse, context.device, publish = observed)
            } catch (deadline: TimeoutCancellationException) {
                clock.cancel(); preferredWait?.cancel(); ranking.finish(); throw deadline
            }
            phase = outcome.discoveryPhase ?: phase
            if (foundRanking == null) ranking.arrived(withSeed(outcome.candidates))
            val finished = ranking.finish()
            val finalRanking = (foundRanking ?: finished)?.copy(discoveryPhase = phase)
            clock.cancel()
            preferredWait?.cancel()
            discoveryComplete = true
            if (listed()) updateState { state ->
                if (finalRanking == null || ranking.failed) state.withSourceList(card, complete = true)
                else {
                    val merged = mergeSourceRows(kept, finalRanking.rows, final = true, protected = protectedSource)
                    val rows = state.playerSourceRows(withPickerDownload(merged, state.pickerDownload))
                    state.replacingSourceIds(rows).withSourceList(card, rows = rows, groups = finalRanking.groups, complete = true)
                }
            }
            finalRanking?.let(::consider)
            if (!listed()) return@coroutineScope
            updateState { it.withSourceList(card, producers = producersLabelled(outcome.producers), torrentOnly = outcome.torrentOnlyProviders) }
            if (!mutable.value.playerSources && (pickerHidden || mutable.value.screen == Screen.Player && mutable.value.playback == null) && !started)
                updateState { it.copy(screen = Screen.Sources, pendingAction = null) }
        }
    } catch (_: TimeoutCancellationException) {
        if (listed() && !mutable.value.playerSources && (pickerHidden || mutable.value.screen == Screen.Player && mutable.value.playback == null))
            updateState { it.copy(screen = Screen.Sources, pendingAction = null) }
        throw LocalFailure(if (mutable.value.sources.isNotEmpty())
            "Some providers did not finish within a minute. Available sources are ready to play."
        else "Providers did not respond within a minute. Try again.")
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        if (listed() && !mutable.value.playerSources && (pickerHidden || mutable.value.screen == Screen.Player && mutable.value.playback == null))
            updateState { it.copy(screen = Screen.Sources, pendingAction = null) }
        throw error
    } finally { if (listed()) updateState { it.copy(findingSources = false) } }
}

internal fun ApplicationController.markSourcesScrolled() { sourcesScrolled = true }

internal fun ApplicationController.producersLabelled(producers: List<SourceProducerOutcome>): List<SourceProducerOutcome> {
    if (producers.none { it.label.isBlank() }) return producers
    val state = mutable.value
    val names = state.addons.associate { it.id to it.name } + state.sourceIntegrations.connections.associate { it.id to it.name }
    return producers.map { it.labelledBy(names) }
}

internal fun RankedSources.autoplayTarget(): org.viptv.engine.wire.SourceCandidate? =
    groups.bestMatches.firstOrNull()?.let { id -> rows.firstOrNull { it.id == id } }

internal fun sourceTarget(card: Card, detail: org.viptv.engine.wire.DetailSnapshot): Card {
    val delegated = card.metadata_origin != null && card.metadata_origin != detail.item.metadata_origin
    if (delegated && !publicMetadataTransition(card, detail.item))
        throw LocalFailure("This title’s integration changed. Open its details again.")
    val direct = card.direct_play || detail.item.direct_play
    val resolved = when {
    card.identity.episode != null -> (if (delegated) detail.episodes.find {
        it.identity.id == card.identity.id && it.identity.kind == card.identity.kind && it.identity.episode == card.identity.episode
    }?.also {
        if (it.metadata_origin != detail.item.metadata_origin || !compatiblePublicIdentity(card.identity, it.identity))
            throw LocalFailure("This episode’s metadata changed. Open its details again.")
    } else detail.episodes.find {
        it.identity == card.identity && (card.metadata_origin == null || it.metadata_origin == card.metadata_origin)
    }) ?: if (delegated || unscopedEpisodeOf(card, detail.item)) {
        card.copy(provider_id = detail.item.provider_id, metadata_origin = detail.item.metadata_origin,
            parent_identity = detail.item.identity)
    } else card
    detail.item.identity.kind == "series" -> when (val next = resolveSeriesEpisodesContinuation(detail.episodes)) {
        is TitleContinuation.Resume -> next.card
        is TitleContinuation.NextEpisode -> next.card
        TitleContinuation.Play, TitleContinuation.Finished -> detail.episodes.firstOrNull {
            val coordinates = it.identity.episode
            coordinates != null && coordinates.seasonNumber() > 0L && coordinates.episode > 0L
        } ?: throw LocalFailure("Choose an episode from this title’s details.")
    }
    else -> detail.item
    }
    return if (direct && !resolved.direct_play) resolved.copy(direct_play = true) else resolved
}

private fun unscopedEpisodeOf(card: Card, item: Card): Boolean {
    val parent = card.parent_identity ?: return false
    return card.metadata_origin == null && card.identity.kind == "series" && item.identity.episode == null &&
        parent.kind == item.identity.kind && parent.id == item.identity.id && parent.episode == null
}

private fun publicMetadataTransition(expected: Card, actual: Card): Boolean {
    if (expected.metadata_origin?.provider_id != "stremio" || actual.metadata_origin?.provider_id != "stremio" ||
        actual.provider_id != actual.metadata_origin.connection_id) return false
    val identity = expected.identity
    val parent = expected.parent_identity
    if (!publicImdbIdentity(identity) || (parent != null && !publicImdbIdentity(parent))) return false
    if (identity.episode == null) return compatiblePublicIdentity(identity, actual.identity)
    if (actual.identity.episode != null || actual.identity.kind != "series" ||
        actual.identity.id != identity.id.substringBefore(':')) return false
    return parent == null || compatiblePublicIdentity(parent, actual.identity)
}

private fun publicImdbIdentity(identity: MediaIdentity): Boolean {
    val parts = identity.id.split(':')
    if (!Regex("tt[0-9]{1,16}").matches(parts.first()) || identity.kind !in listOf("movie", "series")) return false
    val episode = identity.episode ?: return parts.size == 1
    return parts.size == 3 && identity.kind == "series" && episode.order == "aired" &&
        episode.season != null && episode.season in 0..4294967295L && episode.episode in 1..4294967295L &&
        parts[1] == episode.season.toString() && parts[2] == episode.episode.toString()
}

private fun compatiblePublicIdentity(expected: MediaIdentity, actual: MediaIdentity): Boolean {
    if (!publicImdbIdentity(actual) || expected.id != actual.id || expected.kind != actual.kind ||
        expected.episode != actual.episode || (expected.edition != null && expected.edition != actual.edition)) return false
    fun claims(identity: MediaIdentity): Map<String, Set<String>> = identity.ids.mapNotNull { id ->
        val value = when (id.namespace) {
            "imdb" -> id.value.takeIf { Regex("tt[0-9]{1,16}").matches(it) }
            "tmdb", "tvdb", "simkl", "simkl_episode", "kitsu", "mal", "anilist" ->
                id.value.takeIf { it.isNotEmpty() && it.all { char -> char in '0'..'9' } }
                    ?.toULongOrNull()?.takeIf { it > 0uL }?.toString()
            else -> null
        }
        value?.let { id.namespace to it }
    }.plus("imdb" to identity.id.substringBefore(':')).groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
    val actualClaims = claims(actual)
    return claims(expected).all { (namespace, values) -> values.size == 1 && actualClaims[namespace] == values }
}

internal fun DetailSnapshot.ownsCard(card: Card): Boolean {
    if (card.metadata_origin != null && item.metadata_origin != null && card.metadata_origin != item.metadata_origin) return false
    val target = card.parent_identity ?: card.identity
    if (sameLookupIdentity(item.identity, target)) return true
    if (target.episode == null && target.kind == item.identity.kind && target.id == item.identity.id &&
        (target.edition == null || item.identity.edition == null || target.edition == item.identity.edition)) return true
    return episodes.any { sameLookupIdentity(it.identity, card.identity) }
}

internal fun ApplicationController.beginDetails() {
    navigationGeneration++
    cancelDetailSourcePreview()
    cancelSourceDetail()
    updateState { previous ->
        val origin = previous.flowOrigin()
        val history = if (previous.screen == Screen.Details) previous.detailVisits() else emptyList()
        val navBack = if (previous.screen in listOf(Screen.Details, Screen.Sources, Screen.Player)) previous.navBack
            else (previous.navBack + previous.captureBackEntry(previous.screen)).takeLast(32)
        previous.copy(detailReturnScreen = origin, detailHistory = history,
            navBack = navBack, navForward = emptyList(), playTapTitle = null, detailFailure = null, detailRetryable = true, pendingAction = null,
            screen = Screen.Details, detail = null, detailShell = false, calendarEpisode = null).inNewTitleVisit()
    }
}

fun ApplicationController.showMatchingSources() {
    val state = mutable.value
    if (!state.findingSources) return
    val card = state.sourceTitle ?: return
    clearPendingAction()
    playTitle(card, manualSelection = true)
}
