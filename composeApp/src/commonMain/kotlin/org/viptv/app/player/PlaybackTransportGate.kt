package org.viptv.app.player

// Queued transport intent is confirmed only by matching SDK status observations.
internal class PlaybackTransportGate {
    private var opened = false
    private var requestedPause: Boolean? = null
    private var pendingPause: Boolean? = null

    fun request(paused: Boolean, observedStatus: String) {
        opened = true
        requestedPause = paused
        pendingPause = paused.takeUnless { observedStatus == if (paused) "Paused" else "Playing" }
    }

    fun accept(status: String, wantedPause: Boolean? = null): Boolean {
        if (status !in listOf("Playing", "Paused")) return true
        if (!opened || wantedPause != null && wantedPause != requestedPause) return false
        val observedPause = status == "Paused"
        if (pendingPause != null && observedPause != pendingPause) return false
        pendingPause = null
        return true
    }
}
