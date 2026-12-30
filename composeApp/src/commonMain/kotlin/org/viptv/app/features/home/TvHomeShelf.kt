@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package org.viptv.app.features.home

import org.viptv.app.components.landOnItem
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.rememberTvRowFocus
import org.viptv.app.components.FocusLazyRow as LazyRow
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.state.RowSeeAll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import org.viptv.app.components.InlineRetryTile
import org.viptv.app.components.LeavingCard
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Scale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.TvRowFocus
import org.viptv.app.components.artFor
import org.viptv.app.components.cardDecoders
import org.viptv.app.images.ImagePriority
import org.viptv.app.images.priority
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.*

internal const val HOME_ROW_TRAILING = 6

// Only a shelf with focus can start a prefetch. A new scroll or leaving
// the shelf cancels the remaining requests.
@Composable
private fun PrepareNextPosters(cards: List<Card>, state: LazyListState, focus: TvRowFocus) {
    val context = LocalPlatformContext.current
    val currentFocus = rememberUpdatedState(focus)
    LaunchedEffect(state, cards, context) {
        snapshotFlow {
            if (!currentFocus.value.inRow || state.isScrollInProgress) null
            else state.layoutInfo.visibleItemsInfo.lastOrNull()?.let { it.index to it.size }
        }.collectLatest { edge ->
            val (last, width) = edge ?: return@collectLatest
            if (width <= 0 || last >= cards.lastIndex) return@collectLatest
            delay(500)
            val loader = SingletonImageLoader.get(context)
            val height = (width * 3 + 1) / 2
            // Estimate the 2:3 ARGB crop at the measured width. Limit each
            // batch to three tiles and a tenth of the current cache budget.
            val budget = (loader.memoryCache?.maxSize ?: 0L) / 10
            val count = (budget / (width.toLong() * height * 4)).coerceAtMost(3L).toInt()
            for (index in last + 1..minOf(cards.lastIndex, last + count)) {
                val url = cards[index].artFor(PictureFrame.Poster).firstOrNull()?.url ?: continue
                loader.execute(ImageRequest.Builder(context).data(url).size(width, height)
                    .scale(Scale.FILL).priority(ImagePriority.Prefetch)
                    .decoderCoroutineContext(cardDecoders).build())
            }
        }
    }
}

@Composable
private fun TvRowMessageCard(scale: Float, retry: () -> Unit) {
    Box(Modifier.width(940.dp * scale).height(169.dp * scale)
        .background(Palette.text.copy(alpha = .05f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp * scale))
        .border(1.dp * scale, Palette.text.copy(alpha = .07f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp * scale))
        .padding(horizontal = 28.dp * scale, vertical = 24.dp * scale),
        contentAlignment = Alignment.Center) {
        InlineRetryTile(retry, Modifier.fillMaxWidth(), television = true, scale = scale)
    }
}

