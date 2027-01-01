package org.viptv.app.player

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import java.util.zip.CRC32
import org.viptv.app.state.LIVE_PLAYED_ON_MILLIS

@UnstableApi
internal class LiveConnections(private val base: DataSource.Factory, private val note: (String) -> Unit) {
    private val window = Timeline.Window()
    private var last: Long? = null
    private var ended: Long? = null
    private var turnedDown = false
    @Volatile var repeats = false
        private set
    val sources = DataSource.Factory { OpeningSource(base.createDataSource(), ::opened) }

    fun follow(player: ExoPlayer, next: () -> MediaSource) {
        if (player.currentMediaItemIndex > 0) player.removeMediaItems(0, player.currentMediaItemIndex)
        if (player.hasNextMediaItem()) return turnDown(player, player.nextMediaItemIndex)
        if (turnedDown || repeats || !player.playWhenReady || player.playbackState != Player.STATE_READY) return
        // Media3 only knows the length of a plain live stream once its connection has ended.
        val length = player.duration
        if (length == C.TIME_UNSET || length < LIVE_PLAYED_ON_MILLIS || player.statesItsEnd(player.currentMediaItemIndex, window)) return
        val left = length - player.currentPosition
        if (left > NEXT_CONNECTION_MS) return
        note("live_connection_ended_ms=$length live_left_ms=$left")
        synchronized(this) { ended = last }
        player.addMediaSource(next())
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
private class OpeningSource(private val source: DataSource, private val opened: (Long) -> Unit) : DataSource by source {
    private val print = CRC32()
    private var missing = 0

    override fun open(dataSpec: DataSpec): Long {
        print.reset()
        missing = if (dataSpec.position == 0L) OPENING_BYTES else 0
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = source.read(buffer, offset, length)
        if (missing > 0 && count > 0) {
            val used = minOf(count, missing)
            print.update(buffer, offset, used)
            missing -= used
            if (missing == 0) opened(print.value)
        }
        return count
    }

    override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
}

private const val OPENING_BYTES = 64 * 1024
private const val NEXT_CONNECTION_MS = 10_000L
private const val READS_AHEAD_MS = 3_000L
