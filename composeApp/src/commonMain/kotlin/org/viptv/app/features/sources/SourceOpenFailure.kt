package org.viptv.app.features.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.CircleAlert
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.RefreshCw
import org.viptv.app.components.TvAction
import org.viptv.app.state.OPEN_FAILURE_HEADLINE
import org.viptv.app.state.TRY_ANOTHER_SOURCE
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.SourceCandidate

internal fun nextSourceAfter(rows: List<SourceListRow>, failedId: String, failed: List<String>): SourceCandidate? {
    val untried = rows.filter { it.source.id != failedId && it.source.id !in failed }
    val at = rows.indexOfFirst { it.source.id == failedId }
    return untried.firstOrNull { rows.indexOf(it) > at }?.source ?: untried.firstOrNull()?.source
}

@Composable
internal fun SourceOpenFailureCard(message: String, tryAnother: (() -> Unit)?, television: Boolean, scale: Float = 1f,
    requester: FocusRequester? = null, modifier: Modifier = Modifier) {
    val unit = if (television) scale else 1f
    val pad = if (television) 28.dp * unit else 16.dp
    val title = if (television) 28 * unit else 15f
    val body = if (television) 24 * unit else 13f
    Row(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive }
        .background(Palette.raised, RoundedCornerShape(if (television) 16.dp * unit else 12.dp))
        .padding(horizontal = pad, vertical = if (television) 24.dp * unit else 14.dp),
        horizontalArrangement = Arrangement.spacedBy(if (television) 20.dp * unit else 12.dp), verticalAlignment = Alignment.Top) {
        Icon(Lucide.CircleAlert, null, Modifier.padding(top = 2.dp * unit).size(if (television) 32.dp * unit else 20.dp), tint = Palette.danger)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 10.dp * unit else 4.dp)) {
            Text(OPEN_FAILURE_HEADLINE, fontSize = title.sp, lineHeight = (title * 1.3f).sp, fontWeight = FontWeight.Bold)
            Text(message, color = Palette.secondary, fontSize = body.sp, lineHeight = (body * 1.45f).sp)
            if (tryAnother != null) {
                if (television) TvAction(Modifier.padding(top = 8.dp * unit).heightIn(min = 64.dp * unit), unit, primary = true,
                    requester = requester, activate = tryAnother, contentPadding = PaddingValues(horizontal = 24.dp * unit)) { tint ->
                    Icon(Lucide.RefreshCw, null, Modifier.size(26.dp * unit), tint); Spacer(Modifier.width(12.dp * unit))
                    Text(TRY_ANOTHER_SOURCE, color = tint, fontSize = (24 * unit).sp, fontWeight = FontWeight.Bold)
                }
                else org.viptv.app.components.Button(onClick = tryAnother, shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.padding(top = 6.dp).height(40.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
                    Icon(Lucide.RefreshCw, null, Modifier.size(16.dp)); Spacer(Modifier.width(8.dp))
                    Text(TRY_ANOTHER_SOURCE, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
