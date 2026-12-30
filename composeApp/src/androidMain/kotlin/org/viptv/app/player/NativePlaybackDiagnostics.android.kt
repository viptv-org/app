package org.viptv.app.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.plus
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.connection.ViptvClientIdentity
import org.viptv.app.state.ApplicationController

fun ApplicationController.installAndroidTvPlaybackDiagnostics() {
    if (ViptvClientIdentity.platform == ClientPlatform.AndroidTv && tvPlaybackDiagnostics == null)
        tvPlaybackDiagnostics = TvPlaybackDiagnostics(scope + Dispatchers.IO, ::noteNativePlayback)
}

internal actual fun reportNativePlaybackFailure(summary: String) {
    android.util.Log.w("VIPTV_PLAYER", summary)
}

internal fun noteNativePlayback(line: String) {
    android.util.Log.i("VIPTV_PLAYER", line)
}
