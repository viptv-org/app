package org.viptv.app.state

import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.RemoteConnection
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity

private val PLAYBACK_FLOW_SCREENS = setOf(Screen.Details, Screen.Sources, Screen.Player)

internal fun ApplicationState.flowOrigin(): Screen =
    screen.takeUnless { it in PLAYBACK_FLOW_SCREENS || inPlayerSettings() } ?: detailReturnScreen

internal fun ApplicationState.playerExit(): Screen = when {
    playerReturn == Screen.Sources && sourceTitle != null -> Screen.Sources
    playback != null && playingTitleDetails() -> Screen.Details
    playerReturn == Screen.Details && detail != null -> Screen.Details
    playerReturn == Screen.Sources -> pickerExit()
    playerReturn in PLAYBACK_FLOW_SCREENS -> detailReturnScreen
    else -> playerReturn
}

internal fun ApplicationState.pickerExit(): Screen =
    if (sourceReturnScreen == Screen.Details && detail != null) Screen.Details
    else sourceReturnScreen.takeUnless { it in PLAYBACK_FLOW_SCREENS } ?: detailReturnScreen

internal fun ApplicationState.playingTitleDetails(): Boolean {
    val title = sourceTitle ?: return false
    val shown = detail?.takeIf { !detailShell } ?: return false
    return playback?.live != true && shown.ownsCard(title)
}

internal fun ApplicationState.withoutPickerReturn(): ApplicationState =
    if (playerReturn == Screen.Sources) copy(playerReturn = pickerExit()) else this

internal fun ApplicationState.keepingPlaybackReturns(before: ApplicationState): ApplicationState {
    val entered = screen == Screen.Player && before.screen != Screen.Player && !before.inPlayerSettings()
    var next = if (entered) copy(playerReturn = before.screen) else this
    if (next.detailReturnScreen in PLAYBACK_FLOW_SCREENS)
        next = next.copy(detailReturnScreen = before.detailReturnScreen.takeUnless { it in PLAYBACK_FLOW_SCREENS } ?: Screen.Home)
    if (next.sourceReturnScreen == Screen.Sources || next.sourceReturnScreen == Screen.Player)
        next = next.copy(sourceReturnScreen = if (next.detail != null) Screen.Details else next.detailReturnScreen)
    if (next.playerSources && next.screen != Screen.Player && !next.inPlayerSettings()) next = next.copy(playerSources = false)
    return next
}

private fun sameDetailMedia(first: MediaIdentity?, second: MediaIdentity?): Boolean =
    first != null && second != null && first.kind == second.kind && first.id == second.id && first.edition == second.edition

private fun sameDetailCard(first: Card, second: Card): Boolean {
    if (first === second) return true
    if (first.identity.episode == null && second.identity.episode == null) return sameDetailMedia(first.identity, second.identity)
    return sameEpisodeCoordinates(first, second) &&
        (sameDetailMedia(first.identity, second.identity) || sameDetailMedia(first.parent_identity, second.parent_identity))
}

internal fun ApplicationController.cancelPlayingDetail() {
    synchronized(playingDetailGate) {
        playingDetailJob?.cancel()
        playingDetailJob = null
        playingDetailCard = null
    }
}

internal fun ApplicationController.resumePlayingDetail() {
    val state = mutable.value
    if (state.playback == null && !state.inPlayerSettings()) return
    val card = state.sourceTitle ?: return
    loadPlayingDetail(card)
}

internal fun ApplicationController.offerPlayingDetail(remote: RemoteConnection) {
    offeredDetailRemote = remote
    resumePlayingDetail()
}

internal fun ApplicationController.clearOfferedDetail(remote: RemoteConnection) {
    if (offeredDetailRemote === remote) offeredDetailRemote = null
}

internal fun ApplicationController.loadPlayingDetail(card: Card) {
    val state = mutable.value
    if (state.playback?.live == true) { cancelPlayingDetail(); return }
    if (state.detail?.takeIf { !state.detailShell }?.ownsCard(card) == true) return
    if (sourceDetailJob?.isActive == true) return
    val profile = state.selectedProfile ?: state.playback?.profileId ?: return
    val remote = connection?.takeIf { !serverOffline(state) } ?: offeredDetailRemote
    val device = local
    if (remote == null && device == null) return
    synchronized(playingDetailGate) {
        if (playingDetailJob?.isActive == true && playingDetailCard?.let { sameDetailCard(it, card) } == true) return
        playingDetailJob?.cancel()
        playingDetailCard = card
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = currentCoroutineContext()[Job]
            try {
                val detail = try { withTimeoutOrNull(12_000) { device?.detail(profile, card) ?: requireNotNull(remote).detail(card) } }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { null } ?: return@launch
                if (!detail.ownsCard(card)) return@launch
                var shown = false
                updateState { now ->
                    val playing = now.screen == Screen.Player || now.inPlayerSettings()
                    val playingProfile = now.selectedProfile ?: now.playback?.profileId
                    val same = now.sourceTitle?.let { sameDetailCard(it, card) } == true
                    if (!playing || playingProfile != profile || !same || now.playingTitleDetails()) now
                    else {
                        shown = true
                        now.copy(detail = detail.withCardPresentation(card).withOpenedProgress(card), detailShell = false, detailHistory = emptyList(),
                            detailReturnScreen = now.playerReturn.takeUnless { it in PLAYBACK_FLOW_SCREENS } ?: now.detailReturnScreen)
                    }
                }
                if (shown) loadPlaybackSeason()
            } finally {
                synchronized(playingDetailGate) {
                    if (playingDetailJob === self) {
                        playingDetailJob = null
                        playingDetailCard = null
                    }
                }
            }
        }
        playingDetailJob = job
        job.start()
    }
}
