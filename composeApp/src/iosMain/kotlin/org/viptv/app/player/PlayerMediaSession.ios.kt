package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import coil3.compose.LocalPlatformContext

internal actual val opensPlaybackInBackground = false

@Composable
internal actual fun PlayerMediaSession(state: MediaSessionState?, onPlay: () -> Unit, onPause: () -> Unit, onSeek: (Long) -> Unit, onNext: () -> Unit, onPrevious: () -> Unit) {
    val latestOnPlay by rememberUpdatedState(onPlay)
    val latestOnPause by rememberUpdatedState(onPause)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnNext by rememberUpdatedState(onNext)
    val latestOnPrevious by rememberUpdatedState(onPrevious)
    val session = remember { IosNowPlayingSession() }
    DisposableEffect(session) {
        IosPlayback.start(session, PlaybackControls(
            setPaused = { paused -> if (paused) latestOnPause() else latestOnPlay() },
            sought = { latestOnSeek(it) },
            next = { latestOnNext() },
            previous = { latestOnPrevious() },
        ))
        onDispose { IosPlayback.stop(session) }
    }
    SideEffect { IosPlayback.owner.describe(state) }
    val context = LocalPlatformContext.current
    val artwork = state?.metadata?.preferredArtwork()
    LaunchedEffect(session, artwork?.url) {
        val image = artwork?.url?.let { loadIosNowPlayingArtwork(context, it) }
        session.setArtwork(artwork, image)
    }
}
