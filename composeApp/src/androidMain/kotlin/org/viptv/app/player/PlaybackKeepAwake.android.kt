package org.viptv.app.player

internal actual fun playbackAwakeKeeper(): PlaybackKeepAwake = AndroidPlaybackAwakeKeeper

private val AndroidPlaybackAwakeKeeper = PlaybackKeepAwake(NoopPlaybackAwakeBackend)
