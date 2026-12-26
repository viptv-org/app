package org.viptv.app.state

import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.*
import org.viptv.engine.wire.Card

internal suspend fun ApplicationController.rankingContext(profile: String, card: Card,
    reuse: SourceReuseContext = SourceReuseContext()): RankingContext {
    val device = withTimeoutOrNull(CAPABILITY_PROBE_TIMEOUT_MILLIS) { capability() } ?: DeviceCapability()
    return RankingContext(device.copy(maxHeight = deviceMaxVideoHeight()), seriesMemoryOf(profile, card),
        affinityText(sourceMemory.affinity(profile)), reuse, originalLanguage = originalLanguageOf(card))
}

private fun ApplicationController.originalLanguageOf(card: Card): String? =
    card.metadata?.original_language
        ?: mutable.value.detail?.takeIf { it.ownsCard(card) }?.item?.metadata?.original_language
