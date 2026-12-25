package org.viptv.app.features.browse

import org.viptv.app.components.FocusLazyVerticalGrid as LazyVerticalGrid
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.viptv.app.components.FocusOutline
import org.viptv.app.components.getsFocusBack
import org.viptv.app.components.loadingRow
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.rememberTvLoadingShimmer

@Composable
internal fun TvBrowseLoading(scale: Float, remote: Modifier? = null) {
    val shimmer = rememberTvLoadingShimmer(scale)
    val tile = Modifier.loadingRow().size(232.dp * scale, 348.dp * scale).clip(RoundedCornerShape(12.dp * scale)).then(shimmer)
    LazyVerticalGrid(GridCells.Fixed(7), Modifier.width(1720.dp * scale).fillMaxHeight()
        .semantics { contentDescription = "Loading catalog" }, horizontalArrangement = Arrangement.spacedBy(16.dp * scale),
        verticalArrangement = Arrangement.spacedBy(36.dp * scale)) {
        items(14) { index -> if (index == 0 && remote != null) RemoteTile(remote.then(tile), scale) else Box(tile) }
    }
}

@Composable
private fun RemoteTile(modifier: Modifier, scale: Float) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.onFocusLook { focused = it }.semantics { contentDescription = "Loading catalog" }.then(modifier).getsFocusBack().focusable()) {
        FocusOutline(focused, 12.dp * scale, 3.dp * scale, Modifier.matchParentSize())
    }
}
