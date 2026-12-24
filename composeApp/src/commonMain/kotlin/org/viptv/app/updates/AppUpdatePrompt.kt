package org.viptv.app.updates

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.BehindCovers
import org.viptv.app.components.DockEdge
import org.viptv.app.components.LocalNoticeSpace
import org.viptv.app.components.LocalScreenCovers
import org.viptv.app.components.LocalTvCorner
import org.viptv.app.components.NoticeGutter
import org.viptv.app.components.NoticeLayer
import org.viptv.app.components.ServerMessages
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvActionPadding
import org.viptv.app.components.TvCorner
import org.viptv.app.components.TvCornerCard
import org.viptv.app.components.TvCornerHost
import org.viptv.app.components.TvCornerPlace
import org.viptv.app.components.docks
import org.viptv.app.components.frameDelay
import org.viptv.app.components.noticePlace
import org.viptv.app.components.rememberNoticeSpace
import org.viptv.app.components.rememberScreenCovers
import org.viptv.app.features.settings.DisplaySettings
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

val LocalAppUpdater = staticCompositionLocalOf<AppUpdater?> { null }

fun updateStatusLabel(status: UpdateStatus): String = when (status) {
    UpdateStatus.Unchecked -> "Not checked yet"
    UpdateStatus.NoServer -> "Updates come from your server. Sign in to a server to get them."
    UpdateStatus.Checking -> "Checking for updates…"
    UpdateStatus.UpToDate -> "Up to date"
    is UpdateStatus.Available -> "VIPTV ${status.feed.versionName} is available · ${updateSizeLabel(status.feed.size)}"
    is UpdateStatus.Downloading -> if (status.paused) "Downloading VIPTV ${status.feed.versionName}: paused while you watch"
        else "Downloading VIPTV ${status.feed.versionName} · ${downloadPercent(status)}%"
    is UpdateStatus.Ready -> "VIPTV ${status.feed.versionName} is ready to install"
    is UpdateStatus.NeedsSetting -> if (status.setting == UpdateSetting.InstallApps && status.answer != SettingAnswer.Allowed)
        "VIPTV ${status.feed.versionName} needs permission to install" else "VIPTV ${status.feed.versionName} is ready to install"
    is UpdateStatus.Installing -> "Installing VIPTV ${status.feed.versionName}…"
    is UpdateStatus.Failed -> status.message
}

fun updateActionLabel(status: UpdateStatus): String = when {
    status.downloadableFeed != null -> "Download update"
    status is UpdateStatus.Downloading -> "Cancel download"
    status.offeredFeed != null -> "Install update"
    else -> "Check for updates"
}

fun updateActionProminent(status: UpdateStatus): Boolean = status.downloadableFeed != null || status.offeredFeed != null

fun downloadPercent(status: UpdateStatus.Downloading): Int = (status.bytes * 100 / status.feed.size.coerceAtLeast(1)).toInt().coerceIn(0, 100)

fun AppUpdater.settingsAction() {
    val status = state.value.status
    when {
        status.downloadableFeed != null -> accept()
        status is UpdateStatus.Downloading -> stopDownload()
        status.offeredFeed != null -> install()
        status == UpdateStatus.Checking || status is UpdateStatus.Installing -> Unit
        else -> checkNow()
    }
}

@Composable
internal fun PageUnderUpdates(updater: AppUpdater?, television: Boolean, promptAllowed: Boolean,
    updatingChrome: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    DisplaySettings { AppWithUpdatesContent(updater, television, promptAllowed, updatingChrome, content) }
}

@Composable
private fun AppWithUpdatesContent(updater: AppUpdater?, television: Boolean, promptAllowed: Boolean,
    updatingChrome: @Composable () -> Unit, content: @Composable () -> Unit) {
    val covers = rememberScreenCovers()
    val corner = remember { TvCorner() }
    CompositionLocalProvider(LocalNoticeSpace provides rememberNoticeSpace(), LocalScreenCovers provides covers,
        LocalTvCorner provides corner.takeIf { television }) {
        Box(Modifier.fillMaxSize()) {
            BehindCovers(covers, television) {
                CompositionLocalProvider(LocalAppUpdater provides updater, content)
                if (television) TvCornerHost(corner)
            }
            if (updater != null) {
                CompositionLocalProvider(LocalAppUpdater provides updater) {
                    AppUpdatePrompt(updater, television, promptAllowed)
                    AppUpdating(updater, television, updatingChrome)
                    AppUpdateNotice(updater, television)
                }
            }
        }
    }
}

internal class UpdateProgress(val fraction: Float, val label: String, val percent: String)

