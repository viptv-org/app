package org.viptv.app

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.MatroskaFile.element
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number
import org.viptv.app.guardrails.RealPlayerTest
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.mpv.MpvLength
import org.viptv.app.player.mpv.MpvLocale
import org.viptv.app.player.mpv.MpvSession
import kotlin.test.Test
import kotlin.test.assertEquals

@RealPlayerTest
class MpvLengthTest {
    @Test fun aLengthThatIsRightFromTheStartStays() = watching(headerSeconds = 120, heldAtSecond = 40) { known, release ->
        assertEquals(setOf<Long?>(120_000), known())
        release()
        assertEquals(setOf<Long?>(120_000), known())
    }

    @Test fun aLengthTheLastPacketsCorrectComesThroughOnce() = watching(headerSeconds = 110, heldAtSecond = 115) { known, release ->
        assertEquals(setOf<Long?>(110_000), known())
        release()
        assertEquals(setOf<Long?>(110_000, 120_000), known())
    }

    @Test fun aLengthThatOnlyFollowsTheReadingIsUnknownUntilTheRealEnd() {
        for (header in listOf(3, null)) watching(headerSeconds = header, heldAtSecond = 60) { known, release ->
            assertEquals(setOf<Long?>(null), known(), "header $header")
            release()
            assertEquals(setOf(null, 120_000L), known(), "header $header")
        }
    }

    @Test fun aLengthTheReadingLeavesFarBehindIsUnknownUntilTheRealEnd() = watching(headerSeconds = 30, heldAtSecond = 110) { known, release ->
        assertEquals(setOf(30_000L, null), known())
        release()
        assertEquals(setOf(30_000L, null, 120_000L), known())
    }

    @Test fun theLengthFoundAtTheRealEndStaysAfterAJumpBack() {
        val length = MpvLength()
        assertEquals(100.0, length.of(duration = 100.0, readTo = 0.5, atEnd = false))
        assertEquals(100.0, length.of(duration = 111.0, readTo = 111.0, atEnd = false))
        assertEquals(120.0, length.of(duration = 111.0, readTo = 120.0, atEnd = true))
        assertEquals(120.0, length.of(duration = 120.0, readTo = 40.0, atEnd = false))
    }

    @Test fun aSparseSubtitleBehindTheReadingDoesNotMakeARunningLengthKnown() {
        val length = MpvLength()
        length.of(duration = 40.0, readTo = 20.0, atEnd = false)
        assertEquals(null, length.of(duration = 101.0, readTo = 20.0, atEnd = false))
        assertEquals(null, length.of(duration = 130.0, readTo = 110.0, atEnd = false))
        assertEquals(3000.0, length.of(duration = 3000.0, readTo = 2990.0, atEnd = true))
    }

    @Test fun theReadingIsKnownEvenWhenASparseSubtitleHoldsItBack() {
        val length = MpvLength()
        length.of(duration = 100.0, readTo = 20.0, atEnd = false)
        assertEquals(20.0, length.reading)
        length.of(duration = 130.0, readTo = 20.0, atEnd = false)
        assertEquals(130.0, length.reading)
        length.of(duration = 130.0, readTo = 135.0, atEnd = false)
        assertEquals(135.0, length.reading)
    }

    private fun watching(headerSeconds: Int?, heldAtSecond: Int, check: suspend (known: () -> Set<Long?>, release: suspend () -> Unit) -> Unit) = runBlocking {
        MpvLocale.requireNumericCLocale()
        val opened = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val threads = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply { executor = threads }
        server.createContext("/") { exchange ->
            exchange.use {
                val film = film(headerSeconds)
                it.sendResponseHeaders(200, film.sumOf { part -> part.size }.toLong())
                runCatching {
                    film.forEachIndexed { second, part ->
                        when (second) {
                            4 -> { it.responseBody.flush(); opened.await() }
                            heldAtSecond + 1 -> { it.responseBody.flush(); gate.await() }
                        }
                        it.responseBody.write(part)
                    }
                }
            }
        }
        server.start()
        val input = PlaybackInput("film", "http://127.0.0.1:${server.address.port}/film.mkv")
        val session = MpvSession(input)
        val watcher = CoroutineScope(Dispatchers.Unconfined)
        val known = RecordedList<Long?>()
        try {
            session.rendererReady.complete(Unit)
            session.property("ao", "null"); session.property("vid", "no")
            watcher.launch { session.state.collect { if (it.loaded) known += it.durationMs } }
            session.open(input)
            withTimeout(WAIT_TIMEOUT) { session.state.first { it.loaded } }
            opened.countDown()
            session.shownAfterReading(heldAtSecond - 2, length = maxOf(headerSeconds ?: 0, heldAtSecond - 1))
            check({ known.toSet() }) {
                gate.countDown()
                withTimeout(WAIT_TIMEOUT) { session.state.first { (it.cacheAheadMs ?: 0) >= 118_000 && it.durationMs == 120_000L } }
            }
        } finally {
            watcher.cancel(); opened.countDown(); gate.countDown()
            session.closeAfterRenderer()
            withTimeout(WAIT_TIMEOUT) { session.closed.await() }
            server.stop(0); threads.shutdownNow()
        }
    }

    private suspend fun MpvSession.shownAfterReading(seconds: Int, length: Int) = withTimeout(WAIT_TIMEOUT) {
        var round = 0
        do {
            val reached = (readText("duration")?.toDoubleOrNull() ?: 0.0) >= length && (state.value.cacheAheadMs ?: 0) >= seconds * 1_000
            val speed = 1 + ++round / 100.0
            property("speed", "$speed")
            state.first { it.speed == speed }
        } while (!reached)
    }

    private fun film(headerSeconds: Int?): List<ByteArray> {
        val length = headerSeconds?.let { element("4489", number((it * 1_000f).toRawBits(), 4)) } ?: ByteArray(0)
        val sound = MatroskaFile.entry(2, extra = element("D7", number(1, 1)) + element("73C5", number(1, 1)) + element("86", "A_PCM/INT/LIT".encodeToByteArray()) +
            element("E1", element("B5", number(8_000f.toRawBits(), 4)) + element("9F", number(1, 1)) + element("6264", number(16, 1))))
        val opening = ByteArrayOutputStream().apply {
            write(MatroskaFile.EBML); write(MatroskaFile.segment(element("1549A966", element("2AD7B1", number(1_000_000, 3)) + length) + MatroskaFile.tracks(sound)))
        }.toByteArray()
        return listOf(opening) + (0..120).map { second ->
            element("1F43B675", element("E7", number(second * 1_000, 4)) + element("A3", hex("81") + number(0, 2) + hex("80") + ByteArray(16_000)))
        }
    }
}
