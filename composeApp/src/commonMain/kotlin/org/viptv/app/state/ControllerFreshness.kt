package org.viptv.app.state

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope

enum class QuietWork { Check, Refresh }

internal data class QuietOwner(val remote: RemoteConnection?, val local: LocalConnection?, val profile: String)

internal fun Scope.owner() = copy(revision = 0)

fun ApplicationController.appForeground(foreground: Boolean) {
    playbackInFront(foreground)
    freshness.foreground(foreground)
    freshnessWatcher?.cancel(); freshnessWatcher = null
    if (!foreground) return
    closeIdlePlayerOnReturn()
    freshen()
    freshnessWatcher = scope.launch { while (isActive) { delay(Freshness.TICK); freshnessTick() } }
}

fun ApplicationController.foregroundObserver(onReturn: () -> Unit = {}) = LifecycleEventObserver { _, event ->
    when (event) {
        // freshness is behind only after a stop, so a start that sees it behind is a return to the app, not the launch.
        Lifecycle.Event.ON_START -> { val returning = !freshness.active(); appForeground(true); if (returning) retryStartupQuietly(); onReturn() }
        Lifecycle.Event.ON_RESUME -> freshen()
        Lifecycle.Event.ON_STOP -> { saveProgress(false, final = true); appForeground(false) }
        else -> Unit
    }
}

fun ApplicationController.userActivity() {
    freshness.input()
    if (!viewerPresent) { viewerPresent = true; viewerReturned.trySend(Unit) }
}

internal suspend fun ApplicationController.trackViewerPresence(): Nothing {
    while (true) {
        val left = freshness.untilIdle()
        if (left > kotlin.time.Duration.ZERO) { delay(left); continue }
        viewerPresent = false
        viewerReturned.tryReceive()
        if (!viewerPresent) viewerReturned.receive()
    }
}

fun ApplicationController.freshen() {
    val state = mutable.value
    if (!freshness.active() || state.screen == Screen.Player || state.selectedProfile == null) return
    if (state.home != null && freshness.homeStale()) requestQuiet(QuietWork.Refresh)
    else if (freshness.checkDue(polling = false)) requestQuiet(QuietWork.Check)
}

private val POLLED_SCREENS = setOf(Screen.Home, Screen.ContinueWatching)

internal fun ApplicationController.freshnessTick() {
    val state = mutable.value
    if (!freshness.active() || state.screen !in POLLED_SCREENS || state.home == null || state.selectedProfile == null) return
    if (!backend.retryDue()) return
    if (freshness.homeStale() && freshness.idle()) requestQuiet(QuietWork.Refresh)
    else if (freshness.checkDue(polling = true)) requestQuiet(QuietWork.Check)
}

suspend fun ApplicationController.pullToRefresh() {
    val state = mutable.value
    if (state.screen == Screen.Player || state.selectedProfile == null) return
    requestQuiet(QuietWork.Refresh, detail = state.screen in DETAIL_SCREENS)
    while (true) { val running = quietJob ?: return; running.join(); if (quietJob === running) return }
}

internal fun ApplicationController.afterPlayback(live: Boolean = false) {
    if (!live) requestQuiet(QuietWork.Refresh, detail = true)
}

internal fun ApplicationController.requestQuiet(work: QuietWork, detail: Boolean = false) {
    val owner = QuietOwner(connection, local, mutable.value.selectedProfile ?: return)
    if (owner.remote == null && owner.local == null) return
    if (work == QuietWork.Check) freshness.checkRequested()
    if (quietJob?.isActive == true && quietOwner == owner) {
        quietPending = quietPending?.let { maxOf(it, work) } ?: work
        quietDetail = quietDetail || detail
        return
    }
    quietJob?.cancel()
    quietOwner = owner; quietPending = null; quietDetail = false
    quietJob = scope.launch {
        var next: QuietWork? = work
        var withDetail = detail
        while (next != null && current(owner)) {
            quietly(owner) { if (next == QuietWork.Check) checkRevisions(owner) else refreshQuietly(owner, null, withDetail) }
            if (current(owner)) followDownloadLimits()
            if (current(owner)) quietly(owner) { queueDueNextEpisodes(owner) }
            next = quietPending; withDetail = quietDetail
            quietPending = null; quietDetail = false
        }
    }
}

