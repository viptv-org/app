package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette

internal fun showsCrashNotice(screen: Screen): Boolean = screen == Screen.Home || screen == Screen.Settings

@Composable
fun CrashReportNotice(television: Boolean, send: () -> Unit, discard: () -> Unit) {
    if (television) TvCrashNotice(send, discard) else PhoneCrashBanner(send, discard)
}

@Composable
private fun PhoneCrashBanner(send: () -> Unit, discard: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(horizontal = NoticeGutter)) {
        Surface(Modifier.noticePlace(rememberNoticeSpace(), NoticeLayer.Crash, DockEdge.Bottom, margin = 112.dp,
            inset = LocalBottomInset.current).fillMaxWidth().testTag("crash-report-banner"),
            RoundedCornerShape(16.dp), color = Palette.raised, contentColor = Palette.text, shadowElevation = 8.dp) {
            Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("VIPTV closed unexpectedly. Send a crash report?", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(discard) { Text("No", color = Palette.secondary) }
                    TextButton(send) { Text("Send report", color = Palette.accent, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

@Composable
private fun TvCrashNotice(send: () -> Unit, discard: () -> Unit) {
    val first = remember { FocusRequester() }
    val space = rememberNoticeSpace()
    val corner = LocalTvCorner.current
    TvCornerCard(TvCornerPlace.Crash, first, back = discard) { scale ->
        Column(Modifier.then(if (corner == null) Modifier.docks(space, DockEdge.Top, NoticeLayer.Crash) else Modifier)
            .width(760.dp * scale).clip(RoundedCornerShape(24.dp * scale)).background(Color(0xFF202023))
            .padding(horizontal = 44.dp * scale, vertical = 40.dp * scale).testTag("crash-report-prompt"),
            verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            Text("VIPTV closed unexpectedly. Send a crash report?", color = Palette.text,
                fontSize = (28 * scale).sp, lineHeight = (38 * scale).sp, fontWeight = FontWeight.Bold)
            FlowRow(Modifier.padding(top = 8.dp * scale), horizontalArrangement = Arrangement.spacedBy(16.dp * scale),
                verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                TvAction(Modifier.widthIn(min = 260.dp * scale).heightIn(min = 72.dp * scale).testTag("crash-report-send"), scale,
                    requester = first, contentPadding = PaddingValues(horizontal = TvActionPadding * scale), activate = send) {
                    Text("Send report", color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                TvAction(Modifier.widthIn(min = 180.dp * scale).heightIn(min = 72.dp * scale).testTag("crash-report-dismiss"), scale,
                    contentPadding = PaddingValues(horizontal = TvActionPadding * scale), activate = discard) {
                    Text("No", color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}
