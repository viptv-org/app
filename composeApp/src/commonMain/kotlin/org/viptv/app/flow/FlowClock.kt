package org.viptv.app.flow

import kotlinx.coroutines.delay

internal interface FlowClock {
    fun nowMillis(): Long
    suspend fun sleep(millis: Long)
}

internal class DispatcherFlowClock(private val now: () -> Long) : FlowClock {
    override fun nowMillis(): Long = now()
    override suspend fun sleep(millis: Long) = delay(millis)
}
