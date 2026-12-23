package org.viptv.app.player

import java.util.concurrent.ThreadFactory
import org.viptv.app.RecordedList
import kotlin.test.*

class WindowsPlaybackAwakeBackendTest {
    @Test fun acquireAndReleaseFromDifferentCallersRunOnTheBackendThread() {
        val created = RecordedList<Thread>()
        val calls = RecordedList<Pair<Int, Thread>>()
        val backend = WindowsPlaybackAwakeBackend(
            threadFactory = ThreadFactory { runnable ->
                Thread(runnable, "test-execution-state").apply { isDaemon = true }.also { created += it }
            },
            setExecutionState = { flags ->
                calls += flags to Thread.currentThread()
                1
            },
        )

        val acquireCaller = Thread { backend.acquire() }.apply { start(); join() }
        val releaseCaller = Thread { backend.release() }.apply { start(); join() }

        assertEquals(1, created.size)
        val backendThread = created.single()
        assertTrue(backendThread.isDaemon)
        assertEquals("test-execution-state", backendThread.name)
        assertNotSame(acquireCaller, backendThread)
        assertNotSame(releaseCaller, backendThread)

        val acquireFlags = 0x80000000.toInt() or 0x00000001 or 0x00000002
        val releaseFlags = 0x80000000.toInt()
        assertEquals(listOf(acquireFlags to backendThread, releaseFlags to backendThread), calls)
        assertTrue(backendThread.isAlive)
    }
}
