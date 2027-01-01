package org.viptv.app.player

import android.media.AudioTrack
import android.os.SystemClock
import java.nio.ByteBuffer
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowAudioTrack

// Plays what it is given at the speed of the clock, where Robolectric's own track has played everything at once.
@Implements(AudioTrack::class)
class PacedSound : ShadowAudioTrack() {
    @RealObject private lateinit var track: AudioTrack
    private var written = 0L
    private var played = 0.0
    private var at = 0L
    private val frameBytes get() = 2 * track.channelCount

    @Synchronized private fun heard(): Long {
        val now = SystemClock.elapsedRealtime()
        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) played = minOf(written.toDouble(), played + (now - at) * track.sampleRate / 1_000.0)
        at = now
        return played.toLong()
    }

    @Implementation override fun native_write_native_bytes(data: ByteBuffer, from: Int, bytes: Int, format: Int, blocking: Boolean): Int {
        val room = (track.sampleRate - (written - heard())) * frameBytes
        val count = minOf(bytes.toLong(), room).toInt()
        written += count / frameBytes
        return count
    }

    @Implementation override fun getPlaybackHeadPosition(): Int = heard().toInt()
    @Implementation override fun flush() { super.flush(); written = 0; played = 0.0 }
}
