package org.viptv.app.player

import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.viptv.app.RecordedList

@UnstableApi
class GatewayFilmPlaceTest : SeekingTest() {
    private val served = ConcurrentHashMap<String, ByteArray>()
    private val skips = RecordedList<Long>()

    @Test fun thePlaceIsThePicturesAlsoWhenThePlaylistHasMovedPastIt() = watches { film, picture ->
        val places = mutableListOf<Long>()
        var behind = 0L
        playsUntil {
            film.follows(readMillis())
            places += shown()
            if (picture() > 0) assertNear(OPENED_AT + picture(), shown())
            behind = minOf(behind, player.currentPosition)
            shown() >= OPENED_AT + 20_000
        }
        assertTrue(behind < -10_000, "the playlist never moved past the picture: $behind")
        assertTrue(places.zipWithNext().all { (before, after) -> after - before in 0..1_000 }, "$places")
    }

    @Test fun aSkipStartsFromThePicturesPlace() = watches { film, picture ->
        playsUntil { film.follows(readMillis()); player.currentPosition < -10_000 && shown() > OPENED_AT + 15_000 }
        player.pause()
        idleUntil { player.playbackState == Player.STATE_READY }
        val place = OPENED_AT + picture()
        for (by in listOf(-10_000L, 10_000L)) {
            val asked = scope.launch { session.skip(by) }
            idleUntil { asked.isCompleted }
        }
        val (back, forward) = skips.snapshot()
        assertNear(place - 10_000, back)
        assertNear(place + 10_000, forward)
    }

    // The simulated clock runs a little ahead of the four pictures a second.
    private fun assertNear(expected: Long, place: Long) = assertTrue(abs(place - expected) <= 2_000, "at $place, the picture at $expected")
    private fun shown() = facts.snapshot().filterIsInstance<PlayerFact.Progress>().lastOrNull()?.positionMillis ?: 0
    private fun Playing.readMillis() = player.bufferedPosition + player.currentTimeline.let { if (it.isEmpty) 0 else it.getWindow(0, Timeline.Window()).positionInFirstPeriodMs }

    private fun watches(check: Playing.(GatewayFilm, () -> Long) -> Unit) = LocalServer(served).use { server ->
        decodesPictures()
        val film = GatewayFilm(served)
        val scope = CoroutineScope(Dispatchers.Main)
        val input = PlaybackInput("media", server.address("film.m3u8"), timelineOffsetMillis = OPENED_AT, durationMillis = 3_600_000,
            mimeType = "application/x-mpegURL", diagnostics = { lines += it }, remoteSeek = { skips += it })
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it }
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        var picture = 0L
        try {
            session.player.setVideoSurface(surface)
            session.player.setVideoFrameMetadataListener { atUs, _, _, _ -> picture = atUs / 1_000 }
            session.player.trackSelectionParameters = session.player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            session.open(paused = true)
            Playing(input, session, scope).check(film) { picture }
        } finally { session.close(); scope.cancel(); surface.release(); texture.release() }
    }
}

private const val OPENED_AT = 600_000L
