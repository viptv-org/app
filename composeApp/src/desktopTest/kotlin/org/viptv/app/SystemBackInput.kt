package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner

@Composable
internal fun SystemBackInput(input: DirectNavigationEventInput) {
    val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
    DisposableEffect(dispatcher) {
        dispatcher.addInput(input)
        onDispose { dispatcher.removeInput(input) }
    }
}
