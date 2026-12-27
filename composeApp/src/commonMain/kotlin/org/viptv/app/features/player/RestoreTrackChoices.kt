package org.viptv.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import org.viptv.app.components.frameDelay
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.player.PlayerCommand

internal const val carriedSubtitleSearchMillis = 8_000L

@Composable
internal fun RestoreTrackChoices(input: PlaybackInput?, tracks: PlaybackTracks, ready: Boolean, select: suspend (PlayerCommand.SelectTrack) -> Unit) {
    if (input == null) return
    val discovery by input.providerDiscovery.collectAsState()
    val latestSelect by rememberUpdatedState(select)
    LaunchedEffect(input, tracks, ready, discovery) {
        if (!ready) return@LaunchedEffect
        input.restoredTrackCommands(tracks).forEach { latestSelect(it) }
        input.restoreProviderCommand()?.let { latestSelect(it) }
    }
    LaunchedEffect(input, ready) {
        if (!ready || !input.findsCarriedSubtitle) return@LaunchedEffect
        frameDelay(carriedSubtitleSearchMillis)
        input.followProfileSubtitles()
    }
}
