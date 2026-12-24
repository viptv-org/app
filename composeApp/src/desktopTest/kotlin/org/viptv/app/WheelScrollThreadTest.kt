package org.viptv.app

import androidx.compose.runtime.snapshots.Snapshot
import java.util.concurrent.ConcurrentHashMap
import org.junit.Rule
import org.viptv.app.state.Screen
import kotlin.test.*

class WheelScrollThreadTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun aWheelScrollThatTimesOutBetweenFramesFinishesOnTheEventThread() = NoticeStage(NoticeLayout.named("phone-390"), deterministicImages).use { stage ->
        stage.open(Screen.Home, 1f)
        stage.frames(10)
        val writers = ConcurrentHashMap.newKeySet<Thread>()
        val watch = Snapshot.registerGlobalWriteObserver { writers += Thread.currentThread() }
        try {
            stage.scroll(1f)
            stage.frames(20)
            Thread.sleep(PAST_THE_WHEEL_TIMEOUT)
            stage.frames(2)
        } finally { watch.dispose() }
        assertEquals(setOf(Thread.currentThread()), writers.toSet(), "threads that wrote the scene's state")
    }

    private companion object { const val PAST_THE_WHEEL_TIMEOUT = 500L }
}
