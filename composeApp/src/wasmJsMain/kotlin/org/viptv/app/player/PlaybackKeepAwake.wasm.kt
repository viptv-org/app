package org.viptv.app.player

internal actual fun playbackAwakeKeeper(): PlaybackKeepAwake = WasmPlaybackAwakeKeeper

private val WasmPlaybackAwakeKeeper = PlaybackKeepAwake(NoopPlaybackAwakeBackend)
