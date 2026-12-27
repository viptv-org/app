package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NowPlayingSessionTest {
    private val poster = "https://media.example/poster.jpg"
    private val landscape = "https://media.example/landscape.jpg"

    private fun metadata(
        title: String = "The Long Night",
        artist: String? = "Example Show",
        album: String? = "S1 E3",
        kind: MediaSessionKind = MediaSessionKind.Episode,
        artwork: List<MediaSessionArtwork> = listOf(
            MediaSessionArtwork(poster, "512x768"),
            MediaSessionArtwork(landscape, "512x288", landscape = true),
        ),
    ) = MediaSessionMetadata(title, artist, album, kind, artwork)

    private fun state(
        metadata: MediaSessionMetadata = metadata(),
        playing: Boolean = true,
        positionMillis: Long = 30_000,
        durationMillis: Long? = 120_000,
        playbackRate: Double = 1.0,
        actions: Set<MediaSessionAction> = setOf(
            MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo,
            MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack,
        ),
    ): MediaSessionState = MediaSessionState(
        metadata = metadata,
        playing = playing,
        position = durationMillis?.takeIf { it > 0 }?.let {
            MediaSessionPosition(positionMillis.coerceIn(0, it), it, playbackRate)
        },
        actions = actions,
    )

    @Test fun anEpisodeDisplayLineComesFromTheSharedMetadataRules() {
        val display = metadata().display()
        assertEquals("Example Show", display.title)
        assertEquals("S1 E3 · The Long Night", display.secondLine)
        assertEquals("S1 E3", display.album)
        assertEquals(MediaSessionKind.Episode, display.kind)
    }

    @Test fun anEpisodeWithoutASeriesNameFallsBackToItsOwnTitle() {
        val display = metadata(artist = null).display()
        assertEquals("The Long Night", display.title)
        assertEquals("S1 E3 · The Long Night", display.secondLine)
    }

    @Test fun aMovieAndALiveChannelUseTheirOwnLines() {
        val movie = metadata(title = "Movie", artist = null, album = null, kind = MediaSessionKind.Movie).display()
        assertEquals("Movie", movie.title)
        assertNull(movie.secondLine)
        val live = metadata(title = "Channel 1 HD", artist = "The Nine O'Clock News", album = null, kind = MediaSessionKind.Channel).display()
        assertEquals("Channel 1 HD", live.title)
        assertEquals("The Nine O'Clock News", live.secondLine)
    }

    @Test fun artworkPrefersTheLandscapePictureAndFallsBackToThePoster() {
        assertEquals(landscape, metadata().preferredArtwork()?.url)
        val posterOnly = metadata(artwork = listOf(MediaSessionArtwork(poster, "512x768")))
        assertEquals(poster, posterOnly.preferredArtwork()?.url)
        assertNull(metadata(artwork = emptyList()).preferredArtwork())
    }

    @Test fun nowPlayingCarriesTheSharedTextTimingRateAndArtwork() {
        val info = requireNotNull(mediaNowPlayingInfo(state(positionMillis = 61_500, playbackRate = 1.25)))
        assertEquals("Example Show", info.title)
        assertEquals("S1 E3 · The Long Night", info.artist)
        assertEquals("S1 E3", info.album)
        assertEquals(61.5, info.elapsedSeconds)
        assertEquals(120.0, info.durationSeconds)
        assertEquals(1.25, info.playbackRate)
        assertFalse(info.live)
        assertEquals(landscape, info.artwork?.url)
    }

    @Test fun aPausedNowPlayingEntryHasARateOfZero() {
        val info = requireNotNull(mediaNowPlayingInfo(state(playing = false, playbackRate = 1.5)))
        assertEquals(0.0, info.playbackRate)
    }

    @Test fun aLiveStreamHasNoDurationAndStartsAtZeroElapsed() {
        val channel = metadata(title = "Channel 1 HD", artist = "The Nine O'Clock News", album = null, kind = MediaSessionKind.Channel)
        val info = requireNotNull(mediaNowPlayingInfo(state(metadata = channel, durationMillis = null)))
        assertTrue(info.live)
        assertNull(info.durationSeconds)
        assertEquals(0.0, info.elapsedSeconds)
        assertEquals("Channel 1 HD", info.title)
        assertEquals("The Nine O'Clock News", info.artist)
    }

    @Test fun missingMetadataClearsNowPlaying() {
        assertNull(mediaNowPlayingInfo(null))
    }

    @Test fun elapsedOnlyPublishesOnPlayPauseSeekRateMetadataOrActionChanges() {
        val tracker = NowPlayingUpdateTracker()
        val initial = state(playing = true, positionMillis = 10_000, playbackRate = 1.0)
        assertEquals(NowPlayingUpdate.Publish, tracker.next(initial, 0))
        assertEquals(NowPlayingUpdate.None, tracker.next(initial.copy(position = initial.position!!.copy(positionMillis = 10_500)), 500))
        assertEquals(NowPlayingUpdate.None, tracker.next(initial.copy(position = initial.position!!.copy(positionMillis = 11_000)), 1_000))
        assertEquals(NowPlayingUpdate.None, tracker.next(initial.copy(position = initial.position!!.copy(positionMillis = 11_500)), 1_500))
        val paused = initial.copy(position = initial.position!!.copy(positionMillis = 11_500)).copy(playing = false)
        assertEquals(NowPlayingUpdate.Publish, tracker.next(paused, 1_500))
        assertEquals(NowPlayingUpdate.None, tracker.next(paused, 2_000))
        assertEquals(NowPlayingUpdate.Publish, tracker.next(paused.copy(position = paused.position!!.copy(positionMillis = 80_000)), 2_000))
        assertEquals(NowPlayingUpdate.Publish, tracker.next(state(playing = true, positionMillis = 80_000, playbackRate = 1.5), 2_000))
        assertEquals(NowPlayingUpdate.Publish, tracker.next(state(playing = true, positionMillis = 80_000, playbackRate = 1.5, durationMillis = 240_000), 2_000))
        assertEquals(NowPlayingUpdate.Publish, tracker.next(state(playing = true, positionMillis = 80_000, playbackRate = 1.5, durationMillis = 240_000,
            actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause)), 2_000))
    }

    @Test fun aSeekWhilePlayingPublishesButNormalProgressDoesNot() {
        val tracker = NowPlayingUpdateTracker()
        val first = state(playing = true, positionMillis = 30_000, durationMillis = 120_000, playbackRate = 1.5)
        assertEquals(NowPlayingUpdate.Publish, tracker.next(first, 1_000))
        assertEquals(NowPlayingUpdate.None, tracker.next(state(playing = true, positionMillis = 31_500, durationMillis = 120_000, playbackRate = 1.5), 2_000))
        assertEquals(NowPlayingUpdate.Publish, tracker.next(state(playing = true, positionMillis = 45_000, durationMillis = 120_000, playbackRate = 1.5), 2_000))
        assertEquals(NowPlayingUpdate.None, tracker.next(state(playing = true, positionMillis = 46_500, durationMillis = 120_000, playbackRate = 1.5), 3_000))
    }

    @Test fun clearingNowPlayingIsPublishedOnce() {
        val tracker = NowPlayingUpdateTracker()
        assertEquals(NowPlayingUpdate.None, tracker.next(null, 0))
        assertEquals(NowPlayingUpdate.Publish, tracker.next(state(), 1_000))
        assertEquals(NowPlayingUpdate.Clear, tracker.next(null, 2_000))
        assertEquals(NowPlayingUpdate.None, tracker.next(null, 3_000))
    }

    @Test fun liveProgressWithAGrowingWindowNeverPublishesAgain() {
        val tracker = NowPlayingUpdateTracker()
        val channel = metadata(title = "Channel 1 HD", artist = "The Nine O'Clock News", album = null, kind = MediaSessionKind.Channel)
        val live = state(metadata = channel, durationMillis = null, actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause))
        assertEquals(NowPlayingUpdate.Publish, tracker.next(live, 0))
        assertEquals(NowPlayingUpdate.None, tracker.next(live, 30_000))
        assertEquals(NowPlayingUpdate.None, tracker.next(live.copy(position = null), 60_000))
    }

    @Test fun theIpCommandsFollowTheSharedActionSetAndAppStep() {
        val actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo, MediaSessionAction.NextTrack)
        assertEquals(setOf(
            MediaRemoteCommand.Play, MediaRemoteCommand.Pause, MediaRemoteCommand.TogglePlayPause,
            MediaRemoteCommand.ChangePosition, MediaRemoteCommand.SeekForward, MediaRemoteCommand.SeekBackward,
            MediaRemoteCommand.NextTrack,
        ), enabledMediaCommands(actions))
        assertEquals(MediaRemoteIntent.Pause, mediaCommandIntent(MediaRemoteCommand.TogglePlayPause, true, 0, null, null, actions))
        assertEquals(MediaRemoteIntent.Play, mediaCommandIntent(MediaRemoteCommand.TogglePlayPause, false, 0, null, null, actions))
        assertEquals(MediaRemoteIntent.SeekTo(40_000),
            mediaCommandIntent(MediaRemoteCommand.SeekForward, true, 30_000, 120_000, null, actions, MediaSeekPhase.Begin))
        assertEquals(MediaRemoteIntent.SeekTo(20_000),
            mediaCommandIntent(MediaRemoteCommand.SeekBackward, true, 30_000, 120_000, null, actions, MediaSeekPhase.Begin))
        assertEquals(MediaRemoteIntent.SeekTo(120_000),
            mediaCommandIntent(MediaRemoteCommand.ChangePosition, true, 0, 120_000, 180_000, actions))
        assertEquals(MediaRemoteIntent.SeekTo(130_000),
            mediaCommandIntent(MediaRemoteCommand.SeekForward, true, 130_000, 120_000, null, actions, MediaSeekPhase.Begin))
        assertEquals(MediaRemoteIntent.Ignore, mediaCommandIntent(MediaRemoteCommand.SeekForward, true, 30_000, 120_000, null, actions, MediaSeekPhase.End))
        val live = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.NextTrack)
        assertEquals(setOf(MediaRemoteCommand.Play, MediaRemoteCommand.Pause, MediaRemoteCommand.TogglePlayPause, MediaRemoteCommand.NextTrack),
            enabledMediaCommands(live))
        assertNull(mediaCommandIntent(MediaRemoteCommand.ChangePosition, true, 0, null, 45_000, live))
        assertNull(mediaCommandIntent(MediaRemoteCommand.NextTrack, true, 0, null, null, setOf(MediaSessionAction.Play, MediaSessionAction.Pause)))
    }
}
