package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Platform
import java.awt.GraphicsEnvironment
import java.awt.Window
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.viptv.app.player.mpv.playerWindow

internal val LocalDesktopMediaSessionFactory = staticCompositionLocalOf<(Window?) -> DesktopMediaSession?> { ::desktopMediaSession }

@Composable
internal actual fun PlayerMediaSession(
    state: MediaSessionState?,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
) {
    val window = playerWindow()
    val factory = LocalDesktopMediaSessionFactory.current
    val session = remember(window, factory) { factory(window) } ?: return
    val latestOnPlay by rememberUpdatedState(onPlay)
    val latestOnPause by rememberUpdatedState(onPause)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnNext by rememberUpdatedState(onNext)
    val latestOnPrevious by rememberUpdatedState(onPrevious)
    val scope = rememberCoroutineScope()
    val callbacks = remember {
        DesktopMediaCallbacks(
            play = { scope.launch { latestOnPlay() } },
            pause = { scope.launch { latestOnPause() } },
            seekTo = { position -> scope.launch { latestOnSeek(position) } },
            next = { scope.launch { latestOnNext() } },
            previous = { scope.launch { latestOnPrevious() } },
        )
    }
    DisposableEffect(session) {
        DesktopMediaSessions.opened(session)
        onDispose { DesktopMediaSessions.release(session) }
    }
    val artwork = state?.metadata?.artwork?.firstOrNull()
    LaunchedEffect(session, artwork) {
        session.available.first { it }
        val bytes = artwork?.url?.let { fetchMediaSessionArtwork(it) }
        session.setArtwork(artwork, bytes)
    }
    val positionSecond = state?.position?.positionMillis?.div(1000L)
    LaunchedEffect(
        session,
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

private val macMediaSession = SharedMediaSession { MacMediaSession() }
private val linuxMediaSession = SharedMediaSession { SystemMediaSession { MprisControls(it) } }

private fun desktopMediaSession(window: Window?): DesktopMediaSession? = when {
    macMediaSessionAvailable() -> macMediaSession.join()
    Platform.isLinux() -> linuxMediaSession.join()
    Platform.isWindows() && window is ComposeWindow ->
        SystemMediaSession(refreshMillis = SmtcTimelineRefreshMillis) { SmtcControls(it, window.windowHandle) }
    else -> null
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
