package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.sun.jna.Platform

internal interface PlaybackAwakeBackend {
    fun acquire()
    fun release()
}

internal fun playbackKeepsDisplayAwake(paused: Boolean, status: String): Boolean =
    !paused && (status == "Playing" || status == "Buffering")

internal class PlaybackKeepAwake(private val backend: PlaybackAwakeBackend) {
    private val holders = mutableSetOf<Any>()

    @Synchronized fun hold(holder: Any) {
        if (!holders.add(holder)) return
        if (holders.size == 1) runCatching { backend.acquire() }
    }

    @Synchronized fun release(holder: Any) {
        if (!holders.remove(holder)) return
        if (holders.isEmpty()) runCatching { backend.release() }
    }

    @Synchronized fun releaseAll() {
        if (holders.isEmpty()) return
        holders.clear()
        runCatching { backend.release() }
    }

    companion object {
        val desktop: PlaybackKeepAwake by lazy { PlaybackKeepAwake(desktopPlaybackAwakeBackend()) }
    }
}

@Composable
internal fun KeepDisplayAwake(playing: Boolean) {
    val holder = remember { Any() }
    DisposableEffect(holder) { onDispose { PlaybackKeepAwake.desktop.release(holder) } }
    LaunchedEffect(holder, playing) {
        if (playing) PlaybackKeepAwake.desktop.hold(holder) else PlaybackKeepAwake.desktop.release(holder)
    }
}

internal fun desktopPlaybackAwakeBackend(): PlaybackAwakeBackend = when {
    Platform.isMac() -> MacPlaybackAwakeBackend()
    Platform.isWindows() -> WindowsPlaybackAwakeBackend()
    Platform.isLinux() -> LinuxPlaybackAwakeBackend()
    else -> NoopPlaybackAwakeBackend
}

internal object NoopPlaybackAwakeBackend : PlaybackAwakeBackend {
    override fun acquire() = Unit
    override fun release() = Unit
}
