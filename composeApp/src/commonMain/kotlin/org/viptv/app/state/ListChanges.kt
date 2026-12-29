package org.viptv.app.state

import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.home.MY_LIST_ROW
import org.viptv.app.features.library.sameList
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.LibraryMembershipSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState

internal enum class TitleList { ContinueWatching, MyList }

internal data class ListedTitle(val list: TitleList, val card: Card, val listed: Boolean?, val marks: (ApplicationState) -> ApplicationState = { it }) {
    val asShown get() = listed == null
}

internal data class ListOwner(val remote: RemoteConnection?, val local: LocalConnection?, val profile: String?)

internal class ListChange(val title: ListedTitle, val owner: ListOwner, val pending: Boolean = true) {
    fun settled(title: ListedTitle) = ListChange(title, owner, pending = false)
}

internal class HistoryClear(val owner: ListOwner)

internal class ReadStart(private val known: Map<MutationTarget, ListChange>, private val cleared: HistoryClear?) {
    fun misses(target: MutationTarget, change: ListChange) = change.pending || known[target] !== change
    fun misses(clear: HistoryClear) = clear !== cleared
}

internal fun ApplicationController.readStart() = ReadStart(listChanges.toMap(), historyClear)

// Take readStart() before the request leaves: a later start counts the viewer's change as already read.
internal fun ApplicationController.publishRead(start: ReadStart, read: (ApplicationState) -> ApplicationState) =
    updateState { shown -> withNewerChanges(start, shown, read(shown)) }

internal fun ApplicationController.withNewerChanges(start: ReadStart, shown: ApplicationState, read: ApplicationState): ApplicationState {
    val owner = ListOwner(connection, local, read.selectedProfile)
    val cleared = historyClear?.takeIf { it.owner == owner && start.misses(it) }
    val titles = listChanges.filter { (target, change) -> change.owner == owner && start.misses(target, change) }.values.map { it.title }
    val kept = if (cleared == null) read else read.withHistoryOf(shown)
    return if (titles.isEmpty()) kept else titles.fold(kept.keeping(titles, shown)) { state, title -> title.marks(state) }
}

internal fun ApplicationController.publishHistoryClear() {
    val owner = ListOwner(connection, local, mutable.value.selectedProfile)
    historyClear = HistoryClear(owner)
    listChanges.values.removeAll { it.owner == owner && it.title.asShown && !it.pending }
    updateState { it.withHistoryOf(ApplicationState()) }
}

internal fun ApplicationController.beginListChange(target: MutationTarget, title: ListedTitle): ListChange {
    val owner = ListOwner(connection, local, mutable.value.selectedProfile)
    if (!title.asShown) listChanges.values.removeAll {
        !it.title.asShown && it.owner == owner && it.title.list == title.list && sameListed(it.title.card, title.card)
    }
    return ListChange(title, owner).also { listChanges[target] = it }
}

internal fun ApplicationController.endListChange(target: MutationTarget, change: ListChange, saved: Boolean) {
    if (listChanges[target] !== change) return
    val listed = change.title.listed
    when {
        saved -> listChanges[target] = change.settled(change.title)
        listed == null -> listChanges.remove(target)
        else -> listChanges[target] = change.settled(change.title.copy(listed = !listed))
    }
}

// A write that re-reads its list calls this first: until then the change is pending and holds the re-read back too.
internal fun ApplicationController.savedListChange(target: MutationTarget, title: ListedTitle) {
    listChanges[target]?.let { listChanges[target] = it.settled(title) }
}

internal fun ApplicationState.keeping(titles: List<ListedTitle>, shown: ApplicationState): ApplicationState =
    TitleList.entries.fold(this) { state, list ->
        val changed = titles.filter { it.list == list }
        when {
            changed.isEmpty() -> state
            list == TitleList.ContinueWatching -> state.keepingContinueWatching(changed, shown)
            else -> state.keepingMyList(changed, shown)
        }
    }

private fun ApplicationState.keepingContinueWatching(titles: List<ListedTitle>, shown: ApplicationState): ApplicationState {
    val row = shown.home.cardsOf(TitleList.ContinueWatching)
    val page = shown.continueWatching?.takeIf { it.profile == selectedProfile }?.cards
    fun decidedBy(list: List<Card>?) = if (list == null) titles.filterNot { it.asShown } else titles
    return copy(home = home?.keepingRow(TitleList.ContinueWatching, shown.home) { it.keepingCards(decidedBy(row), row ?: page) },
        continueWatchingRead = continueWatchingRead?.let { read ->
            read.copy(list = read.list?.let { it.copy(cards = it.cards.keepingCards(decidedBy(page), page ?: row)) })
        })
}

