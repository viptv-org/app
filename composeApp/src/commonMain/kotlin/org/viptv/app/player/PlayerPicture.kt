package org.viptv.app.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class PicturePlace { Player, Window, Tv, SoundOnly }

internal interface PictureWindowEvents {
    fun changed()
    fun opening()
    fun opened()
    fun failed()
    fun restoring(): Boolean
    fun closed()
}

// The system ignores a stop until its window has opened.
internal interface PictureWindow {
    val possible: Boolean
    fun observe(events: PictureWindowEvents)
    fun start()
    fun stop()
    fun arrange(opensOnLeaving: Boolean, skips: Boolean)
}

// A window that closes without a restore or a stop of ours was closed by the viewer.
@Stable
class PlayerPicture internal constructor(private val window: PictureWindow? = null, private val playing: () -> Boolean = { false },
    private val moved: () -> Unit = {}, private val closedByViewer: () -> Unit = {}, private val later: (Long, () -> Unit) -> Unit = { _, _ -> }) {
    private val external = ExternalPlayback { arrange() }
    private var follow: (Boolean) -> Unit = {}
    private var captionsAway = false
    private var arranged = PicturePlace.Player
    private var active = false
    private var skips = true
    private var backgrounded = false
    private var awaitsWindow = false
    private var returning = false
    private var cancelled = false
    private var request = 0
    private var up by mutableStateOf(false)
    private var ending by mutableStateOf(false)
    private var possible by mutableStateOf(window?.possible == true)
    var on by mutableStateOf(false)
        private set
    var dismissed = false
        private set

    val offered: Boolean get() = window != null
    val enabled: Boolean get() = if (up) !ending else on || possible && screen == null
    val screen: ExternalScreen? get() = external.screen
    val place: PicturePlace get() = when {
        screen != null -> PicturePlace.Tv
        up -> PicturePlace.Window
        backgrounded && !awaitsWindow -> PicturePlace.SoundOnly
        else -> PicturePlace.Player
    }
    val elsewhere: Boolean get() = place == PicturePlace.Tv || place == PicturePlace.Window

    private val events = object : PictureWindowEvents {
        override fun changed() { possible = window?.possible == true }

        override fun opening() {
            awaitsWindow = false
            dismissed = false
            up = active
            ending = !active || cancelled || screen != null
            cancelled = false
            on = up && !ending
            arrange()
        }

        override fun opened() { if (ending) window?.stop() }

        override fun failed() = windowGone()

        override fun restoring(): Boolean {
            ending = true
            return active
        }

        override fun closed() {
            external.check()
            val byViewer = up && !ending
            windowGone()
            if (!byViewer) return
            dismissed = backgrounded
            closedByViewer()
        }
    }

    init { window?.observe(events) }

    internal fun open(signal: ExternalPlaybackSignal, skips: Boolean = true, follow: (Boolean) -> Unit) {
        active = true
        this.skips = skips
        this.follow = follow
        captionsAway = elsewhere
        follow(captionsAway)
        external.open(signal)
        arrange()
    }

    fun sourceReady() = external.sourceReady()

    internal fun close(signal: ExternalPlaybackSignal) { if (external.close(signal)) follow = {} }

    fun leave() {
        active = false
        follow = {}
        external.leave()
        endWindow()
        up = false
        on = false
        dismissed = false
        awaitsWindow = false
        arrange()
    }

    fun resume() { dismissed = false }

    fun toggle() {
        if (!enabled) return
        if (up) return endWindow()
        on = !on
        cancelled = !on
        if (!on) return
        window?.start()
        expectWindow()
    }

    private fun expectWindow() {
        val asked = ++request
        later(OpeningMillis) { if (asked == request && !up) windowGone() }
    }

    fun endWindow() {
        if (!up || ending) return
        ending = true
        on = false
        window?.stop()
    }

    // The system opens its window before or after it says that the app left.
    fun enteredBackground() {
        backgrounded = true
        returning = false
        awaitsWindow = active && !up && screen == null && (on || possible && playing())
        if (awaitsWindow) expectWindow()
        arrange()
    }

    fun enteringForeground() {
        backgrounded = false
        dismissed = false
        awaitsWindow = false
        returning = true
        arrange()
    }

    // The system refuses to close its window before the app is active.
    fun becameActive() {
        if (returning) endWindow()
        returning = false
    }

    private fun windowGone() {
        up = false
        ending = false
        cancelled = false
        on = false
        awaitsWindow = false
        arrange()
    }

    private fun arrange() {
        if (screen != null) endWindow()
        window?.arrange(opensOnLeaving = active && screen == null, skips)
        if (place == arranged) return
        arranged = place
        if (elsewhere != captionsAway) {
            captionsAway = elsewhere
            follow(captionsAway)
        }
        moved()
    }
}

internal const val OpeningMillis = 1_000L
