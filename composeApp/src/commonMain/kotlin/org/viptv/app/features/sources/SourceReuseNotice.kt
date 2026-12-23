package org.viptv.app.features.sources

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import org.viptv.app.components.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.viptv.app.components.DockEdge
import org.viptv.app.components.LocalBottomInset
import org.viptv.app.components.NoticeLayer
import org.viptv.app.components.frameDelay
import org.viptv.app.components.noticePlace
import org.viptv.app.components.rememberNoticeSpace
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

@Composable
internal fun SourceReuseNotice(card: Card, choose: () -> Unit) {
    var manual by remember(card.identity) { mutableStateOf(false) }
    LaunchedEffect(card.identity) { frameDelay(700); manual = true }
    Box(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Snackbar(
            modifier = Modifier.noticePlace(rememberNoticeSpace(), NoticeLayer.Source, DockEdge.Bottom, margin = 24.dp,
                inset = LocalBottomInset.current, maxWidth = 640.dp).testTag("source-reuse-notice")
                .semantics { liveRegion = LiveRegionMode.Polite },
            shape = RoundedCornerShape(20.dp),
            containerColor = Palette.surface3,
            contentColor = Palette.text,
            actionContentColor = Palette.accent,
            action = {
                if (manual) TextButton(choose, colors = ButtonDefaults.textButtonColors(contentColor = Palette.accent)) {
                    Text("Choose source", color = Palette.accent, fontWeight = FontWeight.SemiBold)
                }
            },
        ) {
            Text("Finding a matching source…", color = Palette.text)
        }
    }
}
