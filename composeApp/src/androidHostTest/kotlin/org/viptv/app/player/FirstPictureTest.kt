package org.viptv.app.player

import android.graphics.SurfaceTexture
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.view.Surface
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList
import org.viptv.app.RecordedList
import org.viptv.app.downloads.MatroskaFile
import org.viptv.app.downloads.MatroskaFile.element
import org.viptv.app.downloads.MatroskaFile.hex
import org.viptv.app.downloads.MatroskaFile.number

@UnstableApi
class FirstPictureTest : SeekingTest() {
    private val workers = Executors.newCachedThreadPool()
    private val goesOn = CountDownLatch(1)
    private val pictures = RecordedList<Long>()
    private var server: HttpServer? = null
    private val clusters = (0 until 120).map(::pictureCluster)
    private val opening = MatroskaFile.EBML + MatroskaFile.segment(opening(opening(0).size))

    @Before fun pictureCodec() = ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName("test.vp8.decoder")
        .setCapabilities(MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_VP8, 64, 36))
            .setColorFormats(intArrayOf(CodecCapabilities.COLOR_FormatYUV420Flexible))
            .setProfileLevels(arrayOf(CodecProfileLevel().apply { profile = CodecProfileLevel.VP8ProfileMain; level = CodecProfileLevel.VP8Level_Version0 }))
            .build()).build())

    @After fun stop() { goesOn.countDown(); server?.stop(0); workers.shutdownNow() }

    @Test fun theFirstPictureIsTheOneAtThePlace() = opens(serve(silentAtSecond = null), startMillis = 65_000) {
        shows()
        idleUntil { started }
        assertTrue(pictures.first() in 65_000..65_200, "${pictures.snapshot()}")
    }

    @Test fun aSourceThatGoesSilentOnTheWayToThePlaceHasNoFirstPictureYet() = opens(serve(silentAtSecond = 64), startMillis = 65_000) {
        shows()
        idleUntil { player.playbackState == Player.STATE_BUFFERING && player.videoFormat != null && player.bufferedPosition >= 63_000 }
        repeat(40) { idleUntil { true } }
        assertEquals(emptyList(), pictures.snapshot())
        assertTrue(!started && PlayerFact.Status("Buffering") in facts.snapshot(), "${facts.snapshot()}")
        goesOn.countDown()
        idleUntil { started }
        assertTrue(pictures.first() in 65_000..65_200, "${pictures.snapshot()}")
    }

    private val started get() = facts.snapshot().any { it is PlayerFact.Presentation }

    private fun Playing.shows() {
        player.setVideoFrameMetadataListener { presentationTimeUs, _, _, _ -> pictures += presentationTimeUs / 1_000 }
        player.setVideoSurface(Surface(SurfaceTexture(0)))
    }

    private fun pictureCluster(second: Int) = element("1F43B675", element("E7", number(second * 1_000, 4)) + (0 until FRAMES_PER_SECOND).fold(ByteArray(0)) { blocks, frame ->
        blocks + element("A3", hex("81") + number(frame * 1_000 / FRAMES_PER_SECOND, 2) + hex(if (second % 10 == 0 && frame == 0) "80" else "00") + ByteArray(400))
    })

    private fun opening(cuesEnd: Int): ByteArray {
        val info = element("1549A966", element("2AD7B1", number(1_000_000, 4)) + element("4489", number(120_000f.toRawBits(), 4)))
        val track = MatroskaFile.tracks(MatroskaFile.entry(1, extra = element("D7", number(1, 1)) + element("73C5", number(1, 1)) +
            element("86", "V_VP8".encodeToByteArray()) + element("E0", element("B0", number(64, 2)) + element("BA", number(36, 2)))))
        val starts = clusters.runningFold(cuesEnd) { at, cluster -> at + cluster.size }
        return info + track + element("1C53BB6B", (0 until 120 step 10).fold(ByteArray(0)) { points, second ->
            points + element("BB", element("B3", number(second * 1_000, 4)) + element("B7", element("F7", number(1, 1)) + element("F1", number(starts[second], 4))))
        })
    }

    private fun serve(silentAtSecond: Int?): String {
        val film = clusters.fold(opening) { film, cluster -> film + cluster }
        val silentFrom = silentAtSecond?.let { opening.size + clusters.take(it).sumOf(ByteArray::size) } ?: film.size
        val started = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            executor = workers
            createContext("/film.mkv") { it.answer(film, silentFrom) }
            start()
        }
        server = started
        return "http://127.0.0.1:${started.address.port}/film.mkv"
    }

    private fun HttpExchange.answer(film: ByteArray, silentFrom: Int) {
        try {
            val range = requestHeaders.getFirst("Range")
            val from = range?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
            val end = (range?.substringAfter('-')?.toIntOrNull() ?: (film.size - 1)) + 1
            responseHeaders.add("Content-Type", "video/x-matroska")
            if (range != null) responseHeaders.add("Content-Range", "bytes $from-${end - 1}/${film.size}")
            sendResponseHeaders(if (range != null) 206 else 200, (end - from).toLong())
            val silent = silentFrom.coerceIn(from, end)
            responseBody.write(film, from, silent - from)
            responseBody.flush()
            if (silent < end) { goesOn.await(); responseBody.write(film, silent, end - silent) }
        } catch (_: IOException) { } finally { close() }
    }
}

private const val FRAMES_PER_SECOND = 5
