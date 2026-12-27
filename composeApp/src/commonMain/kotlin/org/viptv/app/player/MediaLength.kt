package org.viptv.app.player

internal const val INDEX_PAST_MILLIS = 5_000L
internal const val BUFFER_PAST_MILLIS = 15_000L
internal const val POSITION_PAST_MILLIS = 30_000L
private const val TICK_MILLIS = 5_000L

internal class MediaLength {
    private var played = 0L
    private var buffered = 0L
    private var previous: Long? = null
    private var finishedBy: Long? = null

    fun observe(fact: PlayerFact) {
        when (fact) {
            is PlayerFact.Progress -> {
                // A renderer that is still opening or seeking reports the requested position, so only a moving clock counts.
                if (previous?.let { fact.positionMillis - it in 1..TICK_MILLIS } == true) played = maxOf(played, fact.positionMillis)
                previous = fact.positionMillis
            }
            is PlayerFact.Buffered -> fact.ranges.forEach { buffered(it.endMillis) }
            else -> Unit
        }
    }

    fun buffered(endMillis: Long) { buffered = maxOf(buffered, endMillis) }

    fun disproves(lengthMillis: Long): Boolean =
        played > lengthMillis + POSITION_PAST_MILLIS || buffered > lengthMillis + BUFFER_PAST_MILLIS

    fun finished(lengthMillis: Long?, before: Boolean) { if (finishedBy != null || !before) finishedBy = lengthMillis }

    val finishedTooEarly: Boolean get() = finishedBy?.let(::disproves) == true

    fun finishTakenBack() { finishedBy = null }
}

internal fun PlaybackInput.observed(fact: PlayerFact): PlayerFact {
    if (live) return fact
    length.observe(fact)
    return if (fact is PlayerFact.Progress && fact.durationMillis?.let(length::disproves) == true) fact.copy(durationMillis = null) else fact
}

private const val KEPT_LENGTHS = 50

internal class MediaLengths {
    private val kept = LinkedHashMap<Pair<String?, Any>, MediaLength>()

    fun of(input: PlaybackInput): MediaLength {
        val key = input.profileId to (input.owner ?: return MediaLength())
        return (kept.remove(key) ?: MediaLength()).also { kept[key] = it; if (kept.size > KEPT_LENGTHS) kept.remove(kept.keys.first()) }
    }
}

internal val PlaybackInput.believedMillis: Long? get() = durationMillis?.takeUnless(length::disproves)
