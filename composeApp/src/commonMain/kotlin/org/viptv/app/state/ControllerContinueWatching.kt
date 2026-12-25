package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import org.viptv.app.connection.*
import org.viptv.app.downloads.PendingNext
import org.viptv.app.downloads.matches
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationPage
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope

internal const val HOME_CONTINUE_ROW_CAP = 12
internal const val CONTINUE_PAGE = 24
private const val CONTINUE_PAGE_MAX = 100

data class ContinueWatchingList(val profile: String, val cards: List<Card>, val next: String?)

data class ContinueWatchingRead(val check: ContinueCheck? = null, val list: ContinueWatchingList? = null)

val ApplicationState.continueWatching: ContinueWatchingList? get() = continueWatchingRead?.list
internal val ApplicationState.continueChecked: ContinueCheck? get() = continueWatchingRead?.check

// Held until the viewer undoes the removal or removes another title.
class ContinueUndo(val profile: String, val card: Card, val index: Int) {
    @Volatile var identity: MediaIdentity = card.identity
    internal var pending: PendingNext? = null
    internal var pendingRestored = false
}

data class ContinueCheck(val profile: String, val home: Scope, val revision: Long)

internal fun ApplicationController.adoptContinuation(page: ContinuationPage?) {
    if (page == null) return
    updateState { next -> next.copy(continueNext = next.continueNext.announced(page.entries)) }
}

internal fun HomeSnapshot.continueRow(): HomeRow? = rows.find { it.id == CONTINUE_ROW && it.opensContinueWatching() }

fun ApplicationController.checkContinueWatching() {
    val state = mutable.value
    val profile = state.selectedProfile ?: return
    val remote = connection ?: return
    if (local != null) return
    val home = state.home ?: return
    val loaded = state.continueWatching?.profile == profile
    if (!loaded && remote.v4ContinueHasMore[profile] == false) return
    if (!loaded && (home.continueRow()?.cards?.size ?: 0) < HOME_CONTINUE_ROW_CAP) return
    val check = ContinueCheck(profile, home.scope.owner(), home.revision)
    if (state.continueChecked == check) return
    updateState { next -> next.copy(continueWatchingRead = ContinueWatchingRead(check, next.continueWatching)) }
    scope.launch {
        try { reloadContinueWatching(remote, profile, check) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (error is RemoteFailure && error.sessionExpired && connection === remote && mutable.value.selectedProfile == profile)
                expireSession(remote, null)
        }
    }
}

internal suspend fun ApplicationController.reloadVisibleContinueWatching(owner: QuietOwner) {
    val remote = owner.remote ?: return
    val check = mutable.value.home?.let { ContinueCheck(owner.profile, it.scope.owner(), it.revision) }
    if (check != null) updateState { next -> next.copy(continueWatchingRead = ContinueWatchingRead(check, next.continueWatching)) }
    reloadContinueWatching(remote, owner.profile, check)
}

private suspend fun ApplicationController.reloadContinueWatching(remote: RemoteConnection, profile: String, check: ContinueCheck?) {
    val rules = mutable.value.listingRules
    val shown = mutable.value.continueWatching?.takeIf { it.profile == profile }
    val limit = (shown?.cards?.size ?: 0).coerceIn(CONTINUE_PAGE, CONTINUE_PAGE_MAX)
    val page = remote.continueWatching(profile, 0, limit)
    if (connection !== remote || mutable.value.selectedProfile != profile) return
    val current = mutable.value.continueWatching?.takeIf { it.profile == profile && !mutable.value.outdated(Screen.ContinueWatching) }
    updateState { next -> withUnsentFinishes(next.copy(continueWatchingRead = ContinueWatchingRead(check ?: next.continueChecked, current.refreshedBy(profile, page, limit)),
        continueWatchingError = null, continueWatchingPageError = null,
        continueNext = next.continueNext.announced(page.entries)).listed(Screen.ContinueWatching, rules)) }
}

