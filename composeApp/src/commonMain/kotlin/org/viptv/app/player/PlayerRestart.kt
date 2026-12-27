package org.viptv.app.player

internal class PlayerRestart(private val input: PlaybackInput, private val observe: (PlayerFact) -> Unit) {
    private var waitsForPlay = false
    private var restarted = false

    fun failed(paused: Boolean, placeMillis: Long) {
        when {
            restarted -> Unit
            input.remoteRestart == null || !input.live && !input.viewing.shown -> observe(PlayerFact.Failed)
            paused -> waitsForPlay = true
            !input.live && input.viewing.restartsAt(placeMillis) -> restart()
            else -> observe(PlayerFact.Failed)
        }
    }

    fun played(): Boolean {
        if (!waitsForPlay) return false
        waitsForPlay = false
        restart()
        return true
    }

    private fun restart() {
        restarted = true
        observe(PlayerFact.Status("Buffering"))
        input.remoteRestart?.invoke(false)
    }
}
