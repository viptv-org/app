package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.Palette

// A list page's body shows the rows, the failure once a request has settled with one, the skeleton while the
// answer is still coming, and an empty state only after that answer.
internal enum class ListPageState { Loading, Failed, Empty, Content }

internal const val ListsLoading = "Loading"

internal fun listPageState(shown: Int, busy: Boolean, error: String?, answered: Boolean = !busy): ListPageState = when {
    shown > 0 -> ListPageState.Content
    error != null && !busy -> ListPageState.Failed
    !answered -> ListPageState.Loading
    else -> ListPageState.Empty
}

internal const val LOADING_PLACEHOLDER_TAG = "loading-placeholder"

// A squeezed aspectRatio keeps its shape and spills over its neighbours.
internal fun Modifier.cutOffBelow(): Modifier = clipToBounds().wrapContentHeight(Alignment.Top, unbounded = true)

@Composable
internal fun ListSkeletonTile(modifier: Modifier, radius: Dp = 8.dp, raised: Boolean = false, shimmer: Boolean = true) {
    Box(modifier.testTag(LOADING_PLACEHOLDER_TAG).clip(RoundedCornerShape(radius)).background(if (raised) Palette.raised else Palette.surface)
        .then(if (shimmer && !LocalReducedMotion.current) rememberTvLoadingShimmer(1f) else Modifier))
}

// Poster tiles in the grid the page itself lays out: three on a phone, as many as fit at desk widths.
@Composable
internal fun PosterSkeleton(phone: Boolean, modifier: Modifier = Modifier, columns: Int? = null,
    gap: Dp = if (phone) 10.dp else 12.dp, rows: Int = 3, tile: Dp = 176.dp, verticalGap: Dp = gap,
    remote: Modifier? = null, scale: Float = 1f) {
    BoxWithConstraints(modifier.fillMaxWidth().clipToBounds().semantics { contentDescription = ListsLoading }) {
        val density = LocalDensity.current
        val fit = columns ?: if (phone) 3 else with(density) {
            ((constraints.maxWidth + gap.roundToPx()) / (tile.roundToPx() + gap.roundToPx())).coerceAtLeast(1)
        }
        val width = ((maxWidth - gap * (fit - 1)) / fit).coerceAtLeast(0.dp)
        val height = width * 1.5f
        Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true),
            verticalArrangement = Arrangement.spacedBy(verticalGap)) {
            repeat(rows) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    repeat(fit) { column ->
                        if (row == 0 && column == 0 && remote != null) TvStandInTile(remote.weight(1f).height(height), scale, 8.dp, ListsLoading) {
                            ListSkeletonTile(Modifier.fillMaxSize())
                        } else ListSkeletonTile(Modifier.weight(1f).height(height))
                    }
                }
            }
        }
    }
}

// The calendar's release rows: a time, a poster and two lines of copy.
@Composable
internal fun ReleaseRowSkeleton(phone: Boolean, modifier: Modifier = Modifier, rows: Int = 4, scale: Float = 1f) {
    Column(modifier.fillMaxWidth().semantics { contentDescription = ListsLoading }.cutOffBelow(),
        verticalArrangement = Arrangement.spacedBy(if (phone) 4.dp else 18.dp * scale)) {
        repeat(rows) {
            Row(Modifier.fillMaxWidth().height(if (phone) 100.dp else 86.dp * scale)
                .clip(RoundedCornerShape(if (phone) 16.dp else 18.dp * scale)).background(Palette.surface)
                .then(if (LocalReducedMotion.current) Modifier else rememberTvLoadingShimmer(1f))
                .padding(horizontal = if (phone) 12.dp else 28.dp * scale, vertical = if (phone) 10.dp else 12.dp * scale),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (phone) 12.dp else 28.dp * scale)) {
                ListSkeletonTile(Modifier.width(if (phone) 62.dp else 90.dp * scale).height(12.dp * scale), radius = 6.dp * scale, raised = true, shimmer = false)
                ListSkeletonTile(Modifier.height(if (phone) 54.dp else 60.dp * scale).aspectRatio(2f / 3f), radius = 6.dp * scale, raised = true, shimmer = false)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (phone) 6.dp else 10.dp * scale)) {
                    ListSkeletonTile(Modifier.fillMaxWidth(0.55f).height(if (phone) 14.dp else 18.dp * scale), radius = 4.dp * scale, raised = true, shimmer = false)
                    ListSkeletonTile(Modifier.fillMaxWidth(0.35f).height(if (phone) 11.dp else 14.dp * scale), radius = 4.dp * scale, raised = true, shimmer = false)
                }
            }
        }
    }
}

// Rows of artwork beside a title and a detail line, or the two lines alone when the rows carry no artwork.
@Composable
internal fun ListRowSkeleton(modifier: Modifier = Modifier, rows: Int = 4, artwork: Dp? = null, artworkRatio: Float = 16f / 9f,
    gap: Dp = 8.dp, scale: Float = 1f, remote: Modifier? = null) {
    Column(modifier.fillMaxWidth().semantics { contentDescription = ListsLoading }.cutOffBelow(), verticalArrangement = Arrangement.spacedBy(gap)) {
        repeat(rows) { index ->
            val line: @Composable () -> Unit = { Row(Modifier.fillMaxWidth().padding(vertical = 4.dp * scale), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp * scale)) {
                artwork?.let { ListSkeletonTile(Modifier.width(it).aspectRatio(artworkRatio)) }
                Column(Modifier.weight(1f).heightIn(min = 56.dp * scale), verticalArrangement = Arrangement.spacedBy(10.dp * scale, Alignment.CenterVertically)) {
                    ListSkeletonTile(Modifier.fillMaxWidth(0.55f).height(16.dp * scale), radius = 4.dp * scale)
                    ListSkeletonTile(Modifier.fillMaxWidth(0.35f).height(12.dp * scale), radius = 4.dp * scale)
                }
            } }
            if (index == 0 && remote != null) TvStandInTile(remote.fillMaxWidth(), scale, 8.dp, ListsLoading) { line() } else line()
        }
    }
}
