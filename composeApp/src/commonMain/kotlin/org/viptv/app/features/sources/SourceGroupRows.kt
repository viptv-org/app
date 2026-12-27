package org.viptv.app.features.sources

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.SourceGroups
import org.viptv.app.connection.failsHardFilter
import org.viptv.app.downloads.DownloadItem
import org.viptv.app.downloads.DownloadState
import org.viptv.app.state.sourceListKey
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.SourceCandidate

internal const val BEST_MATCHES_HEADER = "Best matches"
internal const val ALL_SOURCES_HEADER = "All sources"
internal const val BEST_MATCH_MARKER = "Best match"
internal const val DIDNT_START_LABEL = "Didn’t start"
internal const val PLAYING_MARKER = "Playing"
internal const val DOWNLOADED_HEADER = "Downloaded"

internal fun SourceCandidate.matchesSourceKey(key: String?): Boolean =
    key != null && (id == key || sourceListKey() == key)

@Immutable
internal data class SourceListRow(val source: SourceCandidate, val header: String? = null, val bestMatch: Boolean = false, val didntStart: Boolean = false,
    val download: SourceRowDownload? = null, val key: String = source.sourceListKey())

internal fun SourceGroups.forDownload(ranked: List<SourceCandidate>, blocked: Map<String, String?>): SourceGroups =
    if (bestMatchId == null || blocked[bestMatchId] == null) this
    else copy(bestMatchId = ranked.firstOrNull { blocked[it.id] == null && !it.failsHardFilter() }?.id)

internal fun sourceListRows(visible: List<SourceCandidate>, groups: SourceGroups, failed: List<String> = emptyList(),
    downloaded: Map<String, DownloadItem> = emptyMap(), blocked: Map<String, String?> = emptyMap()): List<SourceListRow> {
    val first = visible.firstOrNull { downloaded[it.id]?.state == DownloadState.Completed }
    val rows = if (first == null) groupedRows(visible, groups, failed)
        else listOf(SourceListRow(first, DOWNLOADED_HEADER, first.id == groups.bestMatchId, first.id in failed)) + groupedRows(visible - first, groups, failed)
    val withDownloads = if (downloaded.isEmpty() && blocked.isEmpty()) rows
        else rows.map { it.copy(download = sourceRowDownload(downloaded[it.source.id], blocked[it.source.id])) }
    val counts = mutableMapOf<String, Int>()
    return withDownloads.map { row ->
        val base = row.source.sourceListKey()
        val seen = (counts[base] ?: 0) + 1
        counts[base] = seen
        row.copy(key = if (seen == 1) base else "$base#$seen")
    }
}

private fun groupedRows(visible: List<SourceCandidate>, groups: SourceGroups, failed: List<String>): List<SourceListRow> {
    val members = groups.bestMatches.toSet()
    val (best, rest) = visible.partition { it.id in members }
    fun rows(sources: List<SourceCandidate>, header: String?) = sources.mapIndexed { index, source ->
        SourceListRow(source, header.takeIf { index == 0 }, source.id == groups.bestMatchId, source.id in failed)
    }
    return if (best.isEmpty()) rows(rest, header = null) else rows(best, BEST_MATCHES_HEADER) + rows(rest, ALL_SOURCES_HEADER)
}

@Composable
internal fun SourceGroupHeader(label: String, fontSize: TextUnit, modifier: Modifier = Modifier, color: Color = Palette.tertiary,
    measured: (Int) -> Unit = {}) {
    Text(label.uppercase(), Modifier.onSizeChanged { measured(it.height) }.then(modifier)
        .semantics(mergeDescendants = true) { heading() }
        .pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
        },
        color = color, fontSize = fontSize, letterSpacing = (fontSize.value * .08f).sp, fontWeight = FontWeight.Bold)
}

internal class SourceHeaderHeight { var pixels = 0 }

@Composable
internal fun KeepSourceListPosition(state: LazyListState, rows: List<SourceListRow>, navigated: String?,
    header: SourceHeaderHeight, leading: Int = 0) {
    val previous = remember(state) { arrayOfNulls<List<SourceListRow>>(1) }
    val before = previous[0]
    SideEffect { previous[0] = rows }
    if (before == null || before.map { it.key } == rows.map { it.key }) return
    Snapshot.withoutReadObservation {
        if (state.isScrollInProgress) return@withoutReadObservation
        val layout = state.layoutInfo
        fun index(key: Any) = rows.indexOfFirst { it.key == key }
        val focusedItem = layout.visibleItemsInfo.firstOrNull { navigated != null && it.key == navigated && index(it.key) >= 0 }
        if (focusedItem == null && state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) {
            state.requestScrollToItem(0)
            return@withoutReadObservation
        }
        val anchor = focusedItem
            ?: layout.visibleItemsInfo.firstOrNull { it.offset >= layout.viewportStartOffset && index(it.key) >= 0 }
            ?: return@withoutReadObservation
        val target = index(anchor.key)
        fun headed(list: List<SourceListRow>) = list.firstOrNull { it.key == anchor.key }?.header != null
        val shift = (if (headed(rows)) header.pixels else 0) - (if (headed(before)) header.pixels else 0)
        state.requestScrollToItem(target + leading, shift - anchor.offset)
    }
}
