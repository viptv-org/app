package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.sun.jna.Platform
import java.awt.GraphicsEnvironment
import kotlinx.coroutines.launch

internal actual val opensPlaybackInBackground = true

@Composable
internal actual fun PlayerMediaSession(
    state: MediaSessionState?,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
) {
    if (!macMediaSessionAvailable()) return
    val latestOnPlay by rememberUpdatedState(onPlay)
    val latestOnPause by rememberUpdatedState(onPause)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnNext by rememberUpdatedState(onNext)
    val latestOnPrevious by rememberUpdatedState(onPrevious)
    val scope = rememberCoroutineScope()
    val session = remember { MacMediaSession() }
    val callbacks = remember {
        MacMediaCallbacks(
            play = { scope.launch { latestOnPlay() } },
            pause = { scope.launch { latestOnPause() } },
            seekTo = { position -> scope.launch { latestOnSeek(position) } },
            next = { scope.launch { latestOnNext() } },
            previous = { scope.launch { latestOnPrevious() } },
        )
    }
    DisposableEffect(session) {
        onDispose { session.release() }
    }
    val artwork = state?.metadata?.artwork?.firstOrNull()
    LaunchedEffect(artwork) {
        val bytes = artwork?.url?.let { fetchMediaSessionArtwork(it) }
        session.setArtwork(artwork, bytes)
    }
    val positionSecond = state?.position?.positionMillis?.div(1000L)
    LaunchedEffect(
        state?.metadata,
        state?.playing,
        state?.actions,
        state?.position?.durationMillis,
        state?.position?.playbackRate,
        positionSecond,
    ) {
        session.update(state, callbacks)
    }
}

internal fun macMediaSessionAvailable(): Boolean =
    Platform.isMac() && !runCatching { GraphicsEnvironment.isHeadless() }.getOrDefault(true) && macNowPlayingEnabled()

internal fun macNowPlayingEnabled(
    property: String? = System.getProperty("viptv.macNowPlaying"),
    environment: String? = System.getenv("VIPTV_MAC_NOW_PLAYING"),
): Boolean {
    val value = property ?: environment ?: return true
    return !disabledFlag(value)
}

private val DisabledMediaSessionFlags = setOf("0", "false", "no", "off", "disabled")

private fun disabledFlag(value: String): Boolean =
    value.trim().lowercase() in DisabledMediaSessionFlags
