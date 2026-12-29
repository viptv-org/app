package org.viptv.app.components

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlin.math.abs

@Composable
internal actual fun rememberCollectionFling(): FlingBehavior {
    if (LocalTvFocusAnchoring.current || LocalPointerHover.current || LocalReducedMotion.current) return ScrollableDefaults.flingBehavior()
    val decay = rememberSplineBasedDecay<Float>()
    return remember(decay) { TouchFling(decay) }
}

private class TouchFling(private val decay: DecayAnimationSpec<Float>) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        if (abs(initialVelocity) <= 1f) return initialVelocity
        // The finger has already established the starting velocity. Use that
        // instant as t=0 so the first vsync advances the same Android spline.
        val motion = AnimationState(initialValue = 0f, initialVelocity = initialVelocity,
            lastFrameTimeNanos = System.nanoTime())
        var applied = 0f
        motion.animateDecay(decay, sequentialAnimation = true) {
            val delta = value - applied
            val consumed = scrollBy(delta)
            applied = value
            if (abs(delta - consumed) > .5f) cancelAnimation()
        }
        return motion.velocity
    }
}
