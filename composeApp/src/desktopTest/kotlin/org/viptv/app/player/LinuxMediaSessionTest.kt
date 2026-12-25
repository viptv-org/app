package org.viptv.app.player

import com.sun.jna.Platform
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.viptv.app.RecordedList
import org.viptv.app.assertHolds
import org.viptv.app.awaitState
import java.io.IOException
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds

private const val Name = "org.mpris.MediaPlayer2.viptv"
private const val MprisObject = "/org/mpris/MediaPlayer2"
private const val Player = "org.mpris.MediaPlayer2.Player"
private const val Properties = "org.freedesktop.DBus.Properties"

class LinuxMediaSessionTest {
    private lateinit var directory: Path
    private lateinit var bus: Bus
    private val sessions = RecordedList<SystemMediaSession>()
    private val calls = RecordedList<String>()
    private val callbacks = DesktopMediaCallbacks(
        play = { calls += "play" },
        pause = { calls += "pause" },
        seekTo = { calls += "seek $it" },
        next = { calls += "next" },
        previous = { calls += "previous" },
    )

    private class Bus(directory: Path) : AutoCloseable {
        private val config = Files.writeString(Files.createTempFile(directory, "bus", ".conf"), """
            <!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN" "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
            <busconfig><type>session</type><listen>unix:dir=$directory</listen>
            <policy context="default"><allow send_destination="*" eavesdrop="true"/><allow eavesdrop="true"/><allow own="*"/></policy></busconfig>
        """.trimIndent())
        private val daemon = ProcessBuilder("dbus-daemon", "--config-file=$config", "--nofork", "--nopidfile", "--print-address=1")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val address: String = daemon.inputReader(Charsets.UTF_8).readLine()
        private var monitor: Process? = null
        private var reader: Thread? = null
        @Volatile private var closingMonitor = false
        val traffic = RecordedList<String>()

        fun send(vararg arguments: String): String {
            val process = ProcessBuilder("dbus-send", "--bus=$address", "--print-reply=literal", "--reply-timeout=5000", *arguments)
                .redirectErrorStream(true).start()
            val output = process.inputReader(Charsets.UTF_8).readText()
            check(process.waitFor(10, TimeUnit.SECONDS)) { "dbus-send did not finish" }
            return output.trim()
        }

        fun player(member: String, vararg arguments: String, name: String = Name) =
            send("--dest=$name", MprisObject, "$Player.$member", *arguments)

        fun property(property: String, iface: String = Player, name: String = Name) =
            send("--dest=$name", MprisObject, "$Properties.Get", "string:$iface", "string:$property")

        fun properties(iface: String = Player) = send("--dest=$Name", MprisObject, "$Properties.GetAll", "string:$iface")

        fun names() = send("--dest=org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus.ListNames")
            .split(Regex("\\s+")).filter { it.startsWith(Name) }

        suspend fun watch() {
            val started = ProcessBuilder("dbus-monitor", "--address", address).redirectErrorStream(true).start()
            monitor = started
            closingMonitor = false
            reader = thread(isDaemon = true, name = "viptv-mpris-monitor") {
                try {
                    started.inputReader(Charsets.UTF_8).forEachLine { traffic += it }
                } catch (failure: IOException) {
                    if (!closingMonitor) throw failure
                }
            }
            awaitState(what = "the bus monitor") {
                names()
                traffic.any { "member=ListNames" in it }
            }
        }

        fun signals(member: String) = traffic.snapshot().count { it.startsWith("signal") && "member=$member" in it && MprisObject in it }

        fun kill() { daemon.destroyForcibly().waitFor() }

        override fun close() {
            closingMonitor = true
            monitor?.destroyForcibly()?.waitFor()
            reader?.join()
            monitor = null
            reader = null
            kill()
        }
    }

    @BeforeTest fun start() {
        assumeTrue("MPRIS exists only on Linux", Platform.isLinux())
        directory = Files.createTempDirectory("viptv-mpris-")
        bus = Bus(directory)
    }

