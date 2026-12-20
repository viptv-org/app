package org.viptv.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

val WAIT_TIMEOUT: Duration = 10.seconds

suspend fun awaitState(timeout: Duration = WAIT_TIMEOUT, what: String = "the expected state", condition: () -> Boolean) {
    withTimeoutOrNull(timeout) { while (!condition()) delay(5) } ?: fail("$what did not happen within $timeout")
}

suspend fun assertHolds(duration: Duration, what: String, condition: () -> Boolean) {
    val end = TimeSource.Monotonic.markNow() + duration
    while (!end.hasPassedNow()) {
        if (!condition()) fail("$what stopped holding within $duration")
        delay(5)
    }
    if (!condition()) fail("$what stopped holding within $duration")
}
