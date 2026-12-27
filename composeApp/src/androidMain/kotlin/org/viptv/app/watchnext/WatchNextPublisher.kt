package org.viptv.app.watchnext

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.continueWatching
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.CONTINUE_PAGE
import org.viptv.app.state.HOME_CONTINUE_ROW_CAP
import org.viptv.app.state.HomeScreenOwner
import org.viptv.app.state.MutationKind
import org.viptv.app.state.Screen
import org.viptv.app.state.continuingCards
import org.viptv.app.state.homeScreenOwner
import org.viptv.engine.wire.Card

internal sealed interface WatchNextView {
    data object Unchanged : WatchNextView
    data object Empty : WatchNextView
    data class Titles(val owner: HomeScreenOwner, val cards: List<Card>) : WatchNextView
}

internal fun ApplicationController.watchNextView(state: ApplicationState, inFront: Boolean): WatchNextView {
    if (state.starting || state.startupRetryable || state.offlineSession) return WatchNextView.Unchanged
    val profile = state.selectedProfile ?: return WatchNextView.Empty
    if (!state.showsOnHomeScreen(profile)) return WatchNextView.Empty
    if (state.home == null)
        return if (state.profileToOpen.let { it != null && it != profile }) WatchNextView.Empty else WatchNextView.Unchanged
    if (inFront && (state.screen == Screen.Player || state.playback != null)) return WatchNextView.Unchanged
    val owner = homeScreenOwner(state) ?: return WatchNextView.Empty
    return WatchNextView.Titles(owner, state.continuingCards().take(CONTINUE_PAGE))
}

private fun ApplicationState.showsOnHomeScreen(profile: String): Boolean {
    if (profiles.find { it.id == profile }?.locked != false) return false
    if (localMode) return true
    val management = profileManagement ?: return false
    return !management.parent.restricted && management.profiles.find { it.id == profile }?.let { !it.kids && !it.locked } == true
}

private val continueWrites = setOf(MutationKind.ContinueWatching, MutationKind.Watched, MutationKind.Undo)

internal class WatchNextPublisher(private val controller: ApplicationController, private val shelf: WatchNextShelf,
    private val io: CoroutineDispatcher = Dispatchers.IO, private val settleMillis: Long = 1_500L,
    private val retryDelays: List<Long> = listOf(2_000L, 10_000L)) {

    suspend fun follow() {
        var rewrites = shelf.rewrites
        var published = rewrites
        combine(controller.state, controller.inFront) { state, inFront ->
            if (inFront) rewrites = shelf.rewrites
            controller.watchNextView(state, inFront) to rewrites
        }.distinctUntilChanged().collectLatest { (view, seen) ->
            when (view) {
                WatchNextView.Unchanged -> Unit
                WatchNextView.Empty -> withContext(io) { shelf.clear() }
                is WatchNextView.Titles -> publish(view, rewritten = seen != published)
            }
            published = seen
        }
    }

    private suspend fun publish(view: WatchNextView.Titles, rewritten: Boolean) {
        withContext(io) { shelf.claim(view.owner) }
        if (controller.inFront.value) delay(settleMillis)
        withTimeoutOrNull(5_000) {
            // The check may have removed the row for a limit this app hasn't read yet.
            if (rewritten) controller.quietJob?.join()
            controller.progressJob?.join()
            controller.mutationJobs.filterKeys { it.kind in continueWrites }.values.toList().joinAll()
        }
        val titles = readTitles(view)?.take(HOME_CONTINUE_ROW_CAP) ?: return
        if (controller.homeScreenOwner() != view.owner) return
        withContext(io) { shelf.show(view.owner, titles) }
    }

    private suspend fun readTitles(view: WatchNextView.Titles): List<WatchNextTitle>? {
        for (wait in retryDelays + null) {
            try { return read(view) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { delay(wait ?: return null) }
        }
        return null
    }

    private suspend fun read(view: WatchNextView.Titles): List<WatchNextTitle>? {
        controller.connection?.let { return watchNextTitles(it.continueWatching(view.owner.profile, 0, CONTINUE_PAGE).entries) }
        return controller.local?.let { localWatchNextTitles(view.cards, it.history(view.owner.profile)) }
    }
}
