package org.viptv.app.player

import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.ConcurrentHashMap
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
    @Volatile private var picture = 0L
    private var playingSince: Long? = null

    @Test fun thePlaceIsThePicturesAlsoWhenThePlaylistHasMovedPastIt() = watches { film ->
        var behind = 0L
        playsUntil {
            follows(film)
            if (playingSince != null) assertRight(shown())
            behind = minOf(behind, player.currentPosition)
            shown() >= OPENED_AT + 20_000
        }
        assertTrue(behind < -10_000, "the playlist never moved past the picture: $behind")
    }

    @Test fun aSkipStartsFromThePicturesPlace() = watches { film ->
        playsUntil { follows(film); player.currentPosition < -10_000 && shown() > OPENED_AT + 15_000 }
        player.pause()
        idleUntil { player.playbackState == Player.STATE_READY }
        for (by in listOf(-10_000L, 10_000L)) {
            val asked = scope.launch { session.skip(by) }
            idleUntil { asked.isCompleted }
            assertRight(skips.snapshot().last(), by)
        }
    }

    // The simulated clock may outrun the pictures, and the player never outruns the clock.
    private fun assertRight(place: Long, by: Long = 0) {
        val earliest = OPENED_AT + by + picture - SLACK_MILLIS
        val latest = OPENED_AT + by + SystemClock.elapsedRealtime() - checkNotNull(playingSince) + SLACK_MILLIS
        assertTrue(place in earliest..latest, "at $place, not in $earliest..$latest")
    }
    private fun Playing.follows(film: GatewayFilm) {
        film.follows(readMillis())
        if (player.isPlaying && playingSince == null) playingSince = SystemClock.elapsedRealtime()
    }
    private fun shown() = facts.snapshot().filterIsInstance<PlayerFact.Progress>().lastOrNull()?.positionMillis ?: 0
    private fun Playing.readMillis() = player.bufferedPosition + player.currentTimeline.let { if (it.isEmpty) 0 else it.getWindow(0, Timeline.Window()).positionInFirstPeriodMs }

    private fun watches(check: Playing.(GatewayFilm) -> Unit) = LocalServer(served).use { server ->
        decodesPictures()
        val film = GatewayFilm(served)
        val scope = CoroutineScope(Dispatchers.Main)
        val input = PlaybackInput("media", server.address("film.m3u8"), timelineOffsetMillis = OPENED_AT, durationMillis = 3_600_000,
            mimeType = "application/x-mpegURL", diagnostics = { lines += it }, remoteSeek = { skips += it })
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it }
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            session.player.setVideoSurface(surface)
            session.player.setVideoFrameMetadataListener { atUs, _, _, _ -> picture = atUs / 1_000 }
            session.player.trackSelectionParameters = session.player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            session.open(paused = true)
            Playing(input, session, scope).check(film)
        } finally { session.close(); scope.cancel(); surface.release(); texture.release() }
    }
}

private const val OPENED_AT = 600_000L
private const val SLACK_MILLIS = 1_000L
