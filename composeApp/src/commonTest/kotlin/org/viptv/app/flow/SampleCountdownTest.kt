package org.viptv.app.flow

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SampleCountdownTest {
    @Test fun theMarkerOffersACountdownStartingNow() {
        val step = reduceSample(SampleState.Waiting, SampleFact.MarkerReached, 1_000)
        assertEquals(SampleState.Offered(Countdown(6_000, SampleCountdownMillis)), step.state)
        assertEquals(emptyList(), step.effects)
    }

    @Test fun anIntentBeforeTheOfferChangesNothing() {
        assertEquals(Step(SampleState.Waiting), reduceSample(SampleState.Waiting, SampleIntent.PlayNow, 0))
    }

    @Test fun theOfferAdvancesWhenItsCountdownEnds() = runTest {
        var advances = 0
        val flow = SampleCountdown(backgroundScope, TestFlowClock(this)) { advances++ }
        flow.observe(SampleFact.MarkerReached)
        advanceTimeBy(SampleCountdownMillis - 1); runCurrent()
        assertEquals(0, advances)
        advanceTimeBy(1); runCurrent()
        assertEquals(1, advances)
        assertEquals(SampleState.Advanced, flow.state.value)
    }

    @Test fun declineChangesStateBeforeItReturnsAndStopsTheTimer() = runTest {
        var advances = 0
        val flow = SampleCountdown(backgroundScope, TestFlowClock(this)) { advances++ }
        flow.observe(SampleFact.MarkerReached)
        flow.send(SampleIntent.Decline)
        assertEquals(SampleState.Declined, flow.state.value)
        advanceTimeBy(SampleCountdownMillis * 2); runCurrent()
        assertEquals(0, advances)
    }

    @Test fun closingLeavesNoChildJob() = runTest {
        val parent = Job()
        val flow = SampleCountdown(CoroutineScope(parent + StandardTestDispatcher(testScheduler)), TestFlowClock(this)) {}
        flow.observe(SampleFact.MarkerReached)
        runCurrent()
        assertTrue(parent.children.any())
        flow.close()
        runCurrent()
        assertEquals(emptyList(), parent.children.toList())
        parent.cancel()
    }
}