internal fun ContinueWatchingList?.refreshedBy(profile: String, page: ContinuationPage, limit: Int): ContinueWatchingList {
    val fresh = ContinueWatchingList(profile, page.entries.map { it.card }.distinctBy(::cardLookupKey), page.next_cursor)
    if (this == null || this.profile != profile || cards.size <= limit || page.next_cursor == null) return fresh
    return fresh.copy(cards = (fresh.cards + cards.drop(limit)).distinctBy(::cardLookupKey), next = next)
}

internal fun ApplicationController.ensureContinueWatching() {
    if (mutable.value.continueWatching?.profile != mutable.value.selectedProfile) retryContinueWatching()
}

fun ApplicationController.retryContinueWatching() { if (!reading(Screen.ContinueWatching)) loadContinueWatching() }

internal fun ApplicationController.loadContinueWatching(navigation: Long = navigationGeneration) {
    val profile = mutable.value.selectedProfile ?: return
    if (mutable.value.continueWatching?.profile == profile && !mutable.value.outdated(Screen.ContinueWatching)) return
    updateState { it.copy(continueWatchingError = null) }
    readList(Screen.ContinueWatching) { readContinueWatching(navigation) }
    endWithPage()
}

internal suspend fun ApplicationController.readContinueWatching(navigation: Long = navigationGeneration) {
    val profile = mutable.value.selectedProfile ?: return
    val rules = mutable.value.listingRules
    val check = mutable.value.home?.let { ContinueCheck(profile, it.scope.owner(), it.revision) }
    try {
        val remote = connection ?: throw LocalFailure("Continue Watching is unavailable on this device.")
        val page = readCurrentPage(navigation) { remote.continueWatching(profile, 0, CONTINUE_PAGE) } ?: return
        updateState { next -> withUnsentFinishes(next.copy(continueWatchingRead = ContinueWatchingRead(
            check,
            null.refreshedBy(profile, page, CONTINUE_PAGE)),
            continueWatchingError = null, continueWatchingPageError = null,
            continueNext = next.continueNext.announced(page.entries)).listed(Screen.ContinueWatching, rules)) }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (mutable.value.selectedProfile == profile) updateState { it.copy(continueWatchingError = failureMessage(error)) }
        throw error
    }
}

fun ApplicationController.continueWatchingMore() {
    val profile = mutable.value.selectedProfile ?: return
    val list = mutable.value.continueWatching?.takeIf { it.profile == profile } ?: return
    val cursor = list.next ?: return
    val offset = cursor.toIntOrNull() ?: return
    val remote = connection ?: return
    val navigation = navigationGeneration
    askOnce("Continue Watching page") { runPage {
        try {
            val page = readCurrentPage(navigation) { remote.continueWatching(profile, offset, CONTINUE_PAGE) } ?: return@runPage
            val shown = mutable.value.continueWatching?.takeIf { it.profile == profile && it.next == cursor } ?: return@runPage
            val merged = (shown.cards + page.entries.map { it.card }).distinctBy(::cardLookupKey)
            val next = page.next_cursor?.takeIf { merged.size > shown.cards.size && it != cursor }
            updateState { current -> withUnsentFinishes(current.copy(continueWatchingRead = ContinueWatchingRead(
                current.continueChecked, shown.copy(cards = merged, next = next)),
                continueWatchingPageError = null,
                continueNext = current.continueNext.announced(page.entries))) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is RemoteFailure && e.sessionExpired) throw e
            updateState { it.copy(continueWatchingPageError = failureMessage(e) ?: "Could not load more.") }
        }
    }; job }
}

