package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.viptv.app.state.Screen

@Stable
internal class TvTabFocus(internal var backChanged: ((() -> Unit)?) -> Unit = {}) {
    val tab = FocusRequester()
    internal var tabFocused = false
    internal var headerFocused = false
    internal var page: (() -> Boolean)? = null
    private var chosen: Screen? = null
    internal var restoring: CompletableDeferred<Boolean>? = null

    fun chose(screen: Screen) { chosen = screen }
    fun settle() { chosen = null }
    fun take(screen: Screen): Boolean = (chosen == screen).also { if (it) chosen = null }
    fun enterPage(): Boolean = page?.invoke() == true
}

internal val LocalTvTabFocus = staticCompositionLocalOf<TvTabFocus?> { null }

@Composable
internal fun TvPageEntry(enter: () -> Boolean) {
    val focus = LocalTvTabFocus.current ?: return
    val latest = rememberUpdatedState(enter)
    DisposableEffect(focus) {
        val entry = { latest.value() }
        focus.page = entry
        onDispose { if (focus.page === entry) focus.page = null }
    }
}

@Stable
internal class TvTabPage internal constructor(private val focus: TvTabFocus?, val enteredFromNav: Boolean,
    internal val top: FocusRequester, private val scope: CoroutineScope) {
    private var topFocused = false
    private var pageFocused = false
    private var claiming: Job? = null
    internal var toTop: suspend () -> Unit = {}
    private val back: () -> Unit = ::back
    internal val active get() = focus != null

    internal fun pageFocus(focused: Boolean) {
        if (focused == pageFocused) return
        pageFocused = focused
        focus?.backChanged?.invoke(if (focused) back else null)
        claiming?.cancel()
        if (focused) return
        claiming = scope.launch {
            withFrameNanos { }
            if (!pageFocused && focus?.tabFocused == false) top.claim()
        }
    }

    internal fun release() { if (pageFocused) focus?.backChanged?.invoke(null) }

    internal fun topControls(): Modifier = Modifier.onFocusChanged { topFocused = it.hasFocus }

    private fun back() {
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
    val page = remember(focus, top) { TvTabPage(focus, focus?.take(screen) == true, top, scope) }
    DisposableEffect(page) { onDispose { page.release() } }
    return page
}

internal fun Modifier.tvTabPage(page: TvTabPage, restore: PageRestoreState, toTop: suspend () -> Unit): Modifier = if (!page.active) this else {
    page.toTop = { toTop(); restore.forget() }
    focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Down) page.top.requestPlacedFocus() } }
        .onFocusChanged { page.pageFocus(it.hasFocus) }
        .focusGroup()
}

internal suspend fun FocusRequester.claim(): Boolean = claim { true }

internal suspend fun FocusRequester.claim(allowed: () -> Boolean): Boolean {
    repeat(30) {
        if (!allowed()) return false
        if (requestPlacedFocus()) return true
        withFrameNanos { }
    }
    return false
}
