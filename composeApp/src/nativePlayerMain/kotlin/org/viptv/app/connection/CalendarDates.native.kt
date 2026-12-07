package org.viptv.app.connection

import java.time.*
import java.time.format.DateTimeFormatter
import org.viptv.app.features.calendar.CALENDAR_TODAY
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.format.formatTimeOfDay
import org.viptv.app.format.is24HourTime

internal actual fun calendarWindow(offsetDays: Int): CalendarWindow {
    val today = LocalDate.now(clock())
    val center = today.plusDays(offsetDays.toLong())
    val shortWeekday = DateTimeFormatter.ofPattern("EEE", appDateLocale)
    val longWeekday = DateTimeFormatter.ofPattern("EEEE", appDateLocale)
    val fullDate = DateTimeFormatter.ofPattern("MMM d, yyyy", appDateLocale)
    val days = (-CALENDAR_VISIBLE_DAYS_PER_SIDE.toLong()..CALENDAR_VISIBLE_DAYS_PER_SIDE.toLong()).map { offset ->
        val day = center.plusDays(offset)
        CalendarDay(day.toString(), day.format(shortWeekday), day.dayOfMonth.toString(),
            if (day == today) CALENDAR_TODAY else day.format(longWeekday), day.format(fullDate),
            dayOfWeek = day.dayOfWeek.value)
    }
    val range = calendarRequestRange(center.toString())
    return CalendarWindow(range.start, range.end, days)
}

internal actual fun calendarMonthWindow(offsetMonths: Int): CalendarWindow {
    val today = LocalDate.now(clock())
    val target = YearMonth.from(today).plusMonths(offsetMonths.toLong())
    val shortWeekday = DateTimeFormatter.ofPattern("EEE", appDateLocale)
    val longWeekday = DateTimeFormatter.ofPattern("EEEE", appDateLocale)
    val fullDate = DateTimeFormatter.ofPattern("MMM d, yyyy", appDateLocale)
    val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", appDateLocale)
    val days = (1..target.lengthOfMonth()).map { dom ->
        val day = target.atDay(dom)
        CalendarDay(day.toString(), day.format(shortWeekday), dom.toString(),
            if (day == today) CALENDAR_TODAY else day.format(longWeekday), day.format(fullDate),
            dayOfWeek = day.dayOfWeek.value)
    }
    return CalendarWindow(
        start = target.atDay(1).toString(),
        end = target.atEndOfMonth().toString(),
        days = days,
        month = target.toString(),
        monthLabel = target.atDay(1).format(monthFormat),
    )
}
internal actual fun calendarLabel(date: String): CalendarLabel? = runCatching {
    if (isDateOnly(date)) {
        val day = LocalDate.parse(date)
        val clock = clock()
        return@runCatching CalendarLabel(day.toString(), "All day", !day.isAfter(LocalDate.now(clock)),
            day.atStartOfDay(clock.zone).toInstant().toEpochMilli())
    }
    val instant = Instant.parse(date)
    val clock = clock()
    val local = instant.atZone(clock.zone)
    CalendarLabel(local.toLocalDate().toString(), formatTimeOfDay(local.hour, local.minute, is24HourTime()), instant.isBefore(clock.instant()),
        instant.toEpochMilli())
}.getOrNull()

internal actual fun calendarClock(): CalendarClock {
    val clock = clock()
    return CalendarClock(LocalDate.now(clock).toString(), clock.millis())
}
