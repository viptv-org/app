package org.viptv.app.state

import org.viptv.app.connection.*
import org.viptv.app.features.library.sameList
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LibraryQuery
import kotlinx.coroutines.CancellationException

private const val MORE_LIBRARY = "Library page"

fun ApplicationController.libraryQuery(query: LibraryQuery) {
    readList(Screen.Library, pending = { it.awaitingLibrary(query.copy(offset = 0)) }) { loadLibraryPage(query.copy(offset = 0)) }
    rememberNavigation()
}
fun ApplicationController.libraryMore() = runOnce(MORE_LIBRARY) {
    val offset = mutable.value.libraryPage?.next_cursor?.toLongOrNull() ?: return@runOnce
    loadLibraryPage(mutable.value.libraryQuery.copy(offset = offset), append = true)
}
fun ApplicationController.refreshLibraryPage() = readList(Screen.Library) { loadLibraryPage(refresh = true) }
internal fun ApplicationController.ensureLibraryPage() { if (mutable.value.libraryPage == null && !reading(Screen.Library)) refreshLibraryPage() }
// A My List write re-reads the page it is showing in place: the pages already loaded stay, and the title the
// write un-saved leaves them.
internal suspend fun ApplicationController.reloadMyListAfterWrite(unsaved: Card? = null) {
    // A page asked for before a title left skips the first title after its offset.
    if (unsaved != null) pageRead(MORE_LIBRARY)?.job?.cancel()
    while (reading(Screen.Library)) pageRead(Screen.Library.name)?.job?.join()
    if (mutable.value.screen != Screen.Library) return
    loadLibraryPage(refresh = true, removed = if (unsaved != null) 1 else 0)
    if (unsaved != null) updateState { it.withoutSavedCard(unsaved) }
}
fun ApplicationController.retryLibrary() {
    if (mutable.value.screen == Screen.Library) readListOnce(Screen.Library) { loadLibraryPage() }
}
internal suspend fun ApplicationController.loadLibraryPage(query: LibraryQuery = mutable.value.libraryQuery, append: Boolean = false, refresh: Boolean = false, removed: Int = 0) {
    val profile = requireNotNull(mutable.value.selectedProfile)
    val rules = mutable.value.listingRules
    val start = readStart()
    val page = try {
        local?.libraryPage(profile, query) ?: requireNotNull(connection).libraryPage(profile, query)
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        if (append && !(e is RemoteFailure && e.sessionExpired)) {
            updateState { it.copy(libraryPageError = failureMessage(e) ?: "Could not load more.") }
            return
        }
        throw e
    }
    if (!mutable.value.libraryQuery.sameList(query)) return
    val previous = mutable.value.libraryPage
    val retainPages = refresh && previous != null && !mutable.value.outdated(Screen.Library) && previous.cards.size > query.limit && page.next_cursor != null
    // A removed row moves every later offset back by one; an opaque cursor cannot be moved, so the last loaded
    // page is read again for the host's own.
    val movedCursor = if (removed > 0) previous?.next_cursor?.movedBack(removed) else null
    val combined = when {
        append && previous != null -> page.copy(
            cards = (previous.cards + page.cards).distinctBy(::cardLookupKey),
            statistics = (previous.statistics + page.statistics).distinctBy(::libraryStatisticsKey))
        retainPages && previous != null -> page.copy(next_cursor = if (removed > 0) movedCursor else previous.next_cursor,
            query = previous.query,
            cards = (page.cards + previous.cards).distinctBy(::cardLookupKey),
            statistics = (page.statistics + previous.statistics).distinctBy(::libraryStatisticsKey))
        else -> page
    }
    publishRead(start) { next -> next.copy(libraryQuery = page.query.copy(offset = 0), libraryPage = combined, libraryPageError = null)
        .let { if (append) it.answering(Screen.Library) else it.listed(Screen.Library, rules) } }
    if (retainPages && removed > 0 && movedCursor == null) previous?.let { loadLibraryPage(it.query, append = true) }
}

private fun String.movedBack(rows: Int): String? = toLongOrNull()?.let { (it - rows).coerceAtLeast(0L).toString() }
