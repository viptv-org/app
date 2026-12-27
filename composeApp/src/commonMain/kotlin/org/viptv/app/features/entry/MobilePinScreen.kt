package org.viptv.app.features.entry

import com.composables.icons.lucide.*

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.connection.Profile
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.BackControl
import org.viptv.app.components.SecureWindow
import org.viptv.app.components.TextButton
import org.viptv.app.components.IconButton
import org.viptv.app.components.pageBottomClearance

private val keyLabels = listOf(
    listOf("1" to "", "2" to "ABC", "3" to "DEF"),
    listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
    listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
    listOf("OK" to "", "0" to "", "⌫" to ""),
)

private class ShrinkingGap(override val spacing: Dp, private val widest: Dp) : Arrangement.Vertical {
    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        val gap = (totalSize - sizes.sum()).coerceIn(spacing.roundToPx(), widest.roundToPx())
        sizes.foldIndexed(0) { index, top, height ->
            outPositions[index] = top
            top + height + gap
        }
    }
}

@Composable
internal fun MobilePinScreen(
    profile: Profile?, pin: String, busy: Boolean, error: String?,
    digit: (String) -> Unit, erase: () -> Unit, submit: () -> Unit, back: () -> Unit, leaving: Boolean = false,
) {
    SecureWindow()
    var forgot by remember { mutableStateOf(false) }
    var headingWraps by remember { mutableStateOf(true) }
    val keySize = with(LocalDensity.current) { maxOf(78.dp, 32.sp.toDp() + 10.sp.toDp() + 16.dp) }
    val keypadGap = if (error == null) 120.dp else 32.dp
    val leastKeypadGap = if (LocalDensity.current.fontScale > 1f) 32.dp else keypadGap
    val aboveKeypad = remember(keypadGap, leastKeypadGap) { ShrinkingGap(leastKeypadGap, keypadGap) }
    org.viptv.app.components.TvFocusScroll(horizontal = false) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).pageBottomClearance(), verticalArrangement = aboveKeypad) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                BackControl(back)
            }
            Spacer(Modifier.height(16.dp))
            ProfileAvatar(profile, 72.dp, 16.dp)
            Spacer(Modifier.height(40.dp))
            Text(if (leaving) "Enter the PIN to leave ${profile?.name.orEmpty()}’s profile" else if (profile?.lockKind == "parent") "Enter the account parent PIN" else "Enter ${profile?.name.orEmpty()}’s PIN",
                Modifier.padding(horizontal = 24.dp), fontSize = 22.sp, fontWeight = FontWeight.Bold,
                textAlign = if (headingWraps) TextAlign.Center else TextAlign.Unspecified, onTextLayout = { headingWraps = it.lineCount > 1 })
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                repeat(maxOf(4, pin.length)) { index ->
                    Box(Modifier.size(16.dp).clip(CircleShape)
                        .background(if (index < pin.length) Palette.text else Color.Transparent)
                        .then(if (index >= pin.length) Modifier.border(2.dp, Palette.secondary, CircleShape) else Modifier))
                }
            }
            error?.let { Text(it, Modifier.padding(top = 12.dp, start = 24.dp, end = 24.dp),
                color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints {
                val keyGap = ((maxWidth - keySize * 3) / 2).coerceIn(0.dp, 25.dp)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    keyLabels.forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(keyGap)) {
                            row.forEach { (value, letters) ->
                                val enabled = !busy && (value != "OK" || pin.length in 4..8)
                                Box(Modifier.size(keySize).clip(CircleShape)
                                    .background(if (value == "⌫" || value == "OK") Color.Transparent else Color(0xFF222224))
                                    .pointerClickable(enabled = enabled, shape = CircleShape) { when (value) { "⌫" -> erase(); "OK" -> submit(); else -> digit(value) } },
                                    contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(value, fontSize = if (value == "OK") 17.sp else 30.sp,
                                            color = if (enabled) Palette.text else Palette.secondary, lineHeight = 32.sp)
                                        if (letters.isNotEmpty()) Text(letters, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.sp, lineHeight = 10.sp)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
            TextButton(onClick = { forgot = true }) { Text("Forgot PIN?", fontSize = 15.sp) }
        }
    } }
    if (forgot) InputAlertDialog(onDismissRequest = { forgot = false }, title = { Text(if (profile?.lockKind == "parent") "Account parent PIN" else "Local profile PIN") },
        text = { Text(if (profile?.lockKind == "parent") "Manage the account parent PIN in the web dashboard." else "This device’s profile PIN cannot be recovered in the app. The device owner can clear app data, which also removes local profiles and settings.") },
        confirmButton = { TextButton(onClick = { forgot = false }) { Text("OK") } })
}
