package org.viptv.app.flow

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal sealed interface SampleState {
    data object Waiting : SampleState
    data class Offered(val countdown: Countdown) : SampleState
    data object Declined : SampleState
    data object Advanced : SampleState
}

internal sealed interface SampleEvent

internal sealed interface SampleFact : SampleEvent { data object MarkerReached : SampleFact }

internal sealed interface SampleIntent : SampleEvent {
    data object PlayNow : SampleIntent
    data object Decline : SampleIntent
}

internal sealed interface SampleEffect { data object Advance : SampleEffect }

private data object Elapsed : SampleEvent

internal const val SampleCountdownMillis = 5_000L

internal fun reduceSample(state: SampleState, event: SampleEvent, nowMillis: Long): Step<SampleState, SampleEffect> = when {
    event == SampleFact.MarkerReached && state == SampleState.Waiting ->
        Step(SampleState.Offered(Countdown.startingAt(nowMillis, SampleCountdownMillis)))
    state !is SampleState.Offered -> Step(state)
    event == SampleIntent.PlayNow -> Step(SampleState.Advanced, listOf(SampleEffect.Advance))
    event == SampleIntent.Decline -> Step(SampleState.Declined)
    event == Elapsed && state.countdown.isDue(nowMillis) -> Step(SampleState.Advanced, listOf(SampleEffect.Advance))
    else -> Step(state)
}

internal class SampleCountdown(private val scope: CoroutineScope, private val clock: FlowClock, private val ports: Ports) {
    fun interface Ports { fun advance() }

    private val mutable = MutableStateFlow<SampleState>(SampleState.Waiting)
    val state: StateFlow<SampleState> = mutable
    private var timer: Job? = null

    fun observe(fact: SampleFact) = apply(fact)

    fun send(intent: SampleIntent) = apply(intent)

    fun close() { timer?.cancel(); timer = null }

    private fun apply(event: SampleEvent) {
        val before = mutable.value
        val step = reduceSample(before, event, clock.nowMillis())
        mutable.value = step.state
        step.effects.forEach { if (it == SampleEffect.Advance) ports.advance() }
        if (step.state != before) arm(step.state)
    }

    private fun arm(state: SampleState) {
        timer?.cancel()
        timer = (state as? SampleState.Offered)?.let { offered ->
            scope.launch { clock.sleep(offered.countdown.endsAtMillis - clock.nowMillis()); apply(Elapsed) }
        }
    }
}
