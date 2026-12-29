package org.viptv.app.flow

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope

internal class TestFlowClock(private val scope: TestScope) : FlowClock {
    override fun nowMillis(): Long = scope.testScheduler.currentTime
    override suspend fun sleep(millis: Long) = delay(millis)
}
