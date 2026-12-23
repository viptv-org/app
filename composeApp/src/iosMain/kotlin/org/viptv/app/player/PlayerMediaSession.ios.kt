package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import org.viptv.app.features.player.LocalPlayerSession

internal actual val opensPlaybackInBackground = false

@Composable
internal actual fun PlayerMediaSession(state: MediaSessionState?, onPlay: () -> Unit, onPause: () -> Unit, onSeek: (Long) -> Unit, onNext: () -> Unit, onPrevious: () -> Unit) {
    val session = LocalPlayerSession.current ?: return
    val latestOnSeek by rememberUpdatedState(onSeek)
    DisposableEffect(session) {
        val sought = { positionMillis: Long -> latestOnSeek(positionMillis) }
        session.sought = sought
        onDispose { if (session.sought === sought) session.sought = null }
    }
}
