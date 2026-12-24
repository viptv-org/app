package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.CloudOff
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.WifiOff
import org.viptv.app.features.downloads.DOWNLOADS_TITLE
import org.viptv.app.features.downloads.PillButton
import org.viptv.app.features.downloads.pillButtonWidth
import org.viptv.app.features.downloads.pillLabelFor
import org.viptv.app.state.CHANGE_SERVER
import org.viptv.app.state.OFFLINE_CHECKING
import org.viptv.app.state.OFFLINE_PAGE_MESSAGE
import org.viptv.app.state.OFFLINE_RETRY
import org.viptv.app.state.OfflineCause
import org.viptv.app.state.offlineMessage
import org.viptv.app.state.offlinePageTitle
import org.viptv.app.theme.Palette

internal const val OFFLINE_BANNER_TAG = "offline-banner"

@Immutable
internal class OfflineStatus(val cause: OfflineCause, val retrying: Boolean = false, val retry: (() -> Unit)? = null,
    val downloads: Boolean = true, val changeServer: (() -> Unit)? = null)

internal val OfflineStatus.icon: ImageVector get() = if (cause == OfflineCause.NoNetwork) Lucide.WifiOff else Lucide.CloudOff

internal val OfflineStatus.retryLabel: String get() = if (retrying) OFFLINE_CHECKING else OFFLINE_RETRY

internal val OfflineStatus.message: String get() = offlineMessage(cause, downloads)

@Composable
internal fun OfflineBanner(status: OfflineStatus, openDownloads: (() -> Unit)?, modifier: Modifier = Modifier, short: Boolean = false) {
    Surface(modifier.widthIn(max = 520.dp).fillMaxWidth().testTag(OFFLINE_BANNER_TAG), RoundedCornerShape(20.dp), color = Palette.surface) {
        BoxWithConstraints(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)) {
            val labels = listOfNotNull(OFFLINE_CHECKING.takeIf { status.retry != null }, DOWNLOADS_TITLE.takeIf { openDownloads != null },
                CHANGE_SERVER.takeIf { status.changeServer != null })
            val rowWidth = maxWidth
            val beside = labels.map { pillButtonWidth(it) + BannerPillGap }.fold(-BannerPillGap, Dp::plus) <= rowWidth - 48.dp
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(36.dp).background(Palette.raised, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(status.icon, null, Modifier.size(18.dp), tint = Palette.text)
                    }
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        FittedText(status.message, TextStyle(color = LocalContentColor.current, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
                            maxLines = if (short) 1 else 5)
                        if (beside) Row(horizontalArrangement = Arrangement.spacedBy(BannerPillGap)) {
                            status.retry?.let { PillButton(status.retryLabel, it) }
                            if (openDownloads != null) PillButton(DOWNLOADS_TITLE, openDownloads)
                            status.changeServer?.let { PillButton(CHANGE_SERVER, it) }
                        }
                    }
                }
                if (!beside) {
                    val label = pillLabelFor(if (short) labels else labels.take(2), rowWidth, BannerPillGap)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(BannerPillGap), verticalArrangement = Arrangement.spacedBy(BannerPillGap)) {
                        status.retry?.let { PillButton(status.retryLabel, it, Modifier.widthIn(min = pillButtonWidth(OFFLINE_CHECKING, label)), labelStyle = label) }
                        if (openDownloads != null) PillButton(DOWNLOADS_TITLE, openDownloads, labelStyle = label)
                        status.changeServer?.let { PillButton(CHANGE_SERVER, it, labelStyle = label) }
                    }
                }
            }
        }
    }
}

private val BannerPillGap = 8.dp

@Composable
internal fun BelowTvBanner(shown: Boolean, status: OfflineStatus, focus: TvBannerFocus, modifier: Modifier, enter: () -> Boolean,
    leave: () -> Boolean, page: @Composable BoxScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        if (shown) TvOfflineBanner(status, focus, modifier, enter, leave)
        Box(Modifier.weight(1f).fillMaxWidth(), content = page)
    }
}

