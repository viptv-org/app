package org.viptv.app

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

const val FRAME_NANOS = 16_666_667L

val WAIT_TIMEOUT: Duration = 10.seconds

@OptIn(ExperimentalComposeUiApi::class)
fun ImageComposeScene.renderUntil(timeout: Duration = WAIT_TIMEOUT, from: Long = 0L, what: String = "the expected state",
    condition: () -> Boolean): Long {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    var frame = from
    while (true) {
        render(frame++ * FRAME_NANOS).close()
        if (condition()) return frame
        if (deadline.hasPassedNow()) fail("the scene did not reach $what within $timeout")
        Thread.yield()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
suspend fun ImageComposeScene.awaitRender(timeout: Duration = WAIT_TIMEOUT, from: Long = 0L, what: String = "the expected state",
    condition: () -> Boolean): Long {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    var frame = from
    while (true) {
        render(frame++ * FRAME_NANOS).close()
        if (condition()) return frame
        if (deadline.hasPassedNow()) fail("the scene did not reach $what within $timeout")
        delay(2)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
suspend fun ImageComposeScene.renderFor(duration: Duration, from: Long = 0L): Long {
    val end = TimeSource.Monotonic.markNow() + duration
    var frame = from
    while (!end.hasPassedNow()) {
        render(frame++ * FRAME_NANOS).close()
        delay(FRAME_NANOS / 1_000_000L)
    }
    render(frame++ * FRAME_NANOS).close()
    return frame
}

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

@OptIn(ExperimentalComposeUiApi::class)
fun ImageComposeScene.renderSettlingFrame(timeNanos: Long, index: Int, count: Int) {
    // An input handler can write state before the scene reports an invalidation.
    Snapshot.sendApplyNotifications()
    if (index == 0 || index == count - 1 || hasInvalidations()) render(timeNanos).close()
}
