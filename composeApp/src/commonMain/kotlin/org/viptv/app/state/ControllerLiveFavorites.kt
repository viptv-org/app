package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput

internal suspend fun ApplicationController.loadLiveFavorites(context: LiveContext = liveContext()) {
    val version = liveFavoriteVersion
    try {
        val saved = context.device?.liveFavorites(context.profile) ?: requireNotNull(context.remote).liveFavorites(context.profile)
        if (ownsLive(context, false)) updateState { next -> next.copy(
            liveFavorites = if (liveFavoriteVersion == version) next.keepPendingLiveFavorites(saved) else next.liveFavorites,
            liveFavoritesAvailable = true, liveFavoritesCanRetry = false, liveFavoriteError = null) }
    } catch (error: CancellationException) { throw error }
    catch (error: Exception) {
        if (error is RemoteFailure && error.status == 401) throw error
        val unsupported = error is UnsupportedOperationException || error is RemoteFailure && error.status == 404
        if (ownsLive(context, false)) updateState { next -> next.copy(liveFavoritesAvailable = false,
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
    val context = liveContext()
    writeLiveFavorite(channel) { target ->
        val now = mutable.value
        if (ownsLive(context, false) && now.presentedLiveChannel(now.playback) == channel) showPlayerFailure(target)
    }
}

private fun ApplicationController.writeLiveFavorite(channel: String, showFailure: ((MutationTarget) -> Unit)? = null) {
    val context = liveContext()
    val saved = !mutable.value.isLiveFavorite(channel)
    val target = liveFavoriteTarget(channel)
    mutate(target, optimistic = { it.withLiveFavorite(channel, saved) },
        revert = { it.withLiveFavorite(channel, !saved) }, onFailure = showFailure?.let { { it(target) } }) {
        val result = context.device?.setLiveFavorite(context.profile, channel, saved) ?: requireNotNull(context.remote).setLiveFavorite(context.profile, channel, saved)
        if (ownsLive(context, false)) {
            liveFavoriteVersion++
            updateState { next -> next.copy(
                liveFavorites = next.liveFavorites.withLiveFavorite(channel, channel in result),
                liveFavoriteError = null) }
            if (ownsLive(context) && mutable.value.liveFavoritesOnly && mutable.value.liveFavorites.isNotEmpty() &&
                mutable.value.livePage?.channels?.none { it.id in mutable.value.liveFavorites } == true && mutable.value.livePage?.next_cursor != null)
                moreLive()
        }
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