@Composable
internal fun TvOfflineBanner(status: OfflineStatus, focus: TvBannerFocus?, modifier: Modifier = Modifier, enter: () -> Boolean = { false },
    leave: () -> Boolean = { false }) {
    val corner = LocalTvCorner.current
    DisposableEffect(corner) { onDispose { corner?.pageTop = 0 } }
    BoxWithConstraints(Modifier.fillMaxWidth().onSizeChanged { corner?.pageTop = it.height }, contentAlignment = Alignment.TopCenter) {
        val scale = maxWidth / 1920.dp
        Row(Modifier.padding(start = 96.dp * scale, top = 32.dp * scale, end = 96.dp * scale)
            .then(modifier).testTag(OFFLINE_BANNER_TAG)
            .clip(RoundedCornerShape(28.dp * scale)).background(Palette.surface)
            .padding(start = 32.dp * scale, top = 16.dp * scale, end = 16.dp * scale, bottom = 16.dp * scale)
            .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
            Box(Modifier.size(56.dp * scale).background(Color.White.copy(alpha = 0.08f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(status.icon, null, Modifier.size(28.dp * scale), tint = Palette.text)
            }
            FittedText(status.message, TextStyle(color = Palette.text, fontSize = (32 * scale).sp, lineHeight = (40 * scale).sp, fontWeight = FontWeight.Bold),
                maxLines = 2, Modifier.weight(1f, fill = false))
            status.retry?.let { retry ->
                Row(Modifier.padding(start = 16.dp * scale).focusProperties {
                    onEnter = {
                        when (requestedFocusDirection) {
                            FocusDirection.Up -> if (!enter()) focus?.requester?.requestPlacedFocus()
                            FocusDirection.Down, FocusDirection.Left, FocusDirection.Right -> cancelFocusChange()
                            else -> Unit
                        }
                    }
                    onExit = {
                        when (requestedFocusDirection) {
                            FocusDirection.Down -> leave()
                            FocusDirection.Left, FocusDirection.Right -> cancelFocusChange()
                            else -> Unit
                        }
                    }
                }.focusGroup().onFocusChanged { focus?.focused?.value = it.hasFocus },
                    horizontalArrangement = Arrangement.spacedBy(20.dp * scale)) {
                    TvBannerAction(status.retryLabel, scale, focus?.requester, retry)
                    status.changeServer?.let { TvBannerAction(CHANGE_SERVER, scale, activate = it) }
                }
            }
        }
    }
}

@Composable
private fun TvBannerAction(label: String, scale: Float, requester: FocusRequester? = null, activate: () -> Unit) {
    TvAction(Modifier.heightIn(min = 72.dp * scale), scale, requester = requester,
        contentPadding = PaddingValues(horizontal = 34.dp * scale), activate = activate) {
        Text(label, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun OfflineLine(status: OfflineStatus, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (status.changeServer == null || maxWidth >= 560.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OfflineLineMessage(status, Modifier.weight(1f))
                OfflineLineActions(status)
            }
        else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OfflineLineMessage(status, Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(BannerPillGap)) { OfflineLineActions(status) }
        }
    }
}

@Composable
private fun OfflineLineMessage(status: OfflineStatus, modifier: Modifier) {
    Row(modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(status.icon, null, Modifier.size(16.dp), tint = Palette.body)
        Text(status.message, color = Palette.body, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun OfflineLineActions(status: OfflineStatus) {
    status.retry?.let { PillButton(status.retryLabel, it) }
    status.changeServer?.let { PillButton(CHANGE_SERVER, it) }
}

@Composable
internal fun OfflinePage(status: OfflineStatus, layout: PageStateLayout, openDownloads: () -> Unit, scale: Float = 1f) {
    PageState(status.icon, offlinePageTitle(status.cause), OFFLINE_PAGE_MESSAGE,
        listOfNotNull(status.retry?.let { PageStateAction(status.retryLabel, primary = true, activate = it) },
            PageStateAction(DOWNLOADS_TITLE, primary = status.retry == null, activate = openDownloads),
            status.changeServer?.let { PageStateAction(CHANGE_SERVER, activate = it) }),
        layout = layout, scale = scale)
}
