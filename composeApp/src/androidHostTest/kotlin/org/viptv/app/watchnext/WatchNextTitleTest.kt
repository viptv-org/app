package org.viptv.app.watchnext

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.viptv.app.components.WATCHED_BADGE
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.state.HomeScreenOwner
import org.viptv.app.state.PROGRESS_OF_UNKNOWN_LENGTH
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.ContinuationStatus
import org.viptv.engine.wire.HistoryEntry
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class WatchNextTitleTest {
    private val application = RuntimeEnvironment.getApplication()
    private val activity = "org.viptv.experiment.MainActivity"

    @After fun detach() { AndroidWatchNext.shelf = null }

    private fun row(card: Card, status: ContinuationStatus = if (card.progress == null) ContinuationStatus.NEXT else ContinuationStatus.RESUME) =
        watchNextTitles(listOf(entry(card, 7, status))).single().contentValues("key", WATCHED_AT, Intent("open"))

    @Test fun anInProgressMovieContinues() {
        val row = row(movie("Film", 0.25).copy(description = "About a film"))
        assertEquals(0, row.getAsInteger("watch_next_type"))
        assertEquals(0, row.getAsInteger("type"))
        assertEquals(1_500_000, row.getAsInteger("last_playback_position_millis"))
        assertEquals(6_000_000, row.getAsInteger("duration_millis"))
        assertEquals("About a film", row.getAsString("short_description"))
        assertEquals("key", row.getAsString("internal_provider_id"))
        assertEquals("key", row.getAsString("content_id"))
        assertNull(row.getAsString("season_display_number"))
    }

    @Test fun aPlaceOfUnknownLengthContinuesWithoutABar() {
        val film = movie("Film", PROGRESS_OF_UNKNOWN_LENGTH)
        val saved = entry(film.copy(progress = null), 7, ContinuationStatus.RESUME)
        val fromServer = watchNextTitles(listOf(saved.copy(record = saved.record.copy(position_millis = 300_000, duration_millis = 0))))
        val onDevice = localWatchNextTitles(listOf(film), listOf(HistoryDisplay(HistoryEntry(film, WATCHED_AT), "Today")))
        for (titles in listOf(fromServer, onDevice)) {
            val row = titles.single().contentValues("key", WATCHED_AT, Intent("open"))
            assertEquals(0, row.getAsInteger("watch_next_type"))
            assertNull(row.getAsString("last_playback_position_millis"))
            assertNull(row.getAsString("duration_millis"))
        }
    }

    @Test fun anUpNextEpisodeIsNext() {
        val row = row(episode("Show", 4))
        assertEquals(1, row.getAsInteger("watch_next_type"))
        assertEquals(3, row.getAsInteger("type"))
        assertEquals("1", row.getAsString("season_display_number"))
        assertEquals("4", row.getAsString("episode_display_number"))
        assertNull(row.getAsString("last_playback_position_millis"))
        assertNull(row.getAsString("duration_millis"))
    }

    @Test fun titlesWithNothingToPlayAreLeftOut() {
        val watched = episode("Show", 4).copy(badges = listOf(WATCHED_BADGE))
        assertEquals(emptyList(), watchNextTitles(listOf(
            entry(watched, 6, ContinuationStatus.CAUGHTUP), entry(episode("Soon", 1), 5, ContinuationStatus.UPCOMING),
            entry(episode("Gone", 1), 4, ContinuationStatus.UNAVAILABLE), entry(episode("Unsure", 1), 3, ContinuationStatus.PENDING),
            entry(movie("Done").copy(badges = listOf(WATCHED_BADGE), progress = null), 2), entry(movie("Credits", 0.95), 1))))
    }

    @Test fun aSeriesHasOneCard() {
        assertEquals(listOf(4L), watchNextTitles(listOf(entry(episode("Show", 4), 6), entry(episode("Show", 2, 0.4), 5)))
            .map { it.card.identity.episode?.episode })
    }

    @Test fun artworkIsWideWhereTheAppHasItAndAPosterOtherwise() {
        val wide = row(movie("Film"))
        assertEquals(0, wide.getAsInteger("poster_art_aspect_ratio"))
        assertTrue("Film.jpg" in Uri.decode(wide.getAsString("poster_art_uri")))
        val poster = row(movie("Film").copy(landscape = null))
        assertEquals(4, poster.getAsInteger("poster_art_aspect_ratio"))
        assertTrue("Film-poster.jpg" in Uri.decode(poster.getAsString("poster_art_uri")))
    }

    @Test fun onlyPublicHttpsArtworkWithoutASecretReachesTheProvider() {
        val proxied = row(movie("Film").copy(landscape = "https://wsrv.nl/?url=https://simkl.in/fanart/12/34_medium.webp&output=webp"))
        assertTrue(proxied.getAsString("poster_art_uri").startsWith("https://"))
        for (secret in listOf("https://watch.example/api/images/simkl/fanart/12/34_medium.webp", "https://art.example/key-123/film.jpg",
            "https://image.tmdb.org/t/p/original/film.jpg?api_key=key-123", "https://user:key-123@image.tmdb.org/film.jpg",
            "http://image.tmdb.org/t/p/original/film.jpg", "https://wsrv.nl/?url=https://art.example/key-123/film.jpg", "/api/images/a.webp")) {
            val row = row(movie("Film").copy(landscape = secret, poster = secret))
            assertNull(row.getAsString("poster_art_uri"), secret)
            assertNull(row.getAsString("poster_art_aspect_ratio"), secret)
        }
    }

    @Test fun engagementFollowsTheAppsOrderAndKeepsRealTimesWhereItCan() {
        val titles = watchNextTitles(listOf(entry(episode("New episode", 5), 1), entry(movie("Film"), 20), entry(movie("Older"), 10)))
        assertEquals(listOf(21L, 20L, 10L), engagementTimes(titles).map { it - WATCHED_AT })
    }

    @Test fun aCardOpensItsTitleAndNamesNeitherItNorTheProfile() {
        WatchNextFixture().use { tv ->
            AndroidWatchNext.attach(application, activity)
            val owner = HomeScreenOwner("https://watch.example", "account-7", "profile-9")
            assertNotNull(AndroidWatchNext.shelf).show(owner, watchNextTitles(listOf(entry(movie("Film"), 1))))
            val row = tv.provider.row("Film")
            val everything = row.valueSet().filterNot { it.key == "title" || it.key == "poster_art_uri" }.joinToString()
            for (private in listOf("watch.example", "account-7", "profile-9", "id-Film", "addon:1")) assertFalse(private in everything, private)
            val intent = Intent.parseUri(row.openUri(), Intent.URI_INTENT_SCHEME)
            assertEquals(activity, intent.component?.className)
            assertEquals(application.packageName, intent.component?.packageName)
            AndroidWatchNext.open(tv.controller, Intent(intent).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
            assertNull(tv.controller.pendingHomeScreenTitle, "Recents reopens the app, not the card")
            AndroidWatchNext.open(tv.controller, intent)
            assertEquals("Film", tv.controller.pendingHomeScreenTitle?.card?.title)
        }
    }

    @Test fun phonesAndFireTvHaveNoRow() {
        WatchNextFixture().use { tv ->
            assertNull(AndroidWatchNext.follow(tv.controller, tv.scope), "never attached on a phone or tablet")
            shadowOf(application.packageManager as PackageManager).setSystemFeature("amazon.hardware.fire_tv", true)
            AndroidWatchNext.attach(application, activity)
            assertNull(AndroidWatchNext.follow(tv.controller, tv.scope))
        }
    }
}
