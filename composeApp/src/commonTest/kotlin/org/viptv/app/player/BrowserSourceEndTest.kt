package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BrowserSourceEndTest {
    private val fullLength = 7_200_000L
    private val minute = 60_000L

    private fun film(uri: String = "https://media.test/film.webm", listed: Long? = null, offset: Long = 0, live: Boolean = false) =
        PlaybackInput("film", uri, durationMillis = listed, timelineOffsetMillis = offset, live = live)

    private fun PlaybackInput.endsAfter(place: Long, own: Long? = fullLength, atTheEnd: Long = own ?: place): PlayerFact {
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
        end.loaded(fullLength)
        assertEquals(PlayerFact.Progress(30 * minute, fullLength), end.progress(30 * minute, fullLength, ended = false))
        assertNull(end.progress(fullLength, fullLength, ended = true))
        assertNull(end.paused(ended = true), "nobody pressed pause")
        assertEquals(PlayerFact.Failed, end.ended())
        assertEquals(PlaybackErrorDetail(SOURCE_CUT), input.failureDetail)
    }

    @Test fun aFilmPlayedToItsEndEnds() {
        for (place in listOf(fullLength - 200, fullLength - minute + 1)) {
            val input = film()
            assertEquals(whole, input.endsAfter(place), "$place")
            assertNull(input.failureDetail)
        }
        val end = BrowserSourceEnd(film())
        end.loaded(fullLength)
        end.progress(fullLength - 200, fullLength, ended = false)
        assertEquals(PlayerFact.Progress(fullLength, fullLength), end.progress(fullLength, fullLength, ended = true))
        assertEquals(PlayerFact.Status("Paused"), end.paused(ended = true))
    }

    @Test fun aViewerWhoPausesOrSkipsToTheEndIsBelieved() {
        val end = BrowserSourceEnd(film())
        end.loaded(fullLength)
        end.progress(30 * minute, fullLength, ended = false)
        assertEquals(PlayerFact.Status("Paused"), end.paused(ended = false))
        for (place in listOf(fullLength - 5_000, fullLength)) {
            end.sought(place)
            assertEquals(PlayerFact.Progress(fullLength, fullLength), end.progress(fullLength, fullLength, ended = true))
            assertEquals(whole, end.ended(), "$place")
            end.sought(0)
        }
    }

    @Test fun aSkipIntoTheMissingPartIsStillACut() {
        val end = BrowserSourceEnd(film())
        end.loaded(fullLength)
        end.progress(30 * minute, fullLength, ended = false)
        end.sought(90 * minute)
        assertEquals(PlayerFact.Failed, end.ended())
    }

    @Test fun theListedLengthCountsWhenTheFileNamesNone() {
        assertEquals(PlayerFact.Failed, film(listed = fullLength).endsAfter(30 * minute, own = null))
        assertEquals(whole, film().endsAfter(30 * minute, own = null), "no length at all")
        assertEquals(whole, film(listed = fullLength + 10 * minute).endsAfter(fullLength - 200), "the file's own length comes first")
        assertEquals(whole, film(listed = fullLength, offset = 90 * minute).endsAfter(30 * minute - 200, own = null), "media that begins at a skip")
    }

    @Test fun onATvThePauseAndTheEndAreTheTvsOwn() {
        var onTv = true
        val input = film()
        val end = BrowserSourceEnd(input, onTv = { onTv })
        end.loaded(fullLength)
        end.progress(30 * minute, fullLength, ended = false)
        assertEquals(PlayerFact.Status("Paused"), end.paused(ended = false), "paused at the TV")
        assertEquals(PlayerFact.Progress(fullLength, fullLength), end.progress(fullLength, fullLength, ended = true), "the page heard nothing in between")
        assertEquals(PlayerFact.Status("Paused"), end.paused(ended = true))
        assertEquals(whole, end.ended())
        assertNull(input.failureDetail)
        onTv = false
        end.progress(30 * minute, fullLength, ended = false)
        assertNull(end.progress(fullLength, fullLength, ended = true))
        assertEquals(PlayerFact.Failed, end.ended(), "back on the page a cut is a cut")
    }

    @Test fun playlistsAndLiveChannelsKeepTheirEnd() {
        assertEquals(whole, film("https://media.test/film.m3u8").endsAfter(30 * minute))
        assertEquals(whole, film(live = true).endsAfter(30 * minute))
    }
}
