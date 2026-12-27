package org.viptv.app.player

internal const val MISSED_LANDING_MILLIS = 30_000L
internal const val MOVING_MILLIS = 1_000L

internal fun missedLanding(targetMillis: Long, positionMillis: Long, durationMillis: Long?): Boolean {
    val reachable = durationMillis?.takeIf { it > 0 }?.coerceAtMost(targetMillis) ?: targetMillis
    return positionMillis < reachable - MISSED_LANDING_MILLIS
}

internal class PlaybackPlace(startMillis: Long) {
    private var target = startMillis
    private var reached: Long? = null
    private var settled = false
    private var previous: Long? = null
    private var beforeSeeking: Pair<Long, Boolean>? = null
    private var start: Long? = startMillis
    private var movingFrom: Long? = null
    var chosen: Long? = null
        private set

    fun sought(positionMillis: Long, chosen: Boolean) {
        beforeSeeking = beforeSeeking ?: (target to settled)
        target = if (chosen || settled) positionMillis else maxOf(target, positionMillis)
        settled = false
        previous = null
        if (chosen) { start = null; this.chosen = positionMillis }
    }

    fun refused() {
        beforeSeeking?.let { (place, landed) -> target = place; settled = landed; chosen = chosen?.let { place } }
        beforeSeeking = null
        previous = null
    }

    fun observe(progress: PlayerFact.Progress) {
        val position = progress.positionMillis
        if (!settled) {
            if (missedLanding(target, position, progress.durationMillis)) { previous = null; return }
            // A renderer that is still opening or seeking reports the requested position, so only a moving clock has landed.
            settled = previous?.let { position > it } == true
            previous = position
        }
        if (settled) { reached = position; beforeSeeking = null; start = null }
    }

    fun missedStart(progress: PlayerFact.Progress): Long? {
        val position = progress.positionMillis
        val wanted = start?.takeIf { position < MISSED_LANDING_MILLIS && missedLanding(it, position, progress.durationMillis) }
        if (wanted == null) { movingFrom = null; return null }
        val from = movingFrom?.takeIf { it <= position } ?: position.also { movingFrom = it }
        return wanted.takeIf { position - from >= MOVING_MILLIS }?.also { start = null }
    }

    fun missed(progress: PlayerFact.Progress): Boolean =
        !settled && missedLanding(target, progress.positionMillis, progress.durationMillis)

    fun toSave(progress: PlayerFact.Progress): PlayerFact.Progress? =
        if (missed(progress)) reached?.let { progress.copy(positionMillis = it) } else progress

    fun toTrack(progress: PlayerFact.Progress): PlayerFact.Progress =
        if (missed(progress)) progress.copy(positionMillis = reached ?: target) else progress

    fun cutAt(endMillis: Long): Long = if (settled) endMillis else maxOf(target, endMillis)

    fun toReopen(progress: PlayerFact.Progress): Long {
        val unseen = !settled && previous == null
        return if (unseen || progress.positionMillis <= 0) target else progress.positionMillis
    }
}
