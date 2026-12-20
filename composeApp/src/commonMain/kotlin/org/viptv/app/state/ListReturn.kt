package org.viptv.app.state

import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import org.viptv.app.features.library.sameList

private val BROWSE_LISTS = setOf(Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime)

internal class ShownList(val profile: String?, val restore: (ApplicationState) -> ApplicationState)

internal class ShownLists {
    private val lists = atomic(emptyMap<Screen, ShownList>())
    fun remember(screen: Screen, list: ShownList) = lists.update { it + (screen to list) }
    fun forProfile(screen: Screen, profile: String?): ShownList? = lists.value[screen]?.takeIf { it.profile == profile }
}

internal fun ApplicationState.listAwaiting(screen: Screen): Boolean = when (screen) {
    Screen.Live -> liveAwaiting
    Screen.Library -> libraryPage?.query?.sameList(libraryQuery) != true
    in BROWSE_LISTS -> browseFor != screen
    else -> false
}

private fun ApplicationState.shownList(): ShownList? {
    val screen = screen
    if (listAwaiting(screen)) return null
    return when (screen) {
        Screen.Live -> livePage?.takeIf { it.channels.isNotEmpty() }?.let { page ->
            ShownList(selectedProfile) { if (it.livePage?.channels.isNullOrEmpty()) it.copy(livePage = page) else it }
        }
        Screen.Library -> libraryPage?.takeIf { it.cards.isNotEmpty() }?.let { page ->
            ShownList(selectedProfile) { if (it.libraryPage?.cards.isNullOrEmpty()) it.copy(libraryPage = page) else it }
        }
        in BROWSE_LISTS -> browseCards.takeIf { it.isNotEmpty() }?.let { cards ->
            val next = browseNext
            ShownList(selectedProfile) { if (it.browseCards.isEmpty()) it.copy(browseCards = cards, browseNext = next) else it }
        }
        else -> null
    }
}

internal fun ApplicationController.rememberShownList() {
    val state = mutable.value
    state.shownList()?.let { shownLists.remember(state.screen, it) }
}

// A list whose load was cancelled by leaving it shows its last rows and reloads in place on every way back.
internal fun ApplicationController.resumeAwaitingList() {
    val state = mutable.value
    val screen = state.screen
    if (!state.listAwaiting(screen) || job?.isActive == true) return
    shownLists.forProfile(screen, state.selectedProfile)?.let { shown -> updateState { if (it.screen == screen) shown.restore(it) else it } }
    when (screen) {
        Screen.Live -> run { loadLive(mutable.value.liveQuery.copy(offset = 0)) }
        Screen.Library -> run { loadLibraryPage() }
        in BROWSE_LISTS -> run { loadBrowse(mutable.value.browseQuery) }
        else -> Unit
    }
}
