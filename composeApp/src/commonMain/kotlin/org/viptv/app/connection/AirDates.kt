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

private const val DAY_MILLIS = 86_400_000L

internal fun Card.airAtMillis(): Long? =
    released_at_millis ?: released_at_date?.takeIf(::isDateOnly)?.let(::dateToUtcMillis)

private fun dateToUtcMillis(value: String): Long? {
    val year = value.substring(0, 4).toIntOrNull() ?: return null
    val month = value.substring(5, 7).toIntOrNull() ?: return null
    val day = value.substring(8, 10).toIntOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31) return null
    val shiftedYear = if (month <= 2) year - 1 else year
    val era = (if (shiftedYear >= 0) shiftedYear else shiftedYear - 399) / 400
    val yearOfEra = shiftedYear - era * 400
    val dayOfYear = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    val days = era * 146_097 + dayOfEra - 719_468
    return days * DAY_MILLIS
}

internal fun lastReleasedOrder(episodes: List<Card>, nowMillis: Long): Card? =
    episodes.asSequence()
        .filter { card -> card.airAtMillis()?.let { at -> at <= nowMillis } == true }
        .maxWithOrNull(EPISODE_ORDER)

internal fun episodeUpcoming(card: Card, lastReleased: Card?, nowMillis: Long): Boolean {
    val releasedAt = card.airAtMillis()
    if (releasedAt != null) return releasedAt > nowMillis
    return lastReleased != null && EPISODE_ORDER.compare(card, lastReleased) > 0
}

internal fun airedEpisodes(episodes: List<Card>, nowMillis: Long): List<Card> {
    val lastReleased = lastReleasedOrder(episodes, nowMillis)
    return episodes.filter { !episodeUpcoming(it, lastReleased, nowMillis) }
}
