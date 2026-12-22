package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal interface NativeFullscreen {
    val fullscreen: Boolean
    val maximized: Boolean
    fun set(fullscreen: Boolean)
}

// macOS drops a fullscreen request while it animates, so Compose gets this state and never asks the window for fullscreen itself.
internal class FullscreenTransitions(private val requests: WindowState) : WindowState {
    private lateinit var native: NativeFullscreen
    private lateinit var scope: CoroutineScope
    private var deadline: Job? = null
    private var moving: Boolean? = null
    private var covering by mutableStateOf(false)
    private var resting by mutableStateOf(requests.placement.takeIf { it != WindowPlacement.Fullscreen } ?: WindowPlacement.Floating)
    private var windowSize = requests.size
    private var windowPosition = requests.position

    override var placement: WindowPlacement
        get() = resting
        set(observed) {
            if (covering || observed == WindowPlacement.Fullscreen || requests.placement != resting) return
            resting = observed
            requests.placement = observed
        }

    override var size: DpSize
        get() = if (covering) windowSize else requests.size
        set(observed) { windowSize = observed; requests.size = observed }

    override var position: WindowPosition
        get() = if (covering) windowPosition else requests.position
        set(observed) { windowPosition = observed; requests.position = observed }

    override var isMinimized by requests::isMinimized

    suspend fun follow(window: NativeFullscreen) = coroutineScope {
        native = window
        scope = this
        snapshotFlow { requests.placement }.collect { requested() }
    }

    fun started(fullscreen: Boolean) {
        if (moving != fullscreen) requests.placement = if (fullscreen) WindowPlacement.Fullscreen else resting
        moving = fullscreen
        covering = true
        settleAfter(TRANSITION_LIMIT)
    }

    fun ended(fullscreen: Boolean) {
        val superseded = moving != null && (requests.placement == WindowPlacement.Fullscreen) != fullscreen
        if (superseded) move(!fullscreen) else settle(fullscreen)
    }

    private fun requested() {
        if (moving != null) return
        val fullscreen = requests.placement == WindowPlacement.Fullscreen
        if (fullscreen != covering) move(fullscreen) else if (!fullscreen) resting = requests.placement
    }

    private fun move(fullscreen: Boolean) {
        moving = fullscreen
        covering = true
        native.set(fullscreen)
        settleAfter(START_LIMIT)
    }

    private fun settleAfter(limit: Duration) {
        deadline?.cancel()
        deadline = scope.launch {
            delay(limit)
            settle(native.fullscreen)
        }
    }

    private fun settle(fullscreen: Boolean) {
        deadline?.cancel()
        moving = null
        if (fullscreen) {
            requests.placement = WindowPlacement.Fullscreen
        } else {
            if (requests.placement == resting || requests.placement == WindowPlacement.Fullscreen) {
                requests.placement = if (native.maximized) WindowPlacement.Maximized else WindowPlacement.Floating
            }
            resting = requests.placement
        }
        covering = fullscreen
        requests.size = windowSize
        requests.position = windowPosition
    }

    private companion object {
        val START_LIMIT = 2.seconds
        val TRANSITION_LIMIT = 10.seconds
    }
}
