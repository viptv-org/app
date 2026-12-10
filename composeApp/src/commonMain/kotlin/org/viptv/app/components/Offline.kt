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
import androidx.compose.ui.graphics.vector.ImageVector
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

@Immutable
internal class OfflineStatus(val cause: OfflineCause, val retrying: Boolean = false, val retry: (() -> Unit)? = null)

internal val OfflineStatus.icon: ImageVector get() = if (cause == OfflineCause.NoNetwork) Lucide.WifiOff else Lucide.CloudOff

internal val OfflineStatus.retryLabel: String get() = if (retrying) OFFLINE_CHECKING else OFFLINE_RETRY

@Composable
internal fun OfflineBanner(status: OfflineStatus, openDownloads: (() -> Unit)?, modifier: Modifier = Modifier) {
    Surface(modifier.widthIn(max = 520.dp).fillMaxWidth(), RoundedCornerShape(20.dp), color = Palette.surface) {
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(36.dp).background(Palette.raised, CircleShape), contentAlignment = Alignment.Center) {
                Icon(status.icon, null, Modifier.size(18.dp), tint = Palette.text)
            }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(offlineMessage(status.cause), fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    status.retry?.let { PillButton(status.retryLabel, it) }
                    if (openDownloads != null) PillButton(DOWNLOADS_TITLE, openDownloads)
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
            Text(offlineMessage(status.cause), color = Palette.body, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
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
