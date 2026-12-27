package org.viptv.app

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.viptv.app.guardrails.RealPlayerTest
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.mpv.MpvSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

@RealPlayerTest
class ChannelPlaylistRealPlayerTest {
    @Test fun aChannelStatesNoEndAlsoWhileItsPlaylistMovesOn() = playing(parts = { second -> second / PART_SECONDS until second / PART_SECONDS + 3 }) { session ->
        while (session.state.value.positionMs < 6_000) { assertEquals(false, session.state.value.statesEnd, "${session.state.value}"); delay(50.milliseconds) }
    }

    @Test fun aPlaylistThatIsOverStatesItsEnd() = playing(parts = { 0 until 10 }, over = true) { session ->
        assertTrue(session.state.value.statesEnd, "${session.state.value}")
    }

    private fun playing(parts: (second: Int) -> IntRange, over: Boolean = false, check: suspend (MpvSession) -> Unit) = runBlocking {
        val started = TimeSource.Monotonic.markNow()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val threads = Executors.newCachedThreadPool().also { server.executor = it }
        server.createContext("/") { exchange ->
            val listed = parts(started.elapsedNow().inWholeSeconds.toInt())
            val body = if (!exchange.requestURI.path.endsWith(".m3u8")) silence else
                ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$PART_SECONDS\n#EXT-X-MEDIA-SEQUENCE:${listed.first}\n" +
                    listed.joinToString("") { "#EXTINF:$PART_SECONDS.0,\n$it.aac\n" } + if (over) "#EXT-X-ENDLIST\n" else "").encodeToByteArray()
            exchange.use { it.sendResponseHeaders(200, body.size.toLong()); it.responseBody.write(body) }
        }
        server.start()
        val session = MpvSession(PlaybackInput("channel", "http://127.0.0.1:${server.address.port}/channel.m3u8", live = true))
        try {
            session.property("ao", "null"); session.property("video", "no")
            session.rendererReady.complete(Unit)
            session.open(PlaybackInput("channel", "http://127.0.0.1:${server.address.port}/channel.m3u8", live = true))
            session.property("pause", "no")
            awaitState(what = "the channel to play") { session.state.value.atPlace }
            check(session)
        } finally {
            session.closeAfterRenderer(); withTimeout(WAIT_TIMEOUT) { session.closed.await() }
            server.stop(0); threads.shutdownNow()
        }
    }

    private val silence = run {
        val frame = byteArrayOf(0x00, 0xc8.toByte(), 0x00, 0x80.toByte(), 0x23, 0x80.toByte())
        val size = frame.size + 7
        val header = byteArrayOf(0xff.toByte(), 0xf1.toByte(), 0x50, (0x40 or (size shr 11)).toByte(), (size shr 3).toByte(), ((size and 7 shl 5) or 0x1f).toByte(), 0xfc.toByte())
        ByteArray(size * FRAMES) { at -> (header + frame)[at % size] }
    }
}

private const val PART_SECONDS = 4
private const val FRAMES = 172
