package org.viptv.app.components

import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal const val READS_IN_FULL = "a single-line name that scrolls in full while focused"

@Composable
internal fun Modifier.readsInFull(active: Boolean): Modifier {
    val marquee = active && !LocalReducedMotion.current
    return allowsTruncation(READS_IN_FULL)
        .then(if (marquee) Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1200) else Modifier)
}
