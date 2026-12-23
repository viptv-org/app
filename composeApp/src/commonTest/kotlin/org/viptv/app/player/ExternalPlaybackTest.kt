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
    private val followed = mutableListOf<Boolean>()
    private var moves = 0
    private val external = ExternalPlayback { moves++ }
    private val signal = FakeExternalSignal()

    private fun playing(signal: FakeExternalSignal = this.signal): FakeExternalSignal {
        external.open(signal, followed::add)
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
        assertEquals(listOf(false, true, false), followed)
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
        assertEquals(listOf(false, true), followed)
        assertEquals(1, moves)
    }

    @Test fun theNextSourceStartsOnTheTvAndStaysThere() {
        playing().change(true)
        external.close(signal)
        assertFalse(signal.observed)
        assertEquals(ExternalScreen("Living Room"), external.screen)

        followed.clear()
        val next = FakeExternalSignal()
        external.open(next, followed::add)
        next.report()
        assertEquals(ExternalScreen("Living Room"), external.screen, "A source that is still opening says nothing about the TV")
        next.change(true)
        external.sourceReady()
        assertEquals(ExternalScreen("Living Room"), external.screen)
        assertEquals(listOf(true), followed)
    }

    @Test fun aReadySourceThatDoesNotPlayOnTheTvBringsThePictureBack() {
        playing().change(true)
        external.close(signal)
        followed.clear()
        playing(FakeExternalSignal())
        assertNull(external.screen)
        assertEquals(listOf(true, false), followed)
    }

    @Test fun leavingThePlayerForgetsTheTvAndStopsObserving() {
        playing().change(true)
        external.leave()
        assertNull(external.screen)
        assertFalse(signal.observed)
        assertEquals(listOf(false, true), followed)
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
