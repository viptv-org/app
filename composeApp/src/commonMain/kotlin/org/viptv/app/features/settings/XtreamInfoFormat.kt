package org.viptv.app.features.settings

import org.viptv.app.connection.XtreamAccountInfo
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefreshCounts
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

internal fun formatCount(value: Long): String {
    if (value < 0) return "0"
    val digits = value.toString()
    return digits.reversed().chunked(3).joinToString(",").reversed()
}

private val xtreamMonths = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

private fun civilDate(epochMillis: Long): Triple<Int, Int, Int> {
    var days = epochMillis / 86_400_000L
    if (epochMillis < 0 && epochMillis % 86_400_000L != 0L) days -= 1
    val z = days + 719468
    val era = (if (z >= 0) z else z - 146096) / 146097
    val doe = z - era * 146097
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val year = yoe + era * 400
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val day = doy - (153 * mp + 2) / 5 + 1
    val month = mp + if (mp < 10) 3 else -9
    return Triple((year + if (month <= 2) 1 else 0).toInt(), month.toInt(), day.toInt())
}

internal fun xtreamEpochMillis(raw: String?): Long? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text.equals("null", true) || text == "0") return null
    val numeric = text.toLongOrNull()
    if (numeric != null) return if (numeric < 10_000_000_000L) numeric * 1000 else numeric
    return runCatching {
        val date = text.substringBefore('T')
        val parts = date.split('-')
        if (parts.size != 3) return@runCatching null
        val year = parts[0].toInt()
        val month = parts[1].toInt()
        val day = parts[2].toInt()
        if (month !in 1..12 || day !in 1..31) return@runCatching null
        val y = year - if (month <= 2) 1 else 0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = month + if (month > 2) -3 else 9
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        (era * 146097 + doe - 719468) * 86_400_000L
    }.getOrNull()
}

internal fun xtreamDateLabel(raw: String?): String? {
    val millis = xtreamEpochMillis(raw) ?: return raw?.trim()?.takeIf(String::isNotEmpty)?.substringBefore('T')
    val (year, month, day) = civilDate(millis)
    return "${xtreamMonths.getOrElse(month - 1) { month.toString() }} $day, $year"
}

internal fun xtreamExpiresSoon(raw: String?, nowMillis: Long): Boolean {
    val millis = xtreamEpochMillis(raw) ?: return false
    return millis > 0 && millis - nowMillis <= 14L * 24 * 60 * 60 * 1000
}

@OptIn(ExperimentalTime::class)
internal fun xtreamNowMillis(): Long = Clock.System.now().toEpochMilliseconds()

@OptIn(ExperimentalTime::class)
internal fun xtreamStatusLabel(connection: XtreamConnection, nowMillis: Long = xtreamNowMillis()): String {
    val info = connection.accountInfo
    val status = info?.status?.lowercase()
    val expires = xtreamEpochMillis(info?.expDate)
    return when {
        !connection.scopes.enabled -> "Disabled"
        info?.isTrial == true || status == "trial" -> "Trial"
        status == "expired" || (expires != null && expires < nowMillis) -> "Expired"
        else -> "Active"
    }
}

internal fun xtreamStreamsLabel(connection: XtreamConnection): String? {
    val info: XtreamAccountInfo? = connection.accountInfo
    val max = info?.maxConnections ?: connection.maxConnections ?: return null
    val active = info?.activeCons ?: 0
    return "$active / $max streams"
}

internal fun xtreamServerLabel(connection: XtreamConnection): String? {
    val info = connection.accountInfo ?: return null
    val host = info.serverHost?.takeIf(String::isNotBlank)
    val formats = info.allowedOutputFormats.takeIf { it.isNotEmpty() }?.joinToString(", ")
    return listOfNotNull(host, formats).takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

internal fun xtreamCountsLabel(counts: XtreamRefreshCounts?): String? {
    if (counts == null) return null
    return "${formatCount(counts.live)} live · ${formatCount(counts.vod)} movies · ${formatCount(counts.series)} series"
}
