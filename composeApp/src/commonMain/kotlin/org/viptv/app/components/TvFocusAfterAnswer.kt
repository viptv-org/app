package org.viptv.app.components

import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester

@Composable
internal fun TvFocusAfterAnswer(answer: Any?, waiting: Boolean, first: FocusRequester?, section: FocusRequester?,
    replaced: Boolean, opensPage: Boolean = true, reveal: suspend () -> Unit = {}) {
    var waited by remember { mutableStateOf(false) }
    var placing by remember { mutableStateOf(opensPage && waiting) }
    LaunchedEffect(answer) {
        val stillOnSection = opensPage && waited && section?.isFocused() == true
        waited = waiting
        if (!replaced && !placing && !stillOnSection) return@LaunchedEffect
        placing = true
        reveal()
        if ((1..5).none { withFrameNanos { }; first?.requestPlacedFocus() == true }) section?.requestPlacedFocus()
        placing = false
    }
}

private fun FocusRequester.isFocused() = captureFocus().also { captured -> if (captured) freeFocus() }