internal fun ApplicationController.current(owner: QuietOwner) =
    connection === owner.remote && local === owner.local && mutable.value.selectedProfile == owner.profile

private suspend fun ApplicationController.quietly(owner: QuietOwner, work: suspend () -> Unit) {
    try { work() }
    catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (error is RemoteFailure) backend.failed()
        if (error is RemoteFailure && error.sessionExpired && current(owner)) expireSession(owner.remote, owner.local)
    }
}

private suspend fun ApplicationController.checkRevisions(owner: QuietOwner) {
    val remote = owner.remote ?: return freshness.unsupported()
    val start = readStart()
    if (remote.v4Supported) {
        val syncResult = try {
            remote.syncV4(owner.profile, freshness.heldRevisions())
        } finally {
            if (current(owner)) freshness.checkFinished()
        }
        if (!current(owner)) return
        when (syncResult) {
            is V4SyncResult.Unchanged -> return
            is V4SyncResult.LibraryDelta -> {
                applyV4LibraryDelta(owner, start, syncResult)
                return
            }
            is V4SyncResult.FullDelta -> {
                applyV4FullDelta(owner, start, syncResult, detail = false)
                return
            }
        }
    }
    // A check that outlived its session must not mark the next session's clock.
    val observed = try { remote.revisions(owner.profile) } finally { if (current(owner)) freshness.checkFinished() }
    if (!current(owner)) return
    if (observed == null) return freshness.unsupported()
    if (freshness.changed(observed)) refreshQuietly(owner, observed, detail = false) else freshness.adopt(observed)
}

private fun ApplicationState.withSettings(changed: PreferencesSnapshot?, management: ProfileManagement?): ApplicationState = copy(
    profiles = management?.cards() ?: profiles, profileManagement = management ?: profileManagement, preferences = changed ?: preferences)

private suspend fun ApplicationController.applyV4LibraryDelta(owner: QuietOwner, start: ReadStart, delta: V4SyncResult.LibraryDelta) {
    publishRead(start) { state ->
        val home = state.home?.let { snapshot ->
            val updatedRows = snapshot.rows.map { row ->
                when (row.id) {
                    "continue" -> row.copy(
                        cards = delta.continueCards,
                        state = if (delta.continueCards.isEmpty()) org.viptv.engine.wire.RowState.EMPTY else org.viptv.engine.wire.RowState.READY,
                    )
                    "favorites" -> row.copy(
                        cards = delta.favoritesCards,
                        state = if (delta.favoritesCards.isEmpty()) org.viptv.engine.wire.RowState.EMPTY else org.viptv.engine.wire.RowState.READY,
                    )
                    else -> row
                }
            }
            snapshot.copy(rows = updatedRows)
        }
        withUnsentFinishes(state.copy(home = home).withSettings(delta.preferences, delta.profileManagement))
    }
    val revLong = mutable.value.home?.revision ?: 0L
    updateLibrary(
        start,
        delta.favoritesCards,
        membership = org.viptv.engine.wire.LibraryMembershipSnapshot(
            identities = delta.savedIds,
            revision = revLong,
            complete = true,
        ),
    )
    freshness.homeBuilt(delta.revisions)
    reloadVisibleLibrary(owner)
    if (mutable.value.screen in DETAIL_SCREENS) reloadDetailQuietly(owner)
}

private suspend fun ApplicationController.applyV4FullDelta(owner: QuietOwner, start: ReadStart, delta: V4SyncResult.FullDelta, detail: Boolean) {
    val libraryMoved = freshness.libraryChanged(delta.revisions)
    val addonsMoved = freshness.addonsChanged(delta.revisions)
    val configurationMoved = freshness.configurationChanged(delta.revisions)
    val stay = loadedTitlesStay(delta.revisions)
    val home = delta.home?.home
    if (delta.home != null) publishHome(start, home, stay, delta.home.rowsBelow == null)
    updateState { state ->
        state.withSettings(delta.preferences, delta.profileManagement).copy(
            discoveryMediaTypes = delta.discoverySummary?.mediaTypes?.takeIf { it.isNotEmpty() } ?: state.discoveryMediaTypes,
            policyRefreshNeeded = false,
        )
    }
    val favCards = home?.rows?.find { it.id == "favorites" }?.cards
    if (favCards != null && delta.savedIds != null) {
        val revLong = home.revision
        updateLibrary(
            start,
            favCards,
            membership = org.viptv.engine.wire.LibraryMembershipSnapshot(
                identities = delta.savedIds,
                revision = revLong,
                complete = true,
            ),
        )
    }
    freshness.homeBuilt(delta.revisions)
    reloadOnDisplay(owner, libraryMoved, stay, detail)
    if (addonsMoved || configurationMoved) reloadAddonsQuietly(owner)
}

