package org.viptv.app.flow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import org.junit.Rule
import org.viptv.app.UiThreadRule
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SampleCountdownParityTest {
    @get:Rule val uiThread = UiThreadRule()

    private val rig = FlowRig<SampleState, SampleIntent, SampleFact, SampleEffect>(
        open = { scope, clock, effect ->
            val flow = SampleCountdown(scope, clock) { effect(SampleEffect.Advance) }
            FlowHandle(flow.state, flow::send, flow::observe, flow::close)
        },
        skin = { surface, state, send -> if (surface.television) TvSampleSkin(state, send) else TouchSampleSkin(state, send) },
    )

    @Test fun everySurfaceAdvancesWhenTheCountdownEnds() = rig.assertParity(flowScript {
        facts(SampleFact.MarkerReached)
        expect("an offer") { it is SampleState.Offered }
        navigate(Direction.Down)
        advance(SampleCountdownMillis)
        expect("advanced") { it == SampleState.Advanced }
        expectEffects(SampleEffect.Advance)
    })

    @Test fun everySurfacePlaysNowOnTheButton() = rig.assertParity(flowScript {
        facts(SampleFact.MarkerReached)
        activate("Play now")
        expect("advanced") { it == SampleState.Advanced }
        expectEffects(SampleEffect.Advance)
        advance(SampleCountdownMillis)
        expectEffects()
    })

    @Test fun everySurfaceDeclinesWithBack() = rig.assertParity(flowScript {
        facts(SampleFact.MarkerReached)
        back()
        expect("declined") { it == SampleState.Declined }
        advance(SampleCountdownMillis)
        expectEffects()
    })

    @Test fun aSkinThatSwallowsAnIntentFailsByDiff() {
        val swallowing = FlowRig<SampleState, SampleIntent, SampleFact, SampleEffect>(rig.open) { surface, state, send ->
            if (surface.television) TvSampleSkin(state) {} else TouchSampleSkin(state, send)
        }
        val failure = assertFailsWith<AssertionError> {
            swallowing.assertParity(flowScript { facts(SampleFact.MarkerReached); back() })
        }
        assertTrue("Touch phone must answer the script exactly as Television does" in failure.message.orEmpty(), failure.message)
    }

    @Test fun everySurfaceDrawsEveryState() = rig.assertDrawsEveryState(sampleStates.map { it.second })

    @Test fun rendersEveryStateWhenAsked() {
        val dir = System.getenv("VIPTV_FLOW_RENDER_DIR") ?: return
        rig.renderEveryState(sampleStates, File(dir))
    }

    private val sampleStates = listOf(
        "waiting" to SampleState.Waiting,
        "offered" to SampleState.Offered(Countdown(SampleCountdownMillis, SampleCountdownMillis)),
        "declined" to SampleState.Declined,
        "advanced" to SampleState.Advanced,
    )
}

@Composable
private fun SampleBack(state: SampleState, send: (SampleIntent) -> Unit) {
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = state is SampleState.Offered,
        onBackCompleted = { send(SampleIntent.Decline) })
}

private fun SampleState.line(): String = when (this) {
    SampleState.Waiting -> "Waiting for the credits"
    is SampleState.Offered -> "Up next"
    SampleState.Declined -> "Keep watching"
    SampleState.Advanced -> "Playing the next episode"
}

@Composable
private fun TouchSampleSkin(state: SampleState, send: (SampleIntent) -> Unit) {
    SampleBack(state, send)
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.Bottom) {
        Text(state.line())
        if (state is SampleState.Offered) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ send(SampleIntent.PlayNow) }) { Text("Play now") }
            OutlinedButton({ send(SampleIntent.Decline) }) { Text("Not now") }
        }
    }
}

@Composable
private fun TvSampleSkin(state: SampleState, send: (SampleIntent) -> Unit) {
    SampleBack(state, send)
    val first = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().padding(48.dp), contentAlignment = Alignment.BottomEnd) {
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(state.line(), fontSize = 28.sp)
            if (state is SampleState.Offered) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Button({ send(SampleIntent.PlayNow) }, Modifier.focusRequester(first)){ Text("Play now") }
                    OutlinedButton({ send(SampleIntent.Decline) }) { Text("Not now") }
                }
                LaunchedEffect(Unit) { first.requestFocus() }
            }
        }
    }
}
