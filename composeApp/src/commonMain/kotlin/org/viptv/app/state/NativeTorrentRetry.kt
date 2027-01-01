package org.viptv.app.state

import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTrackRestore
import org.viptv.engine.wire.SourceCandidate

internal class NativeTorrentRetry(val positionMillis: Long?, val tracks: PlaybackTrackRestore? = null)

internal fun ApplicationController.playsNativeTorrent(input: PlaybackInput, source: SourceCandidate?): Boolean =
    input.localTorrent && !desktopLocalPlayback(source)

internal fun ApplicationController.nativeTorrentRetry(input: PlaybackInput): NativeTorrentRetry? {
    val state = mutable.value
    if (!playsNativeTorrent(input, state.playingSource)) return null
    val position = if (state.sourceTitle?.isLiveCard() == true) null
        else placeToReopen() ?: input.chosenPositionMillis ?: input.titlePositionMillis
    return NativeTorrentRetry(position, input.trackChoicesForRetry())
}

internal val ApplicationController.failedNativeTorrent: NativeTorrentRetry?
    get() = declaredFailure?.nativeRetry?.takeIf { mutable.value.playbackFailure != null }

internal fun ApplicationController.openNativeAgain(source: SourceCandidate, retry: NativeTorrentRetry, paused: Boolean, choice: SourceChoice = SourceChoice.None) =
    openSource(source, forceGateway = false, positionMillis = retry.positionMillis, pausedAfterOpen = paused, choice = choice,
        trackRestore = retry.tracks, nativeRetry = retry)
