package org.viptv.app

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.withFrameNanos
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.viptv.app.components.withFrameTimeoutOrNull
import kotlin.test.*

class FrameTimeoutTest {
    private val frame = 16_666_667L

    @Test fun aFrameBoundedWaitOutlivesAWallClockStallBetweenFrames() = runBlocking<Unit> {
        val clock = BroadcastFrameClock()
        val wait = async(clock, start = CoroutineStart.UNDISPATCHED) {
            withFrameTimeoutOrNull(100) { repeat(3) { withFrameNanos { } }; "placed" }
        }
        clock.sendFrame(0)
        delay(300)
        repeat(4) { clock.sendFrame((it + 1) * frame); settle() }
        assertEquals("placed", wait.await(), "a stalled machine renders fewer frames; the wait counts frames, not milliseconds")
    }

    @Test fun aFrameBoundedWaitGivesUpAfterItsFrameBudget() = runBlocking<Unit> {
        val clock = BroadcastFrameClock()
        val wait = async(clock, start = CoroutineStart.UNDISPATCHED) {
            withFrameTimeoutOrNull(100) { while (true) withFrameNanos { } }
        }
        var index = 0L
        while (!wait.isCompleted && index < 60) { clock.sendFrame(index++ * frame); settle() }
        assertNull(wait.await())
        assertTrue(index in 6L..10L, "100 ms is six frames at 60 Hz, not $index")
    }

    @Test fun compositionWaitsForFramesFocusOrPlacementAreBoundedByFrameTime() {
        val root = File("src/commonMain/kotlin")
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        val timeout = Regex("""withTimeout(?:OrNull)?\([^()]*\)\s*\{""")
        val frameDriven = Regex("""withFrameNanos|snapshotFlow|requestFocus|requestPlacedFocus|bringIntoView|frameDelay""")
        val found = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            timeout.findAll(text).mapNotNull { match ->
                val open = match.range.last
                val body = block(text, open) ?: return@mapNotNull null
                val line = text.substring(0, match.range.first).count { it == '\n' } + 1
                "${file.path}:$line".takeIf { frameDriven.containsMatchIn(body) }
            }
        }.sorted().toList()
        assertEquals(emptyList(), found, "A wait for frames, focus or placement uses withFrameTimeoutOrNull: a wall-clock timeout " +
            "expires on a busy machine before the frames it waits for are rendered")
    }

    private suspend fun settle() = repeat(8) { yield() }

    private fun block(text: String, open: Int): String? {
        var depth = 0
        for (index in open until text.length) {
            when (text[index]) { '{' -> depth++; '}' -> if (--depth == 0) return text.substring(open, index + 1) }
        }
        return null
    }
}
