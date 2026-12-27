package org.viptv.app.player

internal class SpeedPick {
    var current: Double = 1.0
        private set

    fun choose(speed: Double) { current = speed.coerceIn(0.25, 2.0) }

    fun end() { current = 1.0 }
}
