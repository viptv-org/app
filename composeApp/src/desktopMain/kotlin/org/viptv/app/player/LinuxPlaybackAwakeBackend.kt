package org.viptv.app.player

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer

private interface LibDBus : Library {
    fun dbus_error_init(error: Pointer)
    fun dbus_error_free(error: Pointer)
    fun dbus_bus_get(busType: Int, error: Pointer): Pointer?
    fun dbus_connection_set_exit_on_disconnect(connection: Pointer, exitOnDisconnect: Int)
    fun dbus_message_new_method_call(destination: String, path: String, iface: String, method: String): Pointer?
    fun dbus_message_iter_init_append(message: Pointer, iter: Pointer): Int
    fun dbus_message_iter_append_basic(iter: Pointer, type: Int, value: Pointer): Int
    fun dbus_message_iter_init(message: Pointer, iter: Pointer): Int
    fun dbus_message_iter_get_arg_type(iter: Pointer): Int
    fun dbus_message_iter_get_basic(iter: Pointer, value: Pointer)
    fun dbus_connection_send_with_reply_and_block(connection: Pointer, message: Pointer, timeoutMillis: Int, error: Pointer): Pointer?
    fun dbus_message_unref(message: Pointer)

    companion object {
        val api: LibDBus by lazy {
            Native.load("libdbus-1.so.3", LibDBus::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
        }
    }
}

private interface LibCClose : Library {
    fun close(fd: Int): Int

    companion object {
        val api: LibCClose by lazy { Native.load(Platform.C_LIBRARY_NAME, LibCClose::class.java) }
    }
}

private sealed interface DBusArg {
    data class Text(val value: String) : DBusArg
    data class UInt32(val value: Long) : DBusArg
}

internal class LinuxPlaybackAwakeBackend : PlaybackAwakeBackend {
    private var screenSaverCookie = -1L
    private var login1Descriptor = -1
    private var sessionConnection: Pointer? = null
    private var systemConnection: Pointer? = null

    override fun acquire() {
        if (screenSaverCookie >= 0 || login1Descriptor >= 0) return
        runCatching {
            val api = LibDBus.api
            val cookie = inhibitScreenSaver(api)
            if (cookie >= 0) {
                screenSaverCookie = cookie
            } else {
                login1Descriptor = inhibitLogin1(api)
            }
        }
    }

    override fun release() {
        if (screenSaverCookie >= 0) {
            val cookie = screenSaverCookie
            screenSaverCookie = -1L
            runCatching { uninhibitScreenSaver(LibDBus.api, cookie) }
        }
        if (login1Descriptor >= 0) {
            val descriptor = login1Descriptor
            login1Descriptor = -1
            runCatching { LibCClose.api.close(descriptor) }
        }
    }

    private fun inhibitScreenSaver(api: LibDBus): Long {
        val connection = sessionBus(api) ?: return -1L
        val reply = call(api, connection, ScreenSaverName, ScreenSaverPath, ScreenSaverInterface, "Inhibit",
            listOf(DBusArg.Text("VIPTV"), DBusArg.Text(KeepAwakeReason))) ?: return -1L
        try {
            return replyUInt32(api, reply)
        } finally {
            api.dbus_message_unref(reply)
        }
    }

    private fun uninhibitScreenSaver(api: LibDBus, cookie: Long) {
        val connection = sessionBus(api) ?: return
        val reply = call(api, connection, ScreenSaverName, ScreenSaverPath, ScreenSaverInterface, "UnInhibit",
            listOf(DBusArg.UInt32(cookie))) ?: return
        api.dbus_message_unref(reply)
    }

    private fun inhibitLogin1(api: LibDBus): Int {
        val connection = systemBus(api) ?: return -1
        val reply = call(api, connection, Login1Name, Login1Path, Login1Manager, "Inhibit",
            listOf(DBusArg.Text("idle"), DBusArg.Text("VIPTV"), DBusArg.Text(KeepAwakeReason), DBusArg.Text("block"))) ?: return -1
        try {
            // libdbus hands back an fd owned by us; closing it releases the login1 inhibitor.
            return replyUnixFd(api, reply)
        } finally {
            api.dbus_message_unref(reply)
        }
    }

