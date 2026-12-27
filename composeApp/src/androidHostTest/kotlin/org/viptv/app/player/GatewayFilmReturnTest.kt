package org.viptv.app.player

import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.navigateBack
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.openPlayerSettings
import org.viptv.app.state.playSource
import org.viptv.app.state.releasePlaybackSession

@UnstableApi
class GatewayFilmReturnTest : SeekingTest() {
    private val served = ConcurrentHashMap<String, ByteArray>()
    private lateinit var film: GatewayFilm
    private lateinit var viewer: ApplicationController
    @Volatile private var picture = -1L

    @Test fun theFilmComesBackFromItsSettingsWithThePictureThatWasLeft() = LocalServer(served).use { server ->
        decodesPictures()
        val scope = CoroutineScope(Dispatchers.Main)
        viewer = gatewayViewer(scope, lines, savedMillis = OPENED_AT) { served.clear(); film = GatewayFilm(served); server.address("film.m3u8") }
        try {
            viewer.playSource(gatewaySource)
            val left = mounts(scope) { playsUntil { follows(); shown() >= OPENED_AT + 20_000 }; shown() }
            viewer.openPlayerSettings()
            viewer.navigateBack()
            val (shown, seen) = mounts(scope) { openedAt ->
                idleUntil { follows(); session.progress(); player.playbackState == Player.STATE_READY && picture >= 0 && facts.snapshot().any { it is PlayerFact.Progress } }
                shown() to openedAt + picture
            }
            assertTrue(abs(shown - left) <= SLACK_MILLIS && abs(seen - left) <= SLACK_MILLIS, "left at $left, came back showing $shown with the picture of $seen")
        } finally { viewer.releasePlaybackSession(); scope.cancel() }
    }

    private fun shown() = facts.snapshot().filterIsInstance<PlayerFact.Progress>().lastOrNull()?.positionMillis ?: 0
    private fun Playing.follows() = film.follows(player.bufferedPosition +
        player.currentTimeline.let { if (it.isEmpty) 0 else it.getWindow(0, Timeline.Window()).positionInFirstPeriodMs })

    private fun <T> mounts(scope: CoroutineScope, check: Playing.(Long) -> T): T {
        val deadline = System.currentTimeMillis() + 20_000
        while (viewer.state.value.playback == null) {
            check(System.currentTimeMillis() < deadline) { "${viewer.state.value.openFailure}" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10)
        }
        val input = checkNotNull(viewer.state.value.playback)
        facts.clear()
        picture = -1
        val firstPart = input.timelineOffsetMillis + film.droppedMillis
        val session = AndroidPlaybackSession(RuntimeEnvironment.getApplication(), input, scope) { facts += it; viewer.observePlaybackFor(input, it) }
        val texture = SurfaceTexture(0)
        val surface = Surface(texture)
        try {
            session.player.setVideoSurface(surface)
            session.player.setVideoFrameMetadataListener { atUs, _, _, _ -> picture = atUs / 1_000 }
            session.player.trackSelectionParameters = session.player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            session.open(paused = true)
            return Playing(input, session, scope).check(firstPart)
        } finally { session.close(); surface.release(); texture.release() }
    }
}

private const val OPENED_AT = 600_000L
private const val SLACK_MILLIS = 1_000L
