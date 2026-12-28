package org.viptv.app.state

import org.viptv.app.cast.CastTarget
import org.viptv.app.connection.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal fun Exception.expiredSourceGrant(): Boolean =
    this is RemoteFailure && status == 404 && code == "source_not_found"

internal fun SourceCandidate.sameStream(other: SourceCandidate): Boolean =
    provider_id == other.provider_id && label == other.label && detail == other.detail &&
        presentation?.source_id == other.presentation?.source_id && presentation?.size_bytes == other.presentation?.size_bytes

internal fun List<SourceCandidate>.matchingSource(stale: SourceCandidate): SourceCandidate? {
    stale.source_fingerprint?.let { wanted -> firstOrNull { it.source_fingerprint == wanted }?.let { return it } }
    return firstOrNull { it.sameStream(stale) }
}

internal fun SourceCandidate.playsSameRelease(other: SourceCandidate): Boolean =
    listOf(this).matchingSource(other) != null

internal fun SourceCandidate.sourceListKey(): String {
    source_fingerprint?.takeIf { it.isNotEmpty() }?.let { return "f\u001f$it" }
    fun part(value: String?): String = value?.let { "${it.length}:$it" } ?: "-"
    return "s\u001f" + listOf(provider_id, label, detail, presentation?.source_id, presentation?.size_bytes?.toString())
        .joinToString("\u001f", transform = ::part)
}

internal fun List<SourceCandidate>.matchingSourceKey(stale: SourceCandidate): SourceCandidate? {
    val key = stale.sourceListKey()
    return firstOrNull { it.sourceListKey() == key }
}

internal fun RankedSources.equivalentOf(stale: SourceCandidate): SourceCandidate? =
    rows.matchingSource(stale) ?: stale.binge_group?.let { group -> rows.firstOrNull { it.provider_id == stale.provider_id && it.binge_group == group } }

// Discovery grants expire on the server: a source that outlived its grant is found again by what it plays, never by its ID.
internal suspend fun ApplicationController.rediscoveredSource(stale: SourceCandidate, sameFile: Boolean = false): SourceCandidate? {
    val remote = connection ?: return null
    val profile = mutable.value.selectedProfile ?: return null
    val card = mutable.value.sourceTitle ?: return null
    val channel = livePlaybackChannel?.takeIf { card.isLiveCard() }
    if (channel != null) {
        val (sources, found) = liveSourceAgain(remote, local, profile, card, channel, stale)
        if (mutable.value.viewerMovedOn(profile, card)) return null
        if (sources.isNotEmpty()) updateState {
            it.replacingSourceIds(sources).withSourceList(card, rows = sources, groups = SourceGroups.of(sources.map { source -> source.id }, found?.id), complete = true)
        }
        return found
    }
    val (outcome, ranked) = sourcesAgain(remote, profile, card)
    if (mutable.value.viewerMovedOn(profile, card)) return null
    updateState { it.replacingSourceIds(ranked.rows).withSourceList(card, ranked.rows, ranked.groups, producersLabelled(outcome.producers)) }
    return if (sameFile || desktopLocalPlayback(stale)) ranked.rows.matchingSourceKey(stale)
    else ranked.equivalentOf(stale)
}

private suspend fun ApplicationController.liveSourceAgain(remote: RemoteConnection, device: LocalConnection?, profile: String, card: Card,
    channel: String, stale: SourceCandidate): Pair<List<SourceCandidate>, SourceCandidate?> {
    val sources = liveSourcesOf(remote, device, profile, channel)
    return sources to (sources.matchingSource(stale) ?: successorSource(card, sources))
}

internal suspend fun ApplicationController.sourceAgain(remote: RemoteConnection, profile: String, target: CastTarget, stale: SourceCandidate): SourceCandidate? {
    val channel = target.channelId ?: return rediscoveredSource(remote, profile, target.card, stale)
    return liveSourceAgain(remote, local, profile, target.card, channel, stale).second
}

private suspend fun ApplicationController.sourcesAgain(remote: RemoteConnection, profile: String, card: Card): Pair<SourcesOutcome, RankedSources> {
    val context = rankingContext(profile, card)
    val outcome = remote.sources(card, SourceReuseContext(), context.device)
    return outcome to remote.rankSources(profile, outcome.candidates, context)
}

internal suspend fun ApplicationController.rediscoveredSource(remote: RemoteConnection, profile: String, card: Card, stale: SourceCandidate): SourceCandidate? =
    sourcesAgain(remote, profile, card).second.equivalentOf(stale)
