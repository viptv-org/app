package org.viptv.app.features.entry

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.AuthCodeField
import org.viptv.app.components.AuthCodeInput
import org.viptv.app.components.Button
import org.viptv.app.components.TextButton
import org.viptv.app.theme.Palette

internal const val SIGN_IN_CODE_TITLE = "Enter your code"
internal const val SIGN_IN_CODE_BODY = "Open your authenticator app and enter the 6-digit code for VIPTV."
internal const val SIGN_IN_CODE_TV_RECOVERY = "Lost your authenticator? Recover your account on your phone or computer."

@Immutable
class SignInCodeChallenge(
    val username: String,
    val busy: Boolean,
    val error: String?,
    val attempt: Int,
    val verify: (String) -> Unit,
    val cancel: () -> Unit,
    val recover: ((String) -> Unit)? = null,
)

internal fun SignInCodeChallenge.withRecovery(open: (String) -> Unit) =
    SignInCodeChallenge(username, busy, error, attempt, verify, cancel, recover ?: open)

@Immutable
internal class SignInCodeMetrics(
    val title: TextUnit, val titleLine: TextUnit, val body: TextUnit, val bodyLine: TextUnit,
    val field: Dp, val fieldText: TextUnit, val button: Dp, val buttonText: TextUnit, val gap: Dp,
) {
    companion object {
        val Phone = SignInCodeMetrics(25.sp, 31.sp, 15.sp, 22.sp, 54.dp, 22.sp, 48.dp, 16.sp, 18.dp)
        val Desktop = SignInCodeMetrics(22.sp, 28.sp, 14.sp, 20.sp, 48.dp, 20.sp, 44.dp, 14.sp, 14.dp)
    }
}

@Composable
internal fun SignInCodeStep(challenge: SignInCodeChallenge, metrics: SignInCodeMetrics, modifier: Modifier = Modifier) {
    val input = remember { AuthCodeInput() }
    LaunchedEffect(challenge.attempt) { if (challenge.attempt > 0) input.clear() }
    Column(modifier.fillMaxWidth()) {
        Text(SIGN_IN_CODE_TITLE, color = Palette.text, fontSize = metrics.title, lineHeight = metrics.titleLine, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(SIGN_IN_CODE_BODY, color = Palette.secondary, fontSize = metrics.body, lineHeight = metrics.bodyLine)
        Spacer(Modifier.height(metrics.gap))
        Text("Authentication code", color = Palette.secondary, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        AuthCodeField(input, challenge.busy, challenge.verify, height = metrics.field, fontSize = metrics.fieldText,
            invalid = challenge.error != null, onEscape = challenge.cancel)
        challenge.error?.let { Text(it, Modifier.padding(top = 10.dp), color = Palette.danger, fontSize = 13.sp, lineHeight = 18.sp) }
        Spacer(Modifier.height(metrics.gap))
        Button(onClick = { input.submit(challenge.busy, challenge.verify) }, enabled = !challenge.busy && input.complete,
            modifier = Modifier.fillMaxWidth().height(metrics.button), shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
            Text(if (challenge.busy) "Verifying…" else "Verify", fontSize = metrics.buttonText, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        challenge.recover?.let { recover ->
            TextButton(onClick = { recover(challenge.username) }, enabled = !challenge.busy, modifier = Modifier.fillMaxWidth()) {
                Text("Use recovery code", color = Palette.text, fontSize = metrics.buttonText, fontWeight = FontWeight.SemiBold)
            }
        }
        TextButton(onClick = challenge.cancel, modifier = Modifier.fillMaxWidth()) {
            Text("Back to sign in", color = Palette.secondary, fontSize = metrics.buttonText)
        }
    }
}
