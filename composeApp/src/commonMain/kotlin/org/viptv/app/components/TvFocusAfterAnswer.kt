package org.viptv.app.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
        landAfterAnswer(first, section)
        placing = false
    }
}

internal suspend fun landAfterAnswer(first: FocusRequester?, section: FocusRequester?) {
    if ((1..5).none { withFrameNanos { }; first?.requestPlacedFocus() == true }) section?.requestPlacedFocus()
}

@Composable
internal fun TvReplacedByAnswer(focused: (Boolean) -> Unit, spacing: Dp = 0.dp, content: @Composable () -> Unit) {
    DisposableEffect(Unit) { onDispose { focused(false) } }
    Column(Modifier.onFocusChanged { focused(it.hasFocus) }, verticalArrangement = Arrangement.spacedBy(spacing)) { content() }
}

private fun FocusRequester.isFocused() = captureFocus().also { captured -> if (captured) freeFocus() }