private fun ApplicationState.withHistoryOf(shown: ApplicationState): ApplicationState {
    val row = shown.home.cardsOf(TitleList.ContinueWatching)
    val page = shown.continueWatching?.takeIf { it.profile == selectedProfile }
    return copy(history = shown.history,
        home = home?.keepingRow(TitleList.ContinueWatching, shown.home) { row ?: page?.cards.orEmpty() },
        continueWatchingRead = continueWatchingRead?.let { read ->
            read.copy(list = read.list?.copy(cards = page?.cards ?: row.orEmpty(), next = page?.next))
        })
}

private fun ApplicationState.keepingMyList(titles: List<ListedTitle>, shown: ApplicationState): ApplicationState = copy(
    library = library.keepingCards(titles, shown.library),
    libraryPage = libraryPage?.let { page ->
        page.copy(cards = page.cards.keepingCards(titles, shown.libraryPage?.takeIf { it.query.sameList(page.query) }?.cards))
    },
    home = home?.keepingRow(TitleList.MyList, shown.home) { it.keepingCards(titles, shown.home.cardsOf(TitleList.MyList) ?: shown.library) },
    // A press on the star asks these for the host's answer while it is pending, so a first read is taken as it is.
    favoriteKeys = shown.favoriteKeys?.let { keys -> favoriteKeys?.toList()?.keeping(titles, keys.toList()) { (kind, id) -> MediaIdentity(id, kind, emptyList()) }?.toSet() }
        ?: favoriteKeys,
    libraryMembership = shown.libraryMembership?.let { libraryMembership?.keeping(titles, it) } ?: libraryMembership)

private fun LibraryMembershipSnapshot.keeping(titles: List<ListedTitle>, shown: LibraryMembershipSnapshot) = copy(
    identities = identities.keeping(titles, shown.identities) { it },
    scoped_identities = scoped_identities.keeping(titles, shown.scoped_identities) { it.identity },
    legacy_identities = legacy_identities.keeping(titles, shown.legacy_identities) { it })

private fun HomeRow.holds(list: TitleList) = when (list) {
    TitleList.ContinueWatching -> id == CONTINUE_ROW
    TitleList.MyList -> id == MY_LIST_ROW && provider_id == "library"
}

private fun HomeSnapshot?.cardsOf(list: TitleList) = this?.rows?.find { it.holds(list) }?.cards

private fun HomeSnapshot.keepingRow(list: TitleList, shown: HomeSnapshot?, keep: (List<Card>) -> List<Card>): HomeSnapshot {
    fun HomeRow.kept(): HomeRow {
        val kept = keep(cards)
        return if (kept == cards) this else copy(cards = kept.take(maxOf(cards.size, HOME_CONTINUE_ROW_CAP)),
            state = if (kept.isEmpty()) RowState.EMPTY else RowState.READY)
    }
    if (rows.any { it.holds(list) }) return copy(rows = rows.map { if (it.holds(list)) it.kept() else it })
    val place = shown?.rows?.indexOfFirst { it.holds(list) }?.takeIf { it >= 0 } ?: return this
    val row = shown.rows[place].copy(cards = emptyList()).kept()
    return if (row.cards.isEmpty()) this else copy(rows = rows.toMutableList().apply { add(minOf(place, size), row) })
}

private fun List<Card>.keepingCards(titles: List<ListedTitle>, shown: List<Card>?) = keeping(titles, shown) { it.listedIdentity() }

private fun <T> List<T>.keeping(titles: List<ListedTitle>, shown: List<T>?, identity: (T) -> MediaIdentity): List<T> {
    fun T.isOf(title: ListedTitle) = sameListed(identity(this), title.card.listedIdentity())
    val kept = shown.orEmpty().withIndex().filter { (_, item) -> titles.any { item.isOf(it) } }
    val settled = titles.filter { title -> title.listed != true || kept.any { it.value.isOf(title) } }
    if (settled.isEmpty()) return this
    return filterNot { item -> settled.any { item.isOf(it) } }.toMutableList().apply { kept.forEach { (place, item) -> add(minOf(place, size), item) } }
}

private fun Card.listedIdentity() = parent_identity ?: identity

private fun sameListed(first: Card, second: Card) = sameListed(first.listedIdentity(), second.listedIdentity())

private fun sameListed(first: MediaIdentity, second: MediaIdentity): Boolean = first.kind == second.kind && first.edition == second.edition &&
    (first.id == second.id || first.imdbId()?.let { it == second.imdbId() } == true)
