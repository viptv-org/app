package org.viptv.app.cast

import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.mediaProgress
import org.viptv.app.player.mediaSeekPosition
import org.viptv.app.player.missedLanding

// The TV counts from where its media begins, so only this class turns its clock into the title's and back.
internal class CastClock(private val input: PlaybackInput, val startMillis: Long) {
    private var starting: Long? = startMillis
    private var saved: PlayerFact.Progress? = null
    var shown = false
    var progress: PlayerFact.Progress? = null
        private set

    val mediaStartMillis: Long get() = input.mediaSeekPosition(startMillis)
    val mediaLengthMillis: Long? get() = input.durationMillis?.let(input::mediaSeekPosition)
    val unsaved: PlayerFact.Progress? get() = progress?.takeIf { shown && it != saved }

    fun read(status: CastEvent.Status): PlayerFact.Progress? {
        val read = input.mediaProgress(status.positionMillis ?: return null, status.durationMillis)
        // A TV that is still loading reports 0.
        if (starting?.let { missedLanding(it, read.positionMillis, read.durationMillis) } == true) return null
        starting = null
        progress = read
        return read
    }

    fun reaches(placeMillis: Long): Boolean = placeMillis >= input.timelineOffsetMillis

    fun seek(placeMillis: Long): Long {
        if (starting != null) starting = placeMillis
        progress = progress?.copy(positionMillis = placeMillis)
        return input.mediaSeekPosition(placeMillis)
    }

    fun saved(written: PlayerFact.Progress) { saved = written }
}
