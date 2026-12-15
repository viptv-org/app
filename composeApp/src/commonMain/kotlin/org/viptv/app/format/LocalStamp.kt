package org.viptv.app.format

internal data class LocalStamp(val year: Int, val month: Int, val day: Int, val hour: Int, val minute: Int) {
    val epochDay: Long get() {
        val y = if (month <= 2) year - 1L else year.toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val m = month.toLong()
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }
}

internal expect fun localStamp(atMillis: Long): LocalStamp

private val MonthNames = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

internal fun LocalStamp.monthDay(thisYear: Int): String =
    "${MonthNames[month - 1]} $day" + if (year != thisYear) ", $year" else ""
