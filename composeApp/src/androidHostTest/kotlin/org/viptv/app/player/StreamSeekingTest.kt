package org.viptv.app.player

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.viptv.app.RecordedList
import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number
import org.viptv.app.downloads.ReadLimit

@UnstableApi
class StreamSeekingTest : SeekingTest() {
    private val workers = Executors.newCachedThreadPool()
    private val asked = RecordedList<String>()
    private val places = RecordedList<Int>()
    private val moves = AtomicInteger()
    @Volatile private var ranges = true
    @Volatile private var refusals = 0
    @Volatile private var refusedFrom = Int.MAX_VALUE
    @Volatile private var refusedOnce: Int? = null
    @Volatile private var brokenOnce: Int? = null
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

    @Test fun aDecoderThatFailsInAStreamWithoutAnIndexStartsAgainAtThePlace() {
        val decoder = FailingDecoder()
        streams(film(Index.None, filled = true)) {
            playsTo(62_000)
            decoder.fails(second = 50)
            asks(PlayerCommand.Seek(50_000))
            playsUntil { restarts().isNotEmpty() }
            assertEquals(listOf(50_000L), restarts())
            playsTo(55_000)
            assertTrue(failures().isEmpty(), "${failures()}")
        }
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

    @Test fun aHeaderThatIsFarTooShortSeeksToTheRealEnd() = streams(film(Index.None, filled = true, headerMillis = 3_000)) {
        assertEquals(60_000, player.currentPosition)
        seeks(115_000)
        assertEquals(119_000, player.duration)
        seeks(30_000)
    }

    @Test fun aFilmThatCannotBeLookedUpEndsAtItsRealEndNotItsHeaders() {
        ranges = false
        streams(film(Index.None, filled = true, headerMillis = 3_000), startMillis = 0) {
            assertEquals(3_000, player.duration)
            player.setPlaybackSpeed(1.5f)
            player.play()
            idleUntil(seconds = 60) { session.progress(); PlayerFact.Status("Ended") in facts.snapshot() }
            val last = facts.snapshot().filterIsInstance<PlayerFact.Progress>().last()
            assertTrue(last.positionMillis in 115_000..121_000 && last.durationMillis == null, "$last")
            assertTrue(PlayerFact.Failed !in facts.snapshot())
        }
    }

    @Test fun aHeaderThatIsFarTooShortDoesNotEndAFilmThatCannotBeLookedUp() {
        ranges = false
        streams(film(Index.None, headerMillis = 3_000, seconds = 3_000), startMillis = 0) {
            assertEquals(3_000, player.duration)
            player.play()
            var since: Long? = null
            idleUntil(stepMillis = 1_000) {
                val now = SystemClock.elapsedRealtime()
                since = if (player.isPlaying && player.currentPosition > 3_000) since ?: now else null
                PlayerFact.Failed in facts.snapshot() || since.let { it != null && now - it > 2 * ExoPlayer.DEFAULT_STUCK_PLAYING_NOT_ENDING_TIMEOUT_MS }
            }
            assertTrue(PlayerFact.Failed !in facts.snapshot(), "gave up at ${player.currentPosition}")
            session.progress()
            val last = facts.snapshot().filterIsInstance<PlayerFact.Progress>().last()
            assertTrue(last.positionMillis > 63_000 && last.durationMillis == null, "$last")
        }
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

    @Test fun aStartThatCannotBeLookedUpPlaysFromTheBeginning() {
        refusedFrom = 1
        streams(film(Index.None, filled = true)) {
            assertEquals(0, player.currentPosition)
            assertEquals(60_000, input.place.toReopen(PlayerFact.Progress(500, null)))
            assertTrue(PlayerFact.Failed !in facts.snapshot())
        }
    }

    @Test fun aRefusedReadDuringASeekIsTriedAgainAtTheSamePlace() {
        val film = film(Index.None, filled = true)
        streams(film) {
            refusals = 1
            seeks(10_000)
            assertEquals(0, refusals)
            val from = asked.snapshot().last { it.endsWith("-") }.substringAfter('=').removeSuffix("-").toInt()
            assertTrue(from < film.size / 2, "read on from $from of ${film.size}")
        }
    }

    @Test fun aStreamsIndexThatReachesPastTheHeadersLengthGivesTheRealEnd() {
        for (film in listOf(film(Index.Listed, filled = true, headerMillis = 3_000), Mp4File.of(120, indexFirst = true, headerSeconds = 3),
            Mp4File.of(120, indexFirst = false, headerSeconds = 3))) streams(film, startMillis = 0) {
            assertTrue(player.duration in 115_000L..121_000L, "${player.duration}")
            seeks(100_000)
            scope.launch { session.skip(10_000) }
            lands(110_000)
        }
    }

    @Test fun aSoundOnlyMp4KeepsItsLengthAndEndsThere() = listOf(true, false).forEach { indexFirst ->
        facts.clear()
        streams(Mp4File.of(120, indexFirst), startMillis = 110_000) {
            assertEquals(120_000, player.duration)
            player.play()
            idleUntil { PlayerFact.Status("Ended") in facts.snapshot() }
        }
    }

    @Test fun aSeekTheServerRefusesPlaysOnWhereItWas() {
        val film = film(Index.None, filled = true)
        streams(film) {
            refusedFrom = film.size * 3 / 4
            isRefused(119_000)
            lands(60_000)
            refusedFrom = Int.MAX_VALUE
            seeks(119_000)
        }
    }

    @Test fun aRequestRefusedOnceIsAskedAgainAtItsOwnPlace() = indexed.forEach { film ->
        val plain = startsAndSeeks(film)
        listOf(plain[0], plain[1], plain[plain.lastIndex - 1], plain.last()).distinct().forEach { place ->
            refusedOnce = place
            val asked = startsAndSeeks(film)
            assertEquals(null, refusedOnce)
            assertEquals(place, asked[asked.indexOf(place) + 1], "$place in $asked, without a refusal $plain")
        }
    }

    @Test fun aReadThatBreaksOffGoesOnWhereItStopped() = indexed.forEach { film ->
        val place = startsAndSeeks(film).last()
        brokenOnce = place
        val asked = startsAndSeeks(film)
        assertEquals(null, brokenOnce)
        assertTrue(asked[asked.indexOf(place) + 1] - place in 200_000..BROKEN_AFTER, "$place in $asked")
    }

    @Test fun aSeekThatFindsNoPlaceStopsReadingAndPlaysOn() {
        streams(gapped(before = 120, filled = true), startMillis = 30_000) {
            assertEquals(30_000, player.currentPosition)
            val before = asked.size
            isRefused(600_000)
            lands(30_000)
            val read = asked.snapshot().drop(before).filterNot { it.endsWith("-") }.sumOf { range ->
                val (from, to) = range.substringAfter('=').split('-').map(String::toLong)
                to - from + 1
            }
            assertTrue(read in (30L shl 20)..(32L shl 20), "$read bytes for one seek")
        }
    }

    @Test fun aSeekIntoALoadedGapLandsWithoutALookupAndPlaysOn() = streams(gapped(before = 60, filled = false), startMillis = 30_000) {
        assertTrue(player.bufferedPosition >= 1_140_000, "${player.bufferedPosition}")
        val before = asked.size
        seeks(600_000)
        assertEquals(before, asked.size)
        player.play()
        idleUntil { player.currentPosition > 1_140_000 }
    }

    @Test fun thePlayerGoesOnBehindWhatTheLookupHolds() = streams(film(Index.None, filled = true)) {
        val opened = asked.snapshot().last { it.endsWith("-") }.filter(Char::isDigit).toLong()
        assertTrue(opened > 0 && opened % (256 * 1024) == 0L, "$opened")
        val before = asked.size
        seeks(119_000)
        idleUntil { !player.isLoading && player.bufferedPosition >= 119_000 }
        assertTrue(asked.snapshot().drop(before).none { it.endsWith("-") }, "${asked.snapshot().drop(before)}")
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
        val blocks = StreamBlocks(media3HttpDataSourceFactory().createDataSource(), Uri.parse(serve(media)), media.size.toLong(), limit = 8)
        runBlocking {
            assertContentEquals(media.copyOfRange(1_048_000, 1_050_000), blocks.read(1_048_000, 2_000))
            assertContentEquals(media.copyOfRange(10, 500_010), blocks.read(10, 500_000))
            assertEquals(listOf("bytes=786432-1048575", "bytes=1048576-1572863", "bytes=0-262143", "bytes=262144-786431"), asked.snapshot())
            assertContentEquals(media.copyOfRange(media.size - 5, media.size), blocks.read(media.size - 5L, 100))
            assertEquals("bytes=2359296-2621439", asked.snapshot().last())
            assertContentEquals(media.copyOfRange(1_600_000, 1_600_100), blocks.read(1_600_000, 100))
            assertEquals(8, blocks.loaded)
            assertFailsWith<ReadLimit> { blocks.read(1_900_000, 10) }
        }
    }

    @Test fun aRedirectedAddressIsKeptUntilItFails() {
        val media = ByteArray(2 shl 20) { (it / 1_000).toByte() }
        val address = serve(media).replace("/film.mkv", "/moved")
        val blocks = StreamBlocks(media3HttpDataSourceFactory().createDataSource(), Uri.parse(address), media.size.toLong())
        runBlocking {
            blocks.read(0, 10)
            blocks.read(1_000_000, 10)
            assertEquals(1, moves.get())
            refusals = 1
            assertFailsWith<IOException> { blocks.read(2_000_000, 10) }
            assertContentEquals(media.copyOfRange(2_000_000, 2_000_010), blocks.read(2_000_000, 10))
            assertEquals(2, moves.get())
        }
    }

    private fun gapped(before: Int, filled: Boolean): ByteArray {
        val gap = 64 shl 20
        fun clusters(seconds: IntRange) = seconds.fold(ByteArray(0)) { media, second -> media + cluster(second, filled) }
        val opening = MatroskaFile.EBML + MatroskaFile.segment(header(durationMillis = 1_200_000) + clusters(0 until before) + hex("EC08") + number(gap, 4))
        val ending = clusters(1_140 until 1_200)
        return opening.copyOf(opening.size + gap + ending.size).also { ending.copyInto(it, opening.size + gap) }
    }

    private fun Playing.isRefused(positionMillis: Long) {
        val place = input.place.toReopen(PlayerFact.Progress(500, null))
        input.place.sought(positionMillis, chosen = true)
        asks(PlayerCommand.Seek(positionMillis))
        idleUntil { PlayerFact.ControlFailed(PlaybackControl.Seek) in facts.snapshot() }
        assertEquals(place, input.place.toReopen(PlayerFact.Progress(500, null)))
        assertTrue(PlayerFact.Failed !in facts.snapshot())
    }

    private val indexed get() = listOf(film(Index.Listed, filled = true), Mp4File.of(120, indexFirst = true), Mp4File.of(120, indexFirst = false))

    private fun startsAndSeeks(film: ByteArray): List<Int> {
        places.clear()
        streams(film) {
            idleUntil { !player.isLoading }
            assertEquals(60_000, player.currentPosition)
            seeks(10_000)
            idleUntil { !player.isLoading }
            assertTrue(player.bufferedPosition in 60_000L..75_000L, "${player.bufferedPosition}")
        }
        return places.snapshot()
    }

    private fun streams(content: ByteArray, startMillis: Long = 60_000, check: Playing.() -> Unit) = plays(serve(content), startMillis, check)

    private fun serve(content: ByteArray): String {
        server?.stop(0)
        val started = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            executor = workers
            createContext("/film.mkv") { it.answer(content) }
            createContext("/moved") { moves.incrementAndGet(); it.responseHeaders.add("Location", "/film.mkv"); it.sendResponseHeaders(302, -1); it.close() }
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
            val from = range?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
            places += from
            if (from == refusedOnce) { refusedOnce = null; sendResponseHeaders(503, -1); return }
            if (range != null && refusals > 0) { refusals--; sendResponseHeaders(503, -1); return }
            if (from >= refusedFrom) { sendResponseHeaders(503, -1); return }
            val to = range?.substringAfter('-')?.toIntOrNull() ?: (content.size - 1)
            responseHeaders.add("Content-Type", "video/x-matroska")
            if (range != null) responseHeaders.add("Content-Range", "bytes $from-$to/${content.size}")
            sendResponseHeaders(if (range != null) 206 else 200, to - from + 1L)
            val broken = from == brokenOnce
            if (broken) brokenOnce = null
            responseBody.writePieces(content, from, if (broken) BROKEN_AFTER else to - from + 1)
        } catch (_: IOException) { } finally { close() }
    }
}

private const val BROKEN_AFTER = 300_000
