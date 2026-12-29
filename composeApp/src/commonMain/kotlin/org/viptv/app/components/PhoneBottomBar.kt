package org.viptv.app.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import kotlin.math.roundToInt

internal val PhoneBarHide = 24.dp
internal val PhoneBarReveal = 48.dp

// Keep the scroll threshold read out of the page composition. The cast
// controls and bottom bar share one animation even when the user reverses.
@Composable
internal fun PhoneBarMotion(scroll: PhoneScroll, keyboard: Boolean, content: @Composable (State<Float>) -> Unit) {
    content(bottomBarSlide(hidden = keyboard || scroll.barHidden))
}

@Composable
internal fun bottomBarSlide(hidden: Boolean): State<Float> = animateFloatAsState(if (hidden) 1f else 0f,
    animationSpec = motionSpec(tween(Motion.leave, easing = Motion.exit)), label = "bottom bar slide")

// Whole pixels: a fraction blends a row of the page between the bar and the cast player.
internal fun slidBy(slide: Float, height: Float): Int = (slide * height).roundToInt()

// The bar and its bottom fade are one element: the same translation and alpha carry both, so the
// fade cannot teleport while the bar slides. Beside the cast player there is no fade, and the bar stays opaque.
@Composable
internal fun PhoneBottomBar(selected: Screen, navigate: (Screen) -> Unit, slide: State<Float>, fade: Dp = ScrollEdgeFadeHeight) {
    val inset = LocalBottomInset.current
    val height = BottomBarHeight + fade + inset
    val solidStart = fade / height
    Box(Modifier.fillMaxWidth().height(height).graphicsLayer {
        translationY = slidBy(slide.value, size.height).toFloat()
        alpha = if (fade > 0.dp) 1f - slide.value else 1f
    }.drawWithCache {
        // Clamp the same two-stop gradient used at the top of a scrolling
        // list. Its last colour already fills the rest of the bar.
        val brush = if (fade > 0.dp) Brush.verticalGradient(
            0f to Palette.background.copy(alpha = 0f),
            1f to Palette.background,
            endY = size.height * solidStart,
        ) else null
        onDrawBehind {
            if (brush == null) drawRect(Palette.background) else drawRect(brush)
        }
    }) {
        Column(Modifier.fillMaxSize().padding(bottom = inset), verticalArrangement = Arrangement.Bottom) {
            BottomNavigation(selected, navigate)
        }
    }
}
