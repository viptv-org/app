package org.viptv.app

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import kotlinx.coroutines.delay
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

const val FRAME_NANOS = 16_666_667L
val FRAME = 16.milliseconds

@OptIn(ExperimentalComposeUiApi::class)
fun ImageComposeScene.renderUntil(timeout: Duration = WAIT_TIMEOUT, from: Long = 0L, what: String = "the expected state",
    condition: () -> Boolean): Long {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    var frame = from
    while (true) {
        renderFrame(frame++ * FRAME_NANOS)
        if (condition()) return frame
        if (deadline.hasPassedNow()) fail("the scene did not reach $what within $timeout")
        Thread.yield()
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun ImageComposeScene.renderUntil(clock: ControllerClock, timeout: Duration = WAIT_TIMEOUT, from: Long = 0L,
    what: () -> String = { "the expected state" }, condition: () -> Boolean): Long {
    val end = clock.now + timeout
    var frame = from
    while (true) {
        clock.settle()
        renderFrame(frame++ * FRAME_NANOS)
        if (condition()) return frame
        if (clock.now >= end) fail("the scene did not reach ${what()} within $timeout")
        clock.pass(FRAME)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
fun ImageComposeScene.clickWhenReady(
    what: String,
    timeout: Duration = WAIT_TIMEOUT,
    from: Long = 0L,
    click: (SemanticsNode) -> Unit = { node ->
        assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke(), what)
    },
    find: () -> SemanticsNode?,
): Long {
    var target: SemanticsNode? = null
    val frame = renderUntil(timeout = timeout, from = from, what = what) {
        find().also { target = it } != null
    }
    click(checkNotNull(target))
    return frame
}

@OptIn(ExperimentalComposeUiApi::class)
suspend fun ImageComposeScene.awaitRender(timeout: Duration = WAIT_TIMEOUT, from: Long = 0L, what: String = "the expected state",
    condition: () -> Boolean): Long {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    var frame = from
    while (true) {
        renderFrame(frame++ * FRAME_NANOS)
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
        renderFrame(frame++ * FRAME_NANOS)
        delay(FRAME_NANOS / 1_000_000L)
    }
    renderFrame(frame++ * FRAME_NANOS)
    return frame
}

@OptIn(ExperimentalComposeUiApi::class)
fun ImageComposeScene.renderSettlingFrame(timeNanos: Long, index: Int, count: Int) {
    val changed = hasChanged()
    if (index == 0 || index == count - 1 || changed) renderFrame(timeNanos)
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun ImageComposeScene.renderChangedFrame(timeNanos: Long) {
    if (hasChanged()) renderFrame(timeNanos) else pumpSceneEvents()
}

@OptIn(ExperimentalComposeUiApi::class)
private fun ImageComposeScene.hasChanged(): Boolean {
    // An input handler can write state before the scene reports an invalidation.
    Snapshot.sendApplyNotifications()
    return hasInvalidations()
}
