package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner

@Composable
internal fun SystemBackInput(input: NavigationEventInput) {
    val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
    DisposableEffect(dispatcher) {
        dispatcher.addInput(input)
        onDispose { dispatcher.removeInput(input) }
    }
}

// The events Compose's iOS edge swipe sends, and only while a handler is enabled.
internal class EdgeSwipe : NavigationEventInput() {
    var takesTheEdge = false
        private set

    override fun onHasEnabledHandlersChanged(hasEnabledHandlers: Boolean) { takesTheEdge = hasEnabledHandlers }

    fun swipe(finished: Boolean = true, between: () -> Unit = {}) {
        if (!takesTheEdge) return
        dispatchOnBackStarted(at(0f))
        for (progress in listOf(.1f, .3f, .6f)) { dispatchOnBackProgressed(at(progress)); between() }
        if (finished) dispatchOnBackCompleted() else dispatchOnBackCancelled()
    }

    private fun at(progress: Float) = NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = progress, touchX = progress * 390f)
}
