package org.viptv.app.player

import android.media.AudioTrack
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import java.util.concurrent.atomic.AtomicInteger
import org.robolectric.shadows.ShadowAudioTrack

@UnstableApi
internal class FailingSoundOutput {
    private val failures = AtomicInteger()
    @Volatile private var broken: AudioTrack? = null

    init {
        ShadowAudioTrack.addAudioDataListener { track, _, _ ->
            if (track !== broken && failures.getAndUpdate { maxOf(0, it - 1) } > 0) broken = track
            if (track === broken) throw AudioOutput.WriteException(AudioTrack.ERROR_INVALID_OPERATION, false)
        }
    }

    fun fails(times: Int = 1) = failures.set(times)
}
