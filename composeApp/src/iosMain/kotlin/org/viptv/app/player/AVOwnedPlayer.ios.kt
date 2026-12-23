@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import platform.AVFoundation.*
import platform.AVKit.AVPlayerViewController
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds

internal class AVOwnedPlayer(private val player: AVPlayer, private val input: PlaybackInput, video: AVPlayerViewController? = null) : OwnedPlayer {
    private var visible = false
    var video: AVPlayerViewController? = null
        set(value) {
            if (field === value) return
            field?.player = null
            field = value
            // AVKit would otherwise write its own Now Playing entry over ours.
            value?.updatesNowPlayingInfoCenter = false
            if (visible) value?.player = player
        }

    init {
        player.audiovisualBackgroundPlaybackPolicy = AVPlayerAudiovisualBackgroundPlaybackPolicyContinuesIfPossible
        this.video = video
    }

    override val rate: Double get() = player.rate.toDouble()
    override val advancing: Boolean get() = player.timeControlStatus == AVPlayerTimeControlStatusPlaying
    override val positionMillis: Long get() = input.mediaProgress(millis(CMTimeGetSeconds(player.currentTime())) ?: 0L, null).positionMillis
    override val durationMillis: Long? get() =
        input.mediaProgress(0L, player.currentItem?.let { millis(CMTimeGetSeconds(it.duration)) }?.takeIf { it > 0 }).durationMillis

    override fun play(speed: Double) {
        player.defaultRate = speed.toFloat()
        player.rate = speed.toFloat()
    }

    // The system resumes at the default rate, for example from the remote of an AirPlay TV.
    override fun changeSpeed(speed: Double) {
        player.defaultRate = speed.toFloat()
        if (player.rate != 0f) player.rate = speed.toFloat()
    }

    override fun pause() = player.pause()

    override fun seekTo(positionMillis: Long, settled: () -> Unit) {
        input.subtitleSync.discontinuity()
        val reopen = input.remoteSeek
        if (reopen != null) return reopen(positionMillis)
        val time = CMTimeMakeWithSeconds(input.mediaSeekPosition(positionMillis) / 1000.0, 600)
        // AVFoundation throws when a seek with a completion handler reaches an item that is not ready.
        if (player.currentItem?.status == AVPlayerItemStatusReadyToPlay) player.seekToTime(time) { _ -> onMainThread(settled) }
        else { player.seekToTime(time); settled() }
    }

    override fun showVideo(visible: Boolean) {
        this.visible = visible
        video?.player = if (visible) player else null
    }

    private fun millis(seconds: Double): Long? = seconds.takeIf { it.isFinite() }?.let { (it * 1000).toLong() }
}
