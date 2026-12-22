package org.viptv.app.player

internal class PlaybackInterruptionHandler(
    private val play: () -> Unit,
    private val pause: () -> Unit,
    private val reactivate: () -> Unit = {},
) {
    private var resumeWhenEnded = false

    fun began(playing: Boolean) {
        resumeWhenEnded = playing
        if (playing) pause()
    }

    fun ended(shouldResume: Boolean) {
        val resume = resumeWhenEnded && shouldResume
        resumeWhenEnded = false
        if (resume) {
            reactivate()
            play()
        }
    }

    fun routeLost(playing: Boolean) {
        resumeWhenEnded = false
        if (playing) pause()
    }
}
