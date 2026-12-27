package org.viptv.app.player

import kotlin.math.abs

private const val SAME_PLACE_MILLIS = 10_000L

internal class Viewing(var shown: Boolean = false, var moved: Boolean = false) {
    private val restarts = mutableListOf<Long>()

    fun restartsAt(placeMillis: Long): Boolean {
        if (restarts.any { abs(it - placeMillis) < SAME_PLACE_MILLIS }) return false
        restarts += placeMillis
        return true
    }

    fun anew() = Viewing(shown, moved)
}
