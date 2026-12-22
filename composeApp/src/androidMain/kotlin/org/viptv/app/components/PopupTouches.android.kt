package org.viptv.app.components

import android.annotation.SuppressLint
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView

@SuppressLint("ClickableViewAccessibility")
@Composable
internal actual fun PopupTouches(dismissOutside: (() -> Unit)?) {
    if (dismissOutside == null) return
    val root = LocalView.current.rootView
    val dismiss by rememberUpdatedState(dismissOutside)
    DisposableEffect(root) {
        root.setOnTouchListener(OutsideTap { dismiss() })
        onDispose { root.setOnTouchListener(null) }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DisposableEffect(root) {
        val release = backGestureEdges(root)
        onDispose { release() }
    }
}

// Compose closes a popup on the first touch outside it, and a back swipe starts with one: the swipe's Back then reached the page.
private class OutsideTap(private val dismiss: () -> Unit) : View.OnTouchListener {
    private var outside = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            outside = event.x < 0 || event.x >= view.width || event.y < 0 || event.y >= view.height
            outside
        }
        MotionEvent.ACTION_UP -> outside.also { outside = false; if (it) dismiss() }
        MotionEvent.ACTION_CANCEL -> outside.also { outside = false }
        MotionEvent.ACTION_OUTSIDE -> true
        else -> outside
    }
}

// Compose's PopupLayout excludes its whole window from system gestures, which swallows the back swipe over it.
@RequiresApi(Build.VERSION_CODES.Q)
private fun backGestureEdges(root: View): () -> Unit {
    val listener = ViewTreeObserver.OnPreDrawListener {
        if (root.systemGestureExclusionRects.isNotEmpty()) root.systemGestureExclusionRects = emptyList()
        true
    }
    root.viewTreeObserver.addOnPreDrawListener(listener)
    return { root.viewTreeObserver.removeOnPreDrawListener(listener) }
}
