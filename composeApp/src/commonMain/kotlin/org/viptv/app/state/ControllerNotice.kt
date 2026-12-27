package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.saveFavorite
import org.viptv.app.connection.withCard
import org.viptv.app.features.home.MY_LIST_ROW
import org.viptv.app.features.player.playbackTime
import org.viptv.app.player.PlayerFact
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.RowState

internal fun ApplicationController.showNotice(text: String, action: NoticeAction? = null) {
    if (mutable.value.screen == Screen.Player) { showPlayerNotice(text); return }
    updateState { it.copy(notice = AppNotice(text, action, ++noticeSerial)) }
}

internal fun ApplicationController.showFailureNotice(target: MutationTarget, text: String? = null) {
    if (target in openTitleMenus) return
    val failure = mutable.value.mutations.failed(target) ?: return
    updateState { it.copy(notice = AppNotice(text ?: failure.reason, NoticeAction.Retry.takeIf { failure.canRetry }, ++noticeSerial, target)) }
}

internal fun ApplicationController.openTitleMenu(targets: List<MutationTarget>) { openTitleMenus += targets }
internal fun ApplicationController.closeTitleMenu(targets: List<MutationTarget>) { openTitleMenus -= targets }

internal fun ApplicationController.showPlayerNotice(text: String, target: MutationTarget? = null) {
    updateState { it.copy(playerNotice = AppNotice(text, serial = ++noticeSerial, target = target)) }
}

internal fun ApplicationController.showPlayerFailure(target: MutationTarget, text: String? = null) {
    if (mutable.value.screen != Screen.Player) showFailureNotice(target, text)
    else mutable.value.mutations.failed(target)?.let { showPlayerNotice(text ?: it.reason, target) }
}

internal fun missedStartNotice(positionMillis: Long) = "Couldn't continue from ${playbackTime(positionMillis)}. Playing from the beginning."

internal fun ApplicationController.noticeMissedStart(progress: PlayerFact.Progress) {
    val input = mutable.value.playback?.takeUnless { it.live } ?: return
    input.place.missedStart(progress)?.let { showPlayerNotice(missedStartNotice(it)) }
}

fun ApplicationController.dismissPlayerNotice() {
    if (mutable.value.playerNotice == null) return
    updateState { it.copy(playerNotice = null) }
}

fun ApplicationController.dismissNotice() {
    updateState { it.withNoticeDismissed() }
}

fun ApplicationController.runNoticeAction() {
    val notice = mutable.value.notice ?: return
    when (notice.action) {
        NoticeAction.Undo -> undoRemoval()
        NoticeAction.Retry -> { dismissNotice(); notice.target?.let(::retryMutation) }
        null -> Unit
    }
}

fun ApplicationController.undoRemoval() {
    val myList = mutable.value.myListUndo
    if (myList != null) { undoMyListRemoval(myList); return }
    if (mutable.value.continueUndo == null) dismissNotice()
    undoRemoveFromContinueWatching()
}

internal fun ApplicationController.undoMyListRemoval(undo: MyListUndo) {
    val before = mutable.value
    val target = saveTarget(undo.card)
    if (undo.profile != before.selectedProfile || before.mutations.isPending(target)) { dismissNotice(); return }
    val title = ListedTitle(TitleList.MyList, undo.card, listed = true)
    mutate(target, optimistic = { it.withSavedCardRestored(undo) }, revert = { it.keeping(listOf(title.copy(listed = false)), before) },
        message = { notDone("Could not put this title back in My List.", it) }, announced = true, title = title) {
        val session = sessionOwner()
        session.local?.saveFavorite(undo.profile, undo.card) ?: requireNotNull(session.remote).saveFavorite(undo.profile, undo.card)
        if (!owns(session)) return@mutate
        savedListChange(target, title)
        // The title is saved now, whether or not the page can be read again.
        try { loadLibrary(); reloadMyListAfterWrite() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { if (error is RemoteFailure && error.sessionExpired) throw error }
    }
}

internal fun undoTarget(row: String, card: Card) = MutationTarget(MutationKind.Undo, "$row:${cardLookupKey(card)}")

internal fun ApplicationState.withSavedCardRestored(undo: MyListUndo): ApplicationState {
    if (undo.profile != selectedProfile) return withNoticeDismissed()
    val key = cardLookupKey(undo.card)
    fun List<Card>.restored(): List<Card> = if (any { cardLookupKey(it) == key }) this
        else toMutableList().apply { add(undo.index.coerceIn(0, size), undo.card) }
    return copy(
        library = library.restored(),
        libraryPage = libraryPage?.let { page -> page.copy(cards = page.cards.restored()) },
        home = home?.let { snapshot -> snapshot.copy(rows = snapshot.rows.map { row ->
            if (row.id != MY_LIST_ROW || row.provider_id != "library") row
            else row.copy(cards = row.cards.restored(), state = RowState.READY) }) },
        favoriteKeys = favoriteKeys?.let { keys -> keys + (undo.card.identity.kind to undo.card.identity.id) },
        libraryMembership = libraryMembership?.withCard(undo.card),
        notice = null, myListUndo = null, continueUndo = null)
}