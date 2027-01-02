package org.viptv.app.player

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Locale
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
    val sources = DataSource.Factory { OpeningSource(base.createDataSource(), ::opened, ::joined, ::over) }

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
        val ticks = (current ?: newest)?.times?.newest ?: return
        lastPicture.set(ticks - inHand.coerceAtLeast(0) * TICKS_PER_MILLI, SystemClock.elapsedRealtime())
    }

    @Synchronized private fun joined(connection: LiveConnection) {
        newest = connection
        connection.join = lastPicture.join(connection.times.first ?: return, SystemClock.elapsedRealtime())?.also(stats::liveJoined)
    }

    @Synchronized private fun over(connection: LiveConnection, how: String) {
        note(connection.summary(how, SystemClock.elapsedRealtime()))
        if (!left && !connection.statesItsLength) connection.times.newest?.let { lastPicture.set(it, SystemClock.elapsedRealtime()) }
    }

    private fun turnDown(player: ExoPlayer, next: Int) {
        val statesItsEnd = player.statesItsEnd(next, window)
        if (!repeats && !statesItsEnd) return
        // Near its end the player already reads the next item, and removing that one opens the current one from its start again.
        if (player.duration - player.currentPosition < READS_AHEAD_MS) return
        note("live_next_turned_down repeats=$repeats states_its_end=$statesItsEnd")
        turnedDown = true
        player.removeMediaItem(next)
    }

    @Synchronized private fun opened(print: Long) {
        // Media3 opens a broken connection again by itself, and that one may start with the same data on a healthy channel.
        repeats = print == ended
        last = print
    }
}

@UnstableApi
internal fun Player.statesItsEnd(item: Int, window: Timeline.Window): Boolean = !currentTimeline.isEmpty &&
    currentTimeline.getWindow(item, window).let { !it.isPlaceholder && !it.isDynamic && !it.isLive }

@UnstableApi
private class LiveConnection(private val openedAt: Long) {
    val times = TransportTimes()
    var bytes = 0L
    var statesItsLength = false
    var joined = false
    var join: LiveJoin? = null

    fun summary(how: String, now: Long): String = "live_connection end=$how open_ms=${now - openedAt} media_ms=${times.mediaMillis} bytes=$bytes" +
        " first_s=${times.first.seconds()} last_s=${times.newest.seconds()}" + join?.let {
            " start_s=${it.startMillis?.let { start -> (start * TICKS_PER_MILLI).seconds() }} did=${it.action} dropped_ms=${it.droppedMillis} clock_restarted=${it.clockRestarted}"
        }.orEmpty()

    private fun Long?.seconds() = this?.let { String.format(Locale.ROOT, "%.3f", it / (TICKS_PER_MILLI * 1_000.0)) }
}

@UnstableApi
private class OpeningSource(private val source: DataSource, private val opened: (Long) -> Unit, private val joined: (LiveConnection) -> Unit,
    private val over: (LiveConnection, String) -> Unit) : DataSource by source {
    private val print = CRC32()
    private var missing = 0
    private var connection: LiveConnection? = null

    override fun open(dataSpec: DataSpec): Long {
        print.reset()
        missing = if (dataSpec.position == 0L) OPENING_BYTES else 0
        val connection = LiveConnection(SystemClock.elapsedRealtime()).also { connection = it }
        return ending { source.open(dataSpec) }.also { connection.statesItsLength = it != C.LENGTH_UNSET.toLong() }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = ending { source.read(buffer, offset, length) }
        if (count == C.RESULT_END_OF_INPUT) over("eof") else connection?.received(buffer, offset, count)
        if (missing > 0 && count > 0) {
            val used = minOf(count, missing)
            print.update(buffer, offset, used)
            missing -= used
            if (missing == 0) opened(print.value)
        }
        return count
    }

    override fun close() {
        over("closed")
        source.close()
    }

    private fun LiveConnection.received(buffer: ByteArray, offset: Int, count: Int) {
        bytes += count
        times.read(buffer, offset, count)
        if (!joined && !statesItsLength && times.settled) { joined = true; joined(this) }
    }

    private fun over(how: String) {
        val ended = connection ?: return
        connection = null
        if (!ended.joined && !ended.statesItsLength && ended.times.first != null) joined(ended)
        over(ended, how)
    }

    private inline fun <T> ending(step: () -> T): T = try { step() } catch (error: IOException) { over(error.ending()); throw error }

    private fun IOException.ending(): String = when (val cause = generateSequence<Throwable>(this) { it.cause }.last()) {
        is HttpDataSource.InvalidResponseCodeException -> "http_${cause.responseCode}"
        is SocketTimeoutException -> "timeout"
        is InterruptedIOException -> "closed"
        else -> cause.javaClass.simpleName
    }

    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
}

private const val OPENING_BYTES = 64 * 1024
private const val NEXT_CONNECTION_MS = 10_000L
private const val READS_AHEAD_MS = 3_000L
