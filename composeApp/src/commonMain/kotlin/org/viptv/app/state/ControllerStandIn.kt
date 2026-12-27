package org.viptv.app.state

import org.viptv.app.connection.sameLookupIdentity
import org.viptv.app.connection.seasonNumber
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.features.player.failureName
import org.viptv.app.features.player.notReadyDescription
import org.viptv.app.features.player.playerEpisodes
import org.viptv.app.player.ExpectedTitle
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.declaredBytes
import org.viptv.app.player.isHlsPlaylist
import org.viptv.app.player.possibleStandIn
import org.viptv.app.player.runtimeMillis
import org.viptv.app.player.standInClip
import org.viptv.app.player.usualRuntimeMillis

internal const val STAND_IN_OPERATION = "stand_in_clip"

internal class RefusedStandIn(val input: PlaybackInput, val choice: SourceChoice) {
    val chosenPositionMillis: Long? get() = input.chosenStartMillis
}

internal val PlaybackInput.titlePositionMillis: Long get() = positionMillis + timelineOffsetMillis

internal val PlaybackInput.chosenStartMillis: Long? get() = titlePositionMillis.takeIf { startChosen }

internal val PlaybackInput.chosenPositionMillis: Long? get() = if (live) null else place.chosen ?: chosenStartMillis

internal fun ApplicationController.refusedPlayback(): RefusedStandIn? =
    refusedStandIn?.takeIf { it.input === mutable.value.playback }

internal fun ApplicationController.refuseStandIn(fact: PlayerFact): Boolean {
    if (refusedPlayback() != null) return true
    val length = when {
        fact is PlayerFact.Progress -> fact.durationMillis
        fact is PlayerFact.Status && fact.name == "Ended" -> lastProgress?.durationMillis
        else -> null
    }
    if (!possibleStandIn(length)) return false
    val state = mutable.value
    val input = state.playback ?: return false
    val growing = input.durationMillis == null && (remotePlayback?.gateway == true || input.isHlsPlaylist())
    if (input.live || input.localTorrent || growing || !standInClip(length, state.expectedTitle(input))) return false
    refusedStandIn = RefusedStandIn(input, sourceChoice)
    sourceChoice = SourceChoice.None
    lastProgress = null
    completionSeen = false
    tracking = null
    startFailed(PlaybackFailureOrigin.StandIn, input, operation = STAND_IN_OPERATION)
    return true
}

internal fun ApplicationState.expectedTitle(input: PlaybackInput): ExpectedTitle {
    val card = sourceTitle
    val episodes = playerEpisodes(card, detail?.episodes.orEmpty() + playbackSeason)
    val (own, siblings) = episodes.partition { card != null && sameLookupIdentity(it.identity, card.identity) }
    val listed = own.firstOrNull() ?: detail?.item?.takeIf { card != null && sameLookupIdentity(it.identity, card.identity) }
    return ExpectedTitle(
        savedMillis = input.titlePositionMillis,
        runtimeMillis = card?.runtimeMillis ?: listed?.runtimeMillis,
        seasonMillis = usualRuntimeMillis(siblings),
        special = card?.identity?.episode?.seasonNumber() == 0L,
        notCached = playingSource?.debrid_cached == false,
        declaredBytes = playingSource?.declaredBytes,
    )
}

internal fun ApplicationState.standInDescription(): String? =
    if (playbackFailure != PlaybackFailure.NotReady) null
    else notReadyDescription(playingSource?.failureName(), playback?.titlePositionMillis ?: 0)

fun ApplicationController.retryStandIn() {
    if (rejectOfflinePlayerAction()) return
    val refused = refusedPlayback() ?: return
    val source = mutable.value.playingSource ?: return
    val current = mutable.value.sources.matchingSource(source) ?: source
    if (!beginPendingSource(current)) return
    clearBestMatchSession()
    openSource(current, forceGateway = false, positionMillis = refused.chosenPositionMillis, pausedAfterOpen = pausedByViewer(), choice = refused.choice)
}
