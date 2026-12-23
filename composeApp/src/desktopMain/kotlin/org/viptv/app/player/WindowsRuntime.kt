package org.viptv.app.player

import com.sun.jna.Function
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

private interface ComBase : Library {
    fun RoInitialize(type: Int): Int
    fun RoUninitialize()
    fun RoGetActivationFactory(className: Pointer, iid: Pointer, factory: PointerByReference): Int
    fun RoActivateInstance(className: Pointer, instance: PointerByReference): Int
    fun WindowsCreateString(source: WString, length: Int, string: PointerByReference): Int
    fun WindowsDeleteString(string: Pointer?): Int
}

private interface ShellStreams : Library {
    fun SHCreateMemStream(bytes: ByteArray, length: Int): Pointer?
}

private interface ShellCore : Library {
    fun CreateRandomAccessStreamOverStream(stream: Pointer, options: Int, iid: Pointer, result: PointerByReference): Int
}

private val comBase by lazy { Native.load("combase", ComBase::class.java) }
private val shellStreams by lazy { Native.load("shlwapi", ShellStreams::class.java) }
private val shellCore by lazy { Native.load("shcore", ShellCore::class.java) }

internal class WindowsRuntimeException(result: Int) : Exception("0x${result.toUInt().toString(16)}")

private fun succeed(result: Int) { if (result < 0) throw WindowsRuntimeException(result) }

internal fun guidBytes(id: String): ByteArray {
    val uuid = UUID.fromString(id)
    val high = uuid.mostSignificantBits
    return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        .putInt((high ushr 32).toInt()).putShort((high ushr 16).toShort()).putShort(high.toShort())
        .order(ByteOrder.BIG_ENDIAN).putLong(uuid.leastSignificantBits)
        .array()
}

private inline fun <T> withGuid(id: String, block: (Pointer) -> T): T =
    Memory(16).use { memory -> memory.write(0, guidBytes(id), 0, 16); block(memory) }

private inline fun <T> withString(text: String, block: (Pointer?) -> T): T {
    val created = PointerByReference()
    succeed(comBase.WindowsCreateString(WString(text), text.length, created))
    return try {
        block(created.value)
    } finally {
        comBase.WindowsDeleteString(created.value)
    }
}

internal class ComObject(val pointer: Pointer) : AutoCloseable {
    fun call(slot: Int, vararg arguments: Any?) {
        val method = Function.getFunction(pointer.getPointer(0).getPointer(slot.toLong() * Native.POINTER_SIZE))
        succeed(method.invokeInt(arrayOf(pointer, *arguments)))
    }

    fun put(slot: Int, value: Boolean) = call(slot, (if (value) 1 else 0).toByte())

    fun put(slot: Int, text: String) = withString(text) { call(slot, it) }

    fun get(slot: Int, vararg arguments: Any?): ComObject {
        val result = PointerByReference()
        call(slot, *arguments, result)
        return ComObject(checkNotNull(result.value) { "WinRT object" })
    }

    fun query(iid: String): ComObject = withGuid(iid) { get(0, it) }

    override fun close() {
        Function.getFunction(pointer.getPointer(0).getPointer(2L * Native.POINTER_SIZE)).invokeInt(arrayOf(pointer))
    }
}

internal object WindowsRuntime {
    private const val MultiThreaded = 1
    private const val RandomAccessStream = "905a0fe1-bc53-11df-8c49-001e4fc686da"

    fun <T> apartment(block: () -> T): T {
        succeed(comBase.RoInitialize(MultiThreaded))
        return try {
            block()
        } finally {
            comBase.RoUninitialize()
        }
    }

    fun factory(className: String, iid: String): ComObject = withString(className) { name ->
        withGuid(iid) { id ->
            val factory = PointerByReference()
            succeed(comBase.RoGetActivationFactory(checkNotNull(name), id, factory))
            ComObject(factory.value)
        }
    }

    fun activate(className: String): ComObject = withString(className) { name ->
        val instance = PointerByReference()
        succeed(comBase.RoActivateInstance(checkNotNull(name), instance))
        ComObject(instance.value)
    }

    fun interopFor(factory: ComObject, slot: Int, window: Long, iid: String): ComObject =
        withGuid(iid) { factory.get(slot, Pointer(window), it) }

    fun randomAccessStream(bytes: ByteArray): ComObject {
        val stream = ComObject(checkNotNull(shellStreams.SHCreateMemStream(bytes, bytes.size)) { "Memory stream" })
        return stream.use {
            withGuid(RandomAccessStream) { iid ->
                val result = PointerByReference()
                succeed(shellCore.CreateRandomAccessStreamOverStream(it.pointer, 0, iid, result))
                ComObject(result.value)
            }
        }
    }
}
