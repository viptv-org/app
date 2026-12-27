package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BrowserSourceEndTest {
    private val length = 7_200_000L
    private val minute = 60_000L

    private fun film(uri: String = "https://media.test/film.webm", listed: Long? = null, offset: Long = 0, live: Boolean = false) =
        PlaybackInput("film", uri, durationMillis = listed, timelineOffsetMillis = offset, live = live)

    private fun PlaybackInput.endsAfter(place: Long, own: Long? = length, atTheEnd: Long = own ?: place): PlayerFact {
        val end = BrowserSourceEnd(this)
        end.loaded(own)
        end.progress(place, own, ended = false)
        end.progress(atTheEnd, atTheEnd, ended = true)
        return end.ended()
    }

    private val whole = PlayerFact.Status("Ended")

    @Test fun aCutIsAFailureAndTheJumpToTheFullLengthIsNeverAPlace() {
        val input = film()
        val end = BrowserSourceEnd(input)
        end.loaded(length)
        assertEquals(PlayerFact.Progress(30 * minute, length), end.progress(30 * minute, length, ended = false))
        assertNull(end.progress(length, length, ended = true))
        assertNull(end.paused(ended = true), "nobody pressed pause")
        assertEquals(PlayerFact.Failed, end.ended())
        assertEquals(PlaybackErrorDetail(SOURCE_CUT), input.failureDetail)
    }

    @Test fun aFilmPlayedToItsEndEnds() {
        for (place in listOf(length - 200, length - minute + 1)) {
            val input = film()
            assertEquals(whole, input.endsAfter(place), "$place")
            assertNull(input.failureDetail)
        }
        val end = BrowserSourceEnd(film())
        end.loaded(length)
        end.progress(length - 200, length, ended = false)
        assertEquals(PlayerFact.Progress(length, length), end.progress(length, length, ended = true))
        assertEquals(PlayerFact.Status("Paused"), end.paused(ended = true))
    }

    @Test fun aViewerWhoPausesOrSkipsToTheEndIsBelieved() {
        val end = BrowserSourceEnd(film())
        end.loaded(length)
        end.progress(30 * minute, length, ended = false)
        assertEquals(PlayerFact.Status("Paused"), end.paused(ended = false))
        end.sought(length)
        assertEquals(PlayerFact.Progress(length, length), end.progress(length, length, ended = true))
        assertEquals(whole, end.ended())
    }

    @Test fun aSkipIntoTheMissingPartIsStillACut() {
        val end = BrowserSourceEnd(film())
        end.loaded(length)
        end.progress(30 * minute, length, ended = false)
        end.sought(90 * minute)
        assertEquals(PlayerFact.Failed, end.ended())
    }

    @Test fun theListedLengthCountsWhenTheFileNamesNone() {
        assertEquals(PlayerFact.Failed, film(listed = length).endsAfter(30 * minute, own = null))
        assertEquals(whole, film().endsAfter(30 * minute, own = null), "no length at all")
        assertEquals(whole, film(listed = length + 10 * minute).endsAfter(length - 200), "the file's own length comes first")
        assertEquals(whole, film(listed = length, offset = 90 * minute).endsAfter(30 * minute - 200, own = null), "media that begins at a skip")
    }

    @Test fun playlistsAndLiveChannelsKeepTheirEnd() {
        assertEquals(whole, film("https://media.test/film.m3u8").endsAfter(30 * minute))
        assertEquals(whole, film(live = true).endsAfter(30 * minute))
    }
}