@Composable
internal fun TvHomeShelf(row: HomeRow, scale: Float, first: FocusRequester?, showFocus: Boolean = true, up: (() -> Unit)?,
    focus: (Card) -> Unit, open: (Card) -> Unit, modifier: Modifier = Modifier,
    firstPlaced: () -> Unit = {}, more: ((String) -> Unit)? = null,
    appending: Boolean = false, appendError: String? = null, resume: FocusRequester? = null,
    rowAlpha: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>? = null,
    onHeightChange: ((Int) -> Unit)? = null, play: (Card) -> Unit = open, state: LazyListState = rememberPageListState(),
    seeAllFor: (HomeRow) -> RowSeeAll? = { null }, openSeeAll: (RowSeeAll) -> Unit = {}, logoAlpha: () -> Float = { 1f },
    leaving: LeavingCard? = null, landOn: String? = null) {
    if (row.state == RowState.EMPTY || row.state == RowState.FAILED) return
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val portrait = row.id != "continue"
    val activate = if (row.id == CONTINUE_ROW) play else open
    val arrival = rememberTvContentArrival(row.state == RowState.READY)
    val cards = remember(row.cards) { row.cards.distinctBy(::cardLookupKey) }
    val trailing = if (appendError == null && more != null && (row.next_cursor != null || appending)) HOME_ROW_TRAILING else 0
    val endCard = seeAllFor(row).takeIf { trailing == 0 }
    val endKey = seeAllKey(row.id)
    val keys = remember(cards, endCard) { cards.map(::cardLookupKey) + listOfNotNull(endCard?.let { endKey }) }
    val rowFocus = rememberTvRowFocus(row.id, keys, empty = cards.isEmpty(), entry = resume)
    if (portrait && cards.isNotEmpty()) PrepareNextPosters(cards, state, rowFocus)
    // Only a change in the data can require re-anchoring the first card.
    FollowNewFirstCard(state, cards, Snapshot.withoutReadObservation { rowFocus.inRow })
    if (leaving != null) ShowReturnedCard(state, cards, leaving)
    LaunchedEffect(landOn) {
        val index = keys.indexOf(landOn ?: return@LaunchedEffect)
        if (index < 0) return@LaunchedEffect
        state.landOnItem(index)
        rowFocus.land(landOn, index)
    }
    val loadPage = rememberUpdatedState(more)
    LaunchedEffect(row.id, row.next_cursor, appending, appendError, cards.size) {
        val request = loadPage.value ?: return@LaunchedEffect
        if (row.next_cursor == null || appending || appendError != null || cards.isEmpty()) return@LaunchedEffect
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { index -> index > cards.lastIndex }
        request(row.id)
    }
    Column(modifier
        .then(if (rowAlpha != null) Modifier.graphicsLayer { alpha = rowAlpha.value } else Modifier)
        .then(if (onHeightChange != null) Modifier.onSizeChanged { onHeightChange(it.height) } else Modifier)
        .fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        Text(row.title, Modifier.padding(start = 96.dp * scale).heightIn(min = 40.dp * scale), fontSize = (30 * scale).sp, lineHeight = (36 * scale).sp,
            letterSpacing = (-0.3f * scale).sp, fontWeight = FontWeight.SemiBold)

        LazyRow(state = state, modifier = arrival.then(rowFocus.modifier),
            contentPadding = PaddingValues(start = 96.dp * scale), horizontalArrangement = Arrangement.spacedBy((if (portrait) 16 else 20).dp * scale)) {
            when (row.state) {
                RowState.READY -> {
                    itemsIndexed(cards, key = { index, _ -> keys[index] }, contentType = { _, _ -> if (portrait) "portrait" else "wide" }) { index, card ->
                        val entry = Modifier.then(if (index == 0 && first != null) Modifier.focusRequester(first).onPlaced { firstPlaced() } else Modifier)
                            .then(rowFocus.item(index))
                            // The leading card stops at logical start: geometric search would otherwise wander to the profile avatar.
                            .then(if (index == 0) Modifier.focusProperties { if (rtl) right = FocusRequester.Cancel else left = FocusRequester.Cancel } else Modifier)
                        TvCatalogCard(card, scale, portrait, entry,
                            { rowFocus.focused(keys[index], index); focus(it) }, activate, showFocus,
                            onUp = up, artworkWidth = (if (portrait) 255.2f else 422.4f).dp * scale,
                            info = open, logoAlpha = logoAlpha)
                    }
                    if (appendError != null) item(key = "row-append", contentType = "failed") {
                        TvRowMessageCard(scale) { loadPage.value?.invoke(row.id) }
                    } else items(trailing, key = { "append-$it" }, contentType = { "skeleton" }) { TvHomeSkeletonCard(scale, portrait) }
                    if (endCard != null) item(key = endKey, contentType = "see-all") {
                        TvSeeAllCard(endCard, scale, { openSeeAll(endCard) }, Modifier
                            .then(rowFocus.item(cards.size)),
                            portrait = portrait,
                            focused = { rowFocus.focused(endKey, cards.size) },
                            onUp = up)
                    }
                }
                RowState.PENDING -> items(6, contentType = { "skeleton" }) { TvHomeSkeletonCard(scale, portrait) }
                RowState.EMPTY, RowState.FAILED -> Unit
            }
        }

    }
}