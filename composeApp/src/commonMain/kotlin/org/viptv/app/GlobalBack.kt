package org.viptv.app

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.viptv.app.state.*

@Stable
class GlobalBack(private val controller: ApplicationController) {
    private var routeBack by mutableStateOf<(() -> Unit)?>(null)

    val routeBackChanged: ((() -> Unit)?) -> Unit = { routeBack = it }

    fun canGoBack(state: ApplicationState): Boolean = controller.cast.state.value.expanded || routeBack != null || state.canNavigateBack()

    fun canSwipeBack(state: ApplicationState, castExpanded: Boolean): Boolean = !state.starting &&
        (castExpanded || routeBack != null || state.screen != Screen.Home && state.canNavigateBack())

    fun canGoForward(state: ApplicationState): Boolean = state.navForward.isNotEmpty()

    fun back() {
        val state = controller.state.value
        when {
            state.screen == Screen.Sources && state.sourcesForCast -> controller.backSources()
            controller.cast.state.value.expanded -> controller.cast.collapse()
            else -> routeBack?.invoke() ?: controller.navigateBack()
        }
    }

    fun forward() = controller.navigateForward()
}
