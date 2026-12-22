package org.viptv.app.player

import androidx.media3.common.MediaMetadata
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidSessionMetadataTest {
    private val poster = "https://media.example/poster.jpg"
    private val landscape = "https://media.example/landscape.jpg"

    private fun artwork(posterUrl: String? = poster, landscapeUrl: String? = landscape) = listOfNotNull(
        posterUrl?.let { MediaSessionArtwork(it, "512x768") },
        landscapeUrl?.let { MediaSessionArtwork(it, "512x288", landscape = true) },
    )

    private fun media3(metadata: MediaSessionMetadata) = requireNotNull(media3Metadata(metadata))

    @Test fun anEpisodeShowsItsSeriesEpisodeLineArtworkAndType() {
        val metadata = media3(MediaSessionMetadata("The Long Night", "Example Show", "S1 E3", MediaSessionKind.Episode, artwork = artwork()))
        assertEquals("Example Show", metadata.title)
        assertEquals("Example Show", metadata.displayTitle)
        assertEquals("S1 E3 · The Long Night", metadata.artist)
        assertEquals("S1 E3 · The Long Night", metadata.subtitle)
        assertEquals("S1 E3", metadata.albumTitle)
        assertEquals(landscape, metadata.artworkUri.toString())
        assertEquals(MediaMetadata.MEDIA_TYPE_TV_SHOW, metadata.mediaType)
    }

    @Test fun theItemCarriesNoLengthBecauseTheSessionPlayerReportsIt() {
        val episode = media3(MediaSessionMetadata("The Long Night", "Example Show", "S1 E3", MediaSessionKind.Episode, artwork = artwork()))
        val movie = media3(MediaSessionMetadata("Movie", kind = MediaSessionKind.Movie, artwork = artwork()))
        val live = media3(MediaSessionMetadata("Channel 1 HD", "The Nine O'Clock News", kind = MediaSessionKind.Channel, artwork = artwork()))
        assertNull(episode.durationMs)
        assertNull(movie.durationMs)
        assertNull(live.durationMs)
    }

    @Test fun anEpisodeWithoutASeriesNameFallsBackToItsOwnTitle() {
        val metadata = media3(MediaSessionMetadata("Episode 3", null, "S1 E3", MediaSessionKind.Episode, artwork = artwork()))
        assertEquals("Episode 3", metadata.title)
        assertEquals("S1 E3 · Episode 3", metadata.artist)
    }

    @Test fun aMovieShowsItsTitleLandscapeArtworkAndType() {
        val metadata = media3(MediaSessionMetadata("Movie", kind = MediaSessionKind.Movie, artwork = artwork()))
        assertEquals("Movie", metadata.title)
        assertEquals("Movie", metadata.displayTitle)
        assertNull(metadata.artist)
        assertNull(metadata.subtitle)
        assertNull(metadata.albumTitle)
        assertEquals(landscape, metadata.artworkUri.toString())
        assertEquals(MediaMetadata.MEDIA_TYPE_MOVIE, metadata.mediaType)
    }

    @Test fun aMovieWithOnlyAPosterUsesThePoster() {
        val metadata = media3(MediaSessionMetadata("Movie", kind = MediaSessionKind.Movie, artwork = artwork(landscapeUrl = null)))
        assertEquals(poster, metadata.artworkUri.toString())
    }

    @Test fun aTitleWithoutArtworkClearsTheArtworkInsteadOfKeepingTheLastPicture() {
        val previous = media3(MediaSessionMetadata("Previous", kind = MediaSessionKind.Movie, artwork = artwork()))
        assertNotNull(previous.artworkUri)
        val next = media3(MediaSessionMetadata("Next", kind = MediaSessionKind.Movie))
        assertNull(next.artworkUri)
    }

    @Test fun aLiveChannelShowsTheChannelAndCurrentProgramme() {
        val metadata = media3(MediaSessionMetadata("Channel 1 HD", "The Nine O'Clock News", kind = MediaSessionKind.Channel, artwork = artwork()))
        assertEquals("Channel 1 HD", metadata.title)
        assertEquals("The Nine O'Clock News", metadata.artist)
        assertEquals(MediaMetadata.MEDIA_TYPE_TV_CHANNEL, metadata.mediaType)
        assertEquals(landscape, metadata.artworkUri.toString())
    }

    @Test fun anUndescribedPlaybackClearsTheMetadata() {
        assertNull(media3Metadata(null))
    }

    @Test fun theSessionMetadataCarriesNoProviderOrStreamDetails() {
        val card = Card(MediaIdentity("show:1:3", "series", emptyList(), EpisodeCoordinates("aired", 1, 3)),
            provider_id = "some-provider", title = "The Long Night", subtitle = "some-provider stream", badges = emptyList(),
            poster = poster, landscape = landscape)
        val shared = requireNotNull(mediaSessionMetadata(card, card, "Example Show", null, "Stream source title", null))
        val metadata = requireNotNull(media3Metadata(shared))
        val shown = listOfNotNull(metadata.title, metadata.displayTitle, metadata.artist, metadata.subtitle, metadata.albumTitle,
            metadata.artworkUri?.toString()).map { it.toString() }
        assertEquals(listOf("Example Show", "Example Show", "S1 E3 · The Long Night", "S1 E3 · The Long Night", "S1 E3", landscape), shown)
    }
}
