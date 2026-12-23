package org.viptv.app.format

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSince1970

internal actual fun localStamp(atMillis: Long): LocalStamp {
    val parts = NSCalendar.currentCalendar.components(
        NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or NSCalendarUnitHour or NSCalendarUnitMinute,
        NSDate.dateWithTimeIntervalSince1970(atMillis / 1000.0))
    return LocalStamp(parts.year.toInt(), parts.month.toInt(), parts.day.toInt(), parts.hour.toInt(), parts.minute.toInt())
}
