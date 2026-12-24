package org.viptv.app.features.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.Button
import org.viptv.app.components.Checkbox
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.SAVE_AS_FILE_LABEL
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.getsFocusBack
import org.viptv.app.components.rememberRecoveryCodeSave
import org.viptv.app.components.frameDelay
import org.viptv.app.components.pointerToggleable
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.state.NewRecoveryCode
import org.viptv.app.state.recoveryCodeUnsavedWarning
import org.viptv.app.theme.Palette

internal const val saveRecoveryCodeTitle = "Save your recovery code"
internal const val saveRecoveryCodeBody = "This is the only time it's shown. With it you can reset your password if you can't sign in. Keep it somewhere safe, not only on this device."
internal const val recoveryCodeSavedLabel = "I saved this code"

@Composable
internal fun NewRecoveryCodeScreen(code: NewRecoveryCode, compact: Boolean, savedChanged: (Boolean) -> Unit, done: () -> Unit,
    server: String? = null) {
    SecureWindow(readable = true)
    val clipboard = LocalClipboardManager.current
    var copiedAt by remember { mutableStateOf(0) }
    LaunchedEffect(copiedAt) { if (copiedAt > 0) { frameDelay(2_000); copiedAt = 0 } }
    val keys = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { keys.requestFocus() } }
    Column(Modifier.fillMaxSize().focusRequester(keys).getsFocusBack().focusable().onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) { done(); true } else false
        }.verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (!compact) SettingsPaneTitle(saveRecoveryCodeTitle)
        Text(saveRecoveryCodeBody, color = Palette.secondary, fontSize = 14.sp, lineHeight = 20.sp)
        code.kit.codes.forEach { value ->
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Palette.surface) {
                SelectionContainer {
                    Text(value, Modifier.padding(20.dp), fontFamily = FontFamily.Monospace, fontSize = 17.sp, lineHeight = 26.sp, color = Palette.text)
                }
            }
        }
        val saveFile = rememberRecoveryCodeSave(code.kit.codes, server)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ clipboard.setText(AnnotatedString(code.kit.codes.joinToString("\n"))); copiedAt++ }, Modifier.heightIn(min = 40.dp)) {
                Text(if (copiedAt > 0) "Copied" else "Copy code", fontWeight = FontWeight.Bold)
            }
            if (saveFile != null) OutlinedButton(saveFile.save, Modifier.heightIn(min = 40.dp), enabled = !saveFile.saving) {
                Text(SAVE_AS_FILE_LABEL, fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.pointerToggleable(code.saved, role = Role.Checkbox, onValueChange = savedChanged).heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(code.saved, null)
            Text(recoveryCodeSavedLabel)
        }
        if (code.warned && !code.saved) Text(recoveryCodeUnsavedWarning, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.danger)
        Button(done, Modifier.then(if (compact) Modifier.fillMaxWidth() else Modifier.widthIn(min = 160.dp)).height(48.dp), enabled = code.saved) {
            Text("Done")
        }
    }
}
