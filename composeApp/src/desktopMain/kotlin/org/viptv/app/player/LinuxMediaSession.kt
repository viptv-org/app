package org.viptv.app.player

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

private const val MprisPath = "/org/mpris/MediaPlayer2"

private interface LibCEvents : Library {
    fun eventfd(initial: Int, flags: Int): Int
    fun poll(descriptors: Pointer, count: Long, timeoutMillis: Int): Int
    fun read(fd: Int, buffer: Pointer, count: Long): Long
    fun write(fd: Int, buffer: Pointer, count: Long): Long
    fun close(fd: Int): Int

    companion object {
        val api: LibCEvents by lazy { Native.load(Platform.C_LIBRARY_NAME, LibCEvents::class.java) }
    }
}

// An empty or autolaunch address makes libdbus start a bus of its own, so only a bus that is already there counts.
internal fun sessionBusAddress(environment: (String) -> String? = System::getenv): String? {
    environment("DBUS_SESSION_BUS_ADDRESS")?.takeIf { it.isNotBlank() }?.let { return it.takeUnless { address -> "autolaunch:" in address } }
    val socket = environment("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }?.let { Path.of(it, "bus") } ?: return null
    return "unix:path=$socket".takeIf { Files.exists(socket) }
}

private class EventDescriptor(private val api: LibCEvents) {
    private var fd = -1

    fun open(): Int = synchronized(this) { api.eventfd(0, NonBlocking or CloseOnExec).also { fd = it } }

    fun signal() = synchronized(this) {
        if (fd >= 0) Memory(8).use { it.setLong(0, 1); api.write(fd, it, 8) }
        Unit
    }

    fun clear() = synchronized(this) {
        if (fd >= 0) Memory(8).use { api.read(fd, it, 8) }
        Unit
    }

    fun close() = synchronized(this) {
        if (fd >= 0) api.close(fd)
        fd = -1
    }

    private companion object {
        const val NonBlocking = 0x800
        const val CloseOnExec = 0x80000
    }
}

internal class MprisControls(
    private val listener: SystemMediaListener,
    private val address: () -> String? = ::sessionBusAddress,
    private val artworkDirectory: Path = mprisArtworkDirectory(),
    private val nowMillis: () -> Long = ::mediaClockMillis,
) : SystemMediaControls {
    private val pending = AtomicReference<PublishedMedia?>()
    @Volatile private var closing = false
    @Volatile private var wake: EventDescriptor? = null
    private var artworkFile: Path? = null

    init {
        Thread({ run() }, "viptv-mpris").apply { isDaemon = true }.start()
    }

    override fun publish(media: PublishedMedia) {
        pending.set(media)
        wake?.signal()
    }

    override fun close() {
        closing = true
        wake?.signal()
    }

    private fun run() {
        systemMediaTurn.acquireUninterruptibly()
        try {
            if (!closing) address()?.let { serve(LibDBus.api, it) }
        } catch (failure: Throwable) {
            reportMediaFailure(failure)
        } finally {
            replaceArtworkFile(null)
            systemMediaTurn.release()
            listener.lost()
        }
    }

    private fun serve(api: LibDBus, address: String) {
        val connection = api.withError { api.dbus_connection_open_private(address, it) } ?: return
        try {
            api.dbus_connection_set_exit_on_disconnect(connection, 0)
            if (api.withError { api.dbus_bus_register(connection, it) } == 0) return
            val events = EventDescriptor(LibCEvents.api)
            try {
                val eventFd = events.open()
                if (eventFd < 0) return
                wake = events
                Service(api, connection).serve(events, eventFd)
            } finally {
                wake = null
                events.close()
            }
        } finally {
            api.dbus_connection_close(connection)
            api.dbus_connection_unref(connection)
        }
    }

    private fun replaceArtworkFile(image: ByteArray?): String? {
        artworkFile?.let { runCatching { Files.deleteIfExists(it) } }
        artworkFile = null
        val png = image?.let(::mediaArtworkPng) ?: return null
        return runCatching {
            val file = Files.createTempFile(artworkDirectory, "viptv-artwork-", ".png")
            artworkFile = file
            file.toFile().deleteOnExit()
            Files.write(file, png)
            file.toUri().toString()
        }.getOrNull()
    }

    private inner class Service(private val api: LibDBus, private val connection: Pointer) {
        private var media: PublishedMedia? = null
        private var artworkUri: String? = null
        private var named = false

        fun serve(events: EventDescriptor, eventFd: Int) {
            val busFd = Memory(4).use { cell -> if (api.dbus_connection_get_unix_fd(connection, cell) == 0) return else cell.getInt(0) }
            Memory(16).use { descriptors ->
                while (true) {
                    events.clear()
                    if (closing) return
                    pending.getAndSet(null)?.let(::show)
                    if (!named && media != null) {
                        if (!requestName()) return
                        named = true
                        listener.opened()
                    }
                    if (api.dbus_connection_read_write(connection, 0) == 0) return
                    while (true) {
                        val message = api.dbus_connection_pop_message(connection) ?: break
                        try {
                            handle(message)
                        } finally {
                            api.dbus_message_unref(message)
                        }
                    }
                    val writing = api.dbus_connection_has_messages_to_send(connection) != 0
                    descriptors.setInt(0, busFd)
                    descriptors.setInt(4, if (writing) PollIn or PollOut else PollIn)
                    descriptors.setInt(8, eventFd)
                    descriptors.setInt(12, PollIn)
                    if (LibCEvents.api.poll(descriptors, 2, -1) < 0 && Native.getLastError() != Interrupted) return
                }
            }
        }

        private fun requestName(): Boolean = listOf(BusName, "$BusName.instance${ProcessHandle.current().pid()}").any { name ->
            api.withError { api.dbus_bus_request_name(connection, name, DoNotQueue, it) } == PrimaryOwner
        }

        private fun show(next: PublishedMedia) {
            val previous = media
            val before = previous?.let(::playerProperties)
            val now = nowMillis()
            val expected = when {
                previous == null || previous.track != next.track -> 0L
                else -> previous.positionMillis(now)
            }
            if (next.artwork !== previous?.artwork) artworkUri = replaceArtworkFile(next.artwork)
            media = next
            val changed = playerProperties(next).filter { (name, value) -> name != "Position" && before?.get(name) != value }
            if (before != null && changed.isNotEmpty()) signal(PropertiesInterface, "PropertiesChanged",
                DBusValue.Text(PlayerInterface), DBusValue.Dictionary(changed), DBusValue.TextList(emptyList()))
            val position = next.positionMillis(now)
            if (abs(position - expected) > SeekToleranceMillis) signal(PlayerInterface, "Seeked", DBusValue.Int64(position * 1000))
        }

        private fun signal(iface: String, name: String, vararg values: DBusValue) =
            send(api.dbus_message_new_signal(MprisPath, iface, name), values.toList())

        private fun reply(call: Pointer, vararg values: DBusValue) {
            if (api.dbus_message_get_no_reply(call) == 0) send(api.dbus_message_new_method_return(call), values.toList())
        }

        private fun refuse(call: Pointer, error: String, text: String) {
            if (api.dbus_message_get_no_reply(call) == 0) send(api.dbus_message_new_error(call, "$ErrorPrefix.$error", text), emptyList())
        }

        private fun send(message: Pointer?, values: List<DBusValue>) {
            message ?: return
            try {
                api.appendArguments(message, values)
                api.dbus_connection_send(connection, message, null)
            } finally {
                api.dbus_message_unref(message)
            }
        }

        private fun handle(message: Pointer) {
            if (api.dbus_message_get_type(message) != MethodCall) return
            val member = api.dbus_message_get_member(message).orEmpty()
            val iface = api.dbus_message_get_interface(message)
            if (iface == PeerInterface && member == "Ping") return reply(message)
            if (iface == IntrospectableInterface && member == "Introspect") {
                return reply(message, DBusValue.Text(introspection(api.dbus_message_get_path(message).orEmpty())))
            }
            if (api.dbus_message_get_path(message) != MprisPath) return refuse(message, "UnknownObject", "No such object")
            when (iface) {
                PropertiesInterface -> properties(message, member)
                RootInterface -> if (member == "Raise" || member == "Quit") reply(message) else unknown(message)
                PlayerInterface, null -> player(message, member)
                else -> unknown(message)
            }
        }

        private fun unknown(message: Pointer) = refuse(message, "UnknownMethod", "No such method")

        private fun properties(message: Pointer, member: String) {
            val arguments = api.basicArguments(message)
            val values = when (arguments.getOrNull(0)) {
                RootInterface -> rootProperties
                PlayerInterface -> media?.let(::playerProperties).orEmpty()
                else -> return refuse(message, "UnknownInterface", "No such interface")
            }
            when (member) {
                "GetAll" -> reply(message, DBusValue.Dictionary(values))
                "Get" -> values[arguments.getOrNull(1)]?.let { reply(message, DBusValue.Variant(it)) }
                    ?: refuse(message, "UnknownProperty", "No such property")
                "Set" -> refuse(message, "PropertyReadOnly", "Properties are read-only")
                else -> unknown(message)
            }
        }

        private fun player(message: Pointer, member: String) {
            when (member) {
                "Play" -> listener.command(DesktopMediaCommand.Play)
                "Pause", "Stop" -> listener.command(DesktopMediaCommand.Pause)
                "PlayPause" -> listener.command(DesktopMediaCommand.TogglePlayPause)
                "Next" -> listener.command(DesktopMediaCommand.NextTrack)
                "Previous" -> listener.command(DesktopMediaCommand.PreviousTrack)
                "Seek" -> {
                    val offset = api.basicArguments(message).getOrNull(0) as? Long
                        ?: return refuse(message, "InvalidArgs", "Expected an offset")
                    listener.seekBy(offset / 1000)
                }
                "SetPosition" -> {
                    val arguments = api.basicArguments(message)
                    val track = arguments.getOrNull(0) as? String
                    val position = (arguments.getOrNull(1) as? Long)?.div(1000)
                        ?: return refuse(message, "InvalidArgs", "Expected a track and a position")
                    val current = media
                    if (current != null && track == trackPath(current) && position in 0..(current.durationMillis ?: -1L)) {
                        listener.command(DesktopMediaCommand.ChangePosition, position)
                    }
                }
                "OpenUri" -> return refuse(message, "NotSupported", "Opening an address isn't supported")
                else -> return unknown(message)
            }
            reply(message)
        }

        private fun playerProperties(media: PublishedMedia): Map<String, DBusValue> = mapOf(
            "PlaybackStatus" to DBusValue.Text(if (media.playing) "Playing" else "Paused"),
            "Rate" to DBusValue.Real(media.speed),
            "MinimumRate" to DBusValue.Real(media.speed),
            "MaximumRate" to DBusValue.Real(media.speed),
            "Metadata" to DBusValue.Dictionary(metadata(media)),
            "Position" to DBusValue.Int64(media.positionMillis(nowMillis()) * 1000),
            "CanGoNext" to DBusValue.Flag(DesktopMediaCommand.NextTrack in media.commands),
            "CanGoPrevious" to DBusValue.Flag(DesktopMediaCommand.PreviousTrack in media.commands),
            "CanPlay" to DBusValue.Flag(DesktopMediaCommand.Play in media.commands),
            "CanPause" to DBusValue.Flag(DesktopMediaCommand.Pause in media.commands),
            "CanSeek" to DBusValue.Flag(DesktopMediaCommand.ChangePosition in media.commands),
            "CanControl" to DBusValue.Flag(true),
        )

        private fun metadata(media: PublishedMedia): Map<String, DBusValue> = buildMap {
            put("mpris:trackid", DBusValue.ObjectPath(trackPath(media)))
            put("xesam:title", DBusValue.Text(media.info.title))
            media.info.artist?.takeIf { it.isNotBlank() }?.let { put("xesam:artist", DBusValue.TextList(listOf(it))) }
            media.info.album?.takeIf { it.isNotBlank() }?.let { put("xesam:album", DBusValue.Text(it)) }
            media.durationMillis?.let { put("mpris:length", DBusValue.Int64(it * 1000)) }
            artworkUri?.let { put("mpris:artUrl", DBusValue.Text(it)) }
        }
    }

    private companion object {
        const val BusName = "org.mpris.MediaPlayer2.viptv"
        const val RootInterface = "org.mpris.MediaPlayer2"
        const val PlayerInterface = "org.mpris.MediaPlayer2.Player"
        const val PropertiesInterface = "org.freedesktop.DBus.Properties"
        const val IntrospectableInterface = "org.freedesktop.DBus.Introspectable"
        const val PeerInterface = "org.freedesktop.DBus.Peer"
        const val ErrorPrefix = "org.freedesktop.DBus.Error"
        const val MethodCall = 1
        const val DoNotQueue = 4
        const val PrimaryOwner = 1
        const val PollIn = 1
        const val PollOut = 4
        const val Interrupted = 4
        const val SeekToleranceMillis = 1_000L

        val rootProperties = mapOf(
            "Identity" to DBusValue.Text("VIPTV"),
            "DesktopEntry" to DBusValue.Text("viptv-experiment-VIPTV"),
            "CanRaise" to DBusValue.Flag(false),
            "CanQuit" to DBusValue.Flag(false),
            "HasTrackList" to DBusValue.Flag(false),
            "SupportedUriSchemes" to DBusValue.TextList(emptyList()),
            "SupportedMimeTypes" to DBusValue.TextList(emptyList()),
        )

        fun trackPath(media: PublishedMedia) = "/org/viptv/app/track/${media.track}"
    }
}

private fun mprisArtworkDirectory(): Path =
    System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }?.let(Path::of)?.takeIf { Files.isDirectory(it) && Files.isWritable(it) }
        ?: Path.of(System.getProperty("java.io.tmpdir"))

