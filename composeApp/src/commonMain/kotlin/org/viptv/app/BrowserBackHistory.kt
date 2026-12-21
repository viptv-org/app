package org.viptv.app

interface SessionHistory {
    fun push(index: Int, url: String?)
    fun replace(index: Int, url: String?)
    fun go(delta: Int)
}

class BrowserBackHistory(
    private val history: SessionHistory,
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

    fun start() { shown = location(); history.replace(0, shown); settle(navigated = false) }

    fun changed() = settle(navigated = true)

    fun moved(index: Int?) {
        if (pending > 0) { pending--; if (index != null) current = index; settle(navigated = false); return }
        if (index == null) { history.go(-1); return }
        val steps = index - current
        current = index
        when {
            steps < 0 && !canBack() -> { history.go(-(index + 1)); return }
            steps < 0 -> repeat(-steps) { back() }
            steps > 0 -> repeat(steps) { forward() }
        }
        settle(navigated = false)
    }

    private fun settle(navigated: Boolean) {
        if (pending > 0) return
        val url = location() ?: shown
        if (!navigated) show(url)
        // An entry behind to catch Back; pushing also drops entries ahead the app cannot replay.
        if ((canBack() && current == 0) || (!canForward() && top > current) ||
            (navigated && canBack() && !canForward() && url.path() != shown.path())) push(url)
        else show(url)
        // An entry ahead to catch Forward: push it, then step back onto the current one.
        if (canForward() && top == current) { top = current + 1; history.push(top, url); pending++; history.go(-1) }
    }

    private fun show(url: String?) { if (url != shown) { shown = url; history.replace(current, url) } }

    private fun push(url: String?) { current++; top = current; shown = url; history.push(current, url) }

    private fun String?.path() = this?.substringBefore('?')
}
