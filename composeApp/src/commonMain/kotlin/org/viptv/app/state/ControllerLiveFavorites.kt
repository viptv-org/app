package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput

internal data class LiveFavoriteSnapshot(val context: LiveContext, val request: Long, val saved: Set<String>)

internal suspend fun ApplicationController.loadLiveFavorites(context: LiveContext = liveContext()) {
    val version = liveFavoriteVersion
    val request = ++liveFavoriteReadRequest
    fun ownsRead() = ownsLive(context, false) && request >= (liveFavoriteSnapshot?.request ?: 0)
    try {
        val saved = context.device?.liveFavorites(context.profile) ?: requireNotNull(context.remote).liveFavorites(context.profile)
        if (!ownsRead()) return
        val current = liveFavoriteVersion == version
        if (current) liveFavoriteSnapshot = LiveFavoriteSnapshot(context, request, saved)
        updateState { next -> next.copy(
            liveFavorites = if (current) next.keepPendingLiveFavorites(saved) else next.liveFavorites,
            liveFavoritesAvailable = true, liveFavoritesCanRetry = false, liveFavoriteError = null) }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (error is RemoteFailure && error.status == 401) throw error
        val unsupported = error is UnsupportedOperationException || error is RemoteFailure && error.status == 404
        if (ownsRead()) updateState { next -> next.copy(liveFavoritesAvailable = false,
            liveFavoritesCanRetry = !unsupported,
            liveFavoriteError = if (unsupported) "Channel favourites are unavailable for this connection." else "Could not load channel favourites.") }
    }
}
fun ApplicationController.refreshLiveFavorites() = run { loadLiveFavorites() }

fun ApplicationController.toggleLiveFavorite(channel: String) = toggleGuideFavorite(channel, Screen.Live)

internal fun ApplicationController.togglePlayerGuideFavorite(channel: String) = toggleGuideFavorite(channel, Screen.Player)

private fun ApplicationController.toggleGuideFavorite(channel: String, screen: Screen) {
    val before = mutable.value
    if (before.screen != screen || !before.liveFavoritesAvailable || before.liveChannel(channel) == null || before.selectedProfile == null) return
    writeLiveFavorite(channel)
}

internal fun ApplicationState.playingFavoriteChannel(input: PlaybackInput?): String? =
    if (liveFavoritesAvailable && !playerSources) presentedLiveChannel(input) else null

private fun ApplicationState.presentedLiveChannel(input: PlaybackInput?): String? = input?.liveChannelId?.takeIf {
    screen == Screen.Player && !liveReconnecting && !policyRefreshNeeded && playbackFailure == null && presentation != null &&
        selectedProfile != null && selectedProfile == input.profileId && currentPlayback().input === input
}

internal fun ApplicationController.togglePlayingFavorite(input: PlaybackInput) {
    val channel = mutable.value.playingFavoriteChannel(input) ?: return
    writeLiveFavorite(channel, inPlayer = true)
}

private fun ApplicationController.writeLiveFavorite(channel: String, inPlayer: Boolean = false) {
    val context = liveContext()
    val wasSaved = mutable.value.isLiveFavorite(channel)
    val desired = !wasSaved
    val target = liveFavoriteTarget(channel)
    var readsBeforeWrite = liveFavoriteReadRequest
    mutate(target, optimistic = { it.withLiveFavorite(channel, desired) }, revert = { state ->
        if (!ownsLive(context, false)) state else {
            // Only a GET started after dispatch can confirm a write whose reply was lost.
            val confirmed = liveFavoriteSnapshot?.takeIf { it.request > readsBeforeWrite && ownsLive(it.context, false) }
            state.withLiveFavorite(channel, confirmed?.saved?.contains(channel) ?: wasSaved)
        }
    }, onFailure = {
        val now = mutable.value
        if (ownsLive(context, false)) {
            if (inPlayer && now.presentedLiveChannel(now.playback) == channel) showPlayerFailure(target)
            if (wasSaved && now.isLiveFavorite(channel)) continueFavoriteDirectory()
        }
    }) {
        readsBeforeWrite = liveFavoriteReadRequest
        val priorNotice = mutable.value.playerNotice?.takeIf { it.target == target }?.serial
        val result = context.device?.setLiveFavorite(context.profile, channel, desired) ?: requireNotNull(context.remote).setLiveFavorite(context.profile, channel, desired)
        if (ownsLive(context, false)) {
            liveFavoriteVersion++
            updateState { next -> next.copy(
                liveFavorites = next.liveFavorites.withLiveFavorite(channel, channel in result),
                liveFavoriteError = null, playerNotice = next.playerNotice?.takeUnless { it.serial == priorNotice }) }
            if (ownsLive(context)) continueFavoriteDirectory()
        }
    }
}

private fun ApplicationController.continueFavoriteDirectory() {
    val directory = liveContext()
    fun needsPage(): Boolean {
        val state = mutable.value
        val page = state.livePage ?: return false
        return ownsLive(directory) && state.liveFavoritesAvailable && state.liveFavoritesOnly && state.liveFavorites.isNotEmpty() &&
            state.livePageError == null && page.next_cursor != null && page.channels.none { it.id in state.liveFavorites }
    }
    if (!needsPage()) return
    val listing = job
    val operation = generation
    scope.launch {
        listing?.join()
        if (generation == operation && needsPage()) moreLive()
    }
}

internal fun liveFavoriteTarget(channel: String) = MutationTarget(MutationKind.LiveFavorite, channel)

internal fun ApplicationState.isLiveFavorite(channel: String): Boolean = channel in liveFavorites

internal fun ApplicationState.withLiveFavorite(channel: String, favorite: Boolean): ApplicationState =
    copy(liveFavorites = liveFavorites.withLiveFavorite(channel, favorite))

private fun ApplicationState.keepPendingLiveFavorites(saved: Set<String>): Set<String> = mutations.entries.keys
    .filter { it.kind == MutationKind.LiveFavorite && mutations.isPending(it) }
    .fold(saved) { favorites, target -> favorites.withLiveFavorite(target.target, isLiveFavorite(target.target)) }

private fun Set<String>.withLiveFavorite(channel: String, favorite: Boolean): Set<String> = if (favorite) this + channel else this - channel

// A profile or source change drops the writes it can no longer show.
internal fun ApplicationController.cancelLiveFavoriteMutations() {
    val targets = mutationJobs.keys.filter { it.kind == MutationKind.LiveFavorite }
    if (targets.isEmpty()) return
    targets.forEach { mutationJobs.remove(it)?.cancel() }
    updateState { state -> state.copy(mutations = PendingMutations(state.mutations.entries - targets.toSet())) }
}