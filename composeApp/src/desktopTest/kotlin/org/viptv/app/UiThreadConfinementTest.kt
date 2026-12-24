package org.viptv.app

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.awt.EventQueue
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import org.junit.Rule
import org.viptv.app.RecordedList
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class UiThreadConfinementTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun layoutCallbacksOfASlowFrameNeverRunBesideTheTest() {
        val testThread = Thread.currentThread()
        val callbackThreads = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()
        val uncaught = RecordedList<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            var tick by mutableStateOf(0)
            val scene = ImageComposeScene(200, 2000, Density(1f)) {
                Column {
                    Box(Modifier.offset(x = (tick % 7).dp).onLayoutRectChanged(0, 0) { callbackThreads += Thread.currentThread() }.size(1.dp))
                    repeat(300) { i -> if ((i + tick) % 3 != 0) Box(Modifier.offset(x = (tick % 7).dp).size(1.dp)) }
                    // Placement outlasts the 16 ms Compose waits before posting rect callbacks to the Swing event thread.
                    Box(Modifier.layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { if (tick > 0) Thread.sleep(25); placeable.place(0, tick % 5) }
                    }.size(1.dp))
                    repeat(300) { i -> if ((i + tick) % 2 == 0) Box(Modifier.offset(y = (tick % 3).dp).size(1.dp)) }
                }
            }
            try {
                repeat(8) { frame -> tick++; scene.render(frame * 16_666_667L).close() }
            } finally { scene.close() }
        } finally { Thread.setDefaultUncaughtExceptionHandler(previous) }
        assertEquals(setOf(testThread), callbackThreads.toSet(), "rect callbacks ran beside the test thread")
        assertEquals(emptyList(), uncaught.map(Throwable::toString))
    }

    @Test fun sceneTimerResumesOnTheEventThread() {
        val testThread = Thread.currentThread()
        val resumedOn = java.util.concurrent.atomic.AtomicReference<Thread>()
        val loop = java.awt.Toolkit.getDefaultToolkit().systemEventQueue.createSecondaryLoop()
        val scene = ImageComposeScene(200, 200, Density(1f), coroutineContext = UiSceneDispatcher) {
            LaunchedEffect(Unit) { delay(5); resumedOn.set(Thread.currentThread()); EventQueue.invokeLater { loop.exit() } }
        }
        try {
            scene.render(0).close()
            loop.enter()
            assertEquals(testThread, resumedOn.get(), "a scene timer resumed its effect off the Swing event thread")
        } finally { scene.close() }
    }

    @Test fun aSceneCoroutineWokenByALayoutPassResumesAfterIt() {
        val woken = CompletableDeferred<Unit>()
        var layingOut = false
        var resumedInsideLayout: Boolean? = null
        var tick by mutableStateOf(0)
        val scene = uiScene(200, 200) {
            LaunchedEffect(Unit) { woken.await(); resumedInsideLayout = layingOut }
            Box(Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    layingOut = true
                    if (tick == 3) woken.complete(Unit)
                    layingOut = false
                    placeable.place(0, 0)
                }
            }.size(1.dp))
        }
        try {
            repeat(6) { frame -> tick = frame; scene.renderFrame(frame * FRAME_NANOS) }
            assertEquals(false, resumedInsideLayout, "a layout pass resumed a scene coroutine inside itself")
        } finally { scene.close() }
    }

    @Test fun everyDesktopSceneTestRunsOnTheSwingEventThread() {
        val root = File("src/desktopTest/kotlin")
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val rule = "@get:Rule val uiThread = " + "UiThreadRule()"
        val unconfined = root.walkTopDown().filter { it.extension == "kt" && it.name != SceneHelperFile }
            .filter { file -> file.readText().let { text -> buildsScene(text) && rule !in text && "requireUiThread" + "()" !in text } }
            .map { it.path }.sorted().toList()
        assertEquals(emptyList(), unconfined, "ImageComposeScene tests need $rule (app#27)")
    }
}
