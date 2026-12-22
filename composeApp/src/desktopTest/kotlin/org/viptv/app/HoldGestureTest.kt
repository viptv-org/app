package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.holdMenu
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerHoldable
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class HoldGestureTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val at = Offset(100f, 100f)
    private val insideSlop = Offset(100f, 104f)
    private val pastSlop = Offset(100f, 180f)
    private val outside = Offset(100f, 280f)

    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private class Scene(content: @Composable () -> Unit) : AutoCloseable {
        private var frame = 0L
        private val scene = ImageComposeScene(300, 300, Density(1f)) {
            ViptvTheme(pointer = false) { Box(Modifier.fillMaxSize().background(Palette.background)) { content() } }
        }

        init { frames(8) }

        fun frames(count: Int = 1) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }

        suspend fun framesDelayed(count: Int = 1, millis: Long = 4) = repeat(count) {
            scene.render(frame++ * 16_666_667L).close()
            delay(millis)
        }

        suspend fun holdFor(duration: Duration) { frame = scene.renderFor(duration, frame) }

        fun pixels(): Bitmap {
            frames(4)
            return scene.render(frame++ * 16_666_667L).use { Bitmap.makeFromImage(it) }
        }

        private fun PointerButton?.pressed(): PointerButtons? = when (this) {
            PointerButton.Primary -> PointerButtons(isPrimaryPressed = true)
            PointerButton.Secondary -> PointerButtons(isSecondaryPressed = true)
            PointerButton.Tertiary -> PointerButtons(isTertiaryPressed = true)
            else -> null
        }

        fun press(position: Offset, timeMillis: Long, mouse: Boolean = false,
            button: PointerButton? = if (mouse) PointerButton.Primary else null) =
            scene.sendPointerEvent(PointerEventType.Press, position, type = if (mouse) PointerType.Mouse else PointerType.Touch,
                buttons = if (mouse) button.pressed() else null,
                button = if (mouse) button else null, timeMillis = timeMillis)

        fun move(position: Offset, timeMillis: Long, mouse: Boolean = false) =
            scene.sendPointerEvent(PointerEventType.Move, position, type = if (mouse) PointerType.Mouse else PointerType.Touch,
                buttons = if (mouse) PointerButtons(isPrimaryPressed = true) else null, timeMillis = timeMillis)

        fun release(position: Offset, timeMillis: Long, mouse: Boolean = false,
            button: PointerButton? = if (mouse) PointerButton.Primary else null) =
            scene.sendPointerEvent(PointerEventType.Release, position, type = if (mouse) PointerType.Mouse else PointerType.Touch,
                buttons = PointerButtons(), button = if (mouse) button else null, timeMillis = timeMillis)

        override fun close() = scene.close()
    }

    private fun holdTarget(holds: AtomicInteger, clicks: AtomicInteger): @Composable () -> Unit = {
        Box(Modifier.size(200.dp).background(Palette.raised)
            .pointerClickable { clicks.incrementAndGet() }
            .holdMenu(true) { holds.incrementAndGet() })
    }

    private fun holdableTarget(starts: AtomicInteger, ends: AtomicInteger, clicks: AtomicInteger): @Composable () -> Unit = {
        Box(Modifier.size(200.dp).background(Palette.raised)
            .pointerHoldable("Hold", RoundedCornerShape(8.dp),
                onHoldStart = { starts.incrementAndGet() }, onHoldEnd = { ends.incrementAndGet() }) { clicks.incrementAndGet() })
    }

    private suspend fun slowDrag(mouse: Boolean) {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000, mouse)
            val began = TimeSource.Monotonic.markNow()
            var time = 1_000L
            var step = 0
            while (began.elapsedNow() < 560.milliseconds) {
                time += 1
                step += 1
                s.move(Offset(100f, 102f + (step % 3)), time, mouse)
                delay(5)
            }
            time += 16
            s.move(pastSlop, time, mouse)
            s.move(outside, time + 8, mouse)
            s.frames(4)
            s.release(outside, time + 16, mouse)
            s.framesDelayed(10, 4)
            assertEquals(0, holds.get(), "a finger that moved past the touch slop never opens the menu, even after the wall-clock timeout")
            assertEquals(0, clicks.get(), "the drag is not a click")
            s.press(at, 3_000, mouse)
            s.move(insideSlop, 3_001, mouse)
            s.move(pastSlop, 3_002, mouse)
            s.move(outside, 3_008, mouse)
            s.frames(4)
            s.release(outside, 3_016, mouse)
            s.framesDelayed(4, 4)
            s.press(at, 4_000, mouse)
            awaitState(what = "the next hold") { s.frames(1); holds.get() == 1 }
            s.release(at, 4_600, mouse)
            s.framesDelayed(10, 4)
            assertEquals(0, clicks.get(), "releasing a later hold does not click")
            s.press(at, 5_000, mouse)
            s.frames(2)
            s.release(at, 5_050, mouse)
            s.framesDelayed(10, 4)
            assertEquals(1, clicks.get(), "a tap after the hold still clicks once")
        }
    }

    @Test fun aSlowTouchDragInsideTheSlopNeverOpensTheMenu() = onEdt { slowDrag(mouse = false) }

    @Test fun aSlowMouseDragInsideTheSlopNeverOpensTheMenu() = onEdt { slowDrag(mouse = true) }

    @Test fun aStalledFrameDragPastTheSlopNeverOpensTheMenu() = onEdt {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000)
            s.holdFor(250.milliseconds)
            s.move(insideSlop, 1_000)
            s.holdFor(300.milliseconds)
            s.move(pastSlop, 1_016)
            s.move(outside, 1_032)
            s.frames(4)
            s.release(outside, 1_100)
            s.framesDelayed(10, 4)
            assertEquals(0, holds.get(), "the drag break cancels the hold while the frame is stalled")
            assertEquals(0, clicks.get())
        }
    }

    @Test fun aStillFingerOpensTheMenuAtTheNormalTimeAndReleaseDoesNotClick() = onEdt {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000)
            val began = TimeSource.Monotonic.markNow()
            awaitState(what = "the long-press menu") { s.frames(1); holds.get() == 1 }
            val elapsed = began.elapsedNow()
            assertTrue(elapsed >= 400.milliseconds, "not before the long press timeout: $elapsed")
            assertTrue(elapsed < 3.seconds, "within the normal hold time: $elapsed")
            s.release(at, 1_600)
            s.framesDelayed(10, 4)
            assertEquals(0, clicks.get(), "releasing after the menu opens does not click the card")
            s.press(at, 3_000)
            s.frames(2)
            s.release(at, 3_100)
            s.framesDelayed(10, 4)
            assertEquals(1, clicks.get(), "a short tap afterwards still clicks once")
        }
    }

    @Test fun aStalledFrameStillFingerOpensTheMenuAtTheHoldTime() = onEdt {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000)
            val began = TimeSource.Monotonic.markNow()
            awaitState(what = "the menu after the stall") { s.frames(1); holds.get() == 1 }
            assertTrue(began.elapsedNow() >= 400.milliseconds, "not before the long press timeout: ${began.elapsedNow()}")
            assertTrue(began.elapsedNow() < 3.seconds, "the stalled frame did not stop the hold")
            s.release(at, 1_700)
            s.framesDelayed(10, 4)
            assertEquals(0, clicks.get())
        }
    }

    @Test fun twoGesturesInARowWorkAfterATimedOutHold() = onEdt {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000)
            awaitState(what = "the first hold") { s.frames(1); holds.get() == 1 }
            s.release(at, 1_600)
            s.framesDelayed(10, 4)
            s.press(at, 3_000)
            awaitState(what = "the second hold") { s.frames(1); holds.get() == 2 }
            s.release(at, 3_600)
            s.framesDelayed(10, 4)
            assertEquals(0, clicks.get(), "neither hold clicked")
            s.press(at, 5_000)
            s.frames(2)
            s.release(at, 5_050)
            s.framesDelayed(10, 4)
            assertEquals(1, clicks.get(), "a tap after the holds still clicks once")
        }
    }

    @Test fun anEventWhoseOwnUptimePassedTheHoldOpensTheMenuInsideTheSlop() = onEdt {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000)
            s.move(insideSlop, 1_600)
            s.frames(4)
            assertEquals(1, holds.get(), "the pointer's own uptime says the hold time elapsed while still inside the slop")
            s.release(at, 1_616)
            s.framesDelayed(10, 4)
            assertEquals(0, clicks.get())
        }
    }

    @Test fun aMovePastTheSlopAtTheHoldTimeNeverOpensTheMenu() = onEdt {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000)
            s.move(pastSlop, 1_600)
            s.move(outside, 1_608)
            s.holdFor(550.milliseconds)
            assertEquals(0, holds.get(), "movement past the slop wins over the elapsed hold time")
            s.release(outside, 1_616)
            s.framesDelayed(10, 4)
            assertEquals(0, clicks.get())
        }
    }

    @Test fun aHoldableShowsThePressInTheSameFrameAndSuppressesTheReleaseClick() = onEdt {
        val starts = AtomicInteger()
        val ends = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdableTarget(starts, ends, clicks)).use { s ->
            val rest = s.pixels().getColor(100, 100)
            s.press(at, 1_000)
            assertNotEquals(rest, s.pixels().getColor(100, 100), "the press feedback shows in the same frame")
            awaitState(what = "the hold start") { s.frames(1); starts.get() == 1 }
            s.release(at, 1_300)
            s.framesDelayed(10, 4)
            assertEquals(1, ends.get(), "the release ends the hold once")
            assertEquals(0, clicks.get(), "releasing after a hold does not click")
            s.press(at, 2_000)
            s.frames(2)
            s.release(at, 2_050)
            s.framesDelayed(10, 4)
            assertEquals(1, clicks.get(), "a tap after a hold still clicks once")
        }
    }

    @Test fun aHoldableTimeoutsTwiceInARowAndStaysUsable() = onEdt {
        val starts = AtomicInteger()
        val ends = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdableTarget(starts, ends, clicks)).use { s ->
            s.press(at, 1_000)
            awaitState(what = "the first hold") { s.frames(1); starts.get() == 1 }
            s.release(at, 1_300)
            s.framesDelayed(10, 4)
            assertEquals(1, ends.get())
            s.press(at, 2_000)
            awaitState(what = "the second hold") { s.frames(1); starts.get() == 2 }
            s.release(at, 2_300)
            s.framesDelayed(10, 4)
            assertEquals(2, ends.get())
            assertEquals(0, clicks.get(), "neither hold clicked")
            s.press(at, 3_000)
            s.frames(2)
            s.release(at, 3_050)
            s.framesDelayed(10, 4)
            assertEquals(1, clicks.get(), "a tap afterwards still clicks once")
        }
    }

    @Test fun movingOutOfAHoldableBeforeTheHoldCancelsIt() = onEdt {
        val starts = AtomicInteger()
        val ends = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdableTarget(starts, ends, clicks)).use { s ->
            s.press(at, 1_000)
            s.move(outside, 1_100)
            s.holdFor(300.milliseconds)
            assertEquals(0, starts.get(), "a pointer that left the control never starts a hold")
            assertEquals(0, ends.get())
            s.release(outside, 1_400)
            s.framesDelayed(10, 4)
            s.press(at, 2_000)
            awaitState(what = "a hold after the cancelled one") { s.frames(1); starts.get() == 1 }
            s.release(at, 2_300)
            s.framesDelayed(10, 4)
            assertEquals(1, ends.get(), "the gesture after a cancelled hold still works")
            assertEquals(0, clicks.get())
        }
    }

    @Test fun holdingTheRightMouseButtonNeverOpensTheHoldMenu() = onEdt {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000, mouse = true, button = PointerButton.Secondary)
            s.holdFor(600.milliseconds)
            assertEquals(0, holds.get(), "a right-button hold does not open the hold menu")
            s.release(at, 1_700, mouse = true, button = PointerButton.Secondary)
            s.framesDelayed(4, 4)
            s.press(at, 2_000, mouse = true)
            awaitState(what = "the left-button hold") { s.frames(1); holds.get() == 1 }
            s.release(at, 2_600, mouse = true)
            s.framesDelayed(4, 4)
            assertEquals(0, clicks.get())
        }
    }

    @Test fun holdingRightOrMiddleOnAHoldableNeverStartsTheHold() = onEdt {
        for (button in listOf(PointerButton.Secondary, PointerButton.Tertiary)) {
            val starts = AtomicInteger()
            val ends = AtomicInteger()
            val clicks = AtomicInteger()
            Scene(holdableTarget(starts, ends, clicks)).use { s ->
                s.press(at, 1_000, mouse = true, button = button)
                s.holdFor(350.milliseconds)
                assertEquals(0, starts.get(), "$button does not start a hold")
                s.release(at, 1_400, mouse = true, button = button)
                s.framesDelayed(4, 4)
                assertEquals(0, ends.get(), "$button has no hold to end")
                s.press(at, 2_000, mouse = true)
                awaitState(what = "the primary hold after $button") { s.frames(1); starts.get() == 1 }
                s.release(at, 2_300, mouse = true)
                s.framesDelayed(4, 4)
                assertEquals(1, ends.get())
            }
        }
    }

    @Test fun aHoldableUsesItsNewBoundsAfterTheControlShrinks() = onEdt {
        val width = mutableStateOf(200.dp)
        val starts = AtomicInteger()
        val ends = AtomicInteger()
        val clicks = AtomicInteger()
        Scene {
            Box(Modifier.size(width.value, 100.dp).background(Palette.raised)
                .pointerHoldable("Hold", RoundedCornerShape(8.dp),
                    onHoldStart = { starts.incrementAndGet() }, onHoldEnd = { ends.incrementAndGet() }) { clicks.incrementAndGet() })
        }.use { s ->
            s.press(Offset(50f, 50f), 1_000)
            s.frames(4)
            width.value = 80.dp
            s.frames(4)
            s.move(Offset(120f, 50f), 1_050)
            s.holdFor(350.milliseconds)
            assertEquals(0, starts.get(), "a pointer outside the shrunk control cancels the hold")
            assertEquals(0, ends.get(), "the cancelled hold never starts or ends")
            s.release(Offset(120f, 50f), 1_400)
            s.framesDelayed(4, 4)
        }
    }

    @Test fun aHoldableUsesItsNewBoundsAfterTheControlGrows() = onEdt {
        val width = mutableStateOf(80.dp)
        val starts = AtomicInteger()
        val ends = AtomicInteger()
        val clicks = AtomicInteger()
        Scene {
            Box(Modifier.size(width.value, 100.dp).background(Palette.raised)
                .pointerHoldable("Hold", RoundedCornerShape(8.dp),
                    onHoldStart = { starts.incrementAndGet() }, onHoldEnd = { ends.incrementAndGet() }) { clicks.incrementAndGet() })
        }.use { s ->
            s.press(Offset(50f, 50f), 1_000)
            s.frames(4)
            width.value = 200.dp
            s.frames(4)
            s.move(Offset(120f, 50f), 1_050)
            awaitState(what = "the hold inside the grown control") { s.frames(1); starts.get() == 1 }
            assertEquals(1, starts.get(), "a pointer inside the grown control keeps the hold")
            s.release(Offset(120f, 50f), 1_400)
            s.framesDelayed(4, 4)
            assertEquals(1, ends.get())
        }
    }

    @Test fun aTapRightAfterAReleasedHoldStillClicks() = onEdt {
        val holds = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdTarget(holds, clicks)).use { s ->
            s.press(at, 1_000)
            awaitState(what = "the hold") { s.frames(1); holds.get() == 1 }
            s.release(at, 1_600)
            s.press(at, 1_610)
            s.release(at, 1_660)
            s.framesDelayed(10, 4)
            assertEquals(1, clicks.get(), "a tap right after the released hold clicks once")
        }
    }

    @Test fun aTapRightAfterAReleasedHoldableHoldStillClicks() = onEdt {
        val starts = AtomicInteger()
        val ends = AtomicInteger()
        val clicks = AtomicInteger()
        Scene(holdableTarget(starts, ends, clicks)).use { s ->
            s.press(at, 1_000)
            awaitState(what = "the hold") { s.frames(1); starts.get() == 1 }
            s.release(at, 1_300)
            s.press(at, 1_310)
            s.release(at, 1_360)
            s.framesDelayed(10, 4)
            assertEquals(1, ends.get(), "the hold ends on its release")
            assertEquals(1, clicks.get(), "a tap right after the released hold clicks once")
        }
    }
}
