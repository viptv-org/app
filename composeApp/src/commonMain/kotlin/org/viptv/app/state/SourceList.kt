package org.viptv.app.state

import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.SourceProducerOutcome
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate

data class SourceListOwner(val card: Card, val complete: Boolean = false)

private fun sameMedia(first: MediaIdentity?, second: MediaIdentity?): Boolean =
    first != null && second != null && first.kind == second.kind && first.id == second.id && first.edition == second.edition

// A detail read adds ids and changes the metadata origin of the same title, so the lookup key is too strict here.
internal fun sameTitle(first: Card?, second: Card?): Boolean {
    if (first == null || second == null) return first == second
    if (first === second) return true
    if (first.identity.episode == null && second.identity.episode == null) return sameMedia(first.identity, second.identity)
    return sameEpisodeCoordinates(first, second) &&
        (sameMedia(first.identity, second.identity) || sameMedia(first.parent_identity, second.parent_identity))
}

internal fun ApplicationState.viewerMovedOn(profile: String?, title: Card?): Boolean =
    selectedProfile != profile || !sameTitle(sourceTitle, title)

internal fun ApplicationState.withSourceList(card: Card, rows: List<SourceCandidate>? = null, groups: SourceGroups? = null,
    producers: List<SourceProducerOutcome>? = null, torrentOnly: Int? = null, complete: Boolean? = null): ApplicationState {
    if (sourceTitle?.let { sameTitle(it, card) } != true) return this
    val own = keepingOwnSources()
    return own.copy(sources = rows ?: own.sources, sourceGroups = groups ?: own.sourceGroups, sourceProducers = producers ?: own.sourceProducers,
        torrentOnlySources = torrentOnly ?: own.torrentOnlySources, sourceListOwner = SourceListOwner(card, complete ?: (own.sourceListOwner?.complete == true)))
}

internal fun ApplicationState.withoutSourceList(): ApplicationState = copy(sources = emptyList(), sourceGroups = SourceGroups(),
    sourceProducers = emptyList(), torrentOnlySources = 0, sourceListOwner = sourceTitle?.let(::SourceListOwner))

internal fun ApplicationState.keepingOwnSources(): ApplicationState {
    val owner = sourceListOwner ?: return this
    return if (sourceTitle?.let { sameTitle(it, owner.card) } == true) this else withoutSourceList().copy(pickerDownload = null)
}

internal fun ApplicationState.sourceListComplete(): Boolean =
    sourceListOwner?.let { owner -> owner.complete && sourceTitle?.let { sameTitle(it, owner.card) } == true } == true

internal fun ApplicationState.playerSourceRows(rows: List<SourceCandidate>): List<SourceCandidate> {
    if (!playerSources) return rows
    val playing = playingSource ?: return rows
    return if (rows.any { it.playsSameRelease(playing) }) rows else listOf(playing) + rows
}

internal fun mergeSourceRows(kept: List<SourceCandidate>, rows: List<SourceCandidate>, final: Boolean = false,
    protected: SourceCandidate? = null): List<SourceCandidate> {
    if (kept.isEmpty()) return rows
    val unmatched = kept.filter { old -> rows.none { it.playsSameRelease(old) } }
    val stay = if (final) unmatched.filter { old -> protected?.let { old.playsSameRelease(it) } == true } else unmatched
    return if (stay.isEmpty()) rows else stay + rows
}

internal fun ApplicationState.replacingSourceIds(rows: List<SourceCandidate>): ApplicationState {
    val replacements = sources.mapNotNull { old ->
        rows.matchingSource(old)?.takeIf { it.id != old.id }?.let { old.id to it }
    }.toMap()
    if (replacements.isEmpty()) return this
    fun id(value: String): String = replacements[value]?.id ?: value
    fun source(value: SourceCandidate): SourceCandidate = replacements[value.id] ?: value
    fun ids(values: List<String>): List<String> = values.map(::id).distinct()
    val session = bestMatch?.let { current ->
        current.copy(ranked = current.ranked.map(::source).distinctBy { it.id }, failed = ids(current.failed), tried = ids(current.tried),
            demoted = ids(current.demoted), playingId = current.playingId?.let(::id))
    }
    return copy(
        failedOpens = ids(failedOpens),
        openFailure = openFailure?.let { failure -> replacements[failure.sourceId]?.let { failure.copy(sourceId = it.id) } ?: failure },
        pendingAction = pendingAction?.let(::id),
        downloadedSources = downloadedSources.mapKeys { (key, _) -> id(key) },
        downloadableSources = downloadableSources.mapKeys { (key, _) -> id(key) },
        bestMatch = session,
    )
}
