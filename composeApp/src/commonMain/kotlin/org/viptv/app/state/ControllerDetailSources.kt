package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.SourceProducerOutcome
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.rankSources
import org.viptv.app.connection.rankingContext
import org.viptv.app.connection.sources
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal const val DETAIL_SOURCE_PREVIEW_DELAY_MILLIS = 400L
internal const val DETAIL_SOURCE_PREVIEW_TIMEOUT_MILLIS = 180_000L
internal val DETAIL_SOURCE_PREVIEW_SCREENS = setOf(Screen.Details, Screen.Sources, Screen.Player)

fun ApplicationController.previewDetailSources(card: Card) {
    if (card.direct_play || mutable.value.detail?.item?.direct_play == true) {
        cancelDetailSourcePreview()
        return
    }
    val profile = mutable.value.selectedProfile ?: return
    val target = resolveSourcePreviewTarget(card) ?: return
    if (target.direct_play) {
        cancelDetailSourcePreview()
        return
    }
    val key = detailSourcePreviewKey(target, profile)
    if (sourcePreviewSession?.key == key) return
    val state = mutable.value
    if (state.sourceListOwner?.complete == true && !state.findingSources && !state.sourcesForDownload &&
        state.sources.isNotEmpty() && state.sourceTitle != null &&
        detailSourcePreviewKey(state.sourceTitle, profile) == key) {
        cancelDetailSourcePreview()
        sourcePreviewSession = DetailSourcePreviewSession(key, target)
        updateState {
            it.copy(detailSourcePreview = DetailSourcePreview(
                rows = state.sources, groups = state.sourceGroups, producers = state.sourceProducers,
                torrentOnly = state.torrentOnlySources, settled = true))
        }
        return
    }
    cancelDetailSourcePreview()
    val session = DetailSourcePreviewSession(key, target)
    sourcePreviewSession = session
    updateState { it.copy(detailSourcePreview = DetailSourcePreview()) }
    session.job = scope.launch {
        try {
            delay(DETAIL_SOURCE_PREVIEW_DELAY_MILLIS)
            discoverDetailSources(session, target, profile)
        } catch (error: CancellationException) {
            throw error
        }
    }
}

fun ApplicationController.releaseDetailSourcePreview() {
    if (mutable.value.screen !in DETAIL_SOURCE_PREVIEW_SCREENS) cancelDetailSourcePreview()
}

fun ApplicationController.cancelDetailSourcePreview() {
    val session = sourcePreviewSession ?: return
    sourcePreviewSession = null
    session.adopted = false
    session.job?.cancel()
    updateState { it.copy(detailSourcePreview = null) }
}

internal fun ApplicationController.adoptDetailSourcePreview(card: Card): DetailSourcePreview? {
    val session = sourcePreviewSession ?: return null
    val profile = mutable.value.selectedProfile ?: return null
    if (session.key != detailSourcePreviewKey(card, profile)) return null
    val preview = mutable.value.detailSourcePreview ?: return null
    if (preview.rows.isEmpty() && preview.settled) return null
    session.adopted = true
    return preview
}

internal fun ApplicationController.detailSourceSeed(card: Card): SourceStartSeed? {
    val session = sourcePreviewSession ?: return null
    val profile = mutable.value.selectedProfile ?: return null
    if (session.key != detailSourcePreviewKey(card, profile)) return null
    val preview = mutable.value.detailSourcePreview?.takeIf { it.rows.isNotEmpty() } ?: return null
    val ranked = session.ranked?.takeIf { it.rows == preview.rows } ?: return null
    return SourceStartSeed(preview, ranked, session.clock.copy())
}

private fun DetailSourcePreviewSession.observe(ranked: RankedSources) {
    this.ranked = ranked
    clock.observe(ranked)
}

private fun ApplicationController.resolveSourcePreviewTarget(card: Card): Card? {
    if (card.identity.episode != null || card.identity.kind != "series") return card
    val state = mutable.value
    if (state.detailShell) return null
    val detail = state.detail?.takeIf { it.item.identity == card.identity && it.item.provider_id == card.provider_id &&
        it.item.metadata_origin == card.metadata_origin } ?: return null
    return try { sourceTarget(card, detail) } catch (_: LocalFailure) { null }
}

private suspend fun ApplicationController.discoverDetailSources(session: DetailSourcePreviewSession, card: Card, profile: String) {
    val device = local
    val remote = connection
    if (device == null && remote == null) {
        publishDetailSourcePreview(session, DetailSourcePreview(settled = true, failed = true))
        return
    }
    val context = rankingContext(seriesMemoryOf(profile, card), sourceMemory.affinity(profile), capability)
    var rows: List<SourceCandidate> = emptyList()
    var groups = SourceGroups()
    var producers: List<SourceProducerOutcome> = emptyList()
    var torrentOnly = 0
    fun publish(settled: Boolean, failed: Boolean = false) =
        publishDetailSourcePreview(session, DetailSourcePreview(rows, groups, producers, torrentOnly, settled, failed))
    val finished = try {
        withTimeoutOrNull(DETAIL_SOURCE_PREVIEW_TIMEOUT_MILLIS) {
            coroutineScope {
                val ranking = ProgressiveSourceRanking(this,
                    rank = { candidates -> device?.rankSources(profile, candidates, context) ?: remote!!.rankSources(profile, candidates, context) },
                    show = { ranked -> rows = ranked.rows; groups = ranked.groups; session.observe(ranked); publish(false) })
                val observed: (SourcesOutcome) -> Unit = { outcome ->
                    producers = producersLabelled(outcome.producers)
                    torrentOnly = outcome.torrentOnlyProviders
                    publish(false)
                    ranking.arrived(outcome.candidates)
                }
                val outcome = device?.sources(profile, card, observed) ?: remote!!.sources(card, observed)
                producers = producersLabelled(outcome.producers)
                torrentOnly = outcome.torrentOnlyProviders
                ranking.arrived(outcome.candidates)
                ranking.finish().also { ranked -> ranked?.let { rows = it.rows; groups = it.groups; session.observe(it) } }
            }
            true
        } ?: false
    } catch (_: TimeoutCancellationException) {
        false
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }
    publish(settled = true, failed = !finished && rows.isEmpty())
}

private fun ApplicationController.publishDetailSourcePreview(session: DetailSourcePreviewSession, preview: DetailSourcePreview) {
    if (sourcePreviewSession !== session) return
    val listed = session.adopted && mutable.value.screen == Screen.Sources && mutable.value.sourceTitle?.let { sameTitle(it, session.card) } == true
    if (!listed) {
        updateState { it.copy(detailSourcePreview = preview) }
        return
    }
    val unavailable = preview.settled && preview.failed && preview.rows.isEmpty()
    updateState {
        it.withSourceList(session.card, preview.rows, preview.groups, preview.producers, preview.torrentOnly, complete = preview.settled && !preview.failed)
            .copy(detailSourcePreview = preview, findingSources = !preview.settled, error = if (unavailable) SOURCES_UNAVAILABLE_LABEL else it.error)
    }
}