internal fun ApplicationState.withContinueCardRemoved(card: Card): ApplicationState {
    val key = cardLookupKey(card)
    val list = continueWatching?.takeIf { it.profile == selectedProfile }
    val pageIndex = list?.cards?.indexOfFirst { cardLookupKey(it) == key } ?: -1
    val rowIndex = home?.rows?.firstOrNull { it.id == CONTINUE_ROW }?.cards?.indexOfFirst { cardLookupKey(it) == key } ?: -1
    val profile = list?.profile ?: selectedProfile ?: return this
    if (pageIndex < 0 && rowIndex < 0) return this
    return copy(
        continueWatchingRead = if (pageIndex < 0) continueWatchingRead
            else continueWatchingRead?.copy(list = list?.let { shown -> shown.copy(cards = shown.cards.filterIndexed { at, _ -> at != pageIndex }) }),
        home = home?.let { snapshot -> snapshot.copy(rows = snapshot.rows.map { row ->
            if (row.id != CONTINUE_ROW) row
            else row.copy(cards = row.cards.filterNot { cardLookupKey(it) == key }).let {
                if (it.cards.isEmpty()) it.copy(state = RowState.EMPTY) else it
            } }) },
        continueUndo = ContinueUndo(profile, card, if (pageIndex >= 0) pageIndex else rowIndex))
}

internal fun ApplicationState.withContinueCardRestored(undo: ContinueUndo, clearOffer: Boolean = true): ApplicationState {
    val key = cardLookupKey(undo.card)
    fun List<Card>.restored(): List<Card> = if (any { cardLookupKey(it) == key }) this
        else toMutableList().apply { add(undo.index.coerceIn(0, size), undo.card) }
    return copy(
        continueWatchingRead = continueWatchingRead?.let { watch ->
            val list = watch.list?.takeIf { it.profile == undo.profile } ?: return@let watch
            watch.copy(list = list.copy(cards = list.cards.restored()))
        },
        home = home?.let { snapshot -> snapshot.copy(rows = snapshot.rows.map { row ->
            if (row.id != CONTINUE_ROW || row.cards.size >= HOME_CONTINUE_ROW_CAP) row
            else row.copy(cards = row.cards.restored(), state = RowState.READY) }) },
        continueUndo = if (clearOffer) null else continueUndo,
        notice = if (clearOffer) null else notice)
}

fun ApplicationController.removeFromContinueWatching(card: Card) {
    val profile = mutable.value.selectedProfile ?: return
    val remote = connection ?: return
    updateState { state ->
        val removed = state.withContinueCardRemoved(card)
        val offer = removed.continueUndo?.takeIf { cardLookupKey(it.card) == cardLookupKey(card) }
            ?: return@updateState state
        removed.withRemovalNotice(REMOVED_FROM_CONTINUE, ++noticeSerial, continueWatching = offer)
    }
    val undo = mutable.value.continueUndo?.takeIf { it.profile == profile && cardLookupKey(it.card) == cardLookupKey(card) } ?: return
    undo.pending = downloadEngine?.forgetPendingNext(profile, card)
    continueVisibilityJob = scope.launch {
        try {
            undo.identity = remote.hideFromContinueWatching(profile, card)
        }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // A removal refused by the host has to put its card back even if a later removal now owns the offer.
            restorePendingNext(undo)
            updateState { state ->
                state.withContinueCardRestored(undo, clearOffer = state.continueUndo === undo)
                    .copy(error = failureMessage(error))
            }
        }
    }
}

private fun ApplicationController.restorePendingNext(undo: ContinueUndo) {
    if (undo.pendingRestored) return
    val pending = undo.pending ?: return
    undo.pendingRestored = true
    val engine = downloadEngine ?: return
    if (engine.pendingNext().none { it.matches(pending.profileId, undo.card) }) engine.rememberPendingNext(pending)
}

fun ApplicationController.undoRemoveFromContinueWatching() {
    val undo = mutable.value.continueUndo ?: return
    val remote = connection
    val pending = continueVisibilityJob
    updateState { it.withContinueCardRestored(undo) }
    restorePendingNext(undo)
    continueVisibilityJob = if (remote == null) null else scope.launch {
        pending?.join()
        try { remote.showInContinueWatching(undo.profile, undo.identity) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { updateState { it.copy(error = failureMessage(error)) } }
    }
}
