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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Copy
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.Brand
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.theme.Palette
import org.viptv.app.components.Button
import org.viptv.app.components.TextButton
import org.viptv.app.components.Checkbox

internal const val NEW_ACCOUNT_RECOVERY = "You need this code to get back into your account if you forget your password. It's shown only once."

@Composable
internal fun RecoveryCodesScreen(kit: RecoveryKit?, busy: Boolean, error: String?, proceed: () -> Unit, signIn: () -> Unit,
    television: Boolean = false) {
    var saved by remember(kit) { mutableStateOf(false) }
    if (television) { TvRecoveryCodes(kit, busy, error, saved, { saved = it }, proceed, signIn); return }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), contentAlignment = Alignment.Center) {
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
            if (kit?.recovered == true) Text("This code is shown only now. VIPTV does not save a copy on this device.", color = Palette.secondary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(saved, { saved = it }, enabled = !busy)
                Text("I saved my recovery code")
            }
            error?.let { Text(it, color = Palette.danger) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(proceed, enabled = saved && kit != null && !busy, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text(if (error == null) "Continue" else "Retry sign-in")
            }
            if (error != null) TextButton(signIn, enabled = saved && !busy, modifier = Modifier.fillMaxWidth()) { Text("Return to sign in") }
        }
    }
}


@Composable
private fun TvRecoveryCodes(kit: RecoveryKit?, busy: Boolean, error: String?, saved: Boolean,
    setSaved: (Boolean) -> Unit, proceed: () -> Unit, signIn: () -> Unit) {
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        repeat(30) { if (runCatching { first.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; androidx.compose.runtime.withFrameNanos { } }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        Column(Modifier.padding(start = 96.dp * scale, top = 96.dp * scale, end = 96.dp * scale).widthIn(max = 1100.dp * scale),
            verticalArrangement = Arrangement.spacedBy(24.dp * scale)) {
            Text("Save your recovery code", fontSize = (44 * scale).sp, lineHeight = (52 * scale).sp,
                letterSpacing = (-.88f * scale).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(if (kit?.recovered == true) "Your password is updated and your previous recovery code no longer works. Save the replacement below."
                else NEW_ACCOUNT_RECOVERY,
                color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp)
            kit?.codes?.forEach { code ->
                Box(Modifier.fillMaxWidth().background(Palette.surface, androidx.compose.foundation.shape.RoundedCornerShape(14.dp * scale))
                    .border(1.dp * scale, Palette.text.copy(alpha = .14f), androidx.compose.foundation.shape.RoundedCornerShape(14.dp * scale))
                    .padding(horizontal = 28.dp * scale, vertical = 24.dp * scale)) {
                    Text(code, fontFamily = FontFamily.Monospace, fontSize = (30 * scale).sp, lineHeight = (38 * scale).sp)
                }
            }
            Text("This code is shown only now. VIPTV does not save a copy on this device.", color = Palette.secondary, fontSize = (22 * scale).sp)
            error?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                org.viptv.app.components.TvAction(Modifier.heightIn(min = 72.dp * scale).width(300.dp * scale), scale,
                    primary = true, requester = first, enabled = !busy, activate = {
                        if (saved) proceed() else setSaved(true)
                    }) { tint ->
                    Text(if (!saved) "I saved it" else if (error == null) "Continue" else "Retry sign-in",
                        color = tint, fontSize = (26 * scale).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                }
                if (error != null) org.viptv.app.components.TvAction(Modifier.heightIn(min = 72.dp * scale).width(300.dp * scale), scale,
                    enabled = saved && !busy, activate = signIn) { tint ->
                    Text("Return to sign in", color = tint, fontSize = (26 * scale).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                }
            }
        }
    }
}
