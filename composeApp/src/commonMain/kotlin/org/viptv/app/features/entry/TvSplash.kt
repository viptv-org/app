package org.viptv.app.features.entry

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import org.viptv.app.components.Brand
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvRequestedFocus
import org.viptv.app.components.StartupProgressBar
import org.viptv.app.state.CHANGE_SERVER
import org.viptv.app.theme.Palette

@Composable
internal fun TvSplash(changeServer: (() -> Unit)? = null, reason: String? = null, retry: (() -> Unit)? = null) {
    val opacity = remember { Animatable(0f) }
    LaunchedEffect(Unit) { opacity.animateTo(1f, tween(600, easing = CubicBezierEasing(0f, 0f, .58f, 1f))) }
    BoxWithConstraints(Modifier.fillMaxSize().semantics { contentDescription = "Starting VIPTV" }) {
        val scale = maxWidth / 1920.dp
        Box(Modifier.align(Alignment.TopCenter).padding(top = 440.dp * scale).heightIn(min = 104.dp * scale).graphicsLayer { alpha = opacity.value }) {
            Brand(88.dp * scale, (104 * scale).sp, 22.dp * scale, (-4.16f * scale).sp, (104 * scale).sp)
        }
        StartupProgressBar(scale, Modifier.align(Alignment.TopCenter).padding(top = 600.dp * scale))
        if (changeServer != null) {
            val first = remember { FocusRequester() }
            var placed by remember { mutableStateOf(false) }
            TvRequestedFocus(first, placed, enabled = placed)
            TvRequestedFocus(first, retry != null, enabled = retry != null)
            if (reason == null) Text("Getting VIPTV ready…", Modifier.align(Alignment.TopCenter).padding(top = 664.dp * scale),
                color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (34 * scale).sp)
            else Text(reason, Modifier.align(Alignment.TopCenter).padding(top = 664.dp * scale).padding(horizontal = 96.dp * scale),
                color = Palette.danger, fontSize = (26 * scale).sp, lineHeight = (36 * scale).sp, textAlign = TextAlign.Center, maxLines = 3)
            TvEntryActions(scale, Modifier.align(Alignment.TopCenter).padding(top = (if (reason != null) 800 else 736).dp * scale), update = reason != null) {
                if (retry != null) TvAction(Modifier.widthIn(min = 360.dp * scale).heightIn(min = 72.dp * scale).onGloballyPositioned { placed = true },
                    scale, primary = true, requester = first, activate = retry) {
                    Text("Try again", color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                }
                TvAction(Modifier.widthIn(min = 360.dp * scale).heightIn(min = 72.dp * scale).onGloballyPositioned { placed = true },
                    scale, requester = if (retry == null) first else null, activate = changeServer) {
                    Text(CHANGE_SERVER, color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
