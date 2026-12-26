package org.viptv.app.components

import androidx.compose.foundation.focusable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp

@Composable
internal fun Modifier.tvReadingStop(radius: Dp, scale: Float, requester: FocusRequester? = null, left: FocusRequester? = null): Modifier {
    var focused by remember { mutableStateOf(false) }
    val own = remember { FocusRequester() }
    val target = requester ?: own
    val column = rememberTvColumnItem(target)
    return this.then(column.position).focusRequester(target)
        .focusProperties {
            left?.let { this.left = it }
            column.constrain(this)
        }
        .onFocusLook { focused = it }
        .tvCardFocusOutline(focused, radius, scale)
        .semantics(mergeDescendants = true) { }
        .getsFocusBack().focusable()
}
