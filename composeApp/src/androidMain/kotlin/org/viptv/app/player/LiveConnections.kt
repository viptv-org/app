package org.viptv.app.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.CRC32
import org.viptv.app.state.LIVE_PLAYED_ON_MILLIS

@UnstableApi
internal class LiveConnections(private val base: DataSource.Factory, private val lastPicture: LastLivePicture, private val stats: PlaybackStats,
    private val note: (String) -> Unit) {
    private val window = Timeline.Window()
    private var last: Long? = null
    private var ended: Long? = null
    private var turnedDown = false
    @Volatile var repeats = false
        private set
    private var newest: LiveConnection? = null
    private var playing: LiveConnection? = null
    private var left = false
    val sources = DataSource.Factory { OpeningSource(base, this) }

    fun follow(player: ExoPlayer, next: () -> MediaSource) {
        if (player.currentMediaItemIndex > 0) {
            player.removeMediaItems(0, player.currentMediaItemIndex)
            synchronized(this) { playing = null }
        }
        if (player.hasNextMediaItem()) return turnDown(player, player.nextMediaItemIndex)
        if (turnedDown || repeats || !player.playWhenReady || player.playbackState != Player.STATE_READY) return
        // Media3 only knows the length of a plain live stream once its connection has ended.
        val length = player.duration
        if (length == C.TIME_UNSET || length < LIVE_PLAYED_ON_MILLIS || player.statesItsEnd(player.currentMediaItemIndex, window)) return
        val left = length - player.currentPosition
        if (left > NEXT_CONNECTION_MS) return
        note("live_connection_ended_ms=$length live_left_ms=$left")
        synchronized(this) { ended = last; playing = newest }
        player.addMediaSource(next())
    }

    @Synchronized fun leave(player: ExoPlayer) {
        left = true
        val current = playing?.takeIf { player.currentMediaItemIndex == 0 }
        val inHand = when {
            player.statesItsEnd(player.currentMediaItemIndex, window) -> 0
            current != null && player.hasNextMediaItem() -> player.duration - player.currentPosition
            else -> player.totalBufferedDuration
        }
        (current ?: newest)?.let { remember(it, inHand.coerceAtLeast(0)) }
    }

    fun gateFor(connection: LiveConnection): LiveGate? = if (lastPicture.ticks == null) null else
        LiveGate(lastPicture, connection.times, SystemClock::elapsedRealtime) { decided(connection, it) }.also { connection.gate = it }

    @Synchronized private fun decided(connection: LiveConnection, join: LiveJoin) {
        connection.join = join
        stats.liveJoined(join)
        if (join.action != LiveJoinAction.OnlyOld && join.action != LiveJoinAction.TooLate) { passes(connection); lastPicture.playsAsItComes = false }
    }

    @Synchronized fun passes(connection: LiveConnection) {
        connection.passes = true
        newest = connection
    }

    @Synchronized fun over(connection: LiveConnection, how: String) {
        note(connection.summary(how, SystemClock.elapsedRealtime()))
        if (!left && !connection.statesItsLength && (connection.passes || connection.gate == null)) remember(connection, inHandMillis = 0)
    }

    private fun remember(connection: LiveConnection, inHandMillis: Long) {
        val track = connection.times.track
        lastPicture.set((track.newest ?: return) - inHandMillis * TICKS_PER_MILLI, SystemClock.elapsedRealtime(), track.pictures, track.kept())
    }

    // Media3 opens a connection that failed again, except when its media can't be read.
    fun onlyOldSeconds(): IOException = if (repeats) ParserException.createForMalformedContainer("The same seconds again", null) else IOException("Only old seconds")

    private fun turnDown(player: ExoPlayer, next: Int) {
        val statesItsEnd = player.statesItsEnd(next, window)
        if (!repeats && !statesItsEnd) return
        // Near its end the player already reads the next item, and removing that one opens the current one from its start again.
        if (player.duration - player.currentPosition < READS_AHEAD_MS) return
        note("live_next_turned_down repeats=$repeats states_its_end=$statesItsEnd")
        turnedDown = true
        player.removeMediaItem(next)
    }

    @Synchronized fun opened(print: Long) {
        // Media3 opens a broken connection again by itself, and that one may start with the same data on a healthy channel.
        repeats = print == ended
        last = print
    }
}

@UnstableApi
internal fun Player.statesItsEnd(item: Int, window: Timeline.Window): Boolean = !currentTimeline.isEmpty &&
    currentTimeline.getWindow(item, window).let { !it.isPlaceholder && !it.isDynamic && !it.isLive }

internal class LiveConnection(private val openedAt: Long) {
    val times = TransportTimes()
    var bytes = 0L
    var statesItsLength = false
    var gate: LiveGate? = null
    @Volatile var passes = false
    var join: LiveJoin? = null

    fun summary(how: String, now: Long): String = "live_connection end=$how open_ms=${now - openedAt} media_ms=${times.mediaMillis} bytes=$bytes" +
        " first_s=${times.first.seconds()} last_s=${times.newest.seconds()}" + join?.let {
            " start_s=${it.startMillis?.let { start -> (start * TICKS_PER_MILLI).seconds() }} did=${it.action.word} dropped_ms=${it.droppedMillis}" +
                " missing_ms=${it.missingMillis} clock_restarted=${it.clockRestarted}"
        }.orEmpty()

    private fun Long?.seconds() = this?.let { String.format(Locale.ROOT, "%.3f", it / (TICKS_PER_MILLI * 1_000.0)) }
}

