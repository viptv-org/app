package org.viptv.app.player

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.CallbackThreadInitializer
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicReference

internal const val SmtcTimelineRefreshMillis = 5_000L

private const val TicksPerMilli = 10_000L

internal enum class SmtcButton(val rawValue: Int, val enabledSlot: Int?, val command: DesktopMediaCommand) {
    Play(0, 13, DesktopMediaCommand.Play),
    Pause(1, 17, DesktopMediaCommand.Pause),
    Stop(2, null, DesktopMediaCommand.Pause),
    FastForward(4, 21, DesktopMediaCommand.SeekForward),
    Rewind(5, 23, DesktopMediaCommand.SeekBackward),
    Next(6, 27, DesktopMediaCommand.NextTrack),
    Previous(7, 25, DesktopMediaCommand.PreviousTrack);

    companion object {
        fun command(rawValue: Int): DesktopMediaCommand? = entries.firstOrNull { it.rawValue == rawValue }?.command
    }
}

internal fun smtcSubtitle(info: DesktopNowPlayingInfo): String =
    listOfNotNull(info.artist, info.album).filter { it.isNotBlank() }.joinToString(" · ")

internal class SmtcControls(
    private val listener: SystemMediaListener,
    private val window: Long,
    private val nowMillis: () -> Long = ::mediaClockMillis,
) : SystemMediaControls {
    private val pending = AtomicReference<PublishedMedia?>()
    private val wake = Semaphore(0)
    @Volatile private var closing = false

    init {
        Thread({ run() }, "viptv-smtc").apply { isDaemon = true }.start()
    }

    override fun publish(media: PublishedMedia) {
        pending.set(media)
        wake.release()
    }

    override fun close() {
        closing = true
        wake.release()
    }

    private fun run() {
        systemMediaTurn.acquireUninterruptibly()
        try {
            if (!closing) WindowsRuntime.apartment(::serve)
        } catch (failure: Throwable) {
            reportMediaFailure(failure)
        } finally {
            systemMediaTurn.release()
            listener.lost()
        }
    }

    private fun serve() = SmtcTransport(window).use { transport ->
        SmtcEvents.listener = listener
        try {
            var shown: PublishedMedia? = null
            while (!closing) {
                pending.getAndSet(null)?.let { media ->
                    transport.show(media, shown, nowMillis())
                    if (shown == null) listener.opened()
                    shown = media
                }
                wake.acquireUninterruptibly()
                wake.drainPermits()
            }
        } finally {
            SmtcEvents.listener = null
        }
    }
}

private class SmtcTransport(window: Long) : AutoCloseable {
    private val undo = ArrayDeque<() -> Unit>()
    private val transport: ComObject
    private val transport2: ComObject
    private val display: ComObject
    private val timeline: ComObject
    private var positionHandler: Long? = null

