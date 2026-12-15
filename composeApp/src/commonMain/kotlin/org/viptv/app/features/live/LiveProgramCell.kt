package org.viptv.app.features.live

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged

@Composable
internal fun LiveProgramCell(program: LiveProgram, modifier: Modifier, focus: () -> Unit, activate: () -> Unit, selected: Boolean = false, onNow: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    val mark = when { focused -> LiveGuideMark.Lit; selected -> LiveGuideMark.Ringed; else -> LiveGuideMark.None }
    LiveGuideProgrammeBlock(program, mark, onNow, modifier.onFocusChanged { focused = it.isFocused; if (it.isFocused) focus() }, onClick = activate)
}
