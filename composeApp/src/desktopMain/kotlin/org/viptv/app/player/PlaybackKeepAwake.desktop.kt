package org.viptv.app.player

import com.sun.jna.Platform

internal fun desktopPlaybackAwakeBackend(): PlaybackAwakeBackend = when {
    Platform.isMac() -> MacPlaybackAwakeBackend()
    Platform.isWindows() -> WindowsPlaybackAwakeBackend()
    Platform.isLinux() -> LinuxPlaybackAwakeBackend()
    else -> NoopPlaybackAwakeBackend
}

internal actual fun playbackAwakeKeeper(): PlaybackKeepAwake = DesktopPlaybackAwakeKeeper

private val DesktopPlaybackAwakeKeeper: PlaybackKeepAwake by lazy {
    PlaybackKeepAwake(desktopPlaybackAwakeBackend())
}
