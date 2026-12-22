package org.viptv.app.player

internal class PlaybackInterruptionHandler(
    private val play: () -> Unit,
    private val pause: () -> Unit,
    private val reactivate: () -> Unit = {},
) {
    private var resumeWhenEnded = false

    fun began(playing: Boolean) {
        if (!playing) return
        resumeWhenEnded = true
        pause()
    }

    fun ended(shouldResume: Boolean) {
        val resume = resumeWhenEnded && shouldResume
        resumeWhenEnded = false
        if (resume) {
            reactivate()
            play()
        }
    }

    fun forget() { resumeWhenEnded = false }

    fun routeLost(playing: Boolean) {
        resumeWhenEnded = false
        if (playing) pause()
    }
}
