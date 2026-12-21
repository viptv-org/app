package org.viptv.app.player

import com.sun.jna.Library
import com.sun.jna.Native

private interface Kernel32ExecutionState : Library {
    fun SetThreadExecutionState(flags: Int): Int
}

internal class WindowsPlaybackAwakeBackend : PlaybackAwakeBackend {
    override fun acquire() {
        runCatching { kernel32.SetThreadExecutionState(ExecutionContinuous or ExecutionSystemRequired or ExecutionDisplayRequired) }
    }

    override fun release() {
        runCatching { kernel32.SetThreadExecutionState(ExecutionContinuous) }
    }

    private companion object {
        const val ExecutionContinuous = 0x80000000.toInt()
        const val ExecutionSystemRequired = 0x00000001
        const val ExecutionDisplayRequired = 0x00000002

        val kernel32: Kernel32ExecutionState by lazy { Native.load("kernel32", Kernel32ExecutionState::class.java) }
    }
}
