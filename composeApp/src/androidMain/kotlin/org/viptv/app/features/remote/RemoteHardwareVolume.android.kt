package org.viptv.app.features.remote

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView

private tailrec fun Context.remoteActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.remoteActivity()
    else -> null
}

@Composable
internal actual fun RemoteHardwareVolume(enabled: Boolean, onUp: () -> Unit, onDown: () -> Unit) {
    val view = LocalView.current
    val up by rememberUpdatedState(onUp)
    val down by rememberUpdatedState(onDown)
    DisposableEffect(view, enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        val activity = view.context.remoteActivity() ?: return@DisposableEffect onDispose {}
        val window = activity.window
        val original = window.callback
        val callback = object : Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                val volumeUp = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
                val volumeDown = event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                if (!volumeUp && !volumeDown) return original.dispatchKeyEvent(event)
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    if (volumeUp) up() else down()
                }
                return true
            }
        }
        window.callback = callback
        onDispose { if (window.callback === callback) window.callback = original }
    }
}
