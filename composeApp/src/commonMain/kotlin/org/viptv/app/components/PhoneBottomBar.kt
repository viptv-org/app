package org.viptv.app.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette

internal val PhoneBarHide = 24.dp
internal val PhoneBarReveal = 48.dp

// The bar and its bottom fade are one element: the same translation and alpha carry both, so the
// fade cannot teleport while the bar slides.
@Composable
internal fun PhoneBottomBar(selected: Screen, navigate: (Screen) -> Unit, hidden: Boolean, fade: Dp = ScrollEdgeFadeHeight) {
    val density = LocalDensity.current
    val inset = LocalBottomInset.current
    val height = BottomBarHeight + fade + inset
    val solidStart = fade / height
    val slide by animateDpAsState(if (hidden) height else 0.dp,
        animationSpec = motionSpec(tween(Motion.leave, easing = Motion.exit)), label = "bottom bar slide")
    val shown by animateFloatAsState(if (hidden) 0f else 1f,
        animationSpec = motionSpec(tween(Motion.leave, easing = Motion.exit)), label = "bottom bar fade")
    Box(Modifier.fillMaxWidth().height(height).graphicsLayer {
        translationY = with(density) { slide.toPx() }
        alpha = shown
    }.background(Brush.verticalGradient(
        0f to Palette.background.copy(alpha = 0f),
        solidStart to Palette.background,
        1f to Palette.background,
    ))) {
        Column(Modifier.fillMaxSize().padding(bottom = inset), verticalArrangement = Arrangement.Bottom) {
            BottomNavigation(selected, navigate)
        }
    }
}
