package org.viptv.app.features.entry

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.components.AppTextField
import org.viptv.app.components.BackControl
import org.viptv.app.state.ProfileSetup
import org.viptv.app.state.ProfileSetupStep
import org.viptv.app.state.profileNameError
import org.viptv.app.theme.Palette

internal class ProfileSetupActions(
    val next: (String) -> Unit,
    val pick: (AvatarPick) -> Unit,
    val done: () -> Unit,
    val skip: () -> Unit,
    val back: () -> Unit,
)

@Composable
internal fun ProfileSetupScreen(setup: ProfileSetup, saving: Boolean, error: String?, layout: AvatarPickerLayout, actions: ProfileSetupActions,
    backChanged: ((() -> Unit)?) -> Unit = {}) {
    DisposableEffect(setup.canGoBack) {
        backChanged(if (setup.canGoBack) actions.back else null)
        onDispose { backChanged(null) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.background), contentAlignment = Alignment.Center) {
        val metrics = AvatarPickerMetrics.of(layout, maxWidth)
        val phone = layout == AvatarPickerLayout.Phone
        val avatarStep = setup.step == ProfileSetupStep.Avatar
        val width = if (avatarStep) metrics.panel else minOf(metrics.panel, 520.dp * metrics.scale)
        val panel = if (phone) Modifier.fillMaxSize().padding(metrics.padding)
            else Modifier.width(width).heightIn(max = maxHeight - metrics.margin * 2)
        SetupPanel(phone, metrics.radius, panel) {
            Box(Modifier.fillMaxWidth().height(if (setup.canGoBack) 48.dp * metrics.scale else 0.dp), contentAlignment = Alignment.CenterStart) {
                if (setup.canGoBack) BackControl(actions.back)
            }
            if (avatarStep) AvatarStep(setup, saving, error, layout, metrics, actions)
            else NameStep(setup, error, layout, metrics, actions.next)
        }
    }
}

@Composable
private fun SetupPanel(phone: Boolean, radius: Dp, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (phone) Column(modifier, content = content)
    else Surface(modifier, shape = RoundedCornerShape(radius), color = Palette.surface, border = BorderStroke(1.dp, Color(0xFF2A2A2E))) {
        Column(Modifier.padding(horizontal = 32.dp, vertical = 24.dp), content = content)
    }
}

@Composable
private fun ColumnScope.NameStep(setup: ProfileSetup, error: String?, layout: AvatarPickerLayout, metrics: AvatarPickerMetrics,
    next: (String) -> Unit) {
    var name by remember(setup.purpose, setup.profileId) { mutableStateOf(setup.name) }
    var edited by remember(setup.purpose, setup.profileId) { mutableStateOf(false) }
    val problem = profileNameError(name)
    val shown = problem?.takeIf { edited }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(30) { if (runCatching { field.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; withFrameNanos { } } }
    val submit = { if (problem == null) next(name) else edited = true }
    Text("Name your profile", fontSize = metrics.title, fontWeight = FontWeight.Bold)
    Text("This is the name on your profile in Who's watching?", Modifier.padding(top = metrics.gap / 2),
        color = Palette.secondary, fontSize = metrics.body)
    AppTextField(name, { name = it; edited = true }, Modifier.fillMaxWidth().padding(top = metrics.gap * 1.5f).focusRequester(field),
        label = "Name", isError = shown != null, supportingText = shown?.let { { Text(it, color = Palette.danger) } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onNext = { submit() }),
        autocomplete = "nickname")
    error?.let { Text(it, Modifier.padding(top = metrics.gap / 2), color = Palette.danger, fontSize = metrics.body) }
    Spacer(Modifier.height(metrics.gap * 1.5f))
    PickerButton("Next", layout, metrics,
        enabled = problem == null, modifier = Modifier.fillMaxWidth(), primary = true, activate = submit)
}

@Composable
private fun ColumnScope.AvatarStep(setup: ProfileSetup, saving: Boolean, error: String?, layout: AvatarPickerLayout, metrics: AvatarPickerMetrics,
    actions: ProfileSetupActions) {
    val chosen = setup.avatarStyle?.let { style -> setup.avatarChoice?.let { AvatarPick(style, it) } }
    Text("Choose an avatar", fontSize = metrics.title, fontWeight = FontWeight.Bold)
    AvatarChooser(chosen ?: DEFAULT_AVATAR, layout, metrics, enabled = !saving, pick = actions.pick, escape = actions.back,
        focusOnOpen = layout != AvatarPickerLayout.Phone)
    error?.let { Text(it, Modifier.padding(top = metrics.gap / 2), color = Palette.danger, fontSize = metrics.body) }
    Row(Modifier.fillMaxWidth().padding(top = metrics.gap), horizontalArrangement = Arrangement.spacedBy(metrics.gap, Alignment.End),
        verticalAlignment = Alignment.CenterVertically) {
        PickerButton("Skip", layout, metrics, enabled = !saving, activate = actions.skip)
        PickerButton(if (saving) "Saving…" else "Done", layout, metrics, enabled = !saving, primary = true, activate = actions.done)
    }
}
