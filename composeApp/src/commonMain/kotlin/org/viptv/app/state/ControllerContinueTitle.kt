package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.nextEpisode
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.NextEpisodeResult

internal const val NEXT_EPISODE_NOT_FOUND = "Couldn't find the next episode."
internal const val CONTINUE_ANSWER_MILLIS = 8_000L

fun ApplicationController.continueTitle(card: Card) {
    if (card.identity.kind != "series" || card.identity.episode == null || !card.isFinished()) { playTitle(card); return }
    val before = mutable.value
    val profile = before.selectedProfile ?: return
    if (before.continueNext[card]?.released_at_millis?.let { it > clockMillis() } == true) { open(card); return }
    if (!beginPendingPlayback(card)) return
    val pressed = cardLookupKey(card)
    val navigation = navigationGeneration
    val remote = connection
    val device = local
    continueJob?.cancel()
    continueJob = scope.launch {
        val answer = episodeAfterFinished(profile, card)
        val now = mutable.value
        if (navigationGeneration != navigation || now.selectedProfile != profile || connection !== remote || local !== device ||
            now.pendingAction != null && now.pendingAction != pressed) return@launch
        clearPendingAction()
        val next = answer?.playable()
        if (next != null) {
            val continued = card.continuedBy(next)
            playTitle(continued)
            updateState { if (it.screen == now.screen && it.playPending(continued)) it.copy(pendingAction = pressed) else it }
            return@launch
        }
        open(card)
        if (serverOffline()) showNotice(offlineMessage(offlineCause()))
        else if (answer?.status != ContinuationStatus.CAUGHTUP && answer?.status != ContinuationStatus.UPCOMING) showNotice(NEXT_EPISODE_NOT_FOUND)
    }
}

private suspend fun ApplicationController.episodeAfterFinished(profile: String, card: Card): NextEpisodeResult? {
    val answer = if (serverOffline()) null
        else try { withTimeoutOrNull(continueAnswerMillis) { firstUnfinishedAfter(profile, card) { followingEpisode(profile, it) } } }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
    return answer ?: firstUnfinishedAfter(profile, card) { finished ->
        downloadedNextEpisode(profile, finished) { current, next -> next.continuesAfter(current) }?.let { NextEpisodeResult(ContinuationStatus.NEXT, it) } ?: NextEpisodeResult(ContinuationStatus.UNAVAILABLE)
    }.takeIf { it.playable() != null }
}

private suspend fun ApplicationController.firstUnfinishedAfter(profile: String, card: Card, following: suspend (Card) -> NextEpisodeResult): NextEpisodeResult {
    val finished = unsentFinishes(profile)
    var anchor = card
    while (true) {
        val answer = following(anchor)
        val next = answer.playable() ?: return answer
        if (!next.continuesAfter(anchor)) return NextEpisodeResult(ContinuationStatus.UNAVAILABLE)
        if (finished.none { it.card.identity == next.identity }) return answer
        anchor = next
    }
}

private suspend fun ApplicationController.followingEpisode(profile: String, card: Card): NextEpisodeResult {
    val remote = connection.takeIf { local == null } ?: return episodeListedAfter(card)
    return remote.nextEpisode(profile, card) { episodeListedAfter(card) }
}

private suspend fun ApplicationController.episodeListedAfter(card: Card): NextEpisodeResult {
    val next = releasedRegularEpisodes(seriesEpisodes(seriesCardFor(card)), clockMillis()).firstOrNull { it.continuesAfter(card) }
    return NextEpisodeResult(if (next == null) ContinuationStatus.CAUGHTUP else ContinuationStatus.NEXT, next)
}

private fun NextEpisodeResult.playable(): Card? = item?.takeIf { status == ContinuationStatus.NEXT || status == ContinuationStatus.RESUME }

private fun Card.continuesAfter(finished: Card): Boolean {
    val shown = finished.parent_identity ?: return false
    val listed = parent_identity ?: return false
    if (shown.id != listed.id || shown.kind != listed.kind) return false
    return validNextEpisode(finished.copy(provider_id = provider_id, metadata_origin = metadata_origin, parent_identity = parent_identity), this)
}
