package org.viptv.app.flow

import androidx.compose.runtime.Immutable

@Immutable
internal data class Step<out S, out E>(val state: S, val effects: List<E> = emptyList())

@Immutable
internal data class Countdown(val endsAtMillis: Long, val totalMillis: Long) {
    fun remainingMillis(nowMillis: Long): Long = (endsAtMillis - nowMillis).coerceIn(0, totalMillis)
    fun fraction(nowMillis: Long): Float = if (totalMillis <= 0) 0f else remainingMillis(nowMillis).toFloat() / totalMillis
    fun isDue(nowMillis: Long): Boolean = nowMillis >= endsAtMillis

    companion object {
        fun startingAt(nowMillis: Long, totalMillis: Long) = Countdown(nowMillis + totalMillis, totalMillis)
    }
}