@UnstableApi
private class OpeningSource(private val base: DataSource.Factory, private val connections: LiveConnections) : DataSource {
    private var source = base.createDataSource()
    private val listeners = ArrayList<TransferListener>()
    private val print = CRC32()
    private var missing = 0
    private var connection: LiveConnection? = null
    private val packets = TransportPackets()
    private var gate: LiveGate? = null
    private var finished = false
    private var rest = ByteArray(0)
    private var raw = ByteArray(0)
    private var reader: ExecutorService? = null
    private var reading: Future<Int>? = null
    private var heldSince = 0L

    override fun open(dataSpec: DataSpec): Long {
        print.reset()
        missing = if (dataSpec.position == 0L) OPENING_BYTES else 0
        finished = false
        rest = ByteArray(0)
        raw = ByteArray(OPENING_BYTES)
        packets.forget()
        heldSince = 0
        gate = null
        val connection = LiveConnection(SystemClock.elapsedRealtime()).also { connection = it }
        val length = ending { source.open(dataSpec) }
        connection.statesItsLength = length != C.LENGTH_UNSET.toLong()
        if (!connection.statesItsLength) gate = connections.gateFor(connection)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            val gate = gate ?: break
            val count = gate.give(buffer, offset, length)
            if (count > 0) return count
            if (finished) return C.RESULT_END_OF_INPUT
            if (gate.open) {
                this.gate = null
                rest = packets.begun()
                break
            }
            pass(gate)
        }
        if (rest.isNotEmpty()) {
            val count = minOf(length, rest.size)
            rest.copyInto(buffer, offset, 0, count)
            rest = rest.copyOfRange(count, rest.size)
            return count
        }
        // A source takes one read at a time, and the one begun while seconds were held back may still be running.
        reading?.let { begun ->
            val count = ending { result(begun) }
            if (count == C.RESULT_END_OF_INPUT) { over("eof"); return count }
            received(raw, 0, count)
            rest = raw.copyOf(count)
            return read(buffer, offset, length)
        }
        val count = ending { source.read(buffer, offset, length) }
        if (count == C.RESULT_END_OF_INPUT) over("eof") else received(buffer, offset, count)
        return count
    }

    private fun pass(gate: LiveGate) {
        when (val count = ending { arrives(gate) }) {
            null -> gate.giveUp()
            C.RESULT_END_OF_INPUT -> {
                val skipped = gate.skips
                gate.ends()
                over("eof")
                if (skipped) throw connections.onlyOldSeconds()
                gate.adds(packets.begun())
                finished = true
            }
            else -> received(raw, 0, count)
        }
        if (gate.tooLate()) { over("too_late"); throw IOException("Only old seconds so far") }
    }

    // While seconds are held back, a server that goes quiet must not keep them from the player.
    private fun arrives(gate: LiveGate): Int? {
        if (!gate.holds && reading == null) return source.read(raw, 0, raw.size)
        if (gate.holds && heldSince == 0L) heldSince = System.nanoTime()
        val from = source
        val into = raw
        val waits = reading ?: (reader ?: Executors.newSingleThreadExecutor().also { reader = it }).submit<Int> { from.read(into, 0, into.size) }.also { reading = it }
        return try {
            result(waits, if (gate.holds) LONGEST_MATCH_MS * 1_000_000 - (System.nanoTime() - heldSince) else null)
        } catch (_: TimeoutException) {
            null
        }
    }

    private fun result(read: Future<Int>, nanos: Long? = null): Int = try {
        val count = if (nanos == null) read.get() else read.get(nanos, TimeUnit.NANOSECONDS)
        reading = null
        count
    } catch (error: ExecutionException) {
        reading = null
        throw error.cause as? IOException ?: IOException(error.cause)
    } catch (_: InterruptedException) {
        throw InterruptedIOException()
    }

    override fun close() {
        over("closed")
        gate = null
        val reader = reader
        this.reader = null
        // Media3 may open this source again at once, and the one that is still reading can't be opened or closed yet.
        if (reader != null && reading?.isDone == false) {
            val left = source
            reader.execute { runCatching { left.close() } }
            source = base.createDataSource().also { listeners.forEach(it::addTransferListener) }
        } else source.close()
        reading = null
        reader?.shutdown()
    }

    private fun received(buffer: ByteArray, offset: Int, count: Int) {
        val connection = connection ?: return
        if (connection.bytes == 0L && !isTransportStream(buffer, offset, count)) gate?.let {
            gate = null
            connection.gate = null
            rest = buffer.copyOfRange(offset, offset + count)
        }
        connection.bytes += count
        if (missing > 0) {
            val used = minOf(count, missing)
            print.update(buffer, offset, used)
            missing -= used
            if (missing == 0) connections.opened(print.value)
        }
        packets.read(buffer, offset, count) { packet -> connection.times.seen(packet); gate?.take(packet) }
        if (gate == null && !connection.passes && !connection.statesItsLength && connection.times.settled) connections.passes(connection)
    }

    private fun over(how: String) {
        val ended = connection ?: return
        connection = null
        connections.over(ended, how)
    }

    private inline fun <T> ending(step: () -> T): T = try { step() } catch (error: IOException) { over(error.ending()); throw error }

    private fun IOException.ending(): String = when (val cause = generateSequence<Throwable>(this) { it.cause }.last()) {
        is HttpDataSource.InvalidResponseCodeException -> "http_${cause.responseCode}"
        is SocketTimeoutException -> "timeout"
        is InterruptedIOException -> "closed"
        else -> cause.javaClass.simpleName
    }

    override fun addTransferListener(transferListener: TransferListener) { listeners += transferListener; source.addTransferListener(transferListener) }
    override fun getUri(): Uri? = source.uri
    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
}

private const val OPENING_BYTES = 64 * 1024
private const val NEXT_CONNECTION_MS = 10_000L
private const val READS_AHEAD_MS = 3_000L
private const val LONGEST_MATCH_MS = 4_000L
