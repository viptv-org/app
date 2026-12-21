package org.viptv.app.player

import com.sun.jna.Library
import com.sun.jna.Native
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

private interface Kernel32ExecutionState : Library {
    fun SetThreadExecutionState(flags: Int): Int
}

internal class WindowsPlaybackAwakeBackend(
    threadFactory: ThreadFactory = ThreadFactory { runnable ->
        Thread(runnable, "viptv-execution-state").apply { isDaemon = true }
    },
    private val setExecutionState: (Int) -> Int = { flags -> kernel32.SetThreadExecutionState(flags) },
) : PlaybackAwakeBackend {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor(threadFactory)

    override fun acquire() = setState(ExecutionContinuous or ExecutionSystemRequired or ExecutionDisplayRequired)

    override fun release() = setState(ExecutionContinuous)

    // SetThreadExecutionState is per-thread: acquire and release must run on the same long-lived thread.
    private fun setState(flags: Int) {
        runCatching { executor.submit(Runnable { setExecutionState(flags) }).get() }
    }

    private companion object {
        const val ExecutionContinuous = 0x80000000.toInt()
        const val ExecutionSystemRequired = 0x00000001
        const val ExecutionDisplayRequired = 0x00000002

        val kernel32: Kernel32ExecutionState by lazy { Native.load("kernel32", Kernel32ExecutionState::class.java) }
    }
}
