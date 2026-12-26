package org.viptv.app.player

internal const val MISSED_LANDING_MILLIS = 30_000L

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

    fun sought(positionMillis: Long, chosen: Boolean) {
        beforeSeeking = beforeSeeking ?: (target to settled)
        target = if (chosen || settled) positionMillis else maxOf(target, positionMillis)
        settled = false
        previous = null
    }

    fun refused() {
        beforeSeeking?.let { (place, landed) -> target = place; settled = landed }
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
        if (settled) { reached = position; beforeSeeking = null }
    }

    fun missed(progress: PlayerFact.Progress): Boolean =
        !settled && missedLanding(target, progress.positionMillis, progress.durationMillis)

    fun toSave(progress: PlayerFact.Progress): PlayerFact.Progress? =
        if (missed(progress)) reached?.let { progress.copy(positionMillis = it) } else progress

    fun toTrack(progress: PlayerFact.Progress): PlayerFact.Progress =
        if (missed(progress)) progress.copy(positionMillis = reached ?: target) else progress

    fun toReopen(progress: PlayerFact.Progress): Long = if (missed(progress)) target else progress.positionMillis
}
