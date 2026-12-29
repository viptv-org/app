package org.viptv.app.flow

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.UiThreadRule
import org.viptv.app.components.frameDelay
import org.viptv.app.renderUntil
import org.viptv.app.semanticsLabel
import org.viptv.app.semanticsNodes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class)
class SceneFlowClockTest {
    @get:Rule val uiThread = UiThreadRule()

    @Test fun aFlowTimerAndAFrameDelayEndOnTheSameRenderedFrame() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val clock = SceneFlowClock()
        var advancedAt = -1L
        var delayedAt = -1L
        val flow = SampleCountdown(scope, clock) { advancedAt = clock.nowMillis() }
        flow.observe(SampleFact.MarkerReached)
        val scene = ImageComposeScene(400, 300, Density(1f)) {
            clock.Drive()
            val state by flow.state.collectAsState()
            var delayed by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { frameDelay(SampleCountdownMillis); delayedAt = clock.nowMillis(); delayed = true }
            Column {
                if (state == SampleState.Advanced) Text("flow timer ended")
                if (delayed) Text("frame delay ended")
            }
        }
        try {
            fun shown() = scene.semanticsNodes().map { it.semanticsLabel() }
            scene.renderUntil(10.seconds, what = "either timeout") { shown().any { it.endsWith("ended") } }
            assertEquals(listOf("flow timer ended", "frame delay ended"), shown().filter { it.endsWith("ended") },
                "a flow timer on SceneFlowClock and a frameDelay started together are drawn on the same frame")
            assertEquals(SampleCountdownMillis, advancedAt)
            assertEquals(SampleCountdownMillis, delayedAt)
        } finally {
            scene.close()
            scope.cancel()
        }
    }
}