private suspend fun ApplicationController.reloadOnDisplay(owner: QuietOwner, libraryMoved: Boolean, stay: Boolean, detail: Boolean) {
    if (!stay) reloadListOnDisplay(owner) else if (libraryMoved) reloadVisibleLibrary(owner)
    if (detail || ((libraryMoved || !stay) && mutable.value.screen in DETAIL_SCREENS)) reloadDetailQuietly(owner, stay)
}

private suspend fun ApplicationController.refreshQuietly(owner: QuietOwner, observed: Revisions?, detail: Boolean) {
    progressJob?.join()
    val libraryMoved = observed?.let(freshness::libraryChanged) ?: true
    val addonsMoved = observed?.let(freshness::addonsChanged) ?: false
    val configurationMoved = observed?.let(freshness::configurationChanged) ?: false
    if (addonsMoved || configurationMoved) { addonRead?.join(); joinWrites(MutationKind.Addon) }
    val device = owner.local
    val start = readStart()
    var stay = true
    if (device != null) {
        val home = device.refreshHome(owner.profile)
        val continuation = continuationShown(device, owner.profile)
        val membership = device.libraryMembership(owner.profile)
        val cards = device.library(owner.profile)
        if (!current(owner)) return
        publishHome(start, home, keepLoaded = true)
        adoptContinuation(start, continuation)
        updateLibrary(start, cards, membership = membership)
        freshness.homeBuilt(null)
    } else {
        val remote = requireNotNull(owner.remote)
        if (remote.v4Supported) {
            when (val syncResult = remote.syncV4(owner.profile, freshness.heldRevisions())) {
                is V4SyncResult.Unchanged -> {
                    if (detail) reloadDetailQuietly(owner)
                    return
                }
                is V4SyncResult.LibraryDelta -> {
                    applyV4LibraryDelta(owner, start, syncResult)
                    if (detail && mutable.value.screen !in DETAIL_SCREENS) reloadDetailQuietly(owner)
                    return
                }
                is V4SyncResult.FullDelta -> {
                    applyV4FullDelta(owner, start, syncResult, detail = detail)
                    return
                }
            }
        }
        val result = remote.bootstrapWholeHome()
        if (!current(owner) || result.selected != owner.profile) return
        stay = loadedTitlesStay(result.revisions ?: observed)
        publishHome(start, result.home, stay, result.homeWhole)
        adoptContinuation(start, result.continuation)
        updateState { state ->
            state.copy(profiles = result.profiles, profileManagement = result.profileManagement ?: state.profileManagement,
                preferences = result.preferences ?: state.preferences, policyRefreshNeeded = false)
        }
        result.library?.let { updateLibrary(start, it, membership = result.libraryMembership) }
        freshness.homeBuilt(result.revisions ?: observed)
    }
    reloadOnDisplay(owner, libraryMoved, stay, detail)
    if (addonsMoved || configurationMoved) reloadAddonsQuietly(owner)
}

internal val DETAIL_SCREENS = setOf(Screen.Details, Screen.Sources)

internal fun HomeSnapshot.keepingRowsOf(shown: HomeSnapshot?): HomeSnapshot {
    if (shown == null || shown.scope.owner() != scope.owner()) return this
    val read = rows.mapTo(mutableSetOf()) { it.id }
    return copy(rows = rows + shown.rows.filterNot { it.id in read })
}

