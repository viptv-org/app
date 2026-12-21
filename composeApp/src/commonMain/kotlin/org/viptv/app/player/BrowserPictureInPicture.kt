package org.viptv.app.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal interface BrowserPictureInPictureBackend {
    val supported: Boolean
    fun isActive(): Boolean
    fun enter(): Boolean
    fun exit(): Boolean
}

internal fun browserPictureInPictureSupported(standard: Boolean, webkit: Boolean): Boolean = standard || webkit

internal class BrowserPictureInPictureController(private val backend: BrowserPictureInPictureBackend) {
    var active by mutableStateOf(backend.isActive())
        private set
    var supported by mutableStateOf(backend.supported)
        private set

    val toggle: (() -> Unit)?
        get() = if (supported) ::togglePictureInPicture else null

    fun togglePictureInPicture() {
        if (!backend.supported) { supported = false; active = false; return }
        supported = true
        if (backend.isActive()) backend.exit() else backend.enter()
        sync()
    }

    fun exit() {
        if (backend.isActive()) backend.exit()
        sync()
    }

    fun onPictureInPictureChange() {
        supported = backend.supported
        sync()
    }

    private fun sync() { active = backend.isActive() }
}
