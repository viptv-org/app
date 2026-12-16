package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.cardLookupKey
import org.viptv.engine.wire.Card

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

internal fun ApplicationController.loadPlayingDetail(card: Card) {
    val state = mutable.value
    if (state.playback?.live == true || state.detail?.takeIf { !state.detailShell }?.ownsCard(card) == true) return
    if (sourceDetailJob?.isActive == true) return
    val profile = state.selectedProfile ?: return
    val remote = connection?.takeIf { !serverOffline() }
    val device = local
    if (remote == null && device == null) return
    val key = cardLookupKey(card)
    playingDetailJob?.cancel()
    playingDetailJob = scope.launch {
        val detail = try { withTimeoutOrNull(12_000) { device?.detail(profile, card) ?: requireNotNull(remote).detail(card) } }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null } ?: return@launch
        if (!detail.ownsCard(card)) return@launch
        var shown = false
        updateState { now ->
            val playing = now.screen == Screen.Player || now.inPlayerSettings()
            if (!playing || now.selectedProfile != profile || now.sourceTitle?.let(::cardLookupKey) != key || now.playingTitleDetails()) now
            else {
                shown = true
                now.copy(detail = detail.withCardPresentation(card).withOpenedProgress(card), detailShell = false, detailHistory = emptyList(),
                    detailReturnScreen = now.playerReturn.takeUnless { it in PLAYBACK_FLOW_SCREENS } ?: now.detailReturnScreen)
            }
        }
        if (shown) loadPlaybackSeason()
    }
}
