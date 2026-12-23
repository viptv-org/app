package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class FakeExternalSignal(override var active: Boolean = false, override var screenName: String? = "Living Room") : ExternalPlaybackSignal {
    private var changed: (() -> Unit)? = null
    val observed get() = changed != null
    override fun start(changed: () -> Unit) { this.changed = changed }
    override fun stop() { changed = null }
    fun report() { changed?.invoke() }
    fun change(active: Boolean) { this.active = active; report() }
}

class ExternalPlaybackTest {
    private var moves = 0
    private val external = ExternalPlayback { moves++ }
    private val signal = FakeExternalSignal()

    private fun playing(signal: FakeExternalSignal = this.signal): FakeExternalSignal {
        external.open(signal)
        external.sourceReady()
        return signal
    }

    @Test fun theScreenFollowsTheSignalBothWays() {
        playing()
        assertNull(external.screen)
        signal.change(true)
        assertEquals(ExternalScreen("Living Room"), external.screen)
        signal.change(false)
        assertNull(external.screen)
        assertEquals(2, moves)
    }

    @Test fun aNameThatArrivesLaterChangesOnlyTheName() {
        signal.screenName = null
        playing()
        signal.change(true)
        assertEquals(ExternalScreen(null), external.screen)
        signal.screenName = "Bedroom"
        signal.report()
        assertEquals(ExternalScreen("Bedroom"), external.screen)
        assertEquals(1, moves)
    }

    @Test fun theNextSourceStartsOnTheTvAndStaysThere() {
        playing().change(true)
        external.close(signal)
        assertFalse(signal.observed)
        assertEquals(ExternalScreen("Living Room"), external.screen)

        val next = FakeExternalSignal()
        external.open(next)
        next.report()
        assertEquals(ExternalScreen("Living Room"), external.screen, "A source that is still opening says nothing about the TV")
        next.change(true)
        external.sourceReady()
        assertEquals(ExternalScreen("Living Room"), external.screen)
        assertEquals(1, moves)
    }

    @Test fun aReadySourceThatDoesNotPlayOnTheTvBringsThePictureBack() {
        playing().change(true)
        external.close(signal)
        playing(FakeExternalSignal())
        assertNull(external.screen)
        assertEquals(2, moves)
    }

    @Test fun leavingThePlayerForgetsTheTvAndStopsObserving() {
        playing().change(true)
        external.leave()
        assertNull(external.screen)
        assertFalse(signal.observed)
    }

    @Test fun aClosedSourceNoLongerReports() {
        playing()
        val next = playing(FakeExternalSignal())
        assertFalse(signal.observed)
        external.close(signal)
        assertTrue(next.observed, "Closing the old source keeps the new one observed")
        next.change(true)
        assertEquals(ExternalScreen("Living Room"), external.screen)
    }
}
