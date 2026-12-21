package org.viptv.app.player

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AndroidFrameRateTest {
    private fun mode(id: Int, refreshRate: Float, width: Int = 1920, height: Int = 1080) =
        DisplayRefreshMode(id, width, height, refreshRate)

    @Test fun twentyThreePointNineSevenSixPrefersItsExactModeAndAcceptsMatchingMultiples() {
        val modes = listOf(mode(1, 23.976f), mode(2, 24f), mode(3, 48f), mode(4, 120f))
        assertEquals(1, selectDisplayMode(modes, 23.976f, 1920, 1080)?.id)
        assertEquals(2, selectDisplayMode(listOf(mode(2, 24f)), 23.976f, 1920, 1080)?.id)
        assertEquals(2, selectDisplayMode(listOf(mode(2, 24f), mode(3, 48f), mode(4, 120f)), 23.976f, 1920, 1080)?.id)
        assertEquals(4, selectDisplayMode(listOf(mode(4, 120f)), 23.976f, 1920, 1080)?.id)
    }

    @Test fun twentyFourDistinguishesTwentyFourFromTwentyThreePointNineSevenSix() {
        val modes = listOf(mode(1, 23.976f), mode(2, 24f), mode(3, 48f), mode(4, 120f))
        assertEquals(2, selectDisplayMode(modes, 24f, 1920, 1080)?.id)
    }

    @Test fun twentyFiveMatchesFiftyHertz() {
        val modes = listOf(mode(1, 24f), mode(2, 50f), mode(3, 60f))
        assertEquals(2, selectDisplayMode(modes, 25f, 1920, 1080)?.id)
    }

    @Test fun twentyNinePointNineSevenMatchesSixtyHertz() {
        val modes = listOf(mode(1, 24f), mode(2, 60f))
        assertEquals(2, selectDisplayMode(modes, 29.97f, 1920, 1080)?.id)
    }

    @Test fun noMatchingRefreshLeavesTheDisplayUntouched() {
        assertNull(selectDisplayMode(listOf(mode(1, 50f), mode(2, 90f)), 24f, 1920, 1080))
        assertNull(selectDisplayMode(listOf(mode(1, 24f, 3840, 2160)), 24f, 1920, 1080))
    }
}
