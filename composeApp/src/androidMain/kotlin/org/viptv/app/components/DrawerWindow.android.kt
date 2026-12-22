package org.viptv.app.components

import android.os.Build
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.MATCH_PARENT
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy

private val stopsAtNavigationBar = Build.VERSION.SDK_INT < Build.VERSION_CODES.R

// Below API 30 Compose measures an unclipped popup without the navigation bar, so there the window sets its own size.
internal actual val EdgeToEdgeDrawerProperties = PopupProperties(focusable = true, dismissOnBackPress = false,
    dismissOnClickOutside = true, securePolicy = SecureFlagPolicy.Inherit, excludeFromSystemGesture = true,
    clippingEnabled = false, usePlatformDefaultWidth = stopsAtNavigationBar)

@Composable
internal actual fun FillDrawerWindow() {
    if (!stopsAtNavigationBar) return
    val root = LocalView.current.rootView
    DisposableEffect(root) {
        (root.layoutParams as? WindowManager.LayoutParams)?.let { params ->
            params.width = MATCH_PARENT
            params.height = MATCH_PARENT
            root.context.getSystemService(WindowManager::class.java).updateViewLayout(root, params)
        }
        onDispose {}
    }
}
