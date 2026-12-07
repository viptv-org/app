package org.viptv.app.connection

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import org.viptv.app.features.calendar.CALENDAR_TODAY
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.format.formatTimeOfDay
import org.viptv.app.format.is24HourTime
import platform.Foundation.*

private val posixLocale: NSLocale get() = NSLocale(localeIdentifier = "en_US_POSIX")

private fun dayString(date: NSDate): String {
    val f = NSDateFormatter()
    f.locale = posixLocale
    f.dateFormat = "yyyy-MM-dd"
    return f.stringFromDate(date)
}

private fun monthString(date: NSDate): String {
    val f = NSDateFormatter()
    f.locale = posixLocale
    f.dateFormat = "yyyy-MM"
    return f.stringFromDate(date)
}

private fun isoWeekday(date: NSDate): Int {
    val raw = NSCalendar.currentCalendar.components(NSCalendarUnitWeekday, fromDate = date).weekday.toInt()
    return ((raw + 5) % 7) + 1
}

private fun shifted(base: NSDate, days: Int): NSDate {
    val calendar = NSCalendar.currentCalendar
    val components = NSDateComponents()
    components.day = days.toLong()
    return calendar.dateByAddingComponents(components, toDate = base, options = 0u)!!
}

private fun dateFromDayString(value: String): NSDate? {
    val f = NSDateFormatter()
    f.locale = posixLocale
    f.dateFormat = "yyyy-MM-dd"
    f.timeZone = NSTimeZone.localTimeZone
    return f.dateFromString(value)
}

private fun dateFromIsoTimestamp(value: String): NSDate? {
    val withFractional = NSISO8601DateFormatter().apply {
        formatOptions = NSISO8601DateFormatWithInternetDateTime or NSISO8601DateFormatWithFractionalSeconds
    }
    withFractional.dateFromString(value)?.let { return it }
    val standard = NSISO8601DateFormatter().apply {
        formatOptions = NSISO8601DateFormatWithInternetDateTime
    }
    return standard.dateFromString(value)
}

internal actual fun calendarWindow(offsetDays: Int): CalendarWindow {
    val now = NSDate()
    val center = shifted(now, offsetDays)
    val todayId = dayString(now)
    val shortWeekday = NSDateFormatter().apply { dateFormat = "EEE"; locale = appDateLocale }
    val longWeekday = NSDateFormatter().apply { dateFormat = "EEEE"; locale = appDateLocale }
    val fullDate = NSDateFormatter().apply { dateFormat = "MMM d, yyyy"; locale = appDateLocale }
    val days = (-CALENDAR_VISIBLE_DAYS_PER_SIDE..CALENDAR_VISIBLE_DAYS_PER_SIDE).map { n ->
        val d = shifted(center, n)
        val id = dayString(d)
        CalendarDay(
            id = id,
            weekday = shortWeekday.stringFromDate(d),
            number = NSCalendar.currentCalendar.components(NSCalendarUnitDay, fromDate = d).day.toString(),
            label = if (id == todayId) CALENDAR_TODAY else longWeekday.stringFromDate(d),
            fullDate = fullDate.stringFromDate(d),
            dayOfWeek = isoWeekday(d),
        )
    }
    val range = calendarRequestRange(dayString(center))
    return CalendarWindow(
        start = range.start,
        end = range.end,
        days = days,
    )
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun calendarMonthWindow(offsetMonths: Int): CalendarWindow {
    val now = NSDate()
    val calendar = NSCalendar.currentCalendar
    val todayId = dayString(now)
    val base = calendar.components(NSCalendarUnitYear or NSCalendarUnitMonth, fromDate = now).apply { day = 1 }
    val firstOfCurrent = calendar.dateFromComponents(base)!!
    val monthShift = NSDateComponents().apply { month = offsetMonths.toLong() }
    val firstOfTarget = calendar.dateByAddingComponents(monthShift, toDate = firstOfCurrent, options = 0u)!!
    val totalDays = calendar.rangeOfUnit(NSCalendarUnitDay, inUnit = NSCalendarUnitMonth, forDate = firstOfTarget)
        .useContents { length.toInt() }
    val shortWeekday = NSDateFormatter().apply { dateFormat = "EEE"; locale = appDateLocale }
    val longWeekday = NSDateFormatter().apply { dateFormat = "EEEE"; locale = appDateLocale }
    val fullDate = NSDateFormatter().apply { dateFormat = "MMM d, yyyy"; locale = appDateLocale }
    val monthFormat = NSDateFormatter().apply { dateFormat = "MMMM yyyy"; locale = appDateLocale }
    val days = (0 until totalDays).map { index ->
        val d = shifted(firstOfTarget, index)
        val id = dayString(d)
        CalendarDay(
            id = id,
            weekday = shortWeekday.stringFromDate(d),
            number = (index + 1).toString(),
            label = if (id == todayId) CALENDAR_TODAY else longWeekday.stringFromDate(d),
            fullDate = fullDate.stringFromDate(d),
            dayOfWeek = isoWeekday(d),
        )
    }
    return CalendarWindow(
        start = days.first().id,
        end = days.last().id,
        days = days,
        month = monthString(firstOfTarget),
        monthLabel = monthFormat.stringFromDate(firstOfTarget),
    )
}

internal actual fun calendarLabel(date: String): CalendarLabel? {
    if (isDateOnly(date)) {
        val day = dateFromDayString(date) ?: return null
        return CalendarLabel(date, "All day", date <= dayString(NSDate()), (day.timeIntervalSince1970 * 1000.0).toLong())
    }
    val d = dateFromIsoTimestamp(date) ?: return null
    val components = NSCalendar.currentCalendar.components(NSCalendarUnitHour or NSCalendarUnitMinute, fromDate = d)
    return CalendarLabel(
        day = dayString(d),
        time = formatTimeOfDay(components.hour.toInt(), components.minute.toInt(), is24HourTime()),
        aired = d.timeIntervalSince1970 < NSDate().timeIntervalSince1970,
        airMillis = (d.timeIntervalSince1970 * 1000.0).toLong(),
    )
}

internal actual fun calendarClock(): CalendarClock {
    val now = NSDate()
    return CalendarClock(dayString(now), (now.timeIntervalSince1970 * 1000.0).toLong())
}
