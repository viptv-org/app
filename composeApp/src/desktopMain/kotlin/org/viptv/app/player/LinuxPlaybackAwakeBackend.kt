package org.viptv.app.player

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer

private interface LibCClose : Library {
    fun close(fd: Int): Int

    companion object {
        val api: LibCClose by lazy { Native.load(Platform.C_LIBRARY_NAME, LibCClose::class.java) }
    }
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
            listOf(DBusValue.Text("VIPTV"), DBusValue.Text(KeepAwakeReason))) ?: return -1L
        try {
            return api.basicArguments(reply).firstOrNull() as? Long ?: -1L
        } finally {
            api.dbus_message_unref(reply)
        }
    }

    private fun uninhibitScreenSaver(api: LibDBus, cookie: Long) {
        val connection = sessionBus(api) ?: return
        val reply = call(api, connection, ScreenSaverName, ScreenSaverPath, ScreenSaverInterface, "UnInhibit",
            listOf(DBusValue.UInt32(cookie))) ?: return
        api.dbus_message_unref(reply)
    }

    private fun inhibitLogin1(api: LibDBus): Int {
        val connection = systemBus(api) ?: return -1
        val reply = call(api, connection, Login1Name, Login1Path, Login1Manager, "Inhibit",
            listOf(DBusValue.Text("idle"), DBusValue.Text("VIPTV"), DBusValue.Text(KeepAwakeReason), DBusValue.Text("block"))) ?: return -1
        try {
            // libdbus hands back an fd owned by us; closing it releases the login1 inhibitor.
            return api.unixFdArgument(reply)
        } finally {
            api.dbus_message_unref(reply)
        }
    }

    private fun sessionBus(api: LibDBus): Pointer? = sessionConnection ?: api.withError { error ->
        api.dbus_bus_get(BusSession, error)?.also {
            api.dbus_connection_set_exit_on_disconnect(it, 0)
            sessionConnection = it
        }
    }

    private fun systemBus(api: LibDBus): Pointer? = systemConnection ?: api.withError { error ->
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
        args: List<DBusValue>,
    ): Pointer? {
        val message = api.dbus_message_new_method_call(destination, path, iface, method) ?: return null
        try {
            api.appendArguments(message, args)
            return api.withError { error ->
                api.dbus_connection_send_with_reply_and_block(connection, message, CallTimeoutMillis, error)
            }
        } finally {
            api.dbus_message_unref(message)
        }
    }

    private companion object {
        const val BusSession = 0
        const val BusSystem = 1
        const val ScreenSaverName = "org.freedesktop.ScreenSaver"
        const val ScreenSaverPath = "/ScreenSaver"
        const val ScreenSaverInterface = "org.freedesktop.ScreenSaver"
        const val Login1Name = "org.freedesktop.login1"
        const val Login1Path = "/org/freedesktop/login1"
        const val Login1Manager = "org.freedesktop.login1.Manager"
        const val KeepAwakeReason = "VIPTV is playing video"
        const val CallTimeoutMillis = 2_000
    }
}
