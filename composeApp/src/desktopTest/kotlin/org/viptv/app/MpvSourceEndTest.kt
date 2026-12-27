package org.viptv.app

import org.viptv.app.player.mpv.MpvSourceEnd
import org.viptv.app.player.mpv.mpvReconnectOptions
import org.viptv.app.player.mpv.mpvRetriesOpening
import kotlin.test.*

class MpvSourceEndTest {
    private val whole = 1_000_000L
    private fun minutes(value: Int) = value * 60_000L

    private fun cut(sizes: List<Long?>, readTo: Long?, lastByte: Long?, declared: Long?, place: Long = readTo ?: 0) =
        MpvSourceEnd().apply { sizes.forEach(::observe) }.isCut(place, readTo, lastByte, declared)

    @Test fun aFileReadToItsLastByteEndsNormallyWhateverItsHeaderSays() {
        for (declared in listOf(minutes(12), minutes(45), null))
            assertFalse(cut(listOf(whole), readTo = minutes(12) - 20, lastByte = 975_000, declared), "$declared")
    }

    @Test fun aFileThatStopsBeforeItsLastByteIsCut() {
        for (declared in listOf(minutes(12), null)) for (sizes in listOf(listOf(whole), listOf(whole, 0L), listOf(whole, null)))
            assertTrue(cut(sizes, readTo = minutes(5), lastByte = 400_000, declared), "$declared $sizes")
    }

    @Test fun withoutASizeAnEndFarBeforeTheLengthIsACut() {
        assertTrue(cut(listOf(null), readTo = minutes(5), lastByte = 400_000, minutes(12)))
        assertTrue(cut(listOf(2_000), readTo = minutes(5), lastByte = null, minutes(12)))
        assertFalse(cut(listOf(null), readTo = minutes(12) - 20, lastByte = 975_000, minutes(12)))
        assertFalse(cut(listOf(null), readTo = minutes(5), lastByte = 400_000, declared = null))
    }

    @Test fun aLostConnectionAfterTheLastByteIsNotACut() {
        assertFalse(cut(listOf(whole, 0), readTo = minutes(12) - 20, lastByte = 975_000, minutes(45)))
        assertTrue(cut(listOf(whole, 0), readTo = minutes(5), lastByte = null, declared = null))
    }

    @Test fun aSeekThatReadNothingIsACutUnlessTheViewerWentToTheEnd() {
        assertTrue(cut(listOf(whole), readTo = null, lastByte = 975_000, minutes(12), place = minutes(8)))
        assertTrue(cut(listOf(whole), readTo = null, lastByte = null, declared = null, place = minutes(8)))
        assertFalse(cut(listOf(whole), readTo = null, lastByte = null, minutes(12), place = minutes(12)))
    }

    @Test fun aLengthMayOnlyBeTakenFromAFileReadToItsEnd() {
        fun whole(sizes: List<Long?>, lastByte: Long?, ahead: Long) = MpvSourceEnd().apply { sizes.forEach(::observe) }.mayBeReadWhole(lastByte, ahead)
        assertTrue(whole(listOf(whole), lastByte = 300_000, ahead = 710_000))
        assertTrue(whole(listOf(null), lastByte = 300_000, ahead = 100_000))
        assertFalse(whole(listOf(whole), lastByte = 300_000, ahead = 100_000))
        assertFalse(whole(listOf(whole, 0), lastByte = 300_000, ahead = 710_000))
    }

    @Test fun onlyARefusedFirstRequestIsOpenedWithoutRetries() {
        for (line in listOf("http: HTTP error 502 Bad Gateway\n", "https: Will reconnect at 0 in 1 second(s).\n", "http: Will retry at 0 in 0 second(s).\n"))
            assertTrue(mpvRetriesOpening(line), line)
        for (line in listOf("http: HTTP error 404 Not Found\n", "http: Will reconnect at 19655928 in 0 second(s), error=Input/output error.\n",
            "http: Stream ends prematurely at 5021, should be 9827964\n")) assertFalse(mpvRetriesOpening(line), line)
    }

    @Test fun aHostThatRefusesASecondConnectionIsNotAskedAgain() {
        val file = mpvReconnectOptions(playlist = false)
        assertEquals("reconnect_delay_max=15,reconnect_on_http_error=%31%500,502,504,520,521,522,523,524", file)
        assertEquals("reconnect_delay_max=15,reconnect_on_http_error=%3%5xx,reconnect_on_network_error=1", mpvReconnectOptions(playlist = true))
    }
}
