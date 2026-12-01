package org.viptv.app.player

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned

// The topmost edge, in root pixels, of the player chrome that subtitles must stay above.
@Stable
class SubtitleClearance {
    private val tops = mutableStateMapOf<Any, Float>()
    val top: Float? get() = tops.values.minOrNull()

    internal fun report(key: Any, top: Float?) {
        if (top == null) tops.remove(key) else if (tops[key] != top) tops[key] = top
    }
}

val LocalSubtitleClearance = staticCompositionLocalOf<SubtitleClearance?> { null }

fun Modifier.subtitleObstacle(): Modifier = composed {
    val clearance = LocalSubtitleClearance.current ?: return@composed Modifier
    val key = remember { Any() }
    DisposableEffect(clearance, key) { onDispose { clearance.report(key, null) } }
    Modifier.onGloballyPositioned { clearance.report(key, it.boundsInRoot().takeIf { bounds -> bounds.height > 0 }?.top) }
}