@Composable
fun AppUpdatePrompt(updater: AppUpdater, television: Boolean, allowed: Boolean) {
    val state by updater.state.collectAsState()
    if (!showUpdatePrompt(state.status, allowed, state.snoozed)) return
    val status = state.status
    val feed = status.promptFeed ?: return
    val supported = if (state.required) " This version is no longer supported." else ""
    val notes = feed.notes?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: ""
    ViptvTheme(television) {
        when (status) {
            is UpdateStatus.Failed -> UpdateNotice(if (status.downloadAttempt) "Couldn't download the update" else "Couldn't update VIPTV",
                status.message, "Try again", "Later", { if (status.downloadAttempt) updater.accept() else updater.install() }, updater::later, television)
            is UpdateStatus.Downloading -> {
                val percent = downloadPercent(status)
                UpdateNotice("Downloading update", "VIPTV ${feed.versionName}", "Hide", "Cancel", updater::later, updater::stopDownload,
                    television, UpdateProgress(percent / 100f,
                        "${updateSizeLabel(status.bytes.coerceAtMost(feed.size))} of ${updateSizeLabel(feed.size)}", "$percent%"), back = updater::later)
            }
            is UpdateStatus.Available -> UpdateNotice(if (state.required) "Update required" else "Update available",
                "VIPTV ${feed.versionName} is available. The download is ${updateSizeLabel(feed.size)}.$supported$notes",
                "Update", "Later", updater::accept, updater::later, television)
            else -> UpdateNotice(if (state.required) "Update required" else "Update ready",
                "VIPTV ${feed.versionName} is ready to install.$supported$notes", "Install", "Later", updater::install, updater::later, television)
        }
    }
}

@Composable
fun AppUpdateRequiredNotice(television: Boolean, update: (() -> Unit)?, dismiss: () -> Unit,
    body: String = ServerMessages.UPDATE_APP, action: String = "Update") {
    UpdateNotice("Update required", body, update?.let { action }, "Not now",
        { update?.invoke() }, dismiss, television)
}

@Composable
internal fun UpdateNotice(title: String, body: String, primary: String?, secondary: String, act: () -> Unit,
    dismiss: () -> Unit, television: Boolean, progress: UpdateProgress? = null, back: () -> Unit = dismiss) {
    if (television) TvUpdateNotice(title, body, primary, secondary, act, dismiss, progress, back)
    else PhoneUpdateBanner(title, body, primary, secondary, act, dismiss, progress)
}

@Composable
private fun NoticeProgress(progress: UpdateProgress, height: androidx.compose.ui.unit.Dp, fontSize: androidx.compose.ui.unit.TextUnit,
    gap: androidx.compose.ui.unit.Dp) {
    Column(Modifier.fillMaxWidth().padding(top = gap), verticalArrangement = Arrangement.spacedBy(gap)) {
        LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth().height(height).testTag("app-update-download-progress"),
            color = Palette.accent, trackColor = Palette.surface3, drawStopIndicator = {})
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(progress.label, color = Palette.secondary, fontSize = fontSize)
            Text(progress.percent, color = Palette.body, fontSize = fontSize, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PhoneUpdateBanner(title: String, body: String, primary: String?, secondary: String, act: () -> Unit,
    dismiss: () -> Unit, progress: UpdateProgress?) {
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = NoticeGutter)) {
        Surface(Modifier.noticePlace(rememberNoticeSpace(), NoticeLayer.Update, DockEdge.Bottom, margin = 88.dp)
            .fillMaxWidth().testTag("app-update-banner"), RoundedCornerShape(16.dp),
            color = Palette.raised, contentColor = Palette.text, shadowElevation = 8.dp) {
            Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, color = Palette.secondary, style = MaterialTheme.typography.bodyMedium)
                progress?.let { Box(Modifier.padding(end = 8.dp)) { NoticeProgress(it, 6.dp, 13.sp, 8.dp) } }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(dismiss) { Text(secondary, color = Palette.secondary) }
                    primary?.let { label -> TextButton(act) { Text(label, color = Palette.accent, fontWeight = FontWeight.SemiBold) } }
                }
            }
        }
    }
}

@Composable
private fun TvUpdateNotice(title: String, body: String, primary: String?, secondary: String, act: () -> Unit,
    dismiss: () -> Unit, progress: UpdateProgress?, back: () -> Unit) {
    val first = remember { FocusRequester() }
    val space = rememberNoticeSpace()
    val corner = LocalTvCorner.current
    var appeared by remember { mutableStateOf(false) }
    // The prompt can appear while OK is pressed: give its buttons a moment so that press cannot start the install.
    LaunchedEffect(primary) {
        if (!appeared) frameDelay(700)
        appeared = true
        first.requestFocus()
    }
    TvCornerCard(TvCornerPlace.Update, first, back = back) { scale ->
        Column(Modifier.then(if (corner == null) Modifier.docks(space, DockEdge.Top, NoticeLayer.Update) else Modifier).width(760.dp * scale)
            .clip(RoundedCornerShape(24.dp * scale)).background(Color(0xFF202023))
            .padding(horizontal = 44.dp * scale, vertical = 40.dp * scale).testTag("app-update-prompt"),
            verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            Text(title, color = Palette.text, fontSize = (40 * scale).sp, lineHeight = (48 * scale).sp, fontWeight = FontWeight.Bold)
            Text(body, color = Palette.body, fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp)
            progress?.let { NoticeProgress(it, 8.dp * scale, (22 * scale).sp, 12.dp * scale) }
            FlowRow(Modifier.padding(top = 8.dp * scale), horizontalArrangement = Arrangement.spacedBy(16.dp * scale),
                verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                primary?.let { label ->
                    TvAction(Modifier.widthIn(min = 260.dp * scale).heightIn(min = 72.dp * scale), scale, requester = first,
                        contentPadding = PaddingValues(horizontal = TvActionPadding * scale), activate = act) {
                        Text(label, color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
                TvAction(Modifier.widthIn(min = 200.dp * scale).heightIn(min = 72.dp * scale), scale,
                    requester = if (primary == null) first else null,
                    contentPadding = PaddingValues(horizontal = TvActionPadding * scale), activate = dismiss) {
                    Text(secondary, color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}
