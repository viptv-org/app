package org.viptv.app.updates

import androidx.compose.runtime.Composable
import org.viptv.app.components.KeyboardFocusVisibilityRoot
import org.viptv.app.components.ReportsPageUse

// The focus root spans the window: a card's own ViptvTheme would otherwise add one over the page and take its touches.
@Composable
fun AppWithUpdates(updater: AppUpdater?, television: Boolean, promptAllowed: Boolean,
    updatingChrome: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    KeyboardFocusVisibilityRoot(alwaysVisible = television) {
        PageUnderUpdates(updater, television, promptAllowed, updatingChrome) { ReportsPageUse(updater?.page, content) }
    }
}
