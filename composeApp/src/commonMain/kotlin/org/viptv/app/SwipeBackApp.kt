package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import org.viptv.app.components.OpenPage
import org.viptv.app.components.TakesSystemBack
import org.viptv.app.connection.offMainRemoteFactory
import org.viptv.app.features.settings.DisplaySettings
import org.viptv.app.state.ApplicationController

@Composable
internal fun SwipeBackApp(providedController: ApplicationController? = null, manageControllerLifecycle: Boolean = true) {
    val scope = rememberCoroutineScope()
    val controller = providedController ?: remember { ApplicationController(scope, remoteFactory = offMainRemoteFactory) }
    val back = remember(controller) { GlobalBack(controller) }
    val state by controller.state.collectAsState()
    val cast by controller.cast.state.collectAsState()
    // An enabled handler takes touches at the left edge from the page, so it is off where a swipe has nowhere to go.
    TakesSystemBack(OpenPage, back.canSwipeBack(state, cast.expanded), back::back)
    DisplaySettings {
        App(browser = false, providedController = controller, manageControllerLifecycle = manageControllerLifecycle,
            entryBackChanged = back.routeBackChanged)
    }
}
