package org.viptv.app.player

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer

internal interface LibDBus : Library {
    fun dbus_threads_init_default(): Int
    fun dbus_error_init(error: Pointer)
    fun dbus_error_free(error: Pointer)
    fun dbus_bus_get(busType: Int, error: Pointer): Pointer?
    fun dbus_bus_register(connection: Pointer, error: Pointer): Int
    fun dbus_bus_request_name(connection: Pointer, name: String, flags: Int, error: Pointer): Int
    fun dbus_connection_open_private(address: String, error: Pointer): Pointer?
    fun dbus_connection_close(connection: Pointer)
    fun dbus_connection_unref(connection: Pointer)
    fun dbus_connection_set_exit_on_disconnect(connection: Pointer, exitOnDisconnect: Int)
    fun dbus_connection_get_unix_fd(connection: Pointer, fd: Pointer): Int
    fun dbus_connection_has_messages_to_send(connection: Pointer): Int
    fun dbus_connection_read_write(connection: Pointer, timeoutMillis: Int): Int
    fun dbus_connection_pop_message(connection: Pointer): Pointer?
    fun dbus_connection_send(connection: Pointer, message: Pointer, serial: Pointer?): Int
    fun dbus_connection_send_with_reply_and_block(connection: Pointer, message: Pointer, timeoutMillis: Int, error: Pointer): Pointer?
    fun dbus_message_new_method_call(destination: String, path: String, iface: String, method: String): Pointer?
    fun dbus_message_new_method_return(call: Pointer): Pointer?
    fun dbus_message_new_error(call: Pointer, name: String, text: String): Pointer?
    fun dbus_message_new_signal(path: String, iface: String, name: String): Pointer?
    fun dbus_message_get_type(message: Pointer): Int
    fun dbus_message_get_no_reply(message: Pointer): Int
    fun dbus_message_get_path(message: Pointer): String?
    fun dbus_message_get_interface(message: Pointer): String?
    fun dbus_message_get_member(message: Pointer): String?
    fun dbus_message_unref(message: Pointer)
    fun dbus_message_iter_init(message: Pointer, iter: Pointer): Int
    fun dbus_message_iter_next(iter: Pointer): Int
    fun dbus_message_iter_get_arg_type(iter: Pointer): Int
    fun dbus_message_iter_get_basic(iter: Pointer, value: Pointer)
    fun dbus_message_iter_init_append(message: Pointer, iter: Pointer)
    fun dbus_message_iter_append_basic(iter: Pointer, type: Int, value: Pointer): Int
    fun dbus_message_iter_open_container(iter: Pointer, type: Int, contained: String?, sub: Pointer): Int
    fun dbus_message_iter_close_container(iter: Pointer, sub: Pointer): Int

