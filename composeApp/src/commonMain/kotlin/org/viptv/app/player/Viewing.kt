package org.viptv.app.player

import org.viptv.app.features.player.SyncKind
import kotlin.math.abs

private const val SAME_PLACE_MILLIS = 10_000L

internal class Viewing(var shown: Boolean = false, var moved: Boolean = false) {
    var returnToTrackSettings = false
    var returnToEpisodePicker = false
    var returnToSync: SyncKind? = null
    private val restarts = mutableListOf<Long>()

    fun restartsAt(placeMillis: Long): Boolean {
        if (restarts.any { abs(it - placeMillis) < SAME_PLACE_MILLIS }) return false
        restarts += placeMillis
        return true
    }

    fun returned() {
        returnToTrackSettings = false
        returnToEpisodePicker = false
        returnToSync = null
    }

    fun anew() = Viewing(shown, moved).also {
        it.returnToTrackSettings = returnToTrackSettings
        it.returnToEpisodePicker = returnToEpisodePicker
        it.returnToSync = returnToSync
    }
}
