package org.viptv.app.connection

internal actual fun nativePlaybackPlatform(): String =
    if (ViptvClientIdentity.platform == ClientPlatform.AndroidTv) ANDROID_TV_PLAYBACK_PLATFORM else "android"

internal actual fun nativeDisplayBounds(): Pair<Int, Int> = android.content.res.Resources.getSystem().displayMetrics.let {
    it.widthPixels to it.heightPixels
}
