package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.WindowPlacement

internal typealias FloatingBounds = Pair<DpSize, DpOffset>

internal class DesktopFullscreenShortcut {
    var toggle: () -> Unit = {}
    private var held = false

    fun handle(event: KeyEvent, mac: Boolean): Boolean {
        if (!isMacFullscreenShortcut(event, mac)) {
            // Key-typed events arrive between the repeats of a held key.
            if (event.type != KeyEventType.Unknown) held = false
            return false
        }
        if (!held) {
            held = true
            toggle()
        }
        return true
    }
}

internal fun isMacFullscreenShortcut(event: KeyEvent, mac: Boolean): Boolean =
    mac && event.type == KeyEventType.KeyDown && event.key == Key.F &&
        event.isCtrlPressed && event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed

internal class DesktopWindowPlacement(initial: WindowPlacement = WindowPlacement.Floating) {
    var placement by mutableStateOf(initial)
        private set
    var preFullscreen by mutableStateOf<WindowPlacement?>(null)
        private set
    var floatingBounds by mutableStateOf<FloatingBounds?>(null)
        private set

    val fullscreen get() = placement == WindowPlacement.Fullscreen
    val maximized get() = placement == WindowPlacement.Maximized

    fun takeFloatingBounds(): FloatingBounds? {
        val bounds = floatingBounds
        floatingBounds = null
        return bounds
    }

    fun maximize(bounds: FloatingBounds) {
        if (placement == WindowPlacement.Maximized) {
            placement = WindowPlacement.Floating
        } else {
            floatingBounds = bounds
            placement = WindowPlacement.Maximized
        }
    }

    fun follow(actual: WindowPlacement) {
        if (actual == placement) return
        preFullscreen = when {
            actual == WindowPlacement.Fullscreen -> placement
            else -> null
        }
        placement = actual
    }

    fun toggleFullscreen(bounds: FloatingBounds) {
        if (placement == WindowPlacement.Fullscreen) {
            placement = preFullscreen ?: WindowPlacement.Floating
            preFullscreen = null
        } else {
            preFullscreen = placement
            if (placement == WindowPlacement.Floating) floatingBounds = bounds
            placement = WindowPlacement.Fullscreen
        }
    }
}