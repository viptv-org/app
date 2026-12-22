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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.components.AppTextField
import org.viptv.app.components.BackControl
import org.viptv.app.components.TvTextField
import org.viptv.app.components.pageBottomClearance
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
    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.background).pageBottomClearance(), contentAlignment = Alignment.Center) {
        val metrics = AvatarPickerMetrics.of(layout, maxWidth)
        val phone = layout == AvatarPickerLayout.Phone
        val tv = layout == AvatarPickerLayout.Television
        val avatarStep = setup.step == ProfileSetupStep.Avatar
        val width = when {
            avatarStep -> metrics.panel
            tv -> 860.dp * metrics.scale
            else -> minOf(metrics.panel, 520.dp * metrics.scale)
        }
        val panel = if (phone) Modifier.fillMaxSize().padding(metrics.padding)
            else Modifier.width(width).heightIn(max = maxHeight - metrics.margin * 2)
        val panelPadding = if (tv) PaddingValues(horizontal = metrics.padding, vertical = metrics.gap)
            else PaddingValues(horizontal = 32.dp, vertical = 24.dp)
        SetupPanel(phone, metrics.radius, panelPadding, panel) {
            if (!tv) Box(Modifier.fillMaxWidth().height(if (setup.canGoBack) 48.dp * metrics.scale else 0.dp), contentAlignment = Alignment.CenterStart) {
                if (setup.canGoBack) BackControl(actions.back)
            }
            if (avatarStep) AvatarStep(setup, saving, error, layout, metrics, actions)
            else NameStep(setup, error, layout, metrics, actions.next, actions.back.takeIf { setup.canGoBack })
        }
    }
}

@Composable
private fun SetupPanel(phone: Boolean, radius: Dp, contentPadding: PaddingValues, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (phone) Column(modifier, content = content)
    else Surface(modifier, shape = RoundedCornerShape(radius), color = Palette.surface, border = BorderStroke(1.dp, Color(0xFF2A2A2E))) {
        Column(Modifier.padding(contentPadding), content = content)
    }
}

@Composable
private fun ColumnScope.NameStep(setup: ProfileSetup, error: String?, layout: AvatarPickerLayout, metrics: AvatarPickerMetrics,
    next: (String) -> Unit, back: (() -> Unit)?) {
    var name by remember(setup.purpose, setup.profileId) { mutableStateOf(setup.name) }
    var edited by remember(setup.purpose, setup.profileId) { mutableStateOf(false) }
    val problem = profileNameError(name)
    val shown = problem?.takeIf { edited }
    val field = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }
    val tv = layout == AvatarPickerLayout.Television
    LaunchedEffect(Unit) { repeat(30) { if (runCatching { field.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; withFrameNanos { } } }
    val submit = { if (problem == null) next(name) else edited = true }
    val escapeKeys = Modifier.onPreviewKeyEvent { event ->
        if (back != null && event.type == KeyEventType.KeyDown && (event.key == Key.Escape || event.key == Key.Back)) { back(); true } else false
    }
    Text("Name your profile", fontSize = metrics.title, lineHeight = metrics.title * 1.2f, fontWeight = FontWeight.Bold)
    Text("This is the name on your profile in Who's watching?", Modifier.padding(top = metrics.gap / 2),
        color = Palette.secondary, fontSize = metrics.body, lineHeight = metrics.body * 1.3f)
    if (tv) {
        TvTextField(name, { name = it; edited = true }, metrics.scale,
            Modifier.fillMaxWidth().padding(top = metrics.gap * 1.25f),
            label = "Name", invalid = shown != null, imeAction = ImeAction.Next, submit = submit,
            requester = field, down = nextFocus.takeIf { problem == null }, focusOnEnter = true, onEscape = back)
        shown?.let { Text(it, Modifier.padding(top = metrics.gap / 3), color = Palette.danger, fontSize = metrics.body, lineHeight = metrics.body * 1.3f) }
    } else {
        AppTextField(name, { name = it; edited = true }, Modifier.fillMaxWidth().padding(top = metrics.gap * 1.5f).focusRequester(field),
            label = "Name", isError = shown != null, supportingText = shown?.let { { Text(it, color = Palette.danger) } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), keyboardActions = KeyboardActions(onNext = { submit() }),
            autocomplete = "nickname")
    }
    error?.let { Text(it, Modifier.padding(top = metrics.gap / 2), color = Palette.danger, fontSize = metrics.body, lineHeight = metrics.body * 1.3f) }
    Spacer(Modifier.height(metrics.gap * 1.5f))
    PickerButton("Next", layout, metrics, enabled = problem == null,
        modifier = Modifier.fillMaxWidth().focusRequester(nextFocus).focusProperties { if (tv) up = field }.then(escapeKeys),
        primary = true, activate = submit)
}

@Composable
private fun ColumnScope.AvatarStep(setup: ProfileSetup, saving: Boolean, error: String?, layout: AvatarPickerLayout, metrics: AvatarPickerMetrics,
    actions: ProfileSetupActions) {
    val chosen = setup.avatarStyle?.let { style -> setup.avatarChoice?.let { AvatarPick(style, it) } }
    val skipFocus = remember { FocusRequester() }
    val doneFocus = remember { FocusRequester() }
    var returnToChooser by remember { mutableStateOf<(() -> Unit)?>(null) }
    val footerKeys: (FocusRequester?, FocusRequester?) -> Modifier = { leftTarget, rightTarget ->
        Modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                Key.DirectionUp -> { returnToChooser?.invoke(); true }
                Key.DirectionLeft -> if (leftTarget != null) { runCatching { leftTarget.requestFocus() }; true } else false
                Key.DirectionRight -> if (rightTarget != null) { runCatching { rightTarget.requestFocus() }; true } else false
                Key.Escape, Key.Back -> { actions.back(); true }
                else -> false
            }
        }
    }
    Text("Choose an avatar", fontSize = metrics.title, lineHeight = metrics.title * 1.2f, fontWeight = FontWeight.Bold)
    AvatarChooser(chosen ?: DEFAULT_AVATAR, layout, metrics, enabled = !saving, pick = actions.pick, escape = actions.back,
        focusOnOpen = layout != AvatarPickerLayout.Phone,
        downOut = if (layout == AvatarPickerLayout.Television) ({ if (!saving) runCatching { doneFocus.requestFocus() } }) else null,
        onReturnFromBelow = { returnToChooser = it })
    error?.let { Text(it, Modifier.padding(top = metrics.gap / 2), color = Palette.danger, fontSize = metrics.body, lineHeight = metrics.body * 1.3f) }
    Row(Modifier.fillMaxWidth().padding(top = metrics.gap), horizontalArrangement = Arrangement.spacedBy(metrics.gap, Alignment.End),
        verticalAlignment = Alignment.CenterVertically) {
        PickerButton("Skip", layout, metrics, enabled = !saving,
            modifier = Modifier.focusRequester(skipFocus).then(footerKeys(null, doneFocus)), activate = actions.skip)
        PickerButton(if (saving) "Saving…" else "Done", layout, metrics, enabled = !saving, primary = true,
            modifier = Modifier.focusRequester(doneFocus).then(footerKeys(skipFocus, null)), activate = actions.done)
    }
}
