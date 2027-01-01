package org.viptv.app.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.viptv.app.theme.LocalAccent

internal object Motion {
    const val response = 120
    const val arrive = 200
    const val panel = 300
    const val leave = 200
    const val staggerStep = 30
    const val card = .98f
    const val button = .97f
    const val row = .99f
    const val control = .94f
    val standard = CubicBezierEasing(.2f, 0f, 0f, 1f)
    val exit = CubicBezierEasing(.3f, 0f, 1f, 1f)
}

@Composable
internal fun <T> responseSpec(): FiniteAnimationSpec<T> = motionSpec(tween(Motion.response, easing = Motion.standard))

@Composable
internal fun hoverFill(source: InteractionSource, rest: Color, hovered: Color? = null,
    enabled: Boolean = true): Color {
    val target = hovered ?: HoverFill.container(rest, LocalAccent.current)
    val pointerOver = source.pointerHovered()
    return animateColorAsState(if (enabled && pointerOver) target else rest, responseSpec(), label = "Hover fill").value
}

// A press that turns into a drag gives the scale back at once: a scroll must never read as a held control.
@Composable
internal fun Modifier.pressScale(source: InteractionSource, pressed: Float): Modifier {
    if (pressed >= 1f || LocalTvFocusAnchoring.current || LocalReducedMotion.current) return this
    // Scrolling a new shelf into view should start no animations. Only the
    // pressed control needs an Animatable or an extra graphics layer.
    var scale by remember(source, pressed) { mutableStateOf<Animatable<Float, AnimationVector1D>?>(null) }
    LaunchedEffect(source, pressed) {
        var animation: Job? = null
        var active: PressInteraction.Press? = null
        source.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    active = interaction
                    animation?.cancel()
                    val motion = scale ?: Animatable(1f).also { scale = it }
                    animation = launch { motion.animateTo(pressed, tween(Motion.response, easing = Motion.standard)) }
                }
                is PressInteraction.Release -> if (interaction.press === active) {
                    active = null
                    animation?.cancel()
                    val motion = scale ?: return@collect
                    animation = launch {
                        if (motion.value != 1f) motion.animateTo(1f, tween(Motion.arrive, easing = Motion.standard))
                        scale = null
                    }
                }
                is PressInteraction.Cancel -> if (interaction.press === active) {
                    active = null
                    animation?.cancel()
                    scale = null
                }
            }
        }
    }
    val motion = scale ?: return this
    return graphicsLayer { scaleX = motion.value; scaleY = scaleX }
}
