package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.CloudOff
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.WifiOff
import org.viptv.app.features.downloads.DOWNLOADS_TITLE
import org.viptv.app.features.downloads.PillButton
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
    val downloads: Boolean = true)

internal val OfflineStatus.icon: ImageVector get() = if (cause == OfflineCause.NoNetwork) Lucide.WifiOff else Lucide.CloudOff

internal val OfflineStatus.retryLabel: String get() = if (retrying) OFFLINE_CHECKING else OFFLINE_RETRY

internal val OfflineStatus.message: String get() = offlineMessage(cause, downloads)

@Composable
internal fun OfflineBanner(status: OfflineStatus, openDownloads: (() -> Unit)?, modifier: Modifier = Modifier) {
    Surface(modifier.widthIn(max = 520.dp).fillMaxWidth().testTag(OFFLINE_BANNER_TAG), RoundedCornerShape(20.dp), color = Palette.surface) {
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(36.dp).background(Palette.raised, CircleShape), contentAlignment = Alignment.Center) {
                Icon(status.icon, null, Modifier.size(18.dp), tint = Palette.text)
            }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(status.message, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    status.retry?.let { PillButton(status.retryLabel, it) }
                    if (openDownloads != null) PillButton(DOWNLOADS_TITLE, openDownloads)
                }
            }
        }
    }
}

@Composable
internal fun TvOfflineBanner(status: OfflineStatus, focus: TvBannerFocus?, modifier: Modifier = Modifier) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        Column(Modifier.align(Alignment.TopCenter).padding(top = 96.dp * scale).width(980.dp * scale)
            .then(modifier).testTag(OFFLINE_BANNER_TAG)
            .clip(RoundedCornerShape(28.dp * scale)).background(Palette.surface)
            .padding(horizontal = 60.dp * scale, vertical = 54.dp * scale)
            .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            Box(Modifier.size(72.dp * scale).background(Color.White.copy(alpha = 0.08f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(status.icon, null, Modifier.size(34.dp * scale), tint = Palette.text)
            }
            Text(status.message, color = Palette.text, fontSize = (44 * scale).sp, lineHeight = (52 * scale).sp, fontWeight = FontWeight.Bold)
            status.retry?.let { retry ->
                Row(Modifier.padding(top = 10.dp * scale)) {
                    TvAction(Modifier.heightIn(min = 72.dp * scale).onFocusChanged { focus?.focused?.value = it.isFocused }, scale,
                        requester = focus?.requester, contentPadding = PaddingValues(horizontal = 34.dp * scale), activate = retry) {
                        Text(status.retryLabel, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
internal fun OfflineLine(status: OfflineStatus, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(status.icon, null, Modifier.size(16.dp), tint = Palette.body)
            Text(status.message, color = Palette.body, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
        }
        status.retry?.let { PillButton(status.retryLabel, it) }
    }
}

@Composable
internal fun OfflinePage(status: OfflineStatus, layout: PageStateLayout, openDownloads: () -> Unit, scale: Float = 1f) {
    PageState(status.icon, offlinePageTitle(status.cause), OFFLINE_PAGE_MESSAGE,
        listOfNotNull(status.retry?.let { PageStateAction(status.retryLabel, primary = true, activate = it) },
            PageStateAction(DOWNLOADS_TITLE, primary = status.retry == null, activate = openDownloads)),
        layout = layout, scale = scale)
}
