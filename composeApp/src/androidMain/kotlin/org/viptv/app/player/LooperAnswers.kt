package org.viptv.app.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

internal class LooperAnswers {
    @Volatile private var askedAt: Long? = null

    fun silentMillis(looper: Looper): Long {
        val now = SystemClock.elapsedRealtime()
        askedAt?.let { return now - it }
        askedAt = now
        Handler(looper).post { askedAt = null }
        return 0
    }
}
