package org.viptv.app.state

import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.pageQuery
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.home.MY_LIST_ROW
import org.viptv.engine.wire.HomeRow

data class RowSeeAll(val screen: Screen, val title: String, val caption: String, val count: Int? = null,
    val browse: BrowseQuery? = null)

fun ApplicationState.rowSeeAll(row: HomeRow): RowSeeAll? = when (row.id) {
    CONTINUE_ROW -> continueWatchingSeeAll(row)
    MY_LIST_ROW -> myListSeeAll(row)
    else -> catalogSeeAll(row)
}

private fun ApplicationState.continueWatchingSeeAll(row: HomeRow): RowSeeAll? {
    val list = continueWatching?.takeIf { it.profile == selectedProfile } ?: return null
    if (list.next == null && list.cards.size <= row.cards.size) return null
    val count = list.cards.size.takeIf { list.next == null }
    return RowSeeAll(Screen.ContinueWatching, row.title,
        count?.let { "${titleCount(it)} in progress" } ?: "Everything in progress", count)
}

private fun ApplicationState.myListSeeAll(row: HomeRow): RowSeeAll? {
    if (library.size <= row.cards.size) return null
    return RowSeeAll(Screen.Library, row.title, "${titleCount(library.size)} saved", library.size)
}

private fun ApplicationState.catalogSeeAll(row: HomeRow): RowSeeAll? {
    val list = row.pageQuery()?.browseQuery(skip = 0) ?: return null
    if (row.next_cursor == null && row.browse in wholeLists) return null
    val screen = when (list.type.lowercase()) {
        "movie" -> Screen.Movies
        "series" -> Screen.Series
        else -> Screen.Discover
    }
    return RowSeeAll(screen, row.title, "Browse and filter", browse = list)
}

internal fun titleCount(count: Int) = "$count ${if (count == 1) "title" else "titles"}"
