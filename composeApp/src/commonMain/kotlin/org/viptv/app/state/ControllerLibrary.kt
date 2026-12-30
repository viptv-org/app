package org.viptv.app.state

import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.connection.*
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.home.MY_LIST_ROW
import org.viptv.engine.wire.*

fun ApplicationController.toggleFavorite(card: Card, announced: Boolean = false) {
    val saved = mutable.value.isSaved(card)
    val index = if (saved) mutable.value.savedIndex(card) else -1
    mutate(saveTarget(card), optimistic = { it.withSavedOverride(card, !saved) }, revert = { it.withSavedOverride(card, null) },
        announced = announced,
        announcement = { error -> titledFailure(if (saved) "remove %s from My List" else "add %s to My List", card.title, error) },
        title = ListedTitle(TitleList.MyList, card, listed = !saved)) {
        val session = sessionOwner()
        val profile = requireNotNull(session.profile)
        libraryHydration?.cancel()
        libraryHydration?.join()
        if (mutable.value.favoriteKeys == null || card.metadata_origin != null && mutable.value.libraryMembership == null) loadLibrary()
        // A catalog alias that becomes known must not turn a shown Add action into a removal. The optimistic
        // override is this press's own prediction, so the decision reads the host's answer instead of it.
        val wasSaved = if (owns(session)) mutable.value.isSavedByHost(card) else saved
        val favorite = if (wasSaved) card.parent_identity?.let { card.copy(identity = it, parent_identity = null) } ?: card
            else if (card.metadata_origin != null || card.parent_identity != null || card.identity.episode != null)
                (session.local?.detail(profile, card) ?: requireNotNull(session.remote).detail(card)).item else card
        if (wasSaved) session.local?.removeFavorite(profile, favorite) ?: requireNotNull(session.remote).removeFavorite(profile, favorite)
        else session.local?.saveFavorite(profile, favorite) ?: requireNotNull(session.remote).saveFavorite(profile, favorite)
        if (!owns(session)) return@mutate
        savedListChange(saveTarget(card), ListedTitle(TitleList.MyList, favorite, listed = !wasSaved))
        loadLibrary()
        if (!wasSaved) adoptFavoriteAssertions(favorite)
        reloadMyListAfterWrite(unsaved = if (wasSaved) card else null)
        if (!owns(session)) return@mutate
        updateState { it.withSavedOverride(card, null) }
        if (wasSaved) offerMyListUndo(card, index) else showNotice(ADDED_TO_MY_LIST)
    }
}

// The notice answers every trigger of the write: the page's Remove action, the title menu and a card's star.
private fun ApplicationController.offerMyListUndo(card: Card, index: Int) {
    val profile = mutable.value.selectedProfile ?: return
    updateState { it.withRemovalNotice(REMOVED_FROM_MY_LIST, ++noticeSerial, myList = MyListUndo(profile, card, index)) }
}

// The control the viewer pressed flips in the same frame; the write then settles it.
internal fun saveTarget(card: Card) = MutationTarget(MutationKind.MyList, cardLookupKey(card))

internal fun ApplicationState.withSavedOverride(card: Card, saved: Boolean?): ApplicationState {
    val key = cardLookupKey(card)
    return copy(savedOverrides = if (saved == null) savedOverrides - key else savedOverrides + (key to saved))
}

// [ApplicationState.isSaved] without the optimistic override the press just published, so a write decides
// from the host's answer rather than from its own prediction.
internal fun ApplicationState.isSavedByHost(card: Card): Boolean {
    libraryMembership?.let { return it.containsCard(card) }
    // Only an exact saved lookup may match a card with a metadata origin; older hosts send no membership.
    if (card.metadata_origin != null) return savedCardsContain(library, card)
    val identity = card.parent_identity ?: card.identity
    return favoriteKeys?.contains(identity.kind to identity.id) ?: savedCardsContain(library, card)
}

