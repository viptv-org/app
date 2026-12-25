package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.LocalFailure
import org.viptv.app.connection.SourcesOutcome
import org.viptv.app.connection.discoverSources
import org.viptv.app.connection.rankSources
import org.viptv.app.connection.sources
import org.viptv.app.features.details.shownCard
import org.viptv.engine.wire.Card

internal const val DETAIL_SOURCE_PREVIEW_DELAY_MILLIS = 400L
internal const val DETAIL_SOURCE_PREVIEW_TIMEOUT_MILLIS = 180_000L
internal val DETAIL_SOURCE_PREVIEW_SCREENS = setOf(Screen.Details, Screen.Sources, Screen.Player)

fun ApplicationController.previewDetailSources(card: Card) {
    if (card.direct_play || mutable.value.detail?.item?.direct_play == true) {
        cancelDetailSourcePreview()
        return
    }
    val profile = mutable.value.selectedProfile ?: return
    if (!mutable.value.mayPreviewSources(card)) {
        withholdDetailSourcePreview()
        return
    }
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
        sourcePreviewSession = DetailSourcePreviewSession(key, target, freshness.time)
        updateState {
            it.copy(detailSourcePreview = DetailSourcePreview(
                rows = state.sources, groups = state.sourceGroups, producers = state.sourceProducers,
                torrentOnly = state.torrentOnlySources, settled = true))
        }
        return
    }
    cancelDetailSourcePreview()
    val session = DetailSourcePreviewSession(key, target, freshness.time)
    sourcePreviewSession = session
    updateState { it.copy(detailSourcePreview = DetailSourcePreview()) }
    session.job = scope.launch {
        withTimeoutOrNull(DETAIL_SOURCE_PREVIEW_DELAY_MILLIS) { session.wanted.await() }
        if (session.asked || mutable.value.mayPreviewSources(card)) discoverDetailSources(session, target, profile)
        else if (sourcePreviewSession === session) withholdDetailSourcePreview()
    }.also { job -> job.invokeOnCompletion { session.end(PreviewEnd.Failed) } }
}

fun ApplicationController.releaseDetailSourcePreview() {
    if (mutable.value.screen !in DETAIL_SOURCE_PREVIEW_SCREENS) cancelDetailSourcePreview()
}

fun ApplicationController.cancelDetailSourcePreview() {
    val session = sourcePreviewSession
    if (session == null && mutable.value.detailSourcePreview == null) return
    sourcePreviewSession = null
    session?.adopted = false
    session?.job?.cancel()
    updateState { it.copy(detailSourcePreview = null) }
}

internal fun ApplicationState.mayPreviewSources(card: Card): Boolean {
    val listed = detail?.takeUnless { detailShell }
    if (card.identity.episode == null) return card.identity.kind != "series" || listed != null
    val continuing = titleContinuing()
    val finished = (listOfNotNull(card, detail?.item) + detail?.episodes.orEmpty() + continuing).any { it.isFinished() && sameTitle(it, card) }
    if (listed != null) return !finished || sameTitle(shownCard(listed, continuing), card)
    return !finished && sameTitle(continuing.firstOrNull { sameSeriesCard(it, card) } ?: card, card)
}

private fun ApplicationController.withholdDetailSourcePreview() {
    if (sourcePreviewSession?.asked == true) return
    cancelDetailSourcePreview()
    updateState { if (it.detailShell && !it.detailsBusy()) it.copy(detailSourcePreview = DetailSourcePreview(settled = true, failed = true)) else it }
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
    val preview = mutable.value.detailSourcePreview ?: return null
    val search = session.search.value
    if (preview.settled && (preview.rows.isEmpty() || search.ranked?.rows != preview.rows)) return null
    return SourceStartSeed(if (search.unranked) preview.copy(settled = false) else preview, session)
}

private fun ApplicationController.resolveSourcePreviewTarget(card: Card): Card? {
    if (card.identity.episode != null || card.identity.kind != "series") return card
    val detail = mutable.value.detail?.takeIf { it.item.identity == card.identity && it.item.provider_id == card.provider_id &&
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
    val context = rankingContext(profile, card)
    session.search.update { it.copy(context = context) }
    fun publish(settled: Boolean, failed: Boolean = false) = publishDetailSourcePreview(session, session.search.value.shown(settled, failed))
    fun report(outcome: SourcesOutcome) =
        session.search.update { it.copy(producers = producersLabelled(outcome.producers), torrentOnly = outcome.torrentOnlyProviders) }
    val finished = try {
        withTimeoutOrNull(DETAIL_SOURCE_PREVIEW_TIMEOUT_MILLIS) {
            coroutineScope {
                lateinit var ranking: ProgressiveSourceRanking
                ranking = ProgressiveSourceRanking(this,
                    rank = { candidates -> device?.rankSources(profile, candidates, context) ?: remote!!.rankSources(profile, candidates, context) },
                    show = { ranked -> session.ranked(ranked, usable = !ranking.failed); publish(false) })
                val observed: (SourcesOutcome) -> Unit = { outcome ->
                    report(outcome)
                    publish(false)
                    ranking.arrived(outcome.candidates)
                }
                val outcome = device?.discoverSources(profile, card, context, observed) ?: remote!!.sources(card, context.reuse, context.device, publish = observed)
                report(outcome)
                ranking.arrived(outcome.candidates)
                ranking.finish()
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
    session.end(if (finished) PreviewEnd.Finished else PreviewEnd.Failed)
    publish(settled = true, failed = !finished && session.search.value.ranked?.rows.isNullOrEmpty())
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

