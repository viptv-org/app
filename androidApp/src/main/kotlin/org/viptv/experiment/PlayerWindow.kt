package org.viptv.experiment

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

private const val PHONE_MAX_SIDE_DP = 600
private val NavigationBarScrim = Color.argb(0x80, 0x0B, 0x0B, 0x0C)

internal fun isPhoneWindow(television: Boolean, smallestSideDp: Int) = !television && smallestSideDp < PHONE_MAX_SIDE_DP

internal fun ComponentActivity.drawBehindSystemBars() {
    enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        navigationBarStyle = SystemBarStyle.auto(NavigationBarScrim, NavigationBarScrim) { true })
    // Android 11 pans an unspecified window that draws behind the bars, which pushes the page off the top.
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}

internal fun ComponentActivity.configurePlayerWindow(active: Boolean, television: Boolean, behindBars: Boolean = false) {
    val bars = WindowCompat.getInsetsController(window, window.decorView)
    if (active) {
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
    } else bars.show(WindowInsetsCompat.Type.systemBars())
    if (television) {
        preferNavigationRefresh(active)
        return
    }
    requestedOrientation = if (active) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    val fullWindow = active || behindBars
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        // Below API 35 the decor must stop fitting system windows or the content never reaches the cutout.
        WindowCompat.setDecorFitsSystemWindows(window, !fullWindow)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val mode = cutoutMode(fullWindow)
        if (window.attributes.layoutInDisplayCutoutMode != mode) {
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = mode }
        }
    }
}

// Advertise the UI rate only while browsing. Never request a resolution
// change, cap a faster panel, or compete with the player's frame-rate match.
private fun ComponentActivity.preferNavigationRefresh(playing: Boolean) {
    val display = window.decorView.display ?: return
    val mode = display.mode
    val rate = if (playing || mode.refreshRate > 60.1f) 0f else {
        display.supportedModes.asSequence()
            .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
            .map { it.refreshRate }
            .filter { it in 59.9f..60.1f }
            .maxOrNull() ?: 0f
    }
    val attributes = window.attributes
    if (attributes.preferredRefreshRate != rate) {
        attributes.preferredRefreshRate = rate
        window.attributes = attributes
    }
}

private fun cutoutMode(fullWindow: Boolean): Int = when {
    !fullWindow -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    else -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
}
