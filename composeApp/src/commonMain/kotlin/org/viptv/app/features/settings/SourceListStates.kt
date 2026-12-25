package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.SkeletonCard
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvAction
import org.viptv.app.theme.Palette

internal enum class SourceListState(val retryable: Boolean = false) { Loading, Failed(retryable = true), NotLoaded(retryable = true), None, Shown }

internal fun sourceListState(known: Int?, busy: Boolean, error: String?): SourceListState = when {
    error != null -> SourceListState.Failed
    known == null -> if (busy) SourceListState.Loading else SourceListState.NotLoaded
    known == 0 -> SourceListState.None
    else -> SourceListState.Shown
}

internal class SourceListCopy(val loading: String, val notLoaded: String, val none: String, val cardHeight: Dp)

internal val xtreamListCopy = SourceListCopy("Loading connections…", "Connections are not loaded.",
    "No Xtream connections yet. Add one to browse its catalogues.", 181.dp)
internal val playlistListCopy = SourceListCopy("Loading sources…", "Sources are not loaded.",
    "No playlists or sources available on this connection.", 157.dp)

@Composable
internal fun SourceListStatus(state: SourceListState, copy: SourceListCopy, error: String?, busy: Boolean, retry: () -> Unit) {
    when (state) {
        SourceListState.Shown -> Unit
        SourceListState.Loading -> ListRowSkeleton(rows = 2, artwork = 20.dp, artworkRatio = 1f, gap = 10.dp, artworkGap = 10.dp, artworkRadius = 5.dp,
            card = SkeletonCard(16.dp, PaddingValues(16.dp), height = copy.cardHeight, alignment = Alignment.Top))
        SourceListState.None -> Text(copy.none, fontSize = 13.sp, lineHeight = 19.sp, color = Palette.secondary)
        SourceListState.Failed, SourceListState.NotLoaded -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (busy) copy.loading else error ?: copy.notLoaded, Modifier.weight(1f), fontSize = 13.sp, lineHeight = 19.sp,
                color = if (error != null && !busy) Palette.danger else Palette.secondary)
            TextButton(retry, enabled = !busy) { Text("Retry") }
        }
    }
}

@Composable
internal fun TvSourceListStatus(state: SourceListState, copy: SourceListCopy, error: String?, busy: Boolean, retry: () -> Unit,
    scale: Float, requester: FocusRequester, left: FocusRequester?, retryFocused: (Boolean) -> Unit, placeholders: @Composable () -> Unit) {
    when (state) {
        SourceListState.Shown -> Unit
        SourceListState.Loading -> placeholders()
        SourceListState.None -> Text(copy.none, color = Palette.secondary, fontSize = (22 * scale).sp)
        SourceListState.Failed, SourceListState.NotLoaded -> Column(verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
            Text(if (busy) copy.loading else error ?: copy.notLoaded,
                color = if (error != null && !busy) Palette.danger else Palette.secondary, fontSize = (22 * scale).sp)
            DisposableEffect(Unit) { onDispose { retryFocused(false) } }
            TvAction(Modifier.heightIn(min = 60.dp * scale).widthIn(min = 200.dp * scale), scale, requester = requester, left = left,
                onFocusedChanged = retryFocused, activate = { if (!busy) retry() }) { tint ->
                Text(if (busy) "Loading…" else "Retry", color = tint, fontSize = (22 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
