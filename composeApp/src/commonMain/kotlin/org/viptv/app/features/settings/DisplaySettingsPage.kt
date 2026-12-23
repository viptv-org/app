package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pointerSelectable
import org.viptv.app.theme.Palette

internal const val displaySection = "Display"

@Composable
internal fun DisplaySettingsPage(compact: Boolean) {
    val display = LocalTvDisplayState.current ?: rememberTvDisplayState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = if (compact) 16.dp else 32.dp, vertical = if (compact) 8.dp else 32.dp).pageBottomClearance()
        .widthIn(max = 640.dp)) {
        PhonePreferenceGroup { AccentPicker(display.value) { display.change(it) } }
    }
}

@Composable
internal fun AccentPicker(prefs: TvDisplayPreferences, change: (TvDisplayPreferences) -> Unit) {
    val selected = accentChoice(prefs)
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Accent colour", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Progress bars, marks and toggles", color = Palette.secondary, fontSize = 13.sp)
            }
            Text(selected.name, color = Palette.secondary, fontSize = 14.sp)
        }
        Row(Modifier.selectableGroup().onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (event.key) {
                Key.DirectionLeft -> focus.moveFocus(FocusDirection.Previous)
                Key.DirectionRight -> focus.moveFocus(FocusDirection.Next)
                else -> false
            }
        }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentChoices.forEach { choice ->
                val current = choice == selected
                Box(Modifier.size(44.dp).semantics { contentDescription = choice.name }
                    .pointerSelectable(current, role = Role.RadioButton, shape = CircleShape) { change(prefs.copy(accent = choice.color)) }
                    .then(if (current) Modifier.border(2.dp, Color.White, CircleShape).padding(5.dp) else Modifier.padding(2.dp))
                    .background(Color(choice.color), CircleShape))
            }
        }
    }
}