    init {
        try {
            transport = WindowsRuntime.factory("Windows.Media.SystemMediaTransportControls", InteropId).use {
                hold(WindowsRuntime.interopFor(it, 6, window, TransportId))
            }
            transport2 = hold(transport.query(Transport2Id))
            display = hold(transport.get(8))
            timeline = WindowsRuntime.activate("Windows.Media.SystemMediaTransportControlsTimelineProperties").use {
                hold(it.query(TimelineId))
            }
            undo.addLast { transport.put(11, false) }
            undo.addLast { display.call(16); display.call(17) }
            val button = LongByReference().also { transport.call(32, SmtcEvents.button.pointer, it) }.value
            undo.addLast { transport.call(33, button) }
            undo.addLast { offerPosition(false) }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun hold(item: ComObject) = item.also { undo.addLast(it::close) }

    fun show(media: PublishedMedia, shown: PublishedMedia?, nowMillis: Long) {
        for (button in SmtcButton.entries) button.enabledSlot?.let { transport.put(it, button.command in media.commands) }
        if (shown == null) transport.put(11, true)
        if (shown?.info?.title != media.info.title || shown.track != media.track || shown.artwork !== media.artwork) describe(media)
        transport2.call(11, media.speed)
        transport.call(7, if (media.playing) StatusPlaying else StatusPaused)
        val seekable = DesktopMediaCommand.ChangePosition in media.commands
        offerPosition(seekable)
        val duration = media.durationMillis ?: 0L
        timeline.call(7, 0L)
        timeline.call(9, duration * TicksPerMilli)
        timeline.call(11, 0L)
        timeline.call(13, (if (seekable) duration else 0L) * TicksPerMilli)
        timeline.call(15, (if (duration > 0) media.positionMillis(nowMillis) else 0L) * TicksPerMilli)
        transport2.call(12, timeline.pointer)
    }

    // Windows offers a position control for as long as a handler is registered.
    private fun offerPosition(offered: Boolean) {
        val registered = positionHandler
        if (offered && registered == null) {
            positionHandler = LongByReference().also { transport2.call(13, SmtcEvents.position.pointer, it) }.value
        } else if (!offered && registered != null) {
            positionHandler = null
            transport2.call(14, registered)
        }
    }

    private fun describe(media: PublishedMedia) {
        display.call(16)
        display.call(7, TypeVideo)
        display.get(13).use { video ->
            video.put(7, media.info.title)
            video.put(9, smtcSubtitle(media.info))
        }
        media.artwork?.let(::mediaArtworkPng)?.let { runCatching { showPicture(it) }.onFailure(::reportMediaFailure) }
        display.call(17)
    }

    private fun showPicture(png: ByteArray) = WindowsRuntime.randomAccessStream(png).use { stream ->
        WindowsRuntime.factory("Windows.Storage.Streams.RandomAccessStreamReference", StreamReferenceId).use { factory ->
            factory.get(8, stream.pointer).use { display.call(11, it.pointer) }
        }
    }

    override fun close() {
        while (undo.isNotEmpty()) runCatching { undo.removeLast()() }
    }

    private companion object {
        const val InteropId = "ddb0472d-c911-4a1f-86d9-dc3d71a95f5a"
        const val TransportId = "99fa3ff4-1742-42a6-902e-087d41f965ec"
        const val Transport2Id = "ea98d2f6-7f3c-4af2-a586-72889808efb1"
        const val TimelineId = "5125316a-c3a2-475b-8507-93534dc88f15"
        const val StreamReferenceId = "857309dc-3fbf-4e7d-986f-ef3b1a07a964"
        const val StatusPlaying = 3
        const val StatusPaused = 4
        const val TypeVideo = 2
    }
}

// Windows can still call a handler after it is removed, so both live as long as the process.
private object SmtcEvents {
    @Volatile var listener: SystemMediaListener? = null

    val button = EventHandler("0557e996-7b23-5bae-aa81-ea0d671143a4") { arguments ->
        val pressed = IntByReference().also { arguments.call(6, it) }.value
        SmtcButton.command(pressed)?.let { listener?.command(it) }
    }

    val position = EventHandler("44e34f15-bdc0-50a7-ace4-39e91fb753f1") { arguments ->
        val requested = LongByReference().also { arguments.call(6, it) }.value
        listener?.command(DesktopMediaCommand.ChangePosition, requested / TicksPerMilli)
    }
}

private class EventHandler(id: String, private val received: (ComObject) -> Unit) {
    private fun interface Query : Callback { fun callback(self: Pointer, iid: Pointer, result: Pointer): Int }
    private fun interface Count : Callback { fun callback(self: Pointer): Int }
    private fun interface Invoke : Callback { fun callback(self: Pointer, sender: Pointer?, arguments: Pointer?): Int }

    private val accepted = listOf(UnknownId, AgileId, id).map(::guidBytes)
    private val query = Query { self, iid, result ->
        val known = accepted.any { it.contentEquals(iid.getByteArray(0, 16)) }
        result.setPointer(0, if (known) self else null)
        if (known) 0 else NoInterface
    }
    private val count = Count { 1 }
    private val invoke = Invoke { _, _, arguments ->
        if (arguments != null) try {
            received(ComObject(arguments))
        } catch (failure: Throwable) {
            reportMediaFailure(failure)
        }
        0
    }
    private val table = Memory(4L * Native.POINTER_SIZE)
    private val instance = Memory(Native.POINTER_SIZE.toLong())
    val pointer: Pointer get() = instance

    init {
        listOf(query, count, count, invoke).forEachIndexed { slot, callback ->
            Native.setCallbackThreadInitializer(callback, threads)
            table.setPointer(slot.toLong() * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(callback))
        }
        instance.setPointer(0, table)
    }

    private companion object {
        const val UnknownId = "00000000-0000-0000-c000-000000000046"
        const val AgileId = "94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90"
        const val NoInterface = 0x80004002.toInt()
        val threads = CallbackThreadInitializer(true, false, "viptv-smtc-events")
    }
}
