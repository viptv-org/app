package org.viptv.app.state

import org.viptv.app.connection.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal fun ApplicationController.seriesMemoryOf(profile: String, card: Card?): SeriesMemory? =
    card?.takeIf { it.isEpisode() }?.let { seriesMemory.entry(profile, it) }

internal fun ApplicationController.rememberStartedSource(profile: String, card: Card?, source: SourceCandidate?) {
    if (profile.isEmpty() || card?.isEpisode() != true || source == null) return
    source.releaseGroup()?.let { seriesMemory.remember(profile, card, it) } ?: seriesMemory.forget(profile, card)
}

internal fun ApplicationController.forgetStartedSource(profile: String, card: Card, source: SourceCandidate) {
    val remembered = seriesMemoryOf(profile, card) ?: return
    if (remembered == source.releaseGroup()) seriesMemory.forget(profile, card)
}

private fun SourceCandidate.releaseGroup(): SeriesMemory? = SeriesMemory(provider_id, binge_group.orEmpty())
    .takeIf { memory -> listOf(memory.providerId, memory.bingeGroup).all { memoryText(it) && "://" !in it } }

private fun Card.isEpisode(): Boolean = parent_identity != null || (identity.kind == "series" && identity.episode != null)
