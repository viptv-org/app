package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.components.PointerHoldStream
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PointerHoldStreamTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val at = Offset(100f, 100f)
    private val insideSlop = Offset(100f, 104f)
    private val pastSlop = Offset(100f, 180f)
    private val insideHoldable = Offset(60f, 50f)
    private val outsideHoldable = Offset(250f, 50f)

    private class Capture : AutoCloseable {
        val events = mutableListOf<PointerEvent>()
        private var frame = 0L
        private val scene = ImageComposeScene(300, 300, Density(1f)) {
            ViptvTheme(pointer = false) { Box(Modifier.fillMaxSize().background(Palette.background)) {
                Box(Modifier.size(200.dp).background(Palette.raised).pointerInput(Unit) {
                    awaitPointerEventScope { while (true) events += awaitPointerEvent() }
                })
            } }
        }

        init { frames(8) }

        fun frames(count: Int = 1) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }

        fun press(position: Offset, timeMillis: Long) =
            scene.sendPointerEvent(PointerEventType.Press, position, type = PointerType.Touch, timeMillis = timeMillis)

        fun move(position: Offset, timeMillis: Long) =
            scene.sendPointerEvent(PointerEventType.Move, position, type = PointerType.Touch, timeMillis = timeMillis)

        fun release(position: Offset, timeMillis: Long) =
            scene.sendPointerEvent(PointerEventType.Release, position, type = PointerType.Touch, timeMillis = timeMillis)

        override fun close() = scene.close()
    }

    private fun capture(block: Capture.() -> Unit): List<PointerEvent> =
        Capture().use { it.block(); it.events.toList() }

    private fun slopCancel(change: androidx.compose.ui.input.pointer.PointerInputChange) =
        (change.position - at).getDistance() > 18f

    private fun boundsCancel(change: androidx.compose.ui.input.pointer.PointerInputChange) =
        change.isOutOfBounds(IntSize(200, 200), Size.Zero)

    @Test fun aQueuedHoldMenuBurstWithADragBreakAfterTheHoldTimeCancelsTheHold() = runBlocking {
        val events = capture {
            press(at, 1_000)
            move(insideSlop, 1_510)
            move(pastSlop, 1_520)
        }
        val stream = PointerHoldStream()
        events.forEach { stream.accept(it) }
        val down = stream.awaitDown()
        assertFalse(stream.awaitHold(down, 500, ::slopCancel), "the queued drag break wins over the elapsed hold")
    }

    @Test fun aQueuedHoldMenuBurstWithAReleaseAfterTheHoldTimeCancelsTheHold() = runBlocking {
        val events = capture {
            press(at, 1_000)
            move(insideSlop, 1_510)
            release(insideSlop, 1_520)
        }
        val stream = PointerHoldStream()
        events.forEach { stream.accept(it) }
        val down = stream.awaitDown()
        assertFalse(stream.awaitHold(down, 500, ::slopCancel), "the queued release wins over the elapsed hold")
    }

    @Test fun aQueuedHoldableBurstWithAnOutOfBoundsMoveAfterTheHoldTimeCancelsTheHold() = runBlocking {
        val events = capture {
            press(Offset(50f, 50f), 1_000)
            move(insideHoldable, 1_230)
            move(outsideHoldable, 1_240)
        }
        val stream = PointerHoldStream()
        events.forEach { stream.accept(it) }
        val down = stream.awaitDown()
        assertFalse(stream.awaitHold(down, 220, ::boundsCancel), "the queued out-of-bounds move wins over the elapsed hold")
    }

    @Test fun aQueuedHoldableBurstWithAReleaseAfterTheHoldTimeCancelsTheHold() = runBlocking {
        val events = capture {
            press(Offset(50f, 50f), 1_000)
            move(insideHoldable, 1_230)
            release(insideHoldable, 1_240)
        }
        val stream = PointerHoldStream()
        events.forEach { stream.accept(it) }
        val down = stream.awaitDown()
        assertFalse(stream.awaitHold(down, 220, ::boundsCancel), "the queued release wins over the elapsed hold")
    }

    @Test fun anInsideSlopBurstStillHoldsWhenNothingCancelsIt() = runBlocking {
        val events = capture {
            press(at, 1_000)
            move(insideSlop, 1_510)
        }
        val stream = PointerHoldStream()
        events.forEach { stream.accept(it) }
        val down = stream.awaitDown()
        assertTrue(stream.awaitHold(down, 500, ::slopCancel), "an inside-slop hold still opens when nothing cancels it")
    }

    @Test fun thePumpClearsHoldConsumptionOnTheReleaseSoTheNextTapIsNotConsumed() = runBlocking {
        val events = capture {
            press(at, 1_000)
            release(at, 1_100)
            press(at, 2_000)
            release(at, 2_050)
        }
        val stream = PointerHoldStream()
        stream.markHolding()
        stream.accept(events[1])
        assertTrue(events[1].changes.first().isConsumed, "the release that ends the hold is consumed")
        stream.accept(events[2])
        assertFalse(events[2].changes.first().isConsumed, "the next press is not consumed")
        stream.accept(events[3])
        assertFalse(events[3].changes.first().isConsumed, "the next release is not consumed")
    }
}
