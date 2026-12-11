package org.viptv.app.components

import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView

@Composable
internal actual fun PlatformSystemBack(onBack: () -> Unit) {
    val view = LocalView.current
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DisposableEffect(view) {
        val release = BackGestureEdges(view.rootView)
        onDispose { release() }
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val current by rememberUpdatedState(onBack)
    DisposableEffect(view) {
        val registration = BackRegistration(view) { current() }
        onDispose { registration.release() }
    }
}

// Compose's PopupLayout excludes its whole window from system gestures, which swallows the back swipe above the keyboard.
@RequiresApi(Build.VERSION_CODES.Q)
private fun BackGestureEdges(root: View): () -> Unit {
    val listener = ViewTreeObserver.OnPreDrawListener {
        if (root.systemGestureExclusionRects.isNotEmpty()) root.systemGestureExclusionRects = emptyList()
        true
    }
    root.viewTreeObserver.addOnPreDrawListener(listener)
    return { root.viewTreeObserver.removeOnPreDrawListener(listener) }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class BackRegistration(private val view: View, onBack: () -> Unit) : View.OnAttachStateChangeListener {
    private val callback = OnBackInvokedCallback(onBack)
    private var dispatcher: OnBackInvokedDispatcher? = null

    init {
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) onViewAttachedToWindow(view)
    }

    override fun onViewAttachedToWindow(v: View) {
        if (dispatcher != null) return
        dispatcher = v.findOnBackInvokedDispatcher()?.also { it.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback) }
    }

    override fun onViewDetachedFromWindow(v: View) {
        dispatcher?.unregisterOnBackInvokedCallback(callback)
        dispatcher = null
    }

    fun release() {
        view.removeOnAttachStateChangeListener(this)
        onViewDetachedFromWindow(view)
    }
}
