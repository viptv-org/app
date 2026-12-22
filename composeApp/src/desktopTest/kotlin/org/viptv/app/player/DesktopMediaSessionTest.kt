package org.viptv.app.player

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopMediaSessionTest {
    private val title = "Pilot"
    private val metadata = MediaSessionMetadata(
        title = title,
        artist = "Example Show",
        album = "S1 E1",
        artwork = listOf(MediaSessionArtwork("https://media.example/poster.webp", "512x768"),
            MediaSessionArtwork("https://media.example/landscape.webp", "512x288")),
    )

    private fun state(
        playing: Boolean = true,
        positionMillis: Long = 30_000,
        durationMillis: Long? = 120_000,
        playbackRate: Double = 1.0,
        actions: Set<MediaSessionAction> = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo),
        metadata: MediaSessionMetadata? = this.metadata,
    ): MediaSessionState? {
        val resolved = metadata ?: return null
        val duration = durationMillis?.takeIf { it > 0 }
        return MediaSessionState(
            metadata = resolved,
            playing = playing,
            position = duration?.let {
                MediaSessionPosition(positionMillis.coerceIn(0, it), it, playbackRate)
            },
            actions = actions,
        )
    }

    @Test fun playPauseAndSeekCommandsFollowTheActionSet() {
        val commands = enabledMediaCommands(setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo))
        assertEquals(setOf(
            DesktopMediaCommand.Play,
            DesktopMediaCommand.Pause,
            DesktopMediaCommand.TogglePlayPause,
            DesktopMediaCommand.ChangePosition,
            DesktopMediaCommand.SeekForward,
            DesktopMediaCommand.SeekBackward,
        ), commands)
        assertFalse(DesktopMediaCommand.NextTrack in commands)
        assertFalse(DesktopMediaCommand.PreviousTrack in commands)
    }

    @Test fun nextAndPreviousAppearOnlyWhenThePlayerHasThem() {
        val commands = enabledMediaCommands(setOf(
            MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack))
        assertTrue(DesktopMediaCommand.NextTrack in commands)
        assertTrue(DesktopMediaCommand.PreviousTrack in commands)
        assertFalse(DesktopMediaCommand.ChangePosition in commands)
        assertFalse(DesktopMediaCommand.SeekForward in commands)
        assertFalse(DesktopMediaCommand.SeekBackward in commands)
    }

    @Test fun aLiveStreamHasNoSeekCommands() {
        val commands = enabledMediaCommands(setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.NextTrack))
        assertEquals(setOf(DesktopMediaCommand.Play, DesktopMediaCommand.Pause, DesktopMediaCommand.TogglePlayPause,
            DesktopMediaCommand.NextTrack), commands)
    }

    @Test fun playAndPauseCommandsDispatchTheirOwnIntent() {
        val actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause)
        assertEquals(DesktopMediaIntent.Play,
            mediaCommandIntent(DesktopMediaCommand.Play, playing = true, positionMillis = 0, durationMillis = null, eventPositionMillis = null, actions = actions))
        assertEquals(DesktopMediaIntent.Pause,
            mediaCommandIntent(DesktopMediaCommand.Pause, playing = true, positionMillis = 0, durationMillis = null, eventPositionMillis = null, actions = actions))
    }

    @Test fun togglePlayPauseFollowsTheCurrentPlaybackState() {
        val actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause)
        assertEquals(DesktopMediaIntent.Pause,
            mediaCommandIntent(DesktopMediaCommand.TogglePlayPause, playing = true, positionMillis = 0, durationMillis = null, eventPositionMillis = null, actions = actions))
        assertEquals(DesktopMediaIntent.Play,
            mediaCommandIntent(DesktopMediaCommand.TogglePlayPause, playing = false, positionMillis = 0, durationMillis = null, eventPositionMillis = null, actions = actions))
    }

    @Test fun nextAndPreviousIntentsRequireTheirActions() {
        val movie = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo)
        assertNull(mediaCommandIntent(DesktopMediaCommand.NextTrack, playing = true, positionMillis = 0, durationMillis = 1_000, eventPositionMillis = null, actions = movie))
        assertNull(mediaCommandIntent(DesktopMediaCommand.PreviousTrack, playing = true, positionMillis = 0, durationMillis = 1_000, eventPositionMillis = null, actions = movie))
        val series = movie + setOf(MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack)
        assertEquals(DesktopMediaIntent.Next,
            mediaCommandIntent(DesktopMediaCommand.NextTrack, playing = true, positionMillis = 0, durationMillis = 1_000, eventPositionMillis = null, actions = series))
        assertEquals(DesktopMediaIntent.Previous,
            mediaCommandIntent(DesktopMediaCommand.PreviousTrack, playing = true, positionMillis = 0, durationMillis = 1_000, eventPositionMillis = null, actions = series))
    }

    @Test fun aScrubberSeekConvertsSecondsToMillisAndClampsToTheDuration() {
        val actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo)
        assertEquals(DesktopMediaIntent.SeekTo(45_000),
            mediaCommandIntent(DesktopMediaCommand.ChangePosition, playing = true, positionMillis = 0, durationMillis = 120_000, eventPositionMillis = 45_000, actions = actions))
        assertEquals(DesktopMediaIntent.SeekTo(120_000),
            mediaCommandIntent(DesktopMediaCommand.ChangePosition, playing = true, positionMillis = 0, durationMillis = 120_000, eventPositionMillis = 180_000, actions = actions))
        assertEquals(DesktopMediaIntent.SeekTo(0),
            mediaCommandIntent(DesktopMediaCommand.ChangePosition, playing = true, positionMillis = 0, durationMillis = 120_000, eventPositionMillis = -5_000, actions = actions))
        assertNull(mediaCommandIntent(DesktopMediaCommand.ChangePosition, playing = true, positionMillis = 0, durationMillis = 120_000, eventPositionMillis = null, actions = actions))
    }

    @Test fun seekForwardAndBackwardStepTenSecondsWithinTheMedia() {
        val actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo)
        assertEquals(DesktopMediaIntent.SeekTo(40_000),
            mediaCommandIntent(DesktopMediaCommand.SeekForward, playing = true, positionMillis = 30_000, durationMillis = 120_000, eventPositionMillis = null, actions = actions, seekPhase = MediaSeekPhase.Begin))
        assertEquals(DesktopMediaIntent.SeekTo(20_000),
            mediaCommandIntent(DesktopMediaCommand.SeekBackward, playing = true, positionMillis = 30_000, durationMillis = 120_000, eventPositionMillis = null, actions = actions, seekPhase = MediaSeekPhase.Begin))
        assertEquals(DesktopMediaIntent.SeekTo(0),
            mediaCommandIntent(DesktopMediaCommand.SeekBackward, playing = true, positionMillis = 2_000, durationMillis = 120_000, eventPositionMillis = null, actions = actions, seekPhase = MediaSeekPhase.Begin))
        assertEquals(DesktopMediaIntent.SeekTo(120_000),
            mediaCommandIntent(DesktopMediaCommand.SeekForward, playing = true, positionMillis = 115_000, durationMillis = 120_000, eventPositionMillis = null, actions = actions, seekPhase = MediaSeekPhase.Begin))
        assertEquals(DesktopMediaSeekStepMillis, 10_000L)
    }

    @Test fun holdingASeekKeyStepsOnceWhenTheHoldBegins() {
        val actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo)
        fun hold(command: DesktopMediaCommand) = listOf(0L, 1L, 2L, null).map { type ->
            mediaCommandIntent(command, playing = true, positionMillis = 30_000, durationMillis = 120_000,
                eventPositionMillis = null, actions = actions, seekPhase = MediaSeekPhase.of(type))
        }
        assertEquals(listOf(DesktopMediaIntent.SeekTo(40_000), DesktopMediaIntent.Ignore, null, null),
            hold(DesktopMediaCommand.SeekForward))
        assertEquals(listOf(DesktopMediaIntent.SeekTo(20_000), DesktopMediaIntent.Ignore, null, null),
            hold(DesktopMediaCommand.SeekBackward))
    }

    @Test fun aLiveOrUnseekableStateDisablesEverySeekCommand() {
        val live = setOf(MediaSessionAction.Play, MediaSessionAction.Pause)
        assertNull(mediaCommandIntent(DesktopMediaCommand.ChangePosition, playing = true, positionMillis = 0, durationMillis = null, eventPositionMillis = 45_000, actions = live))
        assertNull(mediaCommandIntent(DesktopMediaCommand.SeekForward, playing = true, positionMillis = 0, durationMillis = null, eventPositionMillis = null, actions = live, seekPhase = MediaSeekPhase.Begin))
        assertNull(mediaCommandIntent(DesktopMediaCommand.SeekBackward, playing = true, positionMillis = 0, durationMillis = null, eventPositionMillis = null, actions = live, seekPhase = MediaSeekPhase.Begin))
    }

    @Test fun aSeekableStreamWithUnknownDurationStillAcceptsAScrubbedPosition() {
        val actions = setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo)
        assertEquals(DesktopMediaIntent.SeekTo(45_000),
            mediaCommandIntent(DesktopMediaCommand.ChangePosition, playing = true, positionMillis = 0, durationMillis = null, eventPositionMillis = 45_000, actions = actions))
    }

    @Test fun nowPlayingCarriesTitleSeriesEpisodeAndPosition() {
        val info = requireNotNull(desktopNowPlayingInfo(state(positionMillis = 61_500, durationMillis = 120_000, playbackRate = 1.25)))
        assertEquals(title, info.title)
        assertEquals("Example Show", info.artist)
        assertEquals("S1 E1", info.album)
        assertEquals(61.5, info.elapsedSeconds)
        assertEquals(120.0, info.durationSeconds)
        assertEquals(1.25, info.playbackRate)
        assertFalse(info.live)
    }

    @Test fun nowPlayingSlowsTheRateToZeroWhilePaused() {
        val info = requireNotNull(desktopNowPlayingInfo(state(playing = false, playbackRate = 1.5)))
        assertEquals(0.0, info.playbackRate)
        assertEquals(DesktopPlaybackState.Paused, desktopPlaybackState(state(playing = false)))
    }

    @Test fun nowPlayingMarksAPositionlessStreamAsLive() {
        val info = requireNotNull(desktopNowPlayingInfo(state(durationMillis = null, metadata = metadata.copy(artist = null, album = null))))
        assertTrue(info.live)
        assertNull(info.durationSeconds)
        assertEquals(0.0, info.elapsedSeconds)
        assertEquals(DesktopPlaybackState.Playing, desktopPlaybackState(state(durationMillis = null)))
    }

    @Test fun nowPlayingSelectsThePosterArtworkAndItsBounds() {
        val info = requireNotNull(desktopNowPlayingInfo(state()))
        assertEquals(DesktopNowPlayingArtwork("https://media.example/poster.webp", 512.0, 768.0), info.artwork)
        val landscapeOnly = state(metadata = metadata.copy(artwork = listOf(MediaSessionArtwork("https://media.example/landscape.webp", "512x288"))))
        assertEquals(DesktopNowPlayingArtwork("https://media.example/landscape.webp", 512.0, 288.0),
            requireNotNull(desktopNowPlayingInfo(landscapeOnly)).artwork)
        val noArtwork = state(metadata = metadata.copy(artwork = emptyList()))
        assertNull(requireNotNull(desktopNowPlayingInfo(noArtwork)).artwork)
    }

    @Test fun missingMetadataClearsNowPlayingAndStopsPlayback() {
        assertNull(desktopNowPlayingInfo(null))
        assertEquals(DesktopPlaybackState.Stopped, desktopPlaybackState(null))
        assertEquals(1L, DesktopPlaybackState.Playing.rawValue)
        assertEquals(2L, DesktopPlaybackState.Paused.rawValue)
        assertEquals(3L, DesktopPlaybackState.Stopped.rawValue)
    }

    @Test fun artworkBoundsFallBackToASquareWhenTheSizeIsMissingOrInvalid() {
        assertEquals(512.0 to 768.0, mediaArtworkBounds("512x768"))
        assertEquals(512.0 to 512.0, mediaArtworkBounds(null))
        assertEquals(512.0 to 512.0, mediaArtworkBounds(""))
        assertEquals(512.0 to 512.0, mediaArtworkBounds("wide"))
        assertEquals(512.0 to 512.0, mediaArtworkBounds("0x768"))
        assertEquals(512.0 to 512.0, mediaArtworkBounds("-512x768"))
    }

    @Test fun theSharedStateMappingFeedsNowPlaying() {
        val sessionMetadata = requireNotNull(mediaSessionMetadata(null, null, null, null, title))
        val shared = requireNotNull(mediaSessionState(MediaSessionSnapshot(
            metadata = sessionMetadata,
            live = false,
            ended = false,
            stopped = false,
            paused = true,
            positionMillis = 10_000,
            durationMillis = 60_000,
            playbackRate = 1.0,
            seekable = true,
            next = true,
            previous = false,
        )))
        val info = requireNotNull(desktopNowPlayingInfo(shared))
        assertEquals(title, info.title)
        assertEquals(10.0, info.elapsedSeconds)
        assertEquals(60.0, info.durationSeconds)
        assertEquals(0.0, info.playbackRate)
        assertTrue(shared.actions.containsAll(setOf(MediaSessionAction.SeekTo, MediaSessionAction.NextTrack)))
        assertFalse(shared.actions.contains(MediaSessionAction.PreviousTrack))
    }

    @Test fun anArtworkFileIsReadFromDisk() = runBlocking {
        val file = Files.createTempFile("viptv-media-session-", ".webp")
        try {
            val bytes = byteArrayOf(1, 2, 3, 4, 5)
            Files.write(file, bytes)
            assertContentEquals(bytes, fetchMediaSessionArtwork(file.toUri().toString()))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun theMacNowPlayingKillSwitchHonorsThePropertyThenTheEnvironment() {
        assertTrue(macNowPlayingEnabled(property = null, environment = null))
        assertTrue(macNowPlayingEnabled(property = "1", environment = null))
        assertTrue(macNowPlayingEnabled(property = null, environment = "true"))
        assertTrue(macNowPlayingEnabled(property = "1", environment = "0"))
        assertFalse(macNowPlayingEnabled(property = "0", environment = null))
        assertFalse(macNowPlayingEnabled(property = null, environment = "0"))
        assertFalse(macNowPlayingEnabled(property = null, environment = " OFF "))
        assertFalse(macNowPlayingEnabled(property = "false", environment = "1"))
    }

    @Test fun anUnreadableArtworkUrlYieldsNothing() = runBlocking {
        assertNull(fetchMediaSessionArtwork("file:///does/not/exist/viptv-poster.webp"))
        assertNull(fetchMediaSessionArtwork("ftp://media.example/poster.webp"))
        assertNull(fetchMediaSessionArtwork("not a url"))
    }
}
