package org.viptv.app.features.home

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.layout.layout
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import org.viptv.app.components.motionSpec

@Composable
internal fun TvHomeVisibility(visible: Boolean, scale: Float, offset: Int,
    duration: Int = 450, retain: Boolean = false, focusEnabled: () -> Boolean = { visible },
    content: @Composable () -> Unit) {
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
    val drawing by remember { derivedStateOf { opacity.value > 0f } }
    if (retain || mounted || visible) {
        // Keep measured labels for the return trip, but leave hidden content
        // unplaced so that neither the pointer nor focus search can find it.
        Box(Modifier.fillMaxWidth().layout { measurable, constraints ->
            val panel = measurable.measure(constraints)
            layout(panel.width, panel.height) {
                if (visible || drawing) panel.place(0, 0)
            }
        }.graphicsLayer {
            alpha = opacity.value
            translationY = pixels * (1f - alpha)
        }.then(if (visible) Modifier else Modifier.clearAndSetSemantics { }.focusProperties {
            canFocus = false
            onEnter = { if (!focusEnabled()) cancelFocusChange() }
        })) { content() }
    }
}
