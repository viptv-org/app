package org.viptv.app.player

import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.Surface
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.viptv.app.RecordedList
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playSource
import org.viptv.app.state.releasePlaybackSession
import org.viptv.app.state.saveLeavingProgress
import org.viptv.app.state.tryPlaybackAgain

@UnstableApi
class GatewayFilmFailureTest : SeekingTest() {
    private val served = ConcurrentHashMap<String, ByteArray>()
    private val asked = RecordedList<Long?>()
    private val saved = RecordedList<Long>()
    private var dropped = 0
    private lateinit var decoder: FailingDecoder
    private lateinit var scope: CoroutineScope
    private lateinit var viewer: ApplicationController

    @Test fun aDecoderErrorOpensTheFilmAgainOnceAtThatPlace() = plays {
        var place = film { playsPastTheFirstParts(); losesTheDecoder() }
        assertEquals(listOf(null, place), asked.snapshot())
        idleUntil { place in saved.snapshot() }
        place = film { reaches(place + 12_000); losesTheDecoder() }
        assertEquals(place, asked.snapshot().last())
        decoder.fails()
        film { playsOn { viewer.state.value.playbackFailure == PlaybackFailure.DeviceStalled } }
        assertEquals(3, asked.snapshot().size)
        viewer.tryPlaybackAgain()
        decoder.fails()
        film { playsOn { asked.snapshot().size == 5 } }
        film { reaches(place + 3_000) }
        assertEquals(listOf(place, place, place), asked.snapshot().drop(2))
        assertEquals(null, viewer.state.value.playbackFailure)
    }

    @Test fun aDecoderThatStaysAwayIsTheDeviceAndNotTheSource() = plays {
        val place = film { playsPastTheFirstParts(); losesTheDecoder(times = 100) }
        film { playsUntil { viewer.state.value.playbackFailure != null } }
        assertEquals(PlaybackFailure.DeviceStalled, viewer.state.value.playbackFailure)
        assertEquals(listOf(null, place), asked.snapshot())
        viewer.saveLeavingProgress()
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
        assertEquals(listOf(place), saved.snapshot().distinct())
    }

    @Test fun aPausedFilmOpensAgainWithPlayAndWhenTheViewerComesBack() = plays {
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            var place: Long? = null
            for ((earlier, comesBack) in listOf(false, true, true, false).withIndex()) place = film {
                assertEquals(place, asked.snapshot().last())
                if (earlier == 0) playsPastTheFirstParts() else { player.pause(); idleUntil { grows(); player.playbackState == Player.STATE_READY } }
                player.setVideoSurface(surface)
                player.pause()
                player.clearVideoSurface()
                decoder.fails()
                idleUntil { grows(parts = 9); player.playerError != null }
                repeat(20) { settles() }
                assertEquals(earlier + 1, asked.snapshot().size)
                assertEquals(null, viewer.state.value.playbackFailure)
                if (comesBack) player.setVideoSurface(surface) else player.play()
                idleUntil { asked.snapshot().size == earlier + 2 }
                assertEquals(comesBack, viewer.state.value.paused)
                shown()
            }
            assertEquals(place, asked.snapshot().last())
        } finally { surface.release(); texture.release() }
    }

    private fun Playing.shown() = facts.snapshot().filterIsInstance<PlayerFact.Progress>().lastOrNull()?.positionMillis ?: input.timelineOffsetMillis
    private fun Playing.settles() { session.progress(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
    private fun Playing.droppedMillis() = player.currentTimeline.getWindow(0, Timeline.Window()).positionInFirstPeriodMs

    private fun Playing.grows(parts: Int = 7) {
        val made = ((shown() - input.timelineOffsetMillis) / 1_000 / PART_SECONDS).toInt() + parts
        served[input.uri.substringAfterLast('/')] = playlist(dropped until minOf(PARTS, made))
    }
    private fun Playing.playsOn(condition: () -> Boolean) = playsUntil { grows(); condition() }
    private fun Playing.reaches(place: Long) = playsOn { shown() >= place }
    private fun Playing.playsPastTheFirstParts() {
        reaches(30_000)
        dropped = 4
        playsOn { droppedMillis() == 24_000L }
    }
    private fun Playing.losesTheDecoder(times: Int = 1): Long {
        val opened = asked.snapshot().size
        decoder.fails(times)
        playsOn { player.playerError != null }
        fun answers() = asked.snapshot().size - opened + if (viewer.state.value.playbackFailure == null) 0 else 1
        idleUntil { answers() > 0 }
        repeat(20) { settles() }
        assertEquals(1, answers())
        return shown()
    }

    private fun playlist(parts: IntRange) = ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$PART_SECONDS\n#EXT-X-MEDIA-SEQUENCE:${parts.first}\n" +
        parts.joinToString("") { "#EXTINF:$PART_SECONDS.0,\n$it.ts\n" }).encodeToByteArray()

    private fun <T> film(check: Playing.() -> T): T {
        idleUntil { viewer.state.value.playback != null }
        val input = checkNotNull(viewer.state.value.playback)
        facts.clear()
        dropped = 0
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it; viewer.observePlaybackFor(input, it) }
        return try { session.open(paused = viewer.state.value.paused); Playing(input, session, scope).check() } finally { session.close() }
    }

    private fun idleUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "${viewer.state.value.openFailure} ${asked.snapshot()} ${saved.snapshot()}" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10)
        }
    }

    private fun plays(check: () -> Unit) = LocalServer(served).use { server ->
        (0 until PARTS).forEach { served["$it.ts"] = TransportStreamFile.of(it * PART_SECONDS until (it + 1) * PART_SECONDS) }
        decoder = FailingDecoder()
        scope = CoroutineScope(Dispatchers.Main)
        viewer = gatewayViewer(scope, lines, saved) { place ->
            asked += place
            val from = place ?: 0
            served["$from.m3u8"] = playlist(0 until 7)
            server.address("$from.m3u8")
        }
        try { viewer.playSource(gatewaySource); check() } finally { viewer.releasePlaybackSession(); scope.cancel() }
    }
}

private const val PARTS = 20
private const val PART_SECONDS = 6
