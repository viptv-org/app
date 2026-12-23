package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.AuthCodeInput
import org.viptv.app.components.TvTextField
import org.viptv.app.theme.Palette

@Composable
internal fun TvSignInCodePanel(challenge: SignInCodeChallenge, scale: Float) {
    val input = remember { AuthCodeInput() }
    LaunchedEffect(challenge.attempt) { if (challenge.attempt > 0) input.clear() }
    Box(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.offset(96.dp * scale, 96.dp * scale).width(1130.dp * scale), verticalArrangement = Arrangement.spacedBy(10.dp * scale)) {
            Text("Two-factor authentication", fontSize = (24 * scale).sp, lineHeight = (34.8f * scale).sp, color = Palette.tertiary, fontWeight = FontWeight.SemiBold)
            Text(SIGN_IN_CODE_TITLE, fontSize = (52 * scale).sp, lineHeight = (60 * scale).sp, letterSpacing = (-1.04f * scale).sp, fontWeight = FontWeight.Bold)
            Text(SIGN_IN_CODE_BODY, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, color = Palette.secondary)
        }
        Column(Modifier.offset(96.dp * scale, 300.dp * scale).width(1130.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            TvTextField(input.value, { input.change(it, challenge.busy, challenge.verify) }, scale, Modifier.fillMaxWidth(),
                label = "Authentication code", placeholder = "123456", enabled = !challenge.busy, invalid = challenge.error != null,
                numeric = true, imeAction = ImeAction.Done, submit = { input.submit(challenge.busy, challenge.verify) },
                focusOnEnter = true, onEscape = challenge.cancel)
            challenge.error?.let { Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp) }
            Text(SIGN_IN_CODE_TV_RECOVERY, Modifier.padding(top = 8.dp * scale), fontSize = (22 * scale).sp,
                lineHeight = (32 * scale).sp, color = Palette.secondary)
        }
        Column(Modifier.offset(1290.dp * scale, 340.dp * scale).width(534.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            TvPasswordAction(if (challenge.busy) "Verifying…" else "Verify", Lucide.ArrowRight, scale,
                !challenge.busy && input.complete) { input.submit(challenge.busy, challenge.verify) }
            TvPasswordAction("Back to sign in", Lucide.ArrowLeft, scale, activate = challenge.cancel)
        }
    }
}
