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
    @Volatile internal var hidden = false
    internal var pending: PendingNext? = null
    internal var pendingRestored = false
}

data class ContinueCheck(val profile: String, val home: Scope, val revision: Long)

internal fun ApplicationController.adoptContinuation(start: ReadStart, page: ContinuationPage?) {
    if (page == null) return
    val profile = mutable.value.selectedProfile
    if (local != null && profile != null) publishContinueWatching(start, profile, page, page.entries.size, null, mutable.value.listingRules)
    else updateState { next -> next.copy(continueNext = next.continueNext.announced(page.entries)) }
}

internal suspend fun ApplicationController.showContinuationOnDevice(profile: String) {
    val device = local ?: return
    val start = readStart()
    val page = try { continuationShown(device, profile) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { return }
    if (local !== device || mutable.value.selectedProfile != profile) return
    adoptContinuation(start, page)
    publishRead(start) { state -> withUnsentFinishes(state.copy(home = state.home?.withContinueRow(page))) }
}

internal suspend fun ApplicationController.continuationShown(device: LocalConnection, profile: String): ContinuationPage? =
    device.continuation(profile, limit = continueLimit(profile))

private fun ApplicationController.continueLimit(profile: String): Int =
    (mutable.value.continueWatching?.takeIf { it.profile == profile }?.cards?.size ?: 0).coerceIn(CONTINUE_PAGE, CONTINUE_PAGE_MAX)

private suspend fun ApplicationController.continuePage(profile: String, offset: Int, limit: Int): ContinuationPage =
    local?.continuation(profile, offset, limit) ?: connection?.continueWatching(profile, offset, limit)
        ?: throw LocalFailure("Continue Watching is unavailable on this device.")

private fun ApplicationController.publishContinueWatching(start: ReadStart, profile: String, page: ContinuationPage, limit: Int, check: ContinueCheck?, rules: Long) {
    val current = mutable.value.continueWatching?.takeIf { it.profile == profile && !mutable.value.outdated(Screen.ContinueWatching) }
    publishRead(start) { next -> withUnsentFinishes(next.copy(continueWatchingRead = ContinueWatchingRead(check ?: next.continueChecked, current.refreshedBy(profile, page, limit)),
        continueWatchingError = null, continueWatchingPageError = null,
        continueNext = next.continueNext.announced(page.entries)).listed(Screen.ContinueWatching, rules)) }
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
    val limit = continueLimit(profile)
    val start = readStart()
    val page = remote.continueWatching(profile, 0, limit)
    if (connection !== remote || mutable.value.selectedProfile != profile) return
    publishContinueWatching(start, profile, page, limit, check, rules)
}

internal fun ContinueWatchingList?.refreshedBy(profile: String, page: ContinuationPage, limit: Int): ContinueWatchingList {
    val fresh = ContinueWatchingList(profile, page.entries.map { it.shownCard() }.distinctBy(::cardLookupKey), page.next_cursor)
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
    val start = readStart()
    try {
        val page = readCurrentPage(navigation) { continuePage(profile, 0, CONTINUE_PAGE) } ?: return
        publishRead(start) { next -> withUnsentFinishes(next.copy(continueWatchingRead = ContinueWatchingRead(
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
    val navigation = navigationGeneration
    askOnce("Continue Watching page") { runPage {
        val start = readStart()
        try {
            val page = readCurrentPage(navigation) { continuePage(profile, offset, CONTINUE_PAGE) } ?: return@runPage
            val shown = mutable.value.continueWatching?.takeIf { it.profile == profile && it.next == cursor } ?: return@runPage
            val merged = (shown.cards + page.entries.map { it.shownCard() }).distinctBy(::cardLookupKey)
            val next = page.next_cursor?.takeIf { merged.size > shown.cards.size && it != cursor }
            publishRead(start) { current -> withUnsentFinishes(current.copy(continueWatchingRead = ContinueWatchingRead(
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

internal fun continueTarget(card: Card) = MutationTarget(MutationKind.ContinueWatching, cardLookupKey(card))

private fun ApplicationState.continueRemoval(card: Card): ContinueUndo? {
    val key = cardLookupKey(card)
    val profile = selectedProfile ?: return null
    val lists = listOf(continueWatching?.takeIf { it.profile == profile }?.cards, home?.rows?.firstOrNull { it.id == CONTINUE_ROW }?.cards)
    val place = lists.firstNotNullOfOrNull { cards -> cards?.indexOfFirst { cardLookupKey(it) == key }?.takeIf { it >= 0 } } ?: return null
    return ContinueUndo(profile, card, place)
}

private fun ApplicationState.withoutContinueCard(undo: ContinueUndo): ApplicationState {
    val key = cardLookupKey(undo.card)
    fun List<Card>.without() = filterNot { cardLookupKey(it) == key }
    return copy(
        continueWatchingRead = continueWatchingRead?.let { watch ->
            val list = watch.list?.takeIf { it.profile == undo.profile } ?: return@let watch
            watch.copy(list = list.copy(cards = list.cards.without()))
        },
        home = home?.let { snapshot -> snapshot.copy(rows = snapshot.rows.map { row ->
            if (row.id != CONTINUE_ROW) row
            else row.copy(cards = row.cards.without()).let { if (it.cards.isEmpty()) it.copy(state = RowState.EMPTY) else it } }) })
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

fun ApplicationController.removeFromContinueWatching(card: Card, announced: Boolean = false) {
    val device = local
    val remote = connection
    if (device == null && remote == null) return
    val undo = mutable.value.continueRemoval(card) ?: return
    val restoring = mutationJobs[undoTarget(CONTINUE_ROW, card)]
    mutate(continueTarget(card),
        optimistic = { it.withoutContinueCard(undo).withRemovalNotice(REMOVED_FROM_CONTINUE, ++noticeSerial, continueWatching = undo) },
        // The card comes back even when a later removal owns the offer by now.
        revert = { it.withContinueCardRestored(undo, clearOffer = it.continueUndo === undo) },
        message = { notDone("Could not remove this title from Continue Watching.", it) },
        announced = announced,
        announcement = if (announced) ({ error -> titledFailure("remove %s from Continue Watching", card.title, error) }) else null,
        title = ListedTitle(TitleList.ContinueWatching, card, listed = false)) {
        restoring?.join()
        forgetPendingNext(undo)
        try {
            if (device != null) device.removeFromContinueWatching(undo.profile, card)
            else undo.identity = requireNotNull(remote).hideFromContinueWatching(undo.profile, card)
            undo.hidden = true
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // An Undo that waits for this already put the card back, which is what a failed removal does.
            if (mutable.value.mutations.isPending(undoTarget(CONTINUE_ROW, card))) return@mutate
            restorePendingNext(undo)
            throw error
        }
    }
}

private fun ApplicationController.forgetPendingNext(undo: ContinueUndo) {
    downloadEngine?.forgetPendingNext(undo.profile, undo.card)?.let { undo.pending = it }
    undo.pendingRestored = false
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
    val device = local
    val remote = connection
    if (device == null && remote == null) return dismissNotice()
    val hiding = mutationJobs[continueTarget(undo.card)]
    mutate(undoTarget(CONTINUE_ROW, undo.card),
        optimistic = { it.withContinueCardRestored(undo) },
        revert = { it.withoutContinueCard(undo) },
        message = { notDone("Could not put this title back in Continue Watching.", it) }, announced = true,
        title = ListedTitle(TitleList.ContinueWatching, undo.card, listed = true)) {
        hiding?.join()
        restorePendingNext(undo)
        try {
            if (device != null) device.returnToContinueWatching(undo.profile, undo.card)
            else requireNotNull(remote).showInContinueWatching(undo.profile, undo.identity)
        }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // The title never left the list, so its card is right where it is.
            if (!undo.hidden) return@mutate
            forgetPendingNext(undo)
            throw error
        }
    }
}
