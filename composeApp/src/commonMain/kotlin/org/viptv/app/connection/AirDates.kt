package org.viptv.app.connection

import org.viptv.engine.wire.Card

internal expect fun airDateLabel(atMillis: Long, dateOnly: String? = null): String
internal expect fun airDateWithYearLabel(atMillis: Long, dateOnly: String? = null): String

internal fun isDateOnly(value: String): Boolean =
    value.length == 10 && value[4] == '-' && value[7] == '-'

private val EPISODE_ORDER = compareBy<Card>(
    { it.identity.episode?.season ?: Long.MIN_VALUE / 2 },
    { it.identity.episode?.episode ?: Long.MIN_VALUE / 2 },
)

internal fun lastReleasedOrder(episodes: List<Card>, nowMillis: Long): Card? =
    episodes.asSequence()
        .filter { it.released_at_millis != null && it.released_at_millis <= nowMillis }
        .maxWithOrNull(EPISODE_ORDER)

internal fun episodeUpcoming(card: Card, lastReleased: Card?, nowMillis: Long): Boolean {
    val releasedAt = card.released_at_millis
    if (releasedAt != null) return releasedAt > nowMillis
    return lastReleased != null && EPISODE_ORDER.compare(card, lastReleased) > 0
}

internal fun airedEpisodes(episodes: List<Card>, nowMillis: Long): List<Card> {
    val lastReleased = lastReleasedOrder(episodes, nowMillis)
    return episodes.filter { !episodeUpcoming(it, lastReleased, nowMillis) }
}
