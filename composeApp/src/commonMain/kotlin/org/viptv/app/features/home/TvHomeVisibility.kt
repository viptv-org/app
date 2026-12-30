package org.viptv.app.features.home

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import org.viptv.app.components.motionSpec

@Composable
internal fun TvHomeVisibility(visible: Boolean, scale: Float, offset: Int,
    duration: Int = 450, retain: Boolean = false, prepareBehindHero: Boolean = false, focusEnabled: () -> Boolean = { visible },
    fadeParts: Boolean = false, content: @Composable (Modifier) -> Unit) {
    val pixels = with(LocalDensity.current) { (offset.dp * scale).roundToPx() }
    val easing = CubicBezierEasing(.2f, 0f, 0f, 1f)
    val fade = motionSpec<Float>(tween(duration, easing = easing))
    val opacity = remember { Animatable(if (visible) 1f else 0f) }
    var mounted by remember { mutableStateOf(visible) }
    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            if (opacity.value != 1f) opacity.animateTo(1f, fade)
        } else {
            if (opacity.value != 0f) opacity.animateTo(0f, fade)
            mounted = false
        }
    }
    if (retain || mounted || visible) {
        var prepared by remember { mutableStateOf(visible) }
        val prepare = !prepared && prepareBehindHero && !visible
        if (!prepared && (prepare || visible)) LaunchedEffect(Unit) {
            withFrameNanos { }
            prepared = true
        }
        // Retain placements, move hidden panels outside the hit area and
        // prevent focus entering them until they become visible again.
        val hidden = if (visible) Modifier else Modifier.clearAndSetSemantics { }.focusProperties {
            onEnter = { if (!focusEnabled()) cancelFocusChange() }
        }.focusGroup()
        // The hero copy and preview strip occupy separate rectangles. Fade
        // those groups at their measured sizes instead of blending the whole
        // transparent panel. Their shared parent still handles translation.
        val part = if (fadeParts) Modifier.graphicsLayer { alpha = opacity.value } else Modifier
        Box(Modifier.fillMaxWidth().zIndex(if (prepare) -1f else 0f).graphicsLayer {
            val progress = if (prepare) .5f else opacity.value
            alpha = if (fadeParts && progress > 0f) 1f else progress
            translationY = if (progress == 0f && !visible) -size.height * 2f else pixels * (1f - progress)
        }.then(hidden)) { content(part) }
    }
}
