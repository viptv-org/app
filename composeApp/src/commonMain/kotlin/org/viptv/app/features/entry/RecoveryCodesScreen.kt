package org.viptv.app.features.entry

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Copy
import com.composables.icons.lucide.Download
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.Brand
import org.viptv.app.components.FileSaveAction
import org.viptv.app.components.SAVE_AS_FILE_LABEL
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.rememberRecoveryCodeSave
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFocusScroll
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.components.pointerToggleable
import org.viptv.app.components.tvFocusOutline
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.theme.Palette
import org.viptv.app.components.Button
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TextButton
import org.viptv.app.components.CheckboxRow

internal const val NEW_ACCOUNT_RECOVERY = "You need this code to get back into your account if you forget your password. It's shown only once."

@Composable
internal fun RecoveryCodesScreen(kit: RecoveryKit?, busy: Boolean, error: String?, proceed: () -> Unit, signIn: () -> Unit,
    television: Boolean = false, server: String? = null, signInLabel: String = "Return to sign in") {
    SecureWindow(readable = true)
    var saved by remember(kit) { mutableStateOf(error != null) }
    if (television) { TvRecoveryCodes(kit, busy, error, saved, { saved = it }, proceed, signIn, signInLabel); return }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).pageBottomClearance().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Brand()
            Text("Save your recovery code", style = MaterialTheme.typography.headlineLarge)
            Text(if (kit?.recovered == true) "Your password is updated and your previous recovery code no longer works. Save the replacement below."
                else NEW_ACCOUNT_RECOVERY, color = Palette.secondary)
            val clipboard = LocalClipboardManager.current
            var copied by remember(kit) { mutableStateOf(false) }
            kit?.codes?.forEach { code ->
                Surface(color = Palette.surface, shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SelectionContainer(Modifier.weight(1f)) { Text(code, fontFamily = FontFamily.Monospace) }
                        TextButton({ clipboard.setText(AnnotatedString(kit.codes.joinToString("\n"))); copied = true }) {
                            Icon(if (copied) Lucide.Check else Lucide.Copy, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy")
                        }
                    }
                }
            }
            rememberRecoveryCodeSave(kit?.codes, server)?.let { saveFile -> SaveRecoveryCodeFile(saveFile) }
            if (kit?.recovered == true) Text("This code is shown only now. VIPTV does not save a copy on this device.", color = Palette.secondary)
            CheckboxRow(saved, { saved = it }, Modifier.fillMaxWidth(), enabled = !busy,
                boxModifier = Modifier.minimumInteractiveComponentSize()) {
                Text("I saved my recovery code")
            }
            error?.let { Text(it, color = Palette.danger) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(proceed, enabled = saved && kit != null && !busy, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text(if (error == null) "Continue" else "Retry sign-in")
            }
            if (error != null) TextButton(signIn, enabled = saved && !busy, modifier = Modifier.fillMaxWidth()) { Text(signInLabel) }
        }
    }
}


@Composable
private fun TvRecoveryCodes(kit: RecoveryKit?, busy: Boolean, error: String?, saved: Boolean,
    setSaved: (Boolean) -> Unit, proceed: () -> Unit, signIn: () -> Unit, signInLabel: String) {
    val checkFocus = remember { FocusRequester() }
    val continueFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        repeat(30) { if (runCatching { checkFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; withFrameNanos { } }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        TvFocusScroll(horizontal = false) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 96.dp * scale, vertical = 72.dp * scale),
                verticalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                Column(Modifier.widthIn(max = 1100.dp * scale), verticalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                    Text("Save your recovery code", fontSize = (44 * scale).sp, lineHeight = (52 * scale).sp,
                        letterSpacing = (-.88f * scale).sp, fontWeight = FontWeight.Bold)
                    Text(if (kit?.recovered == true) "Your password is updated and your previous recovery code no longer works. Save the replacement below."
                        else NEW_ACCOUNT_RECOVERY,
                        color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp)
                    kit?.codes?.forEach { code ->
                        Box(Modifier.fillMaxWidth().background(Palette.surface, RoundedCornerShape(14.dp * scale))
                            .border(1.dp * scale, Palette.text.copy(alpha = .14f), RoundedCornerShape(14.dp * scale))
                            .padding(horizontal = 28.dp * scale, vertical = 24.dp * scale)) {
                            Text(code, fontFamily = FontFamily.Monospace, fontSize = (30 * scale).sp, lineHeight = (38 * scale).sp)
                        }
                    }
                    if (kit?.recovered == true) Text("This code is shown only now. VIPTV does not save a copy on this device.",
                        color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
                    TvRecoveryCheckbox(saved, !busy, scale, checkFocus, down = continueFocus) { setSaved(it) }
                    error?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp) }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                        TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 300.dp * scale).focusProperties { up = checkFocus },
                            scale, primary = true, requester = continueFocus, enabled = saved && kit != null && !busy, keepFocus = true,
                            contentPadding = PaddingValues(horizontal = 32.dp * scale, vertical = 14.dp * scale), activate = proceed) { tint ->
                            Text(if (error == null) "Continue" else "Retry sign-in",
                                color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                        }
                        if (error != null) TvAction(Modifier.heightIn(min = 72.dp * scale).widthIn(min = 300.dp * scale).focusProperties { up = checkFocus },
                            scale, enabled = saved && !busy, keepFocus = true, contentPadding = PaddingValues(horizontal = 32.dp * scale, vertical = 14.dp * scale),
                            activate = signIn) { tint ->
                            Text(signInLabel, color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvRecoveryCheckbox(checked: Boolean, enabled: Boolean, scale: Float, requester: FocusRequester,
    down: FocusRequester?, onChange: (Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val radius = 14.dp * scale
    val shape = RoundedCornerShape(radius)
    val ink = if (focused && enabled) Palette.background else Palette.text
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale).focusRequester(requester)
        .focusProperties { down?.let { this.down = it } }
        .onFocusLook { focused = it }
        .tvFocusOutline(focused && enabled, radius, scale)
        .clip(shape)
        .background(if (focused && enabled) Palette.text else Color.White.copy(alpha = .08f))
        .pointerToggleable(checked, enabled = enabled, role = Role.Checkbox, shape = shape, onValueChange = onChange)
        .padding(horizontal = 24.dp * scale, vertical = 16.dp * scale),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp * scale)) {
        Box(Modifier.size(30.dp * scale).clip(RoundedCornerShape(6.dp * scale))
            .background(if (checked) (if (focused) Palette.background else Palette.accent) else Color.Transparent)
            .border(2.dp * scale, if (checked) Color.Transparent else ink.copy(alpha = .7f), RoundedCornerShape(6.dp * scale)),
            contentAlignment = Alignment.Center) {
            if (checked) Icon(Lucide.Check, null, Modifier.size(20.dp * scale), tint = if (focused) Palette.text else Palette.background)
        }
        Text("I saved my recovery code", color = ink, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun SaveRecoveryCodeFile(action: FileSaveAction) {
    TextButton(action.save, enabled = !action.saving) {
        Icon(Lucide.Download, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(SAVE_AS_FILE_LABEL)
    }
}
