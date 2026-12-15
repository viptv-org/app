package org.viptv.app.format

import java.time.Instant
import java.time.ZoneId

internal actual fun localStamp(atMillis: Long): LocalStamp =
    Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault()).let {
        LocalStamp(it.year, it.monthValue, it.dayOfMonth, it.hour, it.minute)
    }
