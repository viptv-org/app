package org.viptv.app.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

internal interface ReceiverSearch {
    val found: Boolean
    fun start(changed: () -> Unit)
    fun stop()
}

/** Searches only while the controls can show the result, because searching drains the battery. */
@Stable
class ExternalScreenPicker internal constructor(private val search: ReceiverSearch,
    val button: @Composable (picker: ExternalScreenPicker, opacity: () -> Float, modifier: Modifier) -> Unit) {
    var offered by mutableStateOf(false)
        private set
    var choosing by mutableStateOf(false)
    private var controlsShown = false
    private var backgrounded = false
    private var searching = false

    fun controls(shown: Boolean) {
        controlsShown = shown
        follow()
    }

    fun background(away: Boolean) {
        backgrounded = away
        if (away) choosing = false
        follow()
    }

    fun leave() {
        controls(false)
        offered = false
        choosing = false
    }

    private fun follow() {
        val wanted = controlsShown && !backgrounded
        if (searching == wanted) return
        searching = wanted
        if (!wanted) return search.stop()
        search.start { if (searching) offered = search.found }
        if (search.found) offered = true
    }
}
