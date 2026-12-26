package org.viptv.app.features.live

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import org.viptv.app.components.isKeyboardFocusVisible

@Composable
internal fun LiveProgramCell(program: LiveProgram, modifier: Modifier, activate: () -> Unit, selected: Boolean = false, onNow: Boolean = true) {
    var focused by remember { mutableStateOf(false) }
    val keyboardFocus = isKeyboardFocusVisible()
    val mark = when { focused && keyboardFocus -> LiveGuideMark.Lit; selected -> LiveGuideMark.Ringed; else -> LiveGuideMark.None }
    LiveGuideProgrammeBlock(program, mark, onNow, modifier.onFocusChanged { focused = it.isFocused }, onClick = activate)
}