// The card leaves at once; the re-read then agrees with the host on membership and the page.
fun ApplicationController.removeFromMyList(card: Card, announced: Boolean = false) {
    val before = mutable.value
    val index = before.savedIndex(card)
    val title = ListedTitle(TitleList.MyList, card, listed = false)
    mutate(saveTarget(card),
        optimistic = { it.withoutSavedCard(card).withSavedOverride(card, false) },
        revert = { it.keeping(listOf(title), before).withSavedOverride(card, null) },
        announced = announced, announcement = { error -> titledFailure("remove %s from My List", card.title, error) }, title = title) {
        val session = sessionOwner()
        val profile = requireNotNull(session.profile)
        libraryHydration?.cancel()
        libraryHydration?.join()
        if (mutable.value.favoriteKeys == null || card.metadata_origin != null && mutable.value.libraryMembership == null) loadLibrary()
        // A catalog alias that became known must not leave the removal pointing at a title nobody saved.
        val favorite = card.parent_identity?.let { card.copy(identity = it, parent_identity = null) } ?: card
        session.local?.removeFavorite(profile, favorite) ?: requireNotNull(session.remote).removeFavorite(profile, favorite)
        if (!owns(session)) return@mutate
        savedListChange(saveTarget(card), title.copy(card = favorite))
        loadLibrary()
        reloadMyListAfterWrite(unsaved = card)
        if (!owns(session)) return@mutate
        updateState { it.withSavedOverride(card, null) }
        offerMyListUndo(card, index)
    }
}

internal fun ApplicationState.withoutSavedCard(card: Card): ApplicationState {
    val key = cardLookupKey(card)
    fun List<Card>.without(): List<Card> = filterNot { cardLookupKey(it) == key }
    return copy(
        library = library.without(),
        libraryPage = libraryPage?.let { page -> page.copy(cards = page.cards.without()) },
        home = home?.let { snapshot -> snapshot.copy(rows = snapshot.rows.map { row ->
            if (row.id != MY_LIST_ROW || row.provider_id != "library") row
            else row.copy(cards = row.cards.without()).let { shown ->
                if (shown.cards.isEmpty()) shown.copy(state = RowState.EMPTY) else shown
            } }) },
        favoriteKeys = favoriteKeys?.filterNot { it == (card.identity.kind to card.identity.id) }?.toSet(),
    )
}

internal suspend fun ApplicationController.loadLibrary() {
    val profile = requireNotNull(mutable.value.selectedProfile)
    val start = readStart()
    val device = local
    if (device != null) {
        val membership = device.libraryMembership(profile)
        updateLibrary(start, device.library(profile), membership = membership)
    }
    else {
        val remote = requireNotNull(connection)
        val membership = remote.libraryMembership(profile)
        updateLibrary(start, remote.library(profile), membership = membership)
    }
}

fun ApplicationController.clearHistory() = runPage {
    val session = sessionOwner()
    val profile = requireNotNull(session.profile)
    send(MutationKind.ContinueWatching, "Could not clear your history.") {
        session.local?.clearHistory(profile) ?: requireNotNull(session.remote).clearHistory(profile)
        if (owns(session)) publishHistoryClear()
    }
    val start = readStart()
    val updated=local?.bootstrap(profile) ?: requireNotNull(connection).bootstrapWholeHome()
    publishHomeRead(start, updated.home, updated.homeWhole, stay = true)
    adoptContinuation(start, updated.continuation)
}

fun ApplicationController.correctHistory(display: HistoryDisplay, correction: HistoryCorrection) = runPage {
    val profile = requireNotNull(mutable.value.selectedProfile)
    val remote = connection ?: return@runPage
    val corrected = send(MutationKind.Watched, "Could not change your history.") { correctProgress(remote, profile, display, correction) }
    updateState { state ->
        val key = cardLookupKey(display.entry.card)
        state.copy(history = state.history.map { existing ->
            if (cardLookupKey(existing.entry.card) != key) existing
            else display.copy(position = corrected.position, duration = corrected.duration, watched = corrected.watched,
                resumeActive = corrected.resumeActive, completionOnly = corrected.completionOnly, watchDateKnown = corrected.watchDateKnown)
        })
    }
}

// A title marked from its own menu has no history row to correct, so the page re-reads instead.
fun ApplicationController.toggleWatched(card: Card, announced: Boolean = false) {
    val watched = !card.isFinished()
    val shown = mutableMapOf<Card, Card>()
    mutate(watchedTarget(card),
        optimistic = { it.mapCards(cardLookupKey(card)) { before -> before.marked(watched).also { after -> shown[after] = before } } },
        revert = { it.mapCards(cardLookupKey(card)) { after -> shown[after] ?: after } },
        message = { notDone(if (watched) "Could not mark this title watched." else "Could not mark this title unwatched.", it) },
        announced = announced,
        announcement = { error -> titledFailure(if (watched) "mark %s watched" else "mark %s unwatched", card.title, error) }) {
        val profile = requireNotNull(mutable.value.selectedProfile)
        val remote = connection ?: throw LocalFailure("Connect to your account to mark this title watched.")
        correctProgress(remote, profile, HistoryDisplay(HistoryEntry(card, 0L), ""), if (watched) HistoryCorrection.Watched else HistoryCorrection.Unwatched)
        requestQuiet(QuietWork.Refresh, detail = true)
    }
}

