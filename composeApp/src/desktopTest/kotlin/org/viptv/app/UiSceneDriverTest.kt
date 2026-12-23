package org.viptv.app

import androidx.compose.runtime.LaunchedEffect
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import kotlin.test.*

class UiSceneDriverTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun aSceneTimerResumesOnTheEventThreadWhileTheBodyHoldsIt() = runBlocking {
        val resumedOn = AtomicReference<Thread>()
        val scene = uiScene(200, 200) { LaunchedEffect(Unit) { delay(5); resumedOn.set(Thread.currentThread()) } }
        try {
            val deadline = System.nanoTime() + WAIT_TIMEOUT.inWholeNanoseconds
            var frame = 0L
            while (resumedOn.get() == null) {
                check(System.nanoTime() < deadline) { "the scene timer never ran while the body held the event thread" }
                scene.renderFrame(frame++ * FRAME_NANOS)
                delay(2)
            }
        } finally { scene.close() }
        assertEquals(Thread.currentThread(), resumedOn.get(), "a scene timer resumed its effect off the Swing event thread")
    }
}
