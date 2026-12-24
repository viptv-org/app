package org.viptv.app.updates

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.BrandMark
import org.viptv.app.components.CoversScreen
import org.viptv.app.components.DockEdge
import org.viptv.app.components.NoticeGutter
import org.viptv.app.components.NoticeLayer
import org.viptv.app.components.PageMessage
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFocusColumn
import org.viptv.app.components.frameDelay
import org.viptv.app.components.noticePlace
import org.viptv.app.components.rememberNoticeSpace
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

private const val FIRE_TV_PERMISSION =
    "On Fire TV, open Settings › My Fire TV › Developer options › Install unknown apps, turn on VIPTV, then come back."
private const val PERMISSION_STEP = "Allow VIPTV to install apps in the screen that opens, then come back to finish the update."
private const val REOPEN_STEP =
    "In the screen that opens, find VIPTV and turn it on, then come back. VIPTV then opens by itself after each update."

@Composable
fun AppUpdating(updater: AppUpdater, television: Boolean, chrome: @Composable () -> Unit = {}) {
    val state by updater.state.collectAsState()
    val status = state.status
    if (!showUpdatingScreen(status)) return
    CoversScreen()
    ViptvTheme(television) {
        Column(Modifier.fillMaxSize()) {
            chrome()
            Box(Modifier.weight(1f)) {
                when (status) {
                    is UpdateStatus.Installing -> InstallingScreen(updater, status, television)
                    is UpdateStatus.NeedsSetting -> key(status.setting) { SettingScreen(updater, status, television) }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun InstallingScreen(updater: AppUpdater, status: UpdateStatus.Installing, television: Boolean) {
    val feed = status.feed
    val fraction = if (status.committed || feed.size <= 0) null else (status.bytes.toFloat() / feed.size).coerceIn(0f, 1f)
    val title = "Updating VIPTV to ${feed.versionName}…"
    val copy = updater.installCopy
    val body = when {
        !status.committed -> copy.writing
        status.confirming -> copy.confirming
        else -> copy.installing
    }
    val detail = when {
        updater.relaunchesAfterUpdate -> copy.restarts
        television -> copy.closesOnTv
        else -> copy.closes
    }
    UpdatingLayout(television, title, body, detail, fraction, percent = fraction?.let { "${(it * 100).toInt()}%" })
}

@Composable
private fun SettingScreen(updater: AppUpdater, status: UpdateStatus.NeedsSetting, television: Boolean) {
    val reopen = status.setting == UpdateSetting.ReopenAfterUpdate
    if (status.answer == SettingAnswer.Allowed) {
        UpdatingLayout(television, "Turned on", "Go back to continue the update.",
            if (reopen) "VIPTV opens by itself after each update." else "VIPTV can install its updates.",
            fraction = null, percent = null, showBar = false,
            action = "Continue", act = updater::install, dismiss = updater::dismissPendingInstall)
        return
    }
    UpdatingLayout(television, when {
        reopen -> "Let VIPTV reopen after updates"
        status.answer == SettingAnswer.StillOff -> "Updates aren't allowed yet"
        else -> "Allow updates"
    }, when {
        reopen -> REOPEN_STEP
        status.settingsScreen -> PERMISSION_STEP
        else -> FIRE_TV_PERMISSION
    }, if (reopen) "The update continues when you come back." else "The update continues by itself when you come back.",
        fraction = null, percent = null, showBar = false,
        action = if (status.settingsScreen) "Open settings" else "Try again", act = updater::openSettings,
        secondary = if (reopen) "Skip" else "Later", dismiss = if (reopen) updater::skipReopen else updater::dismissPendingInstall)
}

@Composable
private fun UpdatingLayout(television: Boolean, title: String, body: String, detail: String, fraction: Float?, percent: String?,
    showBar: Boolean = true, action: String? = null, act: (() -> Unit)? = null, secondary: String = "Later", dismiss: (() -> Unit)? = null) {
    if (television) TvUpdating(title, body, detail, fraction, percent, showBar, action, act, secondary, dismiss)
    else PhoneUpdating(title, body, detail, fraction, percent, showBar, action, act, secondary, dismiss)
}

@Composable
private fun PhoneUpdating(title: String, body: String, detail: String, fraction: Float?, percent: String?, showBar: Boolean,
    action: String?, act: (() -> Unit)?, secondary: String, dismiss: (() -> Unit)?) {
    UpdatingSurface(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        PageMessage(restsIn = PaddingValues(0.dp)) { Column(Modifier.padding(32.dp).widthIn(max = 420.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            BrandMark(56.dp)
            Text(title, style = MaterialTheme.typography.headlineSmall, color = Palette.text, textAlign = TextAlign.Center)
            Text(body, style = MaterialTheme.typography.bodyLarge, color = Palette.secondary, textAlign = TextAlign.Center)
            if (showBar) Progress(fraction, percent, height = 6.dp)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Palette.tertiary, textAlign = TextAlign.Center)
            if (act != null && action != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), itemVerticalAlignment = Alignment.CenterVertically) {
                    dismiss?.let { TextButton(it) { Text(secondary, color = Palette.secondary) } }
                    TextButton(act) { Text(action, color = Palette.accent, fontWeight = FontWeight.SemiBold) }
                }
            }
        } }
    }
}

@Composable
private fun TvUpdating(title: String, body: String, detail: String, fraction: Float?, percent: String?, showBar: Boolean,
    action: String?, act: (() -> Unit)?, secondary: String, dismiss: (() -> Unit)?) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        val first = remember { FocusRequester() }
        val screen = remember { FocusRequester() }
        // The screen itself takes focus while nothing can be chosen, so the page behind it is inert.
        LaunchedEffect(action) { if (action == null) runCatching { screen.requestFocus() } }
        UpdatingSurface(Modifier.fillMaxSize().focusRequester(screen).focusable()) {
            Column(Modifier.fillMaxSize().padding(horizontal = 120.dp * scale), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                BrandMark(120.dp * scale)
                Spacer(Modifier.height(40.dp * scale))
                Text(title, color = Palette.text, fontSize = (56 * scale).sp, lineHeight = (68 * scale).sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp * scale))
                Text(body, color = Palette.body, fontSize = (28 * scale).sp, lineHeight = (40 * scale).sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(40.dp * scale))
                if (showBar) Progress(fraction, percent, height = 8.dp * scale, width = 760.dp * scale, fontSize = (24 * scale).sp)
                Spacer(Modifier.height(24.dp * scale))
                Text(detail, color = Palette.tertiary, fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp, textAlign = TextAlign.Center)
                if (act != null && action != null) {
                    Spacer(Modifier.height(48.dp * scale))
                    TvFocusColumn(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp * scale, Alignment.CenterHorizontally)) {
                            TvAction(Modifier.widthIn(min = 320.dp * scale).heightIn(min = 80.dp * scale), scale, requester = first, activate = act) {
                                Text(action, color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                            }
                            dismiss?.let { leave ->
                                TvAction(Modifier.widthIn(min = 200.dp * scale).heightIn(min = 80.dp * scale), scale, activate = leave) {
                                    Text(secondary, color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    // A permission step follows a press on Install: let the buttons settle so that press cannot also open settings.
                    LaunchedEffect(action) { frameDelay(700); runCatching { first.requestFocus() } }
                }
            }
        }
    }
}

@Composable
private fun UpdatingSurface(modifier: Modifier, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Palette.background).testTag("app-updating")) {
        Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
        })
        Box(modifier.then(Modifier.fillMaxSize()), contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
private fun Progress(fraction: Float?, percent: String?, height: androidx.compose.ui.unit.Dp, width: androidx.compose.ui.unit.Dp? = null,
    fontSize: androidx.compose.ui.unit.TextUnit = 13.sp) {
    Column(Modifier.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (percent != null) Text(percent, color = Palette.body, fontSize = fontSize)
        if (fraction == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(height).testTag("app-updating-progress"),
            color = Palette.accent, trackColor = Palette.raised)
        else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(height).testTag("app-updating-progress"),
            color = Palette.accent, trackColor = Palette.raised, drawStopIndicator = {})
    }
}

@Composable
fun AppUpdateNotice(updater: AppUpdater, television: Boolean) {
    val state by updater.state.collectAsState()
    val message = state.updatedTo?.let { "Updated to $it" }
        ?: state.rolledBackFrom?.let { "VIPTV $it didn't start, so VIPTV ${state.versionName} is back." } ?: return
    ViptvTheme(television) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = NoticeGutter)) {
            Surface(Modifier.noticePlace(rememberNoticeSpace(), NoticeLayer.Updated, DockEdge.Bottom, margin = 16.dp)
                .testTag("app-updated-notice"), RoundedCornerShape(12.dp), color = Palette.raised,
                contentColor = Palette.text, shadowElevation = 8.dp) {
                Text(message, Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}