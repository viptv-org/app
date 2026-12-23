package org.viptv.app.player

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

@Immutable
data class ExternalScreen(val name: String? = null)

internal interface ExternalPlaybackSignal {
    val active: Boolean
    val screenName: String?
    fun start(changed: () -> Unit)
    fun stop()
}

// Between two sources the player has no item and reports that nothing plays externally, so only a ready source can bring the picture back.
internal class ExternalPlayback(private val moved: () -> Unit = {}) {
    var screen by mutableStateOf<ExternalScreen?>(null)
        private set
    private var signal: ExternalPlaybackSignal? = null
    private var follow: (Boolean) -> Unit = {}
    private var ready = false

    fun open(signal: ExternalPlaybackSignal, follow: (Boolean) -> Unit) {
        this.signal?.let(::close)
        this.signal = signal
        this.follow = follow
        ready = false
        follow(screen != null)
        signal.start { changed(signal) }
        changed(signal)
    }

    fun sourceReady() {
        if (ready) return
        ready = true
        signal?.let(::changed)
    }

    fun close(signal: ExternalPlaybackSignal) {
        if (this.signal !== signal) return
        this.signal = null
        follow = {}
        signal.stop()
    }

    fun leave() {
        signal?.let(::close)
        show(null)
    }

    private fun changed(from: ExternalPlaybackSignal) {
        if (signal !== from) return
        if (from.active) show(ExternalScreen(from.screenName?.takeIf(String::isNotBlank))) else if (ready) show(null)
    }

    private fun show(next: ExternalScreen?) {
        if (screen == next) return
        val switches = (screen == null) != (next == null)
        screen = next
        if (!switches) return
        follow(next != null)
        moved()
    }
}