    @AfterTest fun stop() {
        if (!::bus.isInitialized) return
        sessions.forEach { it.release() }
        bus.close()
        directory.toFile().deleteRecursively()
    }

    private fun session(address: () -> String? = { bus.address }) =
        SystemMediaSession { MprisControls(it, address, directory) }.also { sessions += it }

    private suspend fun playing(state: MediaSessionState): SystemMediaSession = session().also { session ->
        session.update(state, callbacks)
        awaitState(what = "the player on the bus") { session.available.value }
    }

    private fun artworkFiles() = Files.list(directory).use { files -> files.filter { it.fileName.toString().endsWith(".png") }.toList() }

    @Test fun theBusShowsTheEpisodeItsArtworkFileAndPositionButNoAddress() = runBlocking {
        bus.watch()
        val artwork = "https://media.example/poster.webp?token=secret"
        val state = mediaState("Pilot – “één”", "Example Show", "S1 E1", next = true, artwork = artwork)
        val session = playing(state)
        session.setArtwork(state.metadata.artwork.single(), pngImage(20, 30))
        awaitState(what = "the artwork") { "mpris:artUrl" in bus.property("Metadata") }

        val metadata = bus.property("Metadata")
        for (expected in listOf("xesam:title", "Pilot – “één”", "xesam:artist", "Example Show", "xesam:album", "S1 E1", "int64 120000000")) {
            assertContains(metadata, expected)
        }
        val file = artworkFiles().single()
        assertContains(metadata, file.toUri().toString())
        assertTrue(file.toUri().toString().startsWith("file:///"))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        assertContentEquals(mediaArtworkPng(pngImage(20, 30)), Files.readAllBytes(file))

        assertContains(bus.property("PlaybackStatus"), "Playing")
        assertContains(bus.property("CanGoNext"), "true")
        assertContains(bus.property("CanGoPrevious"), "false")
        assertContains(bus.property("CanSeek"), "true")
        assertTrue(Regex("int64 (\\d+)").find(bus.property("Position"))!!.groupValues[1].toLong() in 30_000_000L..120_000_000L)
        assertContains(bus.properties("org.mpris.MediaPlayer2"), "VIPTV")
        bus.properties()
        val traffic = bus.traffic.snapshot().joinToString("\n")
        assertContains(traffic, file.toUri().toString())
        assertFalse("http" in traffic || "secret" in traffic)
    }

    @Test fun everyBusCommandReachesThePlayer() = runBlocking {
        val state = mediaState(artist = "Example Show", album = "S1 E2", next = true, previous = true)
        playing(state)
        val track = Regex("/org/viptv/app/track/\\d+").find(bus.property("Metadata"))!!.value
        val commands = listOf(
            listOf("Play") to "play",
            listOf("Pause") to "pause",
            listOf("PlayPause") to "pause",
            listOf("Stop") to "pause",
            listOf("Next") to "next",
            listOf("Previous") to "previous",
            listOf("Seek", "int64:15000000") to "seek 45000",
            listOf("Seek", "int64:-90000000") to "seek 0",
            listOf("SetPosition", "objpath:$track", "int64:61000000") to "seek 61000",
        )
        for ((command, expected) in commands) {
            calls.clear()
            assertEquals("", bus.player(command.first(), *command.drop(1).toTypedArray()))
            assertEquals(listOf(expected), calls.snapshot(), command.toString())
        }
        calls.clear()
        bus.player("SetPosition", "objpath:/org/viptv/app/track/0", "int64:61000000")
        bus.player("SetPosition", "objpath:$track", "int64:900000000")
        assertContains(bus.player("Seek", "string:soon"), "InvalidArgs")
        assertContains(bus.player("OpenUri", "string:file:///etc/hostname"), "NotSupported")
        assertContains(bus.player("Eject"), "UnknownMethod")
        assertContains(bus.property("Volume"), "UnknownProperty")
        assertEquals(emptyList(), calls.snapshot())
    }

