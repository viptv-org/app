package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.player.PlaybackInput
import org.viptv.engine.wire.*

internal data class NextEpisodeKey(
    val input: PlaybackInput, val profile: String, val identity: MediaIdentity,
    val parent: MediaIdentity, val provider: String,
    val remote: RemoteConnection?, val local: LocalConnection?, val homeScope: Scope?, val origin: MetadataOrigin? = null,
)

fun ApplicationController.loadNextEpisode(force: Boolean = false) {
    val state = mutable.value
    val input = state.playback
    val card = state.sourceTitle
    val owner = state.selectedProfile
    val localOnly = local != null && connection == null
    val offline = !catalogOnline() && (input?.downloadId() != null || localOnly)
    val profile = owner ?: input?.profileId?.takeIf { offline }
    val parent = card?.parent_identity
    if (state.screen != Screen.Player || input == null || input.live || profile == null || input.profileId != profile || card == null ||
        card.identity.kind != "series" || card.identity.episode == null || parent == null) {
        cancelNextEpisode()
        cancelNextEpisodePreparation()
        return
    }
    val key = NextEpisodeKey(input, profile, card.identity, parent, card.provider_id, connection, local, state.home?.scope?.owner(), card.metadata_origin)
    if (!force && nextEpisodeKey == key) return
    cancelNextEpisode()
    nextEpisodeKey = key
    val operation = nextEpisodeGeneration
    val detail = state.detail
    fun current() = nextEpisodeGeneration == operation && nextEpisodeKey == key &&
        mutable.value.screen == Screen.Player && mutable.value.playback === input &&
        !mutable.value.viewerMovedOn(owner, card) &&
        mutable.value.home?.scope?.owner() == key.homeScope && connection === key.remote && local === key.local
    updateState { next -> next.copy(nextEpisode = null, nextEpisodeStatus = ContinuationStatus.PENDING, nextEpisodeLoading = true) }
    nextEpisodeJob = scope.launch {
        try {
            val resolved = if (offline) {
                downloadedNextEpisode(profile, card)?.let { NextEpisodeResult(ContinuationStatus.NEXT, it) }
                    ?: NextEpisodeResult(ContinuationStatus.UNAVAILABLE)
            } else if (key.remote != null) {
                withTimeoutOrNull(12_000) {
                    key.remote.nextEpisode(profile, card) {
                        loadedNextEpisode(card, detail)?.let { NextEpisodeResult(ContinuationStatus.NEXT, it) }
                            ?: NextEpisodeResult(ContinuationStatus.UNAVAILABLE)
                    }
                }
            } else {
                val lookedUp = try {
                    withTimeoutOrNull(12_000) {
                        key.local?.let { localNextEpisode(it, profile, card, parent, detail) { current() } }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
                lookedUp ?: downloadedNextEpisode(profile, card)?.let { NextEpisodeResult(ContinuationStatus.NEXT, it) }
                    ?: NextEpisodeResult(ContinuationStatus.UNAVAILABLE)
            }
            if (!current()) return@launch
            val next = resolved?.item?.takeIf { resolved.status == ContinuationStatus.NEXT && validNextEpisode(card, it) }
            val finished = completionSeen
            updateState { latest ->
                val known = latest.copy(nextEpisode = next,
                    nextEpisodeStatus = if (resolved == null || (resolved.status == ContinuationStatus.NEXT && next == null)) ContinuationStatus.UNAVAILABLE else resolved.status)
                if (finished && next != null) known.withReflectedProgress(card, null, finished = true) else known
            }
        } catch (error: CancellationException) {
            if (current()) updateState { next -> next.copy(nextEpisode = null, nextEpisodeStatus = ContinuationStatus.UNAVAILABLE) }
            throw error
        }
        catch (_: Exception) {
            if (current()) updateState { next -> next.copy(nextEpisode = null, nextEpisodeStatus = ContinuationStatus.UNAVAILABLE) }
        } finally {
            if (current()) updateState { next -> next.copy(nextEpisodeLoading = false) }
        }
    }
}

private suspend fun ApplicationController.localNextEpisode(device: LocalConnection, profile: String, card: Card, parent: MediaIdentity,
    detail: DetailSnapshot?, current: () -> Boolean): NextEpisodeResult? {
    fun matches(snapshot: DetailSnapshot) = snapshot.item.identity == parent && snapshot.item.provider_id == card.provider_id &&
        snapshot.item.metadata_origin == card.metadata_origin
    fun hasCard(snapshot: DetailSnapshot) = snapshot.episodes.any {
        it.provider_id == card.provider_id && it.metadata_origin == card.metadata_origin && it.identity == card.identity && it.parent_identity == card.parent_identity
    }
    var snapshot = detail?.takeIf(::matches)
    var candidate = loadedNextEpisode(card, snapshot)
    var sawCard = snapshot?.let(::hasCard) == true
    if (candidate == null && snapshot != null && !sawCard) snapshot = null
    var series = snapshot?.item ?: seriesCardFor(card)
    var cursor: Int? = if (snapshot == null) 0 else snapshot.next_cursor?.toIntOrNull()?.takeIf { it in 1..10_000 }
    val seen = mutableSetOf<Int>()
    while (candidate == null) {
        val offset = cursor ?: break
        if (!seen.add(offset)) break
        if (!current()) throw CancellationException("Playback changed")
        val page = device.detailPage(profile, series, offset, 96)
        if (page.item.provider_id != card.provider_id || page.item.metadata_origin != card.metadata_origin || page.item.identity != parent) break
        sawCard = sawCard || hasCard(page)
        snapshot = if (snapshot == null) page else snapshot.copy(
            episodes = (snapshot.episodes + page.episodes).distinctBy(::cardLookupKey), next_cursor = page.next_cursor)
        series = page.item
        candidate = loadedNextEpisode(card, snapshot)
        cursor = page.next_cursor?.toIntOrNull()?.takeIf { it > offset }
    }
    return candidate?.let { NextEpisodeResult(ContinuationStatus.NEXT, it) } ?: if (sawCard) NextEpisodeResult(ContinuationStatus.UNAVAILABLE) else null
}

fun ApplicationController.playEpisode(card: Card) {
    val download = completedDownloadFor(card)
    if (download == null && rejectOfflinePlayerAction()) return
    val state = mutable.value
    val successor = state.screen == Screen.Player && state.playback != null &&
        state.nextEpisode?.let { cardLookupKey(it) == cardLookupKey(card) } == true &&
        state.sourceTitle?.let { validNextEpisode(it, card) } == true
    if (successor) saveLeavingProgress(acceptedNext = true)
    if (state.screen == Screen.Player) updateState { it.withoutPickerReturn() }
    if (download != null) { if (state.screen == Screen.Player || !catalogOnline()) playDownload(download) else playTitle(card); return }
    if (successor && asksForSource(card, state)) { closePlayer(); chooseSource(card); return }
    if (startPreparedNextEpisode(card)) return
    val reuseEnabled = state.preferences.rememberedSourceReuseEnabled()
    closePlayer()
    if (successor) updateState { it.copy(screen = Screen.Player) }
    // A successor inherits the series' remembered source; otherwise the plain player pick keeps its ask or best-match flow.
    val remembered = reuseEnabled && state.selectedProfile?.let { sourceMemory.choice(it, card) } != null
    if (card.direct_play) playTitle(card)
    else if (successor && !remembered) chooseSource(card, startPlayback = true)
    else if (state.screen == Screen.Player) playTitle(card)
    else chooseSource(card)
}

internal fun ApplicationController.cancelNextEpisode() {
    nextEpisodeGeneration++
    nextEpisodeJob?.cancel(); nextEpisodeJob = null; nextEpisodeKey = null
    updateState { next -> next.copy(nextEpisode = null, nextEpisodeStatus = null, nextEpisodeLoading = false) }
}

internal fun loadedNextEpisode(card: Card, detail: DetailSnapshot?): Card? {
    if (detail == null || detail.item.identity != card.parent_identity || detail.item.provider_id != card.provider_id || detail.item.metadata_origin != card.metadata_origin) return null
    val index = detail.episodes.indexOfFirst { it.provider_id == card.provider_id && it.metadata_origin == card.metadata_origin && it.identity == card.identity && it.parent_identity == card.parent_identity }
    return detail.episodes.getOrNull(index + 1)?.takeIf { index >= 0 && validNextEpisode(card, it) }
}

internal fun validNextEpisode(current: Card, next: Card): Boolean {
    val here = current.identity.episode ?: return false
    val there = next.identity.episode ?: return false
    if (next.metadata_origin != current.metadata_origin || next.provider_id != current.provider_id || next.identity.kind != "series" ||
        next.parent_identity != current.parent_identity || next.identity.id == current.identity.id || here.order != there.order) return false
    val season = here.seasonNumber()
    val nextSeason = there.seasonNumber()
    if ((season == 0L) != (nextSeason == 0L)) return false
    return nextSeason > season || (nextSeason == season && there.episode > here.episode)
}