    private fun sessionBus(api: LibDBus): Pointer? = sessionConnection ?: withError(api) { error ->
        api.dbus_bus_get(BusSession, error)?.also {
            api.dbus_connection_set_exit_on_disconnect(it, 0)
            sessionConnection = it
        }
    }

    private fun systemBus(api: LibDBus): Pointer? = systemConnection ?: withError(api) { error ->
        api.dbus_bus_get(BusSystem, error)?.also {
            api.dbus_connection_set_exit_on_disconnect(it, 0)
            systemConnection = it
        }
    }

    private fun call(
        api: LibDBus,
        connection: Pointer,
        destination: String,
        path: String,
        iface: String,
        method: String,
        args: List<DBusArg>,
    ): Pointer? {
        val message = api.dbus_message_new_method_call(destination, path, iface, method) ?: return null
        try {
            val iterator = Memory(IteratorBytes)
            if (api.dbus_message_iter_init_append(message, iterator) == 0) return null
            for (arg in args) if (!appendArg(api, iterator, arg)) return null
            return withError(api) { error ->
                api.dbus_connection_send_with_reply_and_block(connection, message, CallTimeoutMillis, error)
            }
        } finally {
            api.dbus_message_unref(message)
        }
    }

    private fun appendArg(api: LibDBus, iterator: Pointer, arg: DBusArg): Boolean = when (arg) {
        is DBusArg.Text -> {
            val bytes = arg.value.toByteArray(Charsets.UTF_8)
            val text = Memory((bytes.size + 1).toLong())
            text.write(0, bytes, 0, bytes.size)
            text.setByte(bytes.size.toLong(), 0)
            val cell = Memory(Native.POINTER_SIZE.toLong())
            cell.setPointer(0, text)
            api.dbus_message_iter_append_basic(iterator, TypeString, cell) != 0
        }
        is DBusArg.UInt32 -> {
            val cell = Memory(4)
            cell.setInt(0, arg.value.toInt())
            api.dbus_message_iter_append_basic(iterator, TypeUInt32, cell) != 0
        }
    }

    private fun replyUInt32(api: LibDBus, reply: Pointer): Long {
        val iterator = Memory(IteratorBytes)
        if (api.dbus_message_iter_init(reply, iterator) == 0) return -1L
        if (api.dbus_message_iter_get_arg_type(iterator) != TypeUInt32) return -1L
        val value = Memory(4)
        api.dbus_message_iter_get_basic(iterator, value)
        return value.getInt(0).toLong() and 0xFFFFFFFFL
    }

    private fun replyUnixFd(api: LibDBus, reply: Pointer): Int {
        val iterator = Memory(IteratorBytes)
        if (api.dbus_message_iter_init(reply, iterator) == 0) return -1
        if (api.dbus_message_iter_get_arg_type(iterator) != TypeUnixFd) return -1
        val value = Memory(4)
        api.dbus_message_iter_get_basic(iterator, value)
        return value.getInt(0)
    }

    private inline fun <T> withError(api: LibDBus, block: (Pointer) -> T): T {
        val error = Memory(ErrorBytes)
        api.dbus_error_init(error)
        try {
            return block(error)
        } finally {
            api.dbus_error_free(error)
        }
    }

    private companion object {
        const val BusSession = 0
        const val BusSystem = 1
        const val TypeString = 's'.code
        const val TypeUInt32 = 'u'.code
        const val TypeUnixFd = 'h'.code
        const val ScreenSaverName = "org.freedesktop.ScreenSaver"
        const val ScreenSaverPath = "/ScreenSaver"
        const val ScreenSaverInterface = "org.freedesktop.ScreenSaver"
        const val Login1Name = "org.freedesktop.login1"
        const val Login1Path = "/org/freedesktop/login1"
        const val Login1Manager = "org.freedesktop.login1.Manager"
        const val KeepAwakeReason = "VIPTV is playing video"
        const val CallTimeoutMillis = 2_000
        const val ErrorBytes = 128L
        const val IteratorBytes = 128L
    }
}