private fun introspection(path: String): String {
    if (path == MprisPath) return IntrospectionXml
    val parent = path.trimEnd('/') + "/"
    val child = MprisPath.takeIf { it.startsWith(parent) }?.removePrefix(parent)?.substringBefore('/')
    return "<node>${child?.let { "<node name=\"$it\"/>" }.orEmpty()}</node>"
}

private fun properties(vararg entries: Pair<String, String>) =
    entries.joinToString("") { (name, type) -> "<property name=\"$name\" type=\"$type\" access=\"read\"/>" }

private fun methods(vararg names: String) = names.joinToString("") { "<method name=\"$it\"/>" }

private val IntrospectionXml = buildString {
    append("<node><interface name=\"org.freedesktop.DBus.Introspectable\">")
    append("<method name=\"Introspect\"><arg name=\"xml_data\" type=\"s\" direction=\"out\"/></method></interface>")
    append("<interface name=\"org.freedesktop.DBus.Peer\"><method name=\"Ping\"/></interface>")
    append("<interface name=\"org.freedesktop.DBus.Properties\">")
    append("<method name=\"Get\"><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"v\" direction=\"out\"/></method>")
    append("<method name=\"GetAll\"><arg type=\"s\" direction=\"in\"/><arg type=\"a{sv}\" direction=\"out\"/></method>")
    append("<method name=\"Set\"><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"v\" direction=\"in\"/></method>")
    append("<signal name=\"PropertiesChanged\"><arg type=\"s\"/><arg type=\"a{sv}\"/><arg type=\"as\"/></signal></interface>")
    append("<interface name=\"org.mpris.MediaPlayer2\">").append(methods("Raise", "Quit"))
    append(properties("Identity" to "s", "DesktopEntry" to "s", "CanRaise" to "b", "CanQuit" to "b", "HasTrackList" to "b",
        "SupportedUriSchemes" to "as", "SupportedMimeTypes" to "as")).append("</interface>")
    append("<interface name=\"org.mpris.MediaPlayer2.Player\">")
    append(methods("Play", "Pause", "PlayPause", "Stop", "Next", "Previous"))
    append("<method name=\"Seek\"><arg name=\"Offset\" type=\"x\" direction=\"in\"/></method>")
    append("<method name=\"SetPosition\"><arg name=\"TrackId\" type=\"o\" direction=\"in\"/><arg name=\"Position\" type=\"x\" direction=\"in\"/></method>")
    append("<method name=\"OpenUri\"><arg name=\"Uri\" type=\"s\" direction=\"in\"/></method>")
    append("<signal name=\"Seeked\"><arg name=\"Position\" type=\"x\"/></signal>")
    append(properties("PlaybackStatus" to "s", "Rate" to "d", "MinimumRate" to "d", "MaximumRate" to "d", "Metadata" to "a{sv}",
        "Position" to "x", "CanGoNext" to "b", "CanGoPrevious" to "b", "CanPlay" to "b", "CanPause" to "b", "CanSeek" to "b",
        "CanControl" to "b")).append("</interface></node>")
}
