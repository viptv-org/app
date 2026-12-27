package org.viptv.app.components

import androidx.compose.runtime.staticCompositionLocalOf
import org.viptv.app.state.MutationTarget

internal class TitleMenuPresence(
    val opened: (List<MutationTarget>) -> Unit = {},
    val closed: (List<MutationTarget>) -> Unit = {},
)

internal val LocalTitleMenuPresence = staticCompositionLocalOf { TitleMenuPresence() }
