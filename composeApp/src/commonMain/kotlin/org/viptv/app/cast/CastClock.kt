package org.viptv.app.cast

import org.viptv.app.player.MOVING_MILLIS
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackPlace
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.mediaProgress
import org.viptv.app.player.mediaSeekPosition

// The TV counts from where its media begins, so only this class turns its clock into the title's and back.
internal class CastClock(private val input: PlaybackInput, val startMillis: Long) {
    private val place = PlaybackPlace(startMillis)
    private var saved: PlayerFact.Progress? = null
    private var movingFrom: Long? = null
    private var waiting: Long? = null
    private var shown = false
    var progress: PlayerFact.Progress? = null
        private set

    val mediaStartMillis: Long get() = input.mediaSeekPosition(startMillis)
    val mediaLengthMillis: Long? get() = input.durationMillis?.let(input::mediaSeekPosition)
    val unsaved: PlayerFact.Progress? get() = progress?.takeIf { shown }?.let(place::toSave)?.takeIf { it != saved }
    val placeToReopen: Long get() = place.toReopen(progress ?: PlayerFact.Progress(0, null))

    fun read(status: CastEvent.Status): PlayerFact.Progress? {
        val read = input.mediaProgress(status.positionMillis ?: return null, status.durationMillis)
        place.observe(read)
        if (!place.missed(read)) movingFrom = null
        else {
            // A TV that is still loading or jumping reports a place it is about to leave.
            val from = movingFrom?.takeIf { it <= read.positionMillis } ?: read.positionMillis.also { movingFrom = it }
            if (!shown || read.positionMillis - from < MOVING_MILLIS) return null
        }
        progress = read
        return read
    }

    fun reaches(placeMillis: Long): Boolean = placeMillis >= input.timelineOffsetMillis

    fun seek(placeMillis: Long): Long? {
        place.sought(placeMillis, chosen = true)
        movingFrom = null
        progress = progress?.copy(positionMillis = placeMillis)
        if (!shown) { waiting = placeMillis; return null }
        return input.mediaSeekPosition(placeMillis)
    }

    // A receiver drops a jump that arrives before its first picture.
    fun showsPicture(): Long? {
        shown = true
        return waiting?.let(input::mediaSeekPosition).also { waiting = null }
    }

    fun saved(written: PlayerFact.Progress) { saved = written }
}
