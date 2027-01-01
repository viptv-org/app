package org.viptv.app.player

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Test
import org.junit.runner.RunWith
import org.viptv.app.RecordedList
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidMediaSessionTest {
    private class PlayerStub(looper: Looper) : SimpleBasePlayer(looper) {
        val seeks = RecordedList<Long>()
        var playing = false
        var phase = Player.STATE_IDLE
        var positionMillis = 0L
        var bufferedMillis = 0L
        var durationMillis: Long? = null
        var metadata = MediaMetadata.EMPTY
        var replacements = 0
        var items = 1
        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaylist(List(items) { MediaItemData.Builder("title $it").setMediaMetadata(metadata)
                .setDurationUs(durationMillis?.let { it * 1000 } ?: C.TIME_UNSET).build() })
            .setPlaybackState(phase)
            .setContentPositionMs(positionMillis)
            .setContentBufferedPositionMs { bufferedMillis }
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        fun update(block: PlayerStub.() -> Unit) { block(); invalidateState() }
        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            playing = playWhenReady; invalidateState(); return Futures.immediateVoidFuture()
        }
        override fun handleStop(): ListenableFuture<*> {
            phase = Player.STATE_IDLE; invalidateState(); return Futures.immediateVoidFuture()
        }
        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            seeks += positionMs; return Futures.immediateVoidFuture()
        }
        override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
            mediaItems.firstOrNull()?.mediaMetadata?.let { metadata = it; replacements++; invalidateState() }
            return Futures.immediateVoidFuture()
        }
    }

    private class Controls {
        val targets = RecordedList<Long>()
        val skips = RecordedList<Long>()
    }

    private fun session(player: Player, controls: Controls, input: PlaybackInput = PlaybackInput("lease", "https://media.example/clip")) =
        AndroidMediaSession(RuntimeEnvironment.getApplication(), player, { position, duration -> input.mediaProgress(position, duration) },
            { controls.targets += it }, { controls.skips += it })

    @Test fun playerPositionAndSavedPositionAgreeAfterPauseSeekStopAndIdleOnAGatewayStream() {
        val input = PlaybackInput("lease", "https://gateway.example/index.m3u8", timelineOffsetMillis = 234_022)
        val player = PlayerStub(Looper.getMainLooper())
        val controls = Controls()
        player.update { playing = true; phase = Player.STATE_READY; positionMillis = 599_445; bufferedMillis = 629_445; durationMillis = 1_200_000 }
        session(player, controls, input).use { media ->
            val shown = media.session.player
            fun assertAgree(step: String) {
                val saved = input.mediaProgress(player.currentPosition, player.duration)
                assertEquals(saved.positionMillis, shown.currentPosition, step)
                assertEquals(saved.positionMillis, shown.contentPosition, step)
                assertEquals(saved.durationMillis, shown.duration, step)
                assertEquals(saved.durationMillis, shown.contentDuration, step)
                assertEquals(input.mediaProgress(player.bufferedPosition, null).positionMillis, shown.bufferedPosition, step)
            }
            assertEquals(833_467L, shown.currentPosition)
            assertAgree("playing")
            shown.pause()
            assertFalse(player.playing)
            assertAgree("paused")
            shown.seekTo(600_000)
            assertEquals(listOf(600_000L), controls.targets)
            player.update { positionMillis = input.mediaSeekPosition(controls.targets.last()); bufferedMillis = positionMillis }
            assertEquals(600_000L, shown.currentPosition)
            assertAgree("seeked")
            shown.stop()
            assertEquals(Player.STATE_IDLE, player.playbackState)
            assertAgree("stopped")
            player.update { durationMillis = null }
            assertEquals(C.TIME_UNSET, shown.duration)
            assertEquals(600_000L, shown.currentPosition)
        }
    }

    @Test fun controllerSeekTakesThePlaybackControlPathNotThePlayer() {
        val player = PlayerStub(Looper.getMainLooper())
        val controls = Controls()
        session(player, controls).use { it.session.player.seekTo(42_000) }
        assertEquals(listOf(42_000L), controls.targets)
        assertTrue(player.seeks.isEmpty())
    }

    @Test fun controllerSkipTakesThePlaybackControlPath() {
        val player = PlayerStub(Looper.getMainLooper())
        val controls = Controls()
        session(player, controls).use { it.session.player.seekBack() }
        assertEquals(listOf(-10_000L), controls.skips)
        assertTrue(player.seeks.isEmpty())
    }

    @Test fun controllerSeekByMediaItemTakesThePlaybackControlPath() {
        val player = PlayerStub(Looper.getMainLooper())
        val controls = Controls()
        session(player, controls).use { it.session.player.seekTo(0, 7_000) }
        assertEquals(listOf(7_000L), controls.targets)
    }

    @Test fun playAndPauseReachTheOnePlayer() {
        val player = PlayerStub(Looper.getMainLooper())
        val controls = Controls()
        session(player, controls).use { session ->
            session.session.player.play()
            assertTrue(player.playing)
            session.session.player.pause()
            assertFalse(player.playing)
        }
        assertTrue(controls.targets.isEmpty())
    }

    @Test fun theNextConnectionOfAChannelIsNothingToSkipTo() {
        val player = PlayerStub(Looper.getMainLooper())
        player.update { items = 2; playing = true; phase = Player.STATE_READY }
        session(player, Controls()).use { media ->
            val asked = MediaController.Builder(RuntimeEnvironment.getApplication(), media.session.token).buildAsync()
            while (!asked.isDone) shadowOf(Looper.getMainLooper()).idle()
            val controls = asked.get()
            try {
                assertTrue(controls.hasNextMediaItem())
                assertFalse(controls.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
                assertFalse(controls.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
                assertTrue(controls.isCommandAvailable(Player.COMMAND_PLAY_PAUSE))
            } finally { controls.release() }
        }
    }

    @Test fun theSessionCarriesTheEpisodeArtworkShowEpisodeLineAndType() {
        val player = PlayerStub(Looper.getMainLooper())
        val active = session(player, Controls())
        active.metadata(requireNotNull(media3Metadata(episodeMetadata("The Long Night", "Example Show", "S1 E3"))))
        val shown = requireNotNull(active.session.player.mediaMetadata)
        assertEquals("Example Show", shown.title)
        assertEquals("S1 E3 · The Long Night", shown.subtitle)
        assertEquals("S1 E3", shown.albumTitle)
        assertEquals("https://media.example/landscape.jpg", shown.artworkUri.toString())
        assertEquals(MediaMetadata.MEDIA_TYPE_TV_SHOW, shown.mediaType)
        active.close()
    }

    @Test fun theSessionCarriesTheMovieTitleArtworkAndTypeWithoutAnEpisodeLine() {
        val player = PlayerStub(Looper.getMainLooper())
        val active = session(player, Controls())
        active.metadata(requireNotNull(media3Metadata(MediaSessionMetadata("Movie", kind = MediaSessionKind.Movie,
            artwork = listOf(MediaSessionArtwork("https://media.example/poster.jpg", "512x768"))))))
        val shown = requireNotNull(active.session.player.mediaMetadata)
        assertEquals("Movie", shown.title)
        assertNull(shown.artist)
        assertNull(shown.albumTitle)
        assertEquals("https://media.example/poster.jpg", shown.artworkUri.toString())
        assertEquals(MediaMetadata.MEDIA_TYPE_MOVIE, shown.mediaType)
        active.close()
    }

    @Test fun aNewTitleClearsThePreviousArtwork() {
        val player = PlayerStub(Looper.getMainLooper())
        val active = session(player, Controls())
        active.metadata(requireNotNull(media3Metadata(episodeMetadata("The Long Night", "Example Show", "S1 E3"))))
        assertNotNull(requireNotNull(active.session.player.mediaMetadata).artworkUri)
        active.metadata(requireNotNull(media3Metadata(MediaSessionMetadata("Plain Title", kind = MediaSessionKind.Video))))
        val shown = requireNotNull(active.session.player.mediaMetadata)
        assertEquals("Plain Title", shown.title)
        assertNull(shown.artworkUri)
        active.close()
    }

    @Test fun liveProgressWithAGrowingWindowLeavesTheChannelItemAlone() {
        val player = PlayerStub(Looper.getMainLooper())
        val active = session(player, Controls())
        active.metadata(requireNotNull(media3Metadata(liveMetadata("The Nine O'Clock News", windowMillis = 600_000))))
        assertEquals(1, player.replacements)
        val first = requireNotNull(active.session.player.mediaMetadata)
        assertNull(first.durationMs)
        listOf(720_000L, 840_000L, 960_000L).forEach { window ->
            player.update { durationMillis = window; positionMillis = window / 2 }
            active.metadata(requireNotNull(media3Metadata(liveMetadata("The Nine O'Clock News", windowMillis = window))))
        }
        assertEquals(1, player.replacements)
        assertEquals(first, requireNotNull(active.session.player.mediaMetadata))
    }

    @Test fun aProgrammeChangeStillUpdatesTheChannelItem() {
        val player = PlayerStub(Looper.getMainLooper())
        val active = session(player, Controls())
        active.metadata(requireNotNull(media3Metadata(liveMetadata("The Nine O'Clock News", windowMillis = 600_000))))
        active.metadata(requireNotNull(media3Metadata(liveMetadata("Later With Example", windowMillis = 900_000))))
        assertEquals(2, player.replacements)
        assertEquals("Later With Example", requireNotNull(active.session.player.mediaMetadata).artist)
    }

    @Test fun aGrowingPlaylistDurationLeavesTheMovieItemAlone() {
        val player = PlayerStub(Looper.getMainLooper())
        val active = session(player, Controls())
        active.metadata(requireNotNull(media3Metadata(movieMetadata(durationMillis = 600_000))))
        assertEquals(1, player.replacements)
        val first = requireNotNull(active.session.player.mediaMetadata)
        assertNull(first.durationMs)
        listOf(900_000L, 1_200_000L).forEach { observed ->
            player.update { durationMillis = observed; positionMillis = 120_000 }
            active.metadata(requireNotNull(media3Metadata(movieMetadata(durationMillis = observed))))
        }
        assertEquals(1, player.replacements)
        assertEquals(first, requireNotNull(active.session.player.mediaMetadata))
    }

    @Test fun anActiveSessionIsPublishedForTheServiceAndWithdrawnWithThePlayer() {
        val media = session(PlayerStub(Looper.getMainLooper()), Controls())
        val application = RuntimeEnvironment.getApplication()
        AndroidMediaSessions.publish(application, media.session)
        assertNotNull(AndroidMediaSessions.session)
        AndroidMediaSessions.withdraw(application, media.session)
        assertNull(AndroidMediaSessions.session)
        media.close()
    }
}

private inline fun <T> AndroidMediaSession.use(block: (AndroidMediaSession) -> T): T =
    try { block(this) } finally { close() }

private fun episodeMetadata(title: String, series: String?, album: String) = MediaSessionMetadata(
    title, series, album, MediaSessionKind.Episode,
    artwork = listOf(MediaSessionArtwork("https://media.example/poster.jpg", "512x768"),
        MediaSessionArtwork("https://media.example/landscape.jpg", "512x288", landscape = true)),
)

private fun liveChannelCard() = Card(MediaIdentity("live-1", "live", emptyList()),
    provider_id = "fixture", title = "Channel 1", badges = emptyList(), landscape = "https://media.example/landscape.jpg")

private fun liveMetadata(programme: String?, windowMillis: Long?) = mediaSessionState(MediaSessionSnapshot(
    metadata = requireNotNull(mediaSessionMetadata(liveChannelCard(), liveChannelCard(), null, "Channel 1 HD", null, programme)),
    live = true, ended = false, stopped = false, paused = false,
    positionMillis = 30_000, durationMillis = windowMillis, playbackRate = 1.0, seekable = false, next = false, previous = false,
))?.metadata

private fun movieMetadata(durationMillis: Long?) = mediaSessionState(MediaSessionSnapshot(
    metadata = requireNotNull(mediaSessionMetadata(Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "fixture",
        title = "Movie", badges = emptyList(), landscape = "https://media.example/landscape.jpg"), null, null, null, null)),
    live = false, ended = false, stopped = false, paused = false,
    positionMillis = 120_000, durationMillis = durationMillis, playbackRate = 1.0, seekable = true, next = false, previous = false,
))?.metadata
