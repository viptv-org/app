package org.viptv.app.components

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.foundation.MutatorMutex
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal actual fun rememberRefreshMotion(): PullToRefreshState {
    if (LocalReducedMotion.current) return rememberMaterialRefreshMotion()
    return rememberSaveable(saver = ReleaseMotion.saver) { ReleaseMotion(0f) }
}

@OptIn(ExperimentalMaterial3Api::class)
private class ReleaseMotion(initial: Float) : PullToRefreshState {
    private val changes = MutatorMutex()
    override var distanceFraction by mutableFloatStateOf(initial)
        private set
    override var isAnimating by mutableStateOf(false)
        private set

    override suspend fun snapTo(targetValue: Float) {
        if (!isAnimating && distanceFraction == targetValue) return
        changes.mutate { distanceFraction = targetValue }
    }

    override suspend fun animateToThreshold() = settle(1f)
    override suspend fun animateToHidden() = settle(0f)

    private suspend fun settle(target: Float) {
        if (!isAnimating && distanceFraction == target) return
        changes.mutate {
            // Start Material's spring at release, as with the list fling.
            // A new drag or refresh cancels the old spring before taking over.
            val spring = AnimationState(distanceFraction, lastFrameTimeNanos = System.nanoTime())
            isAnimating = true
            try {
                spring.animateTo(target, sequentialAnimation = true) { distanceFraction = value }
            } finally {
                isAnimating = false
            }
        }
    }

    companion object {
        val saver = Saver<ReleaseMotion, Float>(save = { it.distanceFraction }, restore = ::ReleaseMotion)
    }
}