private fun ApplicationController.homeReadAgain(home: HomeSnapshot?, whole: Boolean, stay: Boolean): HomeSnapshot? {
    if (home == null) return null
    homeRowsBelow?.cancel(); homeRowsBelow = null
    freshness.homeRead(whole)
    return if (stay && !whole) home.keepingRowsOf(mutable.value.home) else home
}

internal fun ApplicationController.publishHomeRead(start: ReadStart, home: HomeSnapshot?, whole: Boolean, stay: Boolean,
    publish: (ApplicationState, HomeSnapshot?) -> ApplicationState = { state, read -> state.copy(home = read) }) {
    val read = homeReadAgain(home, whole, stay)
    publishRead(start) { publish(it, read) }
}

private fun ApplicationController.publishHome(start: ReadStart, fresh: HomeSnapshot?, keepLoaded: Boolean, whole: Boolean = true) =
    publishHomeRead(start, fresh, whole, keepLoaded) { state, read ->
        val merged = mergeHome(state.home, read, keepLoaded) ?: return@publishHomeRead state
        val ids = merged.rows.mapTo(mutableSetOf()) { it.id }
        withUnsentFinishes(state.copy(home = merged, homeRowBusy = state.homeRowBusy intersect ids,
            homeRowErrors = state.homeRowErrors.filterKeys { it in ids }))
    }

internal fun mergeHome(current: HomeSnapshot?, fresh: HomeSnapshot?, keepLoaded: Boolean): HomeSnapshot? {
    if (current == null || fresh == null || current.scope.owner() != fresh.scope.owner()) return fresh
    val shown = current.rows.associateBy { it.id }
    // A rebuild that returns no art must not blank the billboard: the hero would drop to its flat fill and lose its logo until the screen changes.
    val artwork = (current.featured + listOfNotNull(current.hero)).associateBy(::cardLookupKey)
    fun kept(row: HomeRow) = row.copy(cards = row.cards.map { artworkOf(it, artwork[cardLookupKey(it)]) })
    return fresh.copy(hero = fresh.hero?.let { artworkOf(it, artwork[cardLookupKey(it)]) },
        featured = fresh.featured.map { artworkOf(it, artwork[cardLookupKey(it)]) },
        rows = fresh.rows.map { row ->
            val old = shown[row.id]
            if (!keepLoaded || old == null || row.state != RowState.READY || old.state != RowState.READY || row.pageQuery() == null ||
                row.browse != old.browse || old.cards.size <= row.cards.size) kept(row)
            else kept(row.copy(cards = (row.cards + old.cards).distinctBy(::cardLookupKey), next_cursor = old.next_cursor))
        })
}

private fun artworkOf(card: Card, shown: Card?): Card {
    if (shown == null) return card
    fun kept(fresh: String?, current: String?) = fresh?.takeIf { it.isNotBlank() } ?: current
    val landscape = kept(card.landscape, shown.landscape)
    val poster = kept(card.poster, shown.poster)
    val logo = kept(card.logo, shown.logo)
    if (landscape == card.landscape && poster == card.poster && logo == card.logo) return card
    return card.copy(landscape = landscape, poster = poster, logo = logo)
}

private suspend fun ApplicationController.reloadVisibleLibrary(owner: QuietOwner) {
    when (mutable.value.screen) {
        Screen.Library -> if (mutable.value.libraryPage != null && current(owner)) loadLibraryPage(refresh = true)
        Screen.ContinueWatching -> reloadVisibleContinueWatching(owner)
        Screen.History -> {
            val start = readStart()
            val history = owner.local?.history(owner.profile) ?: requireNotNull(owner.remote).history(owner.profile)
            if (current(owner) && mutable.value.screen == Screen.History) publishRead(start) { it.copy(history = history).answering(Screen.History) }
        }
        else -> Unit
    }
}

internal fun ApplicationController.reloadShownTitles() {
    val owner = QuietOwner(connection, local, mutable.value.selectedProfile ?: return)
    dropListedTitles()
    scope.launch { quietly(owner) { reloadOnDisplay(owner, libraryMoved = true, stay = false, detail = true) } }
}

