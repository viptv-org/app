package org.viptv.app.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal class TvStandInRecord {
    var shown = false
    var remoteOn: Any? = null
}

@Stable
internal class TvStandIn(private val record: TvStandInRecord, private val state: ListPageState, private val placeholderFocus: FocusRequester) {
    private val wasShown = record.shown
    private val hadRemote = record.remoteOn != null
    val held get() = wasShown && hadRemote
    val movedAway get() = wasShown && !hadRemote
    val retrying get() = wasShown && state == ListPageState.Loading
    val waiting get() = retrying && hadRemote
    val placeholder: Modifier? get() = if (waiting) watch().focusRequester(placeholderFocus) else null

    fun watch(spot: Any = record): Modifier = Modifier.onFocusChanged {
        if (it.hasFocus) record.remoteOn = spot else if (record.remoteOn == spot) record.remoteOn = null
    }
}

@Composable
internal fun rememberTvStandIn(state: ListPageState, page: Any? = Unit, placeholder: FocusRequester = remember { FocusRequester() },
    failure: FocusRequester = placeholder, land: suspend () -> Unit): TvStandIn {
    val record = remember(page) { TvStandInRecord() }
    // Read while composing: a block that leaves the page also reports losing the remote.
    val standIn = remember(record, state) { TvStandIn(record, state, placeholder) }
    val latest = rememberUpdatedState(land)
    LaunchedEffect(standIn) {
        record.shown = state == ListPageState.Failed || state == ListPageState.Loading && record.shown
        if (standIn.held) when (state) {
            ListPageState.Loading -> placeholder.claim()
            ListPageState.Failed -> failure.claim()
            else -> latest.value()
        }
    }
    return standIn
}

internal fun retryState(failed: Boolean, busy: Boolean): ListPageState = when {
    busy -> ListPageState.Loading
    failed -> ListPageState.Failed
    else -> ListPageState.Content
}

@Composable
internal fun TvStandInTile(modifier: Modifier, scale: Float, radius: Dp, description: String, content: @Composable BoxScope.() -> Unit = {}) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.onFocusLook { focused = it }.semantics { contentDescription = description }.then(modifier).getsFocusBack().focusable(),
        contentAlignment = Alignment.CenterStart) {
        content()
        FocusOutline(focused, radius, 3.dp * scale, Modifier.matchParentSize())
    }
}
