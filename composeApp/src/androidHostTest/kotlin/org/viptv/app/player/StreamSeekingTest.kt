package org.viptv.app.player

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.viptv.app.RecordedList
import org.viptv.app.downloads.ReadLimit

@UnstableApi
class StreamSeekingTest : SeekingTest() {
    private val workers = Executors.newCachedThreadPool()
    private val asked = RecordedList<String>()
    @Volatile private var ranges = true
    @Volatile private var refusals = 0
    @Volatile private var gate: CountDownLatch? = null
    private var server: HttpServer? = null

    @After fun stop() { gate?.countDown(); server?.stop(0); workers.shutdownNow() }

    @Test fun aStreamWithoutAnIndexStartsAtItsPlaceAndSeeks() = streams(film(Index.None, filled = true)) {
        assertEquals(60_000, player.currentPosition)
        seeks(119_000)
        seeks(10_000)
        seeks(0)
        assertTrue(lines.snapshot().any { it.startsWith("stream_seeking=NoListedCues") }, "${lines.snapshot()}")
        assertTrue(lines.snapshot().any { it.startsWith("container=video/x-matroska seekable=true") }, "${lines.snapshot()}")
    }

    @Test fun anIndexTheHeaderDoesNotListSeeksToo() = streams(film(Index.Unlisted, filled = true)) {
        assertEquals(60_000, player.currentPosition)
        seeks(119_000)
        seeks(10_000)
    }

    @Test fun aStreamWithAnIndexIsNeverLookedThrough() = streams(film(Index.Listed, filled = true)) {
        assertEquals(60_000, player.currentPosition)
        seeks(10_000)
        assertTrue(lines.snapshot().none { it.startsWith("stream_") }, "${lines.snapshot()}")
    }

    @Test fun aServerWithoutRangesPlaysOnAndKeepsThePlace() {
        ranges = false
        streams(film(Index.None, filled = true)) {
            assertEquals(0, player.currentPosition)
            input.place.sought(90_000, chosen = true)
            asks(PlayerCommand.Seek(90_000))
            assertEquals(0, player.currentPosition)
            assertTrue(PlayerFact.ControlFailed(PlaybackControl.Seek) in facts.snapshot())
            assertEquals(60_000, input.place.toReopen(PlayerFact.Progress(500, null)))
        }
    }

    @Test fun aRefusedReadDuringASeekIsTriedAgain() = streams(film(Index.None, filled = true)) {
        refusals = 1
        seeks(10_000)
        assertEquals(0, refusals)
    }

    @Test fun aNewSeekReplacesTheOneStillLookingForItsPlace() = streams(film(Index.None, filled = true)) {
        val slow = CountDownLatch(1)
        gate = slow
        val before = asked.size
        asks(PlayerCommand.Seek(119_000))
        assertEquals(119_000, player.currentPosition)
        idleUntil { asked.size > before }
        asks(PlayerCommand.Seek(10_000))
        slow.countDown()
        lands(10_000)
    }

    @Test fun aLookupLoadsEveryBlockOnceUpToItsLimit() {
        val media = ByteArray((5 shl 20) / 2) { (it / 1_000).toByte() }
        val blocks = StreamBlocks(media3HttpDataSourceFactory().createDataSource(), Uri.parse(serve(media)), media.size.toLong(), limit = 3)
        runBlocking {
            assertContentEquals(media.copyOfRange(1_048_000, 1_050_000), blocks.read(1_048_000, 2_000))
            assertContentEquals(media.copyOfRange(10, 500_010), blocks.read(10, 500_000))
            assertEquals(listOf("bytes=0-1048575", "bytes=1048576-2097151"), asked.snapshot())
            assertContentEquals(media.copyOfRange(media.size - 5, media.size), blocks.read(media.size - 5L, 100))
            assertEquals("bytes=2097152-2621439", asked.snapshot().last())
        }
        val spent = StreamBlocks(media3HttpDataSourceFactory().createDataSource(), Uri.parse(serve(media)), media.size.toLong(), limit = 1)
        assertFailsWith<ReadLimit> { runBlocking { spent.read(0, 10); spent.read(2_000_000, 10) } }
    }

    private fun streams(content: ByteArray, startMillis: Long = 60_000, check: Playing.() -> Unit) = plays(serve(content), startMillis, check)

    private fun serve(content: ByteArray): String {
        server?.stop(0)
        val started = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            executor = workers
            createContext("/film.mkv") { it.answer(content) }
            start()
        }
        server = started
        return "http://127.0.0.1:${started.address.port}/film.mkv"
    }

    private fun HttpExchange.answer(content: ByteArray) {
        val range = requestHeaders.getFirst("Range").takeIf { ranges }
        range?.let { asked += it }
        gate?.await(20, TimeUnit.SECONDS)
        try {
            if (range != null && refusals > 0) { refusals--; sendResponseHeaders(503, -1); return }
            val (from, to) = range?.substringAfter('=')?.split('-')?.let { it[0].toInt() to (it[1].toIntOrNull() ?: (content.size - 1)) } ?: (0 to content.size - 1)
            responseHeaders.add("Content-Type", "video/x-matroska")
            if (range != null) responseHeaders.add("Content-Range", "bytes $from-$to/${content.size}")
            sendResponseHeaders(if (range != null) 206 else 200, to - from + 1L)
            responseBody.write(content, from, to - from + 1)
        } catch (_: IOException) { } finally { close() }
    }
}
