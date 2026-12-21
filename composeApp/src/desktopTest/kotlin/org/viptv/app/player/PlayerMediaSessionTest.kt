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
        assertEquals(listOf(MediaSessionArtwork(poster, "512x768"), MediaSessionArtwork(landscape, "512x288")), metadata.artwork)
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
        assertEquals(listOf(poster, landscape), metadata.artwork.map { it.url })
    }

    @Test fun repeatedArtworkUrlsAppearOnce() {
        val metadata = requireNotNull(mediaSessionMetadata(movie(posterUrl = poster, landscapeUrl = poster), null, null, null, null))
        assertEquals(listOf(poster), metadata.artwork.map { it.url })
    }

    @Test fun aLiveChannelExposesItsChannelNameAndArtwork() {
        val channel = Card(MediaIdentity("live-1", "live", emptyList()), provider_id = "fixture", title = "Channel 1", badges = emptyList(), poster = poster)
        val metadata = requireNotNull(mediaSessionMetadata(channel, channel, null, "Channel 1 HD", null))
        assertEquals("Channel 1 HD", metadata.title)
        assertNull(metadata.artist)
        assertEquals(listOf(poster), metadata.artwork.map { it.url })
    }

    @Test fun aPlaybackWithoutAnyTitleExposesNothing() {
        assertNull(mediaSessionMetadata(null, null, null, null, null))
        assertNull(mediaSessionMetadata(movie(title = " "), null, null, null, " "))
    }

    @Test fun theFallbackPlaybackTitleIsUsedWhenNoCardIsAvailable() {
        val metadata = requireNotNull(mediaSessionMetadata(null, null, null, null, "Playback Title"))
        assertEquals("Playback Title", metadata.title)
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
