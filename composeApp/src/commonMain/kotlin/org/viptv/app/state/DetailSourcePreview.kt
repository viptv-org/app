package org.viptv.app.state

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RankingContext
import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.SourceProducerOutcome
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate
import kotlin.time.TimeSource

internal const val SOURCES_EMPTY_LABEL = "No sources found"
internal const val SOURCES_UNAVAILABLE_LABEL = "Sources unavailable"

@Immutable
data class DetailSourcePreview(
    val rows: List<SourceCandidate> = emptyList(),
    val groups: SourceGroups = SourceGroups(),
    val producers: List<SourceProducerOutcome> = emptyList(),
    val torrentOnly: Int = 0,
    val settled: Boolean = false,
    val failed: Boolean = false,
) {
    val best: SourceCandidate? get() = groups.bestMatchId?.let { id -> rows.firstOrNull { it.id == id } } ?: rows.firstOrNull()
    val sourceCountLabel: String get() = "${rows.size} ${if (rows.size == 1) "source" else "sources"}"
}

internal class DetailSourcePreviewSession(val key: String, val card: Card, time: TimeSource = TimeSource.Monotonic) {
    var job: Job? = null
    var adopted = false
    val clock = BestMatchClock(time)
    val wanted = CompletableDeferred<Unit>()
    val search = MutableStateFlow(PreviewSearch())
    val asked: Boolean get() = adopted || wanted.isCompleted

    fun ranked(ranked: RankedSources, usable: Boolean) {
        clock.observe(ranked)
        search.update { it.copy(ranked = ranked, unranked = !usable) }
    }

    fun end(end: PreviewEnd) = search.update { it.copy(end = it.end ?: end) }

    suspend fun ranksWith(context: RankingContext): Boolean {
        wanted.complete(Unit)
        val found = search.first { it.context != null || it.end != null }
        return found.context == context || found.unranked && found.end == PreviewEnd.Finished
    }

    suspend fun follow(show: (PreviewSearch) -> Unit): PreviewSearch? =
        search.onEach { if (it.end != PreviewEnd.Failed && !it.unranked) show(it) }.first { it.end != null || it.unranked }
            .takeIf { it.end == PreviewEnd.Finished }
}

internal enum class PreviewEnd { Finished, Failed }

internal data class PreviewSearch(
    val context: RankingContext? = null,
    val ranked: RankedSources? = null,
    val unranked: Boolean = false,
    val producers: List<SourceProducerOutcome> = emptyList(),
    val torrentOnly: Int = 0,
    val end: PreviewEnd? = null,
) {
    fun shown(settled: Boolean, failed: Boolean = false) = DetailSourcePreview(ranked?.rows.orEmpty(), ranked?.groups ?: SourceGroups(),
        producers, torrentOnly, settled, failed)
}

internal class SourceStartSeed(val preview: DetailSourcePreview, val session: DetailSourcePreviewSession)

internal fun detailSourcePreviewKey(card: Card, profile: String): String = listOf(profile, card.provider_id,
    card.identity.kind, card.identity.id, card.identity.episode?.order.orEmpty(),
    card.identity.episode?.season?.toString().orEmpty(), card.identity.episode?.episode?.toString().orEmpty(),
    card.identity.edition.orEmpty())
    .joinToString("|")