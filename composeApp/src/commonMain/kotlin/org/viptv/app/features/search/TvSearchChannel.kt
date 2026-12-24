package org.viptv.app.features.search

import org.viptv.app.components.ImageWithFallback
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import org.viptv.app.components.onFocusLook
import org.viptv.app.resources.Res
import org.viptv.app.resources.bricolage
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.app.components.LiveBadge
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.readsInFull

@Composable
internal fun TvSearchChannel(card: Card, scale: Float, open: (Card) -> Unit, onFocus: () -> Unit = {}, last: Boolean = false,
    modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val frame by animateFloatAsState(if (focused) 1f else 0f, tween(120), label = "Channel focus")
    val shape = RoundedCornerShape(10.dp * scale)
    Column(modifier.width(356.dp * scale)
        .focusProperties { if (last) right = androidx.compose.ui.focus.FocusRequester.Cancel }
        .onFocusLook { focused = it }.onFocusChanged { if (it.isFocused) onFocus() }
        .pointerClickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { open(card) }) {
        Box(Modifier.fillMaxWidth().heightIn(min = 200.dp * scale).clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF1D2230), Color(0xFF121318)))), contentAlignment = Alignment.Center) {
            val logo = org.viptv.app.images.rememberLogoRequest(card.logo, org.viptv.app.images.ImagePriority.Visible, org.viptv.app.images.TrimLogo)
            ImageWithFallback(logo.takeIf { card.logo != null }, card.title, Modifier.matchParentSize(), Modifier.size(140.dp * scale)) {
                Box(Modifier.matchParentSize().padding(top = 56.dp * scale), contentAlignment = Alignment.Center) {
                    Text(card.title, Modifier.readsInFull(focused), fontSize = (56 * scale).sp, lineHeight = (67 * scale).sp, letterSpacing = (-1.12f * scale).sp,
                        fontFamily = FontFamily(Font(Res.font.bricolage, FontWeight.ExtraBold)), fontWeight = FontWeight.ExtraBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            LiveBadge(Modifier.align(Alignment.TopStart).padding(12.dp * scale), scale, television = true)
            if (frame > 0f) Box(Modifier.matchParentSize().border(3.dp * scale, Color.White.copy(alpha = frame), shape))
        }
        Text(card.title, Modifier.padding(top = 12.dp * scale).readsInFull(focused), fontSize = (22 * scale).sp, lineHeight = (26 * scale).sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        card.subtitle?.let { Text(it, Modifier.padding(top = 4.dp * scale).readsInFull(focused), fontSize = (20 * scale).sp,
            lineHeight = (26 * scale).sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
