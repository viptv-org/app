package org.viptv.app.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

private const val LIST_STAGGER_CAP = 8

@Stable
internal class ListEntrance internal constructor(restored: Boolean) {
    var animate by mutableStateOf(false)
        private set
    private var opened = restored

    internal fun register(hasContent: Boolean) {
        if (opened || !hasContent) return
        opened = true
        animate = true
    }

    // One timeline per page. A newly visible item joins the current stagger
    // instead of starting another animation when it scrolls into view.
    private var elapsed by mutableFloatStateOf(0f)

    fun progress(index: Int): Float {
        val start = index.coerceIn(0, LIST_STAGGER_CAP) * Motion.staggerStep
        return Motion.standard.transform(((elapsed - start) / Motion.arrive).coerceIn(0f, 1f))
    }

    internal suspend fun play() {
        val duration = Motion.staggerStep * LIST_STAGGER_CAP + Motion.arrive
        animate(0f, duration.toFloat(), animationSpec = tween(duration, easing = LinearEasing)) { time, _ ->
            elapsed = time
        }

        animate = false
    }
}

@Composable
internal fun rememberListEntrance(hasContent: Boolean): ListEntrance {
    val skip = LocalTvFocusAnchoring.current || LocalReducedMotion.current
    val entrance = remember(skip) { ListEntrance(hasContent || skip) }
    entrance.register(hasContent)
    if (entrance.animate) {
        LaunchedEffect(entrance) { entrance.play() }
    }
    return entrance
}

@Composable
internal fun Modifier.listItemEntrance(index: Int, entrance: ListEntrance): Modifier {
    if (!entrance.animate) return this
    return graphicsLayer {
        val shown = entrance.progress(index)
        alpha = shown
        translationY = (1f - shown) * 8.dp.toPx()
    }
}
