package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.components.back
import org.viptv.app.components.openPanel
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.webPath

internal const val PanelLeavesMillis = 500L

interface SessionHistory {
    fun push(index: Int, url: String?)
    fun replace(index: Int, url: String?)
    fun go(delta: Int)
}

class BrowserBackHistory(
    private val history: SessionHistory,
    private val panels: NavigationEventDispatcher,
    private val scope: CoroutineScope,
    private val canBack: () -> Boolean,
    private val canForward: () -> Boolean,
    private val back: () -> Unit,
    private val forward: () -> Unit,
    private val location: () -> String? = { null },
) {
    private var current = 0
    private var top = 0
    private var pending = 0
    private var shown: String? = null
    private var owed = 0
    private var closing: Job? = null
    private val panel get() = panels.history.value.openPanel()

    fun start() { shown = location(); history.replace(0, shown); settle(navigated = false) }

    fun changed() = settle(navigated = true)

    fun moved(index: Int?) {
        if (pending > 0) { pending--; if (index != null) current = index; settle(navigated = false); return }
        if (index == null) { history.go(-1); return }
        val steps = index - current
        current = index
        when {
            steps < 0 && (panel != null || closing?.isActive == true) -> { closePanels(-steps); return }
            steps < 0 && !canBack() -> { history.go(-(index + 1)); return }
            steps < 0 -> repeat(-steps) { back() }
            steps > 0 -> repeat(steps) { forward() }
        }
        settle(navigated = false)
    }

    // The browser has already moved: it returns to the entry it left, so Forward still reaches the same pages.
    private fun closePanels(backs: Int) {
        pending++
        history.go(backs)
        owed += backs
        if (closing?.isActive == true) return
        closing = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            while (owed > 0) {
                val top = panel ?: break
                owed--
                panels.back()
                withTimeoutOrNull(PanelLeavesMillis) { panels.history.first { it.openPanel() !== top } }
            }
            val pages = owed
            owed = 0
            if (pages > 0 && canBack()) history.go(-pages)
        }
    }

    private fun settle(navigated: Boolean) {
        if (pending > 0) return
        val url = location() ?: shown
        if (!navigated) show(url)
        // An entry behind to catch Back; pushing also drops entries ahead the app cannot replay.
        if (((canBack() || panel != null) && current == 0) || (!canForward() && top > current) ||
            (navigated && canBack() && !canForward() && url.path() != shown.path())) push(url)
        else show(url)
        // An entry ahead to catch Forward: push it, then step back onto the current one.
        if (canForward() && top == current) { top = current + 1; history.push(top, url); pending++; history.go(-1) }
    }

    private fun show(url: String?) { if (url != shown) { shown = url; history.replace(current, url) } }

    private fun push(url: String?) { current++; top = current; shown = url; history.push(current, url) }

    private fun String?.path() = this?.substringBefore('?')
}

@Composable
internal fun rememberBrowserBackHistory(session: SessionHistory, controller: ApplicationController, back: GlobalBack): BrowserBackHistory {
    val panels = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
    val scope = rememberCoroutineScope()
    val history = remember(session, controller, back, panels) {
        BrowserBackHistory(session, panels, scope, { back.canGoBack(controller.state.value) }, { back.canGoForward(controller.state.value) },
            back::back, back::forward) { controller.state.value.webPath(controller.pendingWebLocation) }
    }
    val state by controller.state.collectAsState()
    LaunchedEffect(history) {
        val pages = snapshotFlow { Triple(back.canGoBack(state), back.canGoForward(state), state.webPath(controller.pendingWebLocation)) }
        history.start()
        merge(pages, panels.history).collect { history.changed() }
    }
    return history
}