    @Test fun aLiveChannelOffersNoSeekingAndIgnoresIt() = runBlocking {
        playing(mediaState("Channel 1", live = true, next = true))
        assertContains(bus.property("CanSeek"), "false")
        assertContains(bus.property("CanGoPrevious"), "false")
        assertFalse("mpris:length" in bus.property("Metadata"))
        bus.player("Seek", "int64:15000000")
        bus.player("Previous")
        bus.player("Next")
        assertEquals(listOf("next"), calls.snapshot())
    }

    @Test fun closingTheBusWhileItWatchesLeavesNoException() {
        repeat(50) {
            val watching = Bus(directory)
            try {
                runBlocking { watching.watch() }
            } finally {
                watching.close()
            }
        }
    }

    @Test fun onlyRealChangesAreAnnounced() = runBlocking {
        bus.watch()
        val session = playing(mediaState())
        session.update(mediaState(paused = true), callbacks)
        awaitState(what = "the pause announcement") { bus.signals("PropertiesChanged") == 1 }
        assertContains(bus.property("PlaybackStatus"), "Paused")
        assertEquals(1, bus.signals("Seeked"), "a title that starts part-way announces its position")
        session.update(mediaState(paused = true, positionMillis = 90_000), callbacks)
        awaitState(what = "the seek announcement") { bus.signals("Seeked") == 2 }
        assertEquals(1, bus.signals("PropertiesChanged"))
        assertTrue(bus.traffic.snapshot().any { "int64 90000000" in it })
    }

    @Test fun thePlayerLeavesTheBusWithItsArtworkWhenReleased() = runBlocking {
        val state = mediaState(artwork = "https://media.example/poster.webp")
        val session = playing(state)
        session.setArtwork(state.metadata.artwork.single(), pngImage(20, 30))
        awaitState(what = "the artwork file") { artworkFiles().size == 1 }
        assertEquals(listOf(Name), bus.names())
        session.release()
        awaitState(what = "an empty bus") { bus.names().isEmpty() && artworkFiles().isEmpty() }
    }

    @Test fun theNextPlayerTakesOverTheSameName() = runBlocking {
        val first = playing(mediaState())
        val second = session()
        second.update(mediaState(title = "Second film"), callbacks)
        assertHolds(200.milliseconds, "one player at a time") { !second.available.value }
        first.release()
        awaitState(what = "the second player") { second.available.value }
        assertEquals(listOf(Name), bus.names())
        assertContains(bus.property("Metadata"), "Second film")
    }

    @Test fun aSecondCopyOfTheAppGetsItsOwnName() = runBlocking {
        val api = LibDBus.api
        val other = requireNotNull(api.withError { api.dbus_connection_open_private(bus.address, it) })
        try {
            api.dbus_connection_set_exit_on_disconnect(other, 0)
            api.withError { api.dbus_bus_register(other, it) }
            assertEquals(1, api.withError { api.dbus_bus_request_name(other, Name, 0, it) })
            playing(mediaState())
            assertEquals(setOf(Name, "$Name.instance${ProcessHandle.current().pid()}"), bus.names().toSet())
        } finally {
            api.dbus_connection_close(other)
            api.dbus_connection_unref(other)
        }
    }

    @Test fun aBusThatDiesEndsTheServiceAndTheNextPlaybackStillWorks() = runBlocking {
        val session = playing(mediaState())
        bus.kill()
        awaitState(what = "the lost service") { !session.available.value }
        session.update(mediaState(paused = true), callbacks)
        session.update(null, callbacks)
        bus = Bus(directory)
        session.update(mediaState(title = "Second film"), callbacks)
        awaitState(what = "the player on the new bus") { session.available.value }
        assertContains(bus.property("Metadata"), "Second film")
    }

