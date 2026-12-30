package org.viptv.app.features.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.viptv.app.components.ListRemoval
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.state.saveTarget
import org.viptv.app.state.watchedTarget
import org.viptv.engine.wire.Card

@Composable
internal fun TitleFailures(card: Card, removal: ListRemoval?, modifier: Modifier, scale: Float, retry: Boolean) {
    if (LocalPendingMutation.current.pending.entries.isEmpty()) return
    listOfNotNull(saveTarget(card), watchedTarget(card), removal?.takeIf { it.continueWatching }?.target(card))
        .forEach { MutationFailure(it, modifier, scale, retry) }
}
