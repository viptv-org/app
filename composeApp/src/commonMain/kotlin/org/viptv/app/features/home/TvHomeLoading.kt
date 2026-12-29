package org.viptv.app.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.viptv.app.components.loadingRow
import org.viptv.app.theme.Palette
import org.viptv.app.components.rememberTvLoadingShimmer

@Composable
internal fun TvHomeLoading(scale: Float) {
    val shimmer = rememberTvLoadingShimmer(scale)
    Box(Modifier.fillMaxSize().background(Palette.background).semantics { contentDescription = "Loading Home" }) {
        TvSkeleton(Modifier.offset(96.dp * scale, 288.dp * scale).size(520.dp * scale, 172.dp * scale), 12f * scale, shimmer)
        TvSkeleton(Modifier.offset(96.dp * scale, 494.dp * scale).size(520.dp * scale, 30.dp * scale), 6f * scale, shimmer)
        TvSkeleton(Modifier.offset(96.dp * scale, 548.dp * scale).size(760.dp * scale, 26.dp * scale), 6f * scale, shimmer)
        TvSkeleton(Modifier.offset(96.dp * scale, 586.dp * scale).size(600.dp * scale, 26.dp * scale), 6f * scale, shimmer)
        TvSkeleton(Modifier.offset(96.dp * scale, 662.dp * scale).size(208.dp * scale, 76.dp * scale), 38f * scale, shimmer)
        TvSkeleton(Modifier.offset(322.dp * scale, 662.dp * scale).size(174.dp * scale, 76.dp * scale), 38f * scale, shimmer)
        TvSkeleton(Modifier.offset(514.dp * scale, 662.dp * scale).size(76.dp * scale), 38f * scale, shimmer)
        TvSkeleton(Modifier.offset(96.dp * scale, 828.dp * scale).size(300.dp * scale, 32.dp * scale), 6f * scale, shimmer)
        org.viptv.app.components.TvFocusScroll(horizontal = true) { Row(Modifier.offset(96.dp * scale, 876.dp * scale).horizontalScroll(rememberScrollState(), enabled = false), horizontalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            repeat(5) { TvHomeSkeletonCard(scale, false, shimmer) }
        } }
    }
}

@Composable
internal fun TvHomeSkeletonCard(scale: Float, portrait: Boolean, shimmer: Modifier = rememberTvLoadingShimmer(scale)) {
    TvSkeleton(Modifier.loadingRow().width((if (portrait) 255.2f else 422.4f).dp * scale).aspectRatio(if (portrait) 2f / 3 else 16f / 9), 10f * scale, shimmer)
}

@Composable
private fun TvSkeleton(modifier: Modifier, radius: Float, shimmer: Modifier) {
    Box(modifier.clip(RoundedCornerShape(radius.dp)).then(shimmer))
}
