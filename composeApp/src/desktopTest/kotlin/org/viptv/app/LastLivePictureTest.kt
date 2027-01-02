package org.viptv.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.viptv.app.player.LastLivePicture
import org.viptv.app.player.LiveJoin

class LastLivePictureTest {
    private val picture = LastLivePicture()
    private fun ticks(seconds: Double) = (seconds * 90_000).toLong()
    private fun start(last: Double, first: Double, waitedMillis: Long = 1_000): LiveJoin? {
        picture.set(ticks(last), atMillis = 50_000)
        return picture.join(ticks(first), nowMillis = 50_000 + waitedMillis)
    }

    @Test fun nothingIsComparedBeforeTheFirstPicture() = assertNull(picture.join(ticks(20.0), nowMillis = 0))

    @Test fun olderMediaStartsBeforeTheLastPictureAndNewerAfterIt() {
        assertEquals(LiveJoin(-9_500, clockRestarted = false), start(5_000.0, 4_990.5))
        assertEquals(LiveJoin(12_500, clockRestarted = false), start(5_000.0, 5_012.5))
    }

    @Test fun aClockThatRunsOverItsLastValueKeepsItsPlace() {
        val over = (1L shl 33) / 90_000.0
        assertEquals(LiveJoin(5_000, clockRestarted = false), start(over - 3, 2.0))
        assertEquals(-5_000, start(2.0, over - 3)?.startMillis)
    }

    @Test fun aClockThatStartedOverHasNoPlace() {
        assertEquals(LiveJoin(null, clockRestarted = true), start(5_000.0, 1.4))
        assertEquals(LiveJoin(null, clockRestarted = true), start(61.4, 1.4))
        assertEquals(LiveJoin(null, clockRestarted = true), start(5_000.0, 9_000.0))
    }

    @Test fun aLongWaitIsNoRestartedClock() {
        assertEquals(600_000, start(5_000.0, 5_600.0, waitedMillis = 590_000)?.startMillis)
    }
}
