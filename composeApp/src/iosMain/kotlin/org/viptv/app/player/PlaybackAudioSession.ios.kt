@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionModeMoviePlayback
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.setActive

internal object IosPlaybackAudioSession {
    private val owner = PlaybackAudioSessionOwner(IosPlaybackAudioSessionBackend())

    val active: Boolean get() = owner.active

    fun hold(holder: Any) = owner.hold(holder)
    fun release(holder: Any) = owner.release(holder)
    fun reactivate() = owner.reactivate()
}

private class IosPlaybackAudioSessionBackend : PlaybackAudioSessionBackend {
    override fun activate() {
        val session = AVAudioSession.sharedInstance()
        session.setCategory(AVAudioSessionCategoryPlayback, mode = AVAudioSessionModeMoviePlayback, options = 0uL, error = null)
        session.setActive(true, null)
    }

    override fun deactivate() {
        AVAudioSession.sharedInstance().setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
    }
}