    companion object {
        val api: LibDBus by lazy {
            Native.load("libdbus-1.so.3", LibDBus::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
                .also { it.dbus_threads_init_default() }
        }
    }
}

internal sealed class DBusValue(val signature: String) {
    data class Text(val value: String) : DBusValue("s")
    data class ObjectPath(val value: String) : DBusValue("o")
    data class UInt32(val value: Long) : DBusValue("u")
    data class Int64(val value: Long) : DBusValue("x")
    data class Real(val value: Double) : DBusValue("d")
    data class Flag(val value: Boolean) : DBusValue("b")
    data class TextList(val values: List<String>) : DBusValue("as")
    data class Dictionary(val entries: Map<String, DBusValue>) : DBusValue("a{sv}")
    data class Variant(val value: DBusValue) : DBusValue("v")
}

internal inline fun <T> LibDBus.withError(block: (Pointer) -> T): T = Memory(ErrorBytes).use { error ->
    dbus_error_init(error)
    try {
        block(error)
    } finally {
        dbus_error_free(error)
    }
}

internal fun LibDBus.appendArguments(message: Pointer, values: List<DBusValue>) = Memory(IteratorBytes).use { iterator ->
    dbus_message_iter_init_append(message, iterator)
    values.forEach { append(iterator, it) }
}

private fun LibDBus.append(iterator: Pointer, value: DBusValue) {
    when (value) {
        is DBusValue.Text -> appendString(iterator, value.signature, value.value)
        is DBusValue.ObjectPath -> appendString(iterator, value.signature, value.value)
        is DBusValue.UInt32 -> appendBasic(iterator, value.signature) { it.setInt(0, value.value.toInt()) }
        is DBusValue.Int64 -> appendBasic(iterator, value.signature) { it.setLong(0, value.value) }
        is DBusValue.Real -> appendBasic(iterator, value.signature) { it.setDouble(0, value.value) }
        is DBusValue.Flag -> appendBasic(iterator, value.signature) { it.setInt(0, if (value.value) 1 else 0) }
        is DBusValue.TextList -> container(iterator, 'a', "s") { list ->
            value.values.forEach { append(list, DBusValue.Text(it)) }
        }
        is DBusValue.Dictionary -> container(iterator, 'a', "{sv}") { dictionary ->
            for ((key, item) in value.entries) container(dictionary, 'e', null) { entry ->
                append(entry, DBusValue.Text(key))
                append(entry, DBusValue.Variant(item))
            }
        }
        is DBusValue.Variant -> container(iterator, 'v', value.value.signature) { append(it, value.value) }
    }
}

private inline fun LibDBus.container(iterator: Pointer, type: Char, contained: String?, block: (Pointer) -> Unit) =
    Memory(IteratorBytes).use { sub ->
        check(dbus_message_iter_open_container(iterator, type.code, contained, sub) != 0) { "D-Bus container" }
        block(sub)
        check(dbus_message_iter_close_container(iterator, sub) != 0) { "D-Bus container" }
    }

private inline fun LibDBus.appendBasic(iterator: Pointer, signature: String, write: (Memory) -> Unit) = Memory(8).use { cell ->
    write(cell)
    check(dbus_message_iter_append_basic(iterator, signature.single().code, cell) != 0) { "D-Bus argument" }
}

private fun LibDBus.appendString(iterator: Pointer, signature: String, value: String) {
    // libdbus aborts the process on a string that isn't valid UTF-8; the encoder replaces lone surrogates.
    val bytes = value.replace("\u0000", "").toByteArray(Charsets.UTF_8)
    Memory(bytes.size + 1L).use { text ->
        text.write(0, bytes, 0, bytes.size)
        text.setByte(bytes.size.toLong(), 0)
        appendBasic(iterator, signature) { it.setPointer(0, text) }
    }
}

internal fun LibDBus.basicArguments(message: Pointer): List<Any?> = Memory(IteratorBytes).use { iterator ->
    if (dbus_message_iter_init(message, iterator) == 0) return emptyList()
    Memory(8).use { cell ->
        buildList {
            do {
                val type = dbus_message_iter_get_arg_type(iterator).toChar()
                if (type in "soxu") dbus_message_iter_get_basic(iterator, cell)
                add(when (type) {
                    's', 'o' -> cell.getPointer(0).getString(0, "UTF-8")
                    'x' -> cell.getLong(0)
                    'u' -> cell.getInt(0).toLong() and 0xFFFFFFFFL
                    else -> null
                })
            } while (dbus_message_iter_next(iterator) != 0)
        }
    }
}

internal fun LibDBus.unixFdArgument(message: Pointer): Int = Memory(IteratorBytes).use { iterator ->
    if (dbus_message_iter_init(message, iterator) == 0) return -1
    if (dbus_message_iter_get_arg_type(iterator) != 'h'.code) return -1
    Memory(4).use { cell ->
        dbus_message_iter_get_basic(iterator, cell)
        cell.getInt(0)
    }
}

private const val ErrorBytes = 128L
private const val IteratorBytes = 128L
