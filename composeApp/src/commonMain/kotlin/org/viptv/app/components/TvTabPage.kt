package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.viptv.app.state.Screen

@Stable
internal class TvTabFocus {
    val tab = FocusRequester()
    internal var tabFocused = false
    private var chosen: Screen? = null

    fun chose(screen: Screen) { chosen = screen }
    fun settle() { chosen = null }
    fun take(screen: Screen): Boolean = (chosen == screen).also { if (it) chosen = null }
}

internal val LocalTvTabFocus = staticCompositionLocalOf<TvTabFocus?> { null }

@Stable
internal class TvTabPage internal constructor(private val focus: TvTabFocus?, val enteredFromNav: Boolean,
    internal val top: FocusRequester, private val scope: CoroutineScope) {
    private var topFocused = false
    private var pageFocused = false
    internal val active get() = focus != null

    internal fun pageFocus(focused: Boolean) {
        val dropped = pageFocused && !focused
        pageFocused = focused
        if (!dropped) return
        scope.launch {
            withFrameNanos { }
            if (!pageFocused && focus?.tabFocused == false) top.claim()
        }
    }

    internal fun topControls(): Modifier = Modifier.onFocusChanged { topFocused = it.hasFocus }

    internal fun back(toTop: suspend () -> Unit) {
        val nav = focus?.tab ?: return
        if (topFocused) { nav.requestPlacedFocus(); return }
        scope.launch {
            toTop()
            if (!top.claim()) nav.requestPlacedFocus()
        }
    }
}

@Composable
internal fun rememberTvTabPage(screen: Screen, top: FocusRequester): TvTabPage {
    val focus = LocalTvTabFocus.current
    val scope = rememberCoroutineScope()
    return remember(focus, top) { TvTabPage(focus, focus?.take(screen) == true, top, scope) }
}

internal fun Modifier.tvTabPage(page: TvTabPage, toTop: suspend () -> Unit): Modifier = if (!page.active) this else
    focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Down) page.top.requestPlacedFocus() } }
        .onKeyEvent { event ->
            if (event.key != Key.Back && event.key != Key.Escape) false
            else { if (event.type == KeyEventType.KeyDown) page.back(toTop); true }
        }
        .onFocusChanged { page.pageFocus(it.hasFocus) }
        .focusGroup()

internal suspend fun FocusRequester.claim(): Boolean {
    repeat(30) {
        if (requestPlacedFocus()) return true
        withFrameNanos { }
    }
    return false
}
