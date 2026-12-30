package org.viptv.app.components

import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay

internal const val MarqueeWaitMillis = 1200L
internal val LocalMarqueeWait = staticCompositionLocalOf<suspend (Long) -> Unit> { ::delay }
internal const val READS_IN_FULL = "a single-line name that scrolls in full while focused"

@Composable
internal fun Modifier.readsInFull(active: Boolean): Modifier {
    val label = allowsTruncation(READS_IN_FULL)
    if (!active || LocalReducedMotion.current) return label
    // Avoid installing and measuring a marquee for each label the remote
    // passes over. Leaving focus disposes the timer before it creates a layer.
    var settled by remember { mutableStateOf(false) }
    val wait = LocalMarqueeWait.current
    LaunchedEffect(wait) { wait(MarqueeWaitMillis); settled = true }
    return if (settled) label.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 0) else label
}

// A card shares one dwell timer across its title and metadata.
@Composable
internal fun Modifier.readsInFull(settled: State<Boolean>): Modifier {
    val label = allowsTruncation(READS_IN_FULL)
    return if (settled.value && !LocalReducedMotion.current)
        label.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 0)
    else label
}