private suspend fun ApplicationController.reloadAddonsQuietly(owner: QuietOwner) {
    val remote = owner.remote ?: return
    while (true) {
        addonRead?.join()
        joinWrites(MutationKind.Addon)
        val followed = addonRead
        val written = writes.landed(MutationKind.Addon)
        fun moved() = addonRead !== followed || writes.landed(MutationKind.Addon) != written
        val result = remote.addons(owner.profile)
        if (!current(owner)) return
        if (moved()) continue
        val keepBrowse = mutable.value.screen in BROWSE_LISTS
        publishAddons(result, keepBrowse = keepBrowse, refreshDiscovery = false)
        val version = beginDiscoveryMediaTypesRefresh()
        val controls = fetchDiscoveryControls(owner.local, remote, owner.profile)
        if (!current(owner)) return
        if (moved()) continue
        if (controls != null) publishDiscoveryMediaTypes(version, controls.availableTypes())
        return
    }
}

private suspend fun ApplicationController.reloadDetailQuietly(owner: QuietOwner, stay: Boolean = true) {
    val shown = mutable.value.detail ?: return
    val played = mutable.value.sourceTitle?.identity?.episode
    val season = played?.let { coordinates -> shown.seasons.firstOrNull { it.season == coordinates.season } }
    val offset = season?.offset?.toInt()?.coerceIn(0, 10_000) ?: 0
    val limit = (season?.episode_count?.toInt() ?: 24).coerceIn(1, 96)
    val key = cardLookupKey(shown.item)
    val fresh = try {
        owner.local?.detailPage(owner.profile, shown.item, offset, limit)
            ?: requireNotNull(owner.remote).detail(shown.item, offset, limit)
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (!stay && current(owner)) updateState { state ->
            val open = state.detail?.takeIf { cardLookupKey(it.item) == key } ?: return@updateState state
            if (error is RemoteFailure && error.status == 403) state.refused(open.item, error)
            else state.copy(detail = open.copy(recommendations = emptyList()))
        }
        throw error
    }
    if (!current(owner)) return
    val shownNow = mutable.value.detail ?: return
    if (cardLookupKey(shownNow.item) != key || cardLookupKey(fresh.item) != key) return
    val updated = fresh.episodes.associateBy(::cardLookupKey)
    updateState { state ->
        val loaded = state.detail ?: return@updateState state
        if (cardLookupKey(loaded.item) != key) return@updateState state
        // A sparse refresh must not blank the art the page already shows.
        val progress = when {
            fresh.item.isFinished() -> null
            fresh.item.isResuming() -> fresh.item.resumeProgress()
            fresh.item.identity.kind != "series" && fresh.item.identity.episode == null -> {
                state.continuingCards().firstOrNull { continuesMovieCard(it, fresh.item) }
                    ?.resumeProgress()
                    ?: loaded.item.resumeProgress().takeIf { state.home == null && state.continueWatching == null }
            }
            else -> null
        }
        val item = fresh.item.copy(landscape = fresh.item.landscape ?: loaded.item.landscape,
            poster = fresh.item.poster ?: loaded.item.poster, logo = fresh.item.logo ?: loaded.item.logo,
            progress = progress)
        state.copy(detail = loaded.copy(item = item, episodes = loaded.episodes.map { updated[cardLookupKey(it)] ?: it },
            recommendations = if (stay) loaded.recommendations else fresh.recommendations))
    }
}

private fun ApplicationState.refused(title: Card, error: RemoteFailure): ApplicationState {
    val left = withoutSourceList().copy(detail = DetailSnapshot(item = title, episodes = emptyList()), detailShell = true,
        detailLoadingOffset = null, findingSources = false)
    return if (screen in DETAIL_SCREENS) left.copy(error = error.message, errorCode = error.code, detailRetryable = true) else left
}

internal fun ApplicationController.checkAfterRefusal(error: Exception) {
    if (error is RemoteFailure && error.status == 403 && freshness.checkDue(polling = false)) requestQuiet(QuietWork.Check)
}

internal fun ApplicationState.continuingCards(): List<Card> =
    home?.rows?.find { it.id == org.viptv.app.features.home.CONTINUE_ROW }?.cards.orEmpty() +
        continueWatching?.takeIf { it.profile == selectedProfile }?.cards.orEmpty()

internal fun ApplicationState.titleContinuing(): List<Card> = listOfNotNull(calendarEpisode) + continuingCards()