    @Test fun aServiceThatCrashesLeavesNothingBehind() = runBlocking {
        val lost = RecordedList<Unit>()
        val ready = RecordedList<Unit>()
        val controls = MprisControls(object : SystemMediaListener {
            override fun opened() { ready += Unit }
            override fun lost() { lost += Unit }
            override fun command(command: DesktopMediaCommand, positionMillis: Long?) = error("broken")
            override fun seekBy(offsetMillis: Long) = Unit
        }, { bus.address }, directory)
        controls.publish(PublishedMedia(requireNotNull(desktopNowPlayingInfo(mediaState())), true, 1.0,
            setOf(DesktopMediaCommand.Pause), 1, pngImage(20, 30), 0))
        awaitState { ready.size == 1 }
        assertContains(bus.player("Pause"), "Error")
        awaitState(what = "an empty bus") { bus.names().isEmpty() && artworkFiles().isEmpty() && lost.size == 1 }
        playing(mediaState())
        assertEquals(listOf(Name), bus.names())
    }

    @Test fun withoutABusPlaybackCarriesOnAlone() = runBlocking {
        for (address in listOf(null, "unix:path=/dev/null", "unix:path=$directory/missing", "nonsense")) {
            val session = session { address }
            session.update(mediaState(), callbacks)
            session.update(mediaState(paused = true), callbacks)
            assertHolds(100.milliseconds, "no service on $address") { !session.available.value }
            session.release()
        }
        playing(mediaState())
        assertEquals(listOf(Name), bus.names())
    }

    @Test fun waitingForCommandsUsesNoProcessorTime() = runBlocking {
        playing(mediaState())
        val threads = ManagementFactory.getThreadMXBean()
        fun used() = threads.getThreadInfo(threads.allThreadIds).filterNotNull().filter { it.threadName == "viptv-mpris" }
            .maxOf { threads.getThreadCpuTime(it.threadId) }.nanoseconds
        val before = used()
        assertHolds(1_000.milliseconds, "the player on the bus") { sessions.last().available.value }
        assertTrue(used() - before < 100.milliseconds)
    }

    @Test fun onlyABusThatIsAlreadyThereIsUsed() {
        fun address(vararg variables: Pair<String, String>) = sessionBusAddress(variables.toMap()::get)
        assertEquals("unix:path=/run/bus", address("DBUS_SESSION_BUS_ADDRESS" to "unix:path=/run/bus"))
        assertNull(address("DBUS_SESSION_BUS_ADDRESS" to "autolaunch:"))
        assertNull(address())
        assertNull(address("XDG_RUNTIME_DIR" to directory.toString()))
        Files.createFile(directory.resolve("bus"))
        assertEquals("unix:path=$directory/bus", address("DBUS_SESSION_BUS_ADDRESS" to "", "XDG_RUNTIME_DIR" to directory.toString()))
    }

    @Test fun theObjectTreeLeadsToThePlayer() = runBlocking {
        playing(mediaState())
        fun introspect(path: String) = bus.send("--dest=$Name", path, "org.freedesktop.DBus.Introspectable.Introspect")
        assertContains(introspect("/"), "<node name=\"org\"/>")
        assertContains(introspect("/org/mpris"), "<node name=\"MediaPlayer2\"/>")
        assertContains(introspect(MprisObject), "<interface name=\"$Player\">")
        assertContains(bus.send("--dest=$Name", "/org/elsewhere", "$Player.Pause"), "UnknownObject")
        assertContains(bus.send("--dest=$Name", MprisObject, "$Properties.Set", "string:$Player", "string:Rate", "variant:double:2"), "PropertyReadOnly")
        assertEquals(emptyList(), calls.snapshot())
    }

    @Test fun messagesCarryTheirArgumentsUnchangedAndNeverHandOverAFile() {
        val api = LibDBus.api
        val message = requireNotNull(api.dbus_message_new_method_call("org.example.Service", "/", "org.example.Service", "Call"))
        try {
            assertEquals(emptyList(), api.basicArguments(message))
            api.appendArguments(message, listOf(DBusValue.Text("“één”"), DBusValue.UInt32(4_000_000_000), DBusValue.Int64(-5),
                DBusValue.ObjectPath("/a"), DBusValue.Flag(true), DBusValue.Text("a\u0000b\uD800")))
            assertEquals(listOf("“één”", 4_000_000_000, -5L, "/a", null, "ab?"), api.basicArguments(message))
            assertEquals(-1, api.unixFdArgument(message))
        } finally {
            api.dbus_message_unref(message)
        }
    }
}
