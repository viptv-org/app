package org.viptv.app.player

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference

private interface CoreFoundationLibrary : Library {
    fun CFStringCreateWithCString(allocator: Pointer?, value: Pointer, encoding: Int): Pointer?
    fun CFRelease(value: Pointer)
}

private interface IoKitLibrary : Library {
    fun IOPMAssertionCreateWithName(type: Pointer, level: Int, name: Pointer, assertion: IntByReference): Int
    fun IOPMAssertionRelease(assertion: Int): Int
}

internal class MacPlaybackAwakeBackend : PlaybackAwakeBackend {
    private var assertion = 0

    override fun acquire() {
        if (assertion != 0) return
        runCatching {
            val type = cfString("PreventUserIdleDisplaySleep")
            val name = cfString("VIPTV is playing video")
            val assertionId = IntByReference()
            val created = try {
                ioKit.IOPMAssertionCreateWithName(type, AssertionLevelOn, name, assertionId)
            } finally {
                coreFoundation.CFRelease(type)
                coreFoundation.CFRelease(name)
            }
            if (created == 0) assertion = assertionId.value
        }.onFailure { assertion = 0 }
    }

    override fun release() {
        val current = assertion
        if (current == 0) return
        assertion = 0
        runCatching { ioKit.IOPMAssertionRelease(current) }
    }

    private fun cfString(value: String): Pointer {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val buffer = Memory((bytes.size + 1).toLong())
        buffer.write(0, bytes, 0, bytes.size)
        buffer.setByte(bytes.size.toLong(), 0)
        return coreFoundation.CFStringCreateWithCString(null, buffer, StringEncodingUtf8)
            ?: error("CFString allocation failed")
    }

    private companion object {
        const val AssertionLevelOn = 255
        const val StringEncodingUtf8 = 0x08000100

        val coreFoundation: CoreFoundationLibrary by lazy {
            Native.load("/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation", CoreFoundationLibrary::class.java)
        }
        val ioKit: IoKitLibrary by lazy {
            Native.load("/System/Library/Frameworks/IOKit.framework/IOKit", IoKitLibrary::class.java)
        }
    }
}
