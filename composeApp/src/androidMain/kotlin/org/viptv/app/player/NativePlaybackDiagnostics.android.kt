package org.viptv.app.player

internal actual fun reportNativePlaybackFailure(summary: String) {
    android.util.Log.w("VIPTV_PLAYER", summary)
}

internal fun noteNativePlayback(line: String) {
    android.util.Log.i("VIPTV_PLAYER", line)
}
