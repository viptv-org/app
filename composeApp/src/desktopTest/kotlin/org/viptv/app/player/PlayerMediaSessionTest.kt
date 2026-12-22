package org.viptv.app.player

import org.viptv.app.features.player.previousEpisodeBefore
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerMediaSessionTest {
    private val poster = "https://media.example/poster.jpg"
    private val landscape = "https://media.example/landscape.jpg"

    private fun movie(title: String = "Movie", posterUrl: String? = poster, landscapeUrl: String? = landscape) =
        Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "fixture", title = title, badges = emptyList(),
            poster = posterUrl, landscape = landscapeUrl)

    private fun episode(number: Long) = Card(
        MediaIdentity("show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        provider_id = "fixture", title = "Episode $number", badges = emptyList(), poster = poster, landscape = landscape,
    )

    @Test fun anEpisodeExposesItsTitleSeriesEpisodeNumberAndArtwork() {
        val metadata = requireNotNull(mediaSessionMetadata(episode(3), episode(3), "Example Show", null, null))
        assertEquals("Episode 3", metadata.title)
        assertEquals("Example Show", metadata.artist)
        assertEquals("S1 E3", metadata.album)
        assertEquals(MediaSessionKind.Episode, metadata.kind)
        assertEquals(listOf(MediaSessionArtwork(poster, "512x768"), MediaSessionArtwork(landscape, "512x288", landscape = true)), metadata.artwork)
    }

    @Test fun anEpisodeUsesTheEnrichedTitleAsSeriesWhenNoSeriesNameWasResolved() {
        val current = episode(3)
        val enriched = current.copy(title = "Example Show")
        val metadata = requireNotNull(mediaSessionMetadata(current, enriched, null, null, null))
        assertEquals("Episode 3", metadata.title)
        assertEquals("Example Show", metadata.artist)
    }

    @Test fun aMovieExposesItsTitleAndArtworkWithoutSeriesOrEpisode() {
        val metadata = requireNotNull(mediaSessionMetadata(movie(), movie(), null, null, null))
        assertEquals("Movie", metadata.title)
        assertNull(metadata.artist)
        assertNull(metadata.album)
        assertEquals(MediaSessionKind.Movie, metadata.kind)
        assertEquals(listOf(poster, landscape), metadata.artwork.map { it.url })
    }

    @Test fun repeatedArtworkUrlsAppearOnce() {
        val metadata = requireNotNull(mediaSessionMetadata(movie(posterUrl = poster, landscapeUrl = poster), null, null, null, null))
        assertEquals(listOf(poster), metadata.artwork.map { it.url })
    }

    @Test fun aLiveChannelExposesItsChannelNameProgrammeAndArtwork() {
        val channel = Card(MediaIdentity("live-1", "live", emptyList()), provider_id = "fixture", title = "Channel 1", badges = emptyList(), poster = poster)
        val metadata = requireNotNull(mediaSessionMetadata(channel, channel, null, "Channel 1 HD", null, "The Nine O'Clock News"))
        assertEquals("Channel 1 HD", metadata.title)
        assertEquals("The Nine O'Clock News", metadata.artist)
        assertEquals(MediaSessionKind.Channel, metadata.kind)
        assertEquals(listOf(poster), metadata.artwork.map { it.url })
    }

    @Test fun aLiveChannelWithoutAGuideHasNoProgrammeLine() {
        val channel = Card(MediaIdentity("live-1", "live", emptyList()), provider_id = "fixture", title = "Channel 1", badges = emptyList())
        assertNull(requireNotNull(mediaSessionMetadata(channel, channel, null, "Channel 1", null)).artist)
    }

    @Test fun theProgrammePlayingNowIsTheOneWhoseSlotContainsTheClock() {
        fun programme(title: String, start: Long, end: Long) =
            org.viptv.engine.wire.LiveProgram(id = title, title = title, start_millis = start, end_millis = end)
        val programs = listOf(programme("Earlier", 0, 1_000), programme("Now", 1_000, 2_000), programme("Later", 2_000, 3_000))
        assertEquals("Now", liveProgrammeTitle(programs, 1_500))
        assertNull(liveProgrammeTitle(programs, 3_500))
        assertNull(liveProgrammeTitle(emptyList(), 1_500))
    }

    @Test fun aPlaybackWithoutAnyTitleExposesNothing() {
        assertNull(mediaSessionMetadata(null, null, null, null, null))
        assertNull(mediaSessionMetadata(movie(title = " "), null, null, null, " "))
    }

    @Test fun theFallbackPlaybackTitleIsUsedWhenNoCardIsAvailable() {
        val metadata = requireNotNull(mediaSessionMetadata(null, null, null, null, "Playback Title"))
        assertEquals("Playback Title", metadata.title)
        assertEquals(MediaSessionKind.Video, metadata.kind)
        assertTrue(metadata.artwork.isEmpty())
    }

    @Test fun aPausedVodRegistersPlayPauseSeekNextAndPreviousWithAFinitePosition() {
        val metadata = requireNotNull(mediaSessionMetadata(movie(), movie(), null, null, null))
        val state = requireNotNull(mediaSessionState(MediaSessionSnapshot(
            metadata = metadata, live = false, ended = false, stopped = false, paused = true,
            positionMillis = 2_400, durationMillis = 2_000, playbackRate = 1.5, seekable = true, next = true, previous = true,
        )))
        assertEquals(false, state.playing)
        assertEquals(MediaSessionPosition(2_000, 2_000, 1.5), state.position)
        assertEquals(setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo,
            MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack), state.actions)
    }

    @Test fun aPlayingMovieRegistersOnlyTheActionsItSupports() {
        val metadata = requireNotNull(mediaSessionMetadata(movie(), movie(), null, null, null))
        val state = requireNotNull(mediaSessionState(MediaSessionSnapshot(
            metadata = metadata, live = false, ended = false, stopped = false, paused = false,
            positionMillis = 500, durationMillis = 1_000, playbackRate = 1.0, seekable = true, next = false, previous = false,
        )))
        assertEquals(true, state.playing)
        assertEquals(setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo), state.actions)
    }

    @Test fun unknownDurationOmitsPositionStateButKeepsPlayPauseAndSeek() {
        val metadata = requireNotNull(mediaSessionMetadata(movie(), movie(), null, null, null))
        val state = requireNotNull(mediaSessionState(MediaSessionSnapshot(
            metadata = metadata, live = false, ended = false, stopped = false, paused = false,
            positionMillis = 500, durationMillis = null, playbackRate = 1.0, seekable = true, next = false, previous = false,
        )))
        assertNull(state.position)
        assertEquals(setOf(MediaSessionAction.Play, MediaSessionAction.Pause, MediaSessionAction.SeekTo), state.actions)
    }

    @Test fun liveProgressFactsWithAGrowingWindowKeepTheChannelMetadataEqual() {
        val channel = Card(MediaIdentity("live-1", "live", emptyList()), provider_id = "fixture", title = "Channel 1", badges = emptyList(), poster = poster)
        fun state(windowMillis: Long) = requireNotNull(mediaSessionState(MediaSessionSnapshot(
            metadata = requireNotNull(mediaSessionMetadata(channel, channel, null, "Channel 1 HD", null, "The Nine O'Clock News")),
            live = true, ended = false, stopped = false, paused = false,
            positionMillis = 30_000, durationMillis = windowMillis, playbackRate = 1.0, seekable = false, next = false, previous = false,
        )))
        val first = state(600_000)
        val later = state(960_000)
        assertEquals(first.metadata, later.metadata)
        assertNull(first.position)
        assertNull(later.position)
    }

    @Test fun aGrowingPlaylistDurationChangesThePositionNotTheMetadata() {
        fun state(observedMillis: Long) = requireNotNull(mediaSessionState(MediaSessionSnapshot(
            metadata = requireNotNull(mediaSessionMetadata(movie(), movie(), null, null, null)),
            live = false, ended = false, stopped = false, paused = false,
            positionMillis = 120_000, durationMillis = observedMillis, playbackRate = 1.0, seekable = true, next = false, previous = false,
        )))
        val first = state(600_000)
        val later = state(1_200_000)
        assertEquals(first.metadata, later.metadata)
        assertEquals(1_200_000L, requireNotNull(later.position).durationMillis)
    }

    @Test fun aLiveStreamHasNoPositionOrSeekAction() {
        val channel = Card(MediaIdentity("live-1", "live", emptyList()), provider_id = "fixture", title = "Channel 1", badges = emptyList())
        val metadata = requireNotNull(mediaSessionMetadata(channel, channel, null, "Channel 1", null))
        val state = requireNotNull(mediaSessionState(MediaSessionSnapshot(
            metadata = metadata, live = true, ended = false, stopped = false, paused = false,
            positionMillis = 500, durationMillis = 60_000, playbackRate = 1.0, seekable = false, next = true, previous = true,
        )))
        assertNull(state.position)
        assertEquals(setOf(MediaSessionAction.Play, MediaSessionAction.Pause,
            MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack), state.actions)
    }

    @Test fun endedStoppedOrUntitledPlaybackClearsTheSession() {
        val metadata = requireNotNull(mediaSessionMetadata(movie(), movie(), null, null, null))
        fun snapshot(metadata: MediaSessionMetadata?, ended: Boolean = false, stopped: Boolean = false) = MediaSessionSnapshot(
            metadata = metadata, live = false, ended = ended, stopped = stopped, paused = false,
            positionMillis = 500, durationMillis = 1_000, playbackRate = 1.0, seekable = true, next = false, previous = false,
        )
        assertNull(mediaSessionState(snapshot(metadata, ended = true)))
        assertNull(mediaSessionState(snapshot(metadata, stopped = true)))
        assertNull(mediaSessionState(snapshot(null)))
    }

    @Test fun anInvalidPlaybackRateFallsBackToOne() {
        val metadata = requireNotNull(mediaSessionMetadata(movie(), movie(), null, null, null))
        val state = requireNotNull(mediaSessionState(MediaSessionSnapshot(
            metadata = metadata, live = false, ended = false, stopped = false, paused = false,
            positionMillis = 0, durationMillis = 1_000, playbackRate = 0.0, seekable = true, next = false, previous = false,
        )))
        assertEquals(1.0, requireNotNull(state.position).playbackRate)
    }

    @Test fun thePreviousEpisodeIsTheOneBeforeTheCurrentEpisode() {
        val parent = MediaIdentity("show", "series", emptyList())
        val origin = org.viptv.engine.wire.MetadataOrigin("meta", "connection", "a".repeat(32))
        fun card(number: Long) = Card(
            MediaIdentity("show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
            provider_id = "fixture", title = "Episode $number", badges = emptyList(), parent_identity = parent, metadata_origin = origin,
        )
        val episodes = listOf(card(3), card(1), card(2))
        assertEquals(card(1), previousEpisodeBefore(card(2), episodes))
        assertNull(previousEpisodeBefore(card(1), episodes))
        assertNull(previousEpisodeBefore(card(4), episodes))
    }
}
