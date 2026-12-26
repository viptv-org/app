package org.viptv.app.features.live

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.ListSkeletonTile
import org.viptv.app.components.ListsLoading
import org.viptv.app.components.TextLineSkeleton
import org.viptv.app.components.cutOffBelow
import org.viptv.app.components.loadingRow

@Composable
internal fun LiveSearchSkeleton(modifier: Modifier = Modifier) {
    ListSkeletonTile(modifier.fillMaxWidth().height(44.dp), radius = 12.dp)
}

@Composable
internal fun LivePreviewSkeleton(layout: LivePanelLayout = LivePanelLayout.Wide) {
    when (layout) {
        LivePanelLayout.Wide -> BoxWithConstraints(Modifier.fillMaxWidth()) {
            val artWidth = livePanelArtWidth(maxWidth)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                ListSkeletonTile(Modifier.width(artWidth).aspectRatio(16f / 9), radius = 12.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextLineSkeleton(150.dp, LocalLiveGuideType.current.panelChannel)
                    TextLineSkeleton(280.dp, 24.sp, lineHeight = 30.sp)
                    PanelActionsSkeleton(listOf(110.dp, 130.dp, 120.dp), 10.dp)
                }
            }
        }
        LivePanelLayout.Stacked -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ListSkeletonTile(Modifier.width(132.dp).aspectRatio(16f / 9), radius = 10.dp)
                PanelLinesSkeleton(Modifier.weight(1f))
            }
            PanelActionsSkeleton(listOf(96.dp, 116.dp, 40.dp), 8.dp)
        }
        LivePanelLayout.Strip -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ListSkeletonTile(Modifier.width(80.dp).aspectRatio(16f / 9))
            PanelLinesSkeleton(Modifier.weight(1f))
            PanelActionsSkeleton(listOf(96.dp, 116.dp, 40.dp), 8.dp)
        }
    }
}

@Composable
private fun PanelLinesSkeleton(modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        TextLineSkeleton(90.dp, 12.sp, lineHeight = 16.sp)
        TextLineSkeleton(160.dp, 14.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun PanelActionsSkeleton(widths: List<Dp>, gap: Dp) {
    Row(Modifier.height(maxOf(40.dp, LocalMinimumInteractiveComponentSize.current)), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(gap)) {
        widths.forEach { ListSkeletonTile(Modifier.width(it).height(40.dp), radius = 12.dp) }
    }
}

@Composable
internal fun LiveGuideSkeleton() {
    BoxWithConstraints(Modifier.fillMaxWidth().semantics { contentDescription = ListsLoading }.cutOffBelow()) {
        val metrics = liveGuideMetrics
        val channelWidth = if (LocalLiveGuideType.current == LiveGuideType.Tv || maxWidth >= 840.dp) metrics.channelWidth else metrics.compactChannelWidth
        Column(Modifier.padding(top = liveGuideHeaderHeight()), verticalArrangement = Arrangement.spacedBy(LiveGuideRowGap)) {
            repeat(6) {
                Row(Modifier.loadingRow().fillMaxWidth().height(metrics.rowHeight), horizontalArrangement = Arrangement.spacedBy(LiveGuideColumnGap)) {
                    ListSkeletonTile(Modifier.width(channelWidth).fillMaxHeight())
                    ListSkeletonTile(Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

@Composable
internal fun liveGuideHeaderHeight(): Dp =
    maxOf(LiveGuideHeaderHeight, with(LocalDensity.current) { LocalLiveGuideType.current.rulerLine.toDp() } + LiveGuideHeaderPadding * 2)