internal fun watchedTarget(card: Card) = MutationTarget(MutationKind.Watched, cardLookupKey(card))

private fun Card.marked(watched: Boolean): Card {
    val others = badges.filterNot { it.equals(WATCHED_BADGE, ignoreCase = true) }
    return if (watched) copy(badges = others + WATCHED_BADGE) else copy(badges = others, progress = progress.takeUnless { isFinished() })
}

internal fun ApplicationState.withoutWatched(card: Card): ApplicationState = mapCards(cardLookupKey(card)) { it.marked(watched = false) }

private fun ApplicationState.mapCards(key: String, change: (Card) -> Card): ApplicationState {
    fun Card.changed() = if (cardLookupKey(this) == key) change(this) else this
    fun List<Card>.changed() = map { it.changed() }
    return copy(library = library.changed(), libraryPage = libraryPage?.let { it.copy(cards = it.cards.changed()) },
        results = results.changed(), searchRows = searchRows.map { it.copy(cards = it.cards.changed()) }, browseCards = browseCards.changed(),
        detail = detail?.let { it.copy(item = it.item.changed(), episodes = it.episodes.changed(), recommendations = it.recommendations.changed()) },
        home = home?.let { shown -> shown.copy(hero = shown.hero?.changed(), featured = shown.featured.changed(),
            rows = shown.rows.map { row -> row.copy(cards = row.cards.changed()) }) },
        continueWatchingRead = continueWatchingRead?.let { it.copy(list = it.list?.let { list -> list.copy(cards = list.cards.changed()) }) })
}

internal fun ApplicationController.updateLibrary(start: ReadStart, cards: List<Card>, identities: List<MediaIdentity> = cards.map { it.identity },
    membership: LibraryMembershipSnapshot? = null) {
    val ordered = cards.sortedWith(compareByDescending<Card> { it.added_at_millis ?: Long.MIN_VALUE }.thenBy { it.title.lowercase() })
    publishRead(start) { next ->
        val home = next.home?.let { snapshot ->
            val existing = snapshot.rows.find { it.id == MY_LIST_ROW && it.provider_id == "library" }
            val row = existing?.copy(cards = ordered.take(12), state = if (ordered.isEmpty()) RowState.EMPTY else RowState.READY, next_cursor = null)
                ?: HomeRow(id = MY_LIST_ROW, title = "My List", provider_id = "library", state = if (ordered.isEmpty()) RowState.EMPTY else RowState.READY, cards = ordered.take(12))
            val rows = if (existing != null) snapshot.rows.map { if (it === existing) row else it }
                else snapshot.rows.toMutableList().apply { add(indexOfFirst { it.id != CONTINUE_ROW }.takeIf { it >= 0 } ?: size, row) }
            snapshot.copy(rows = rows)
        }
        next.copy(library = ordered, home = home, favoriteKeys = (membership?.identities ?: identities).map { it.kind to it.id }.toSet(), libraryMembership = membership)
    }
}

private fun ApplicationController.adoptFavoriteAssertions(authoritative: Card) {
    if (authoritative.metadata_origin == null) return
    fun adopt(card: Card): Card = if (card.metadata_origin == authoritative.metadata_origin &&
        card.provider_id == authoritative.provider_id && card.identity.kind == authoritative.identity.kind &&
        card.identity.id == authoritative.identity.id && card.identity.episode == authoritative.identity.episode &&
        card.identity.edition == authoritative.identity.edition && card.identity.ids.all { it in authoritative.identity.ids })
        card.copy(identity = authoritative.identity) else card
    updateState { state -> state.copy(
        results = state.results.map(::adopt), searchRows = state.searchRows.map { it.copy(cards = it.cards.map(::adopt)) },
        browseCards = state.browseCards.map(::adopt), detail = state.detail?.let { it.copy(item = adopt(it.item)) },
        home = state.home?.let { home -> home.copy(hero = home.hero?.let(::adopt), featured = home.featured.map(::adopt),
            rows = home.rows.map { row -> if (row.provider_id == "library" || row.id in setOf(MY_LIST_ROW, CONTINUE_ROW)) row
                else row.copy(cards = row.cards.map(::adopt)) }) }) }
}
