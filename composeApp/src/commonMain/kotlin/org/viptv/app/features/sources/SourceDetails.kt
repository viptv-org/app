package org.viptv.app.features.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvTextPanel
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.dismissScrim
import org.viptv.app.components.requestFocusWhenPlaced
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.SourceCandidate

internal const val SOURCE_DETAILS_LABEL = "Source details"

private val PointerDetailsWidth = 460.dp

@Composable
internal fun SourceDetailsPanel(source: SourceCandidate, television: Boolean, scale: Float, dismiss: () -> Unit) {
    val description = source.addonText()
    if (television) return TvTextPanel(SOURCE_DETAILS_LABEL, source.label.takeIf { description != null }, description ?: source.label, scale, dismiss)
    val close = remember { FocusRequester() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .62f))
            .dismissScrim(remember { MutableInteractionSource() }, dismiss))
        Column(Modifier.padding(24.dp).widthIn(max = if (LocalPointerHover.current) PointerDetailsWidth else Dp.Infinity).fillMaxWidth()
            .clip(RoundedCornerShape(18.dp)).background(Palette.raised)
            .semantics { paneTitle = SOURCE_DETAILS_LABEL }
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .closesOnBack(close = dismiss).padding(24.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(SOURCE_DETAILS_LABEL, Modifier.weight(1f).semantics { heading() }, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                AccessibleIconButton(Lucide.X, "Close", dismiss, iconSize = 18.dp, wash = null)
            }
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(source.label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                description?.let { Text(it, fontSize = 13.sp, lineHeight = 19.sp, color = Palette.secondary) }
            }
            TextButton(onClick = dismiss, modifier = Modifier.padding(top = 16.dp).heightIn(min = 44.dp).then(close.requestFocusWhenPlaced())) {
                Text("Close", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
