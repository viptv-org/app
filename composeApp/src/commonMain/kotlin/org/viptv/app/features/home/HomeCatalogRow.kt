package org.viptv.app.features.home

import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyRow as LazyRow
import org.viptv.app.connection.cardLookupKey
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import kotlinx.coroutines.launch
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.*
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.InlineRetryTile
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.LeavingCard
import org.viptv.app.components.ListEntrance
import org.viptv.app.components.listItemEntrance
import kotlinx.coroutines.flow.first
import org.viptv.app.state.RowSeeAll

internal const val CONTINUE_ROW = "continue"
internal const val MY_LIST_ROW = "favorites"

@Composable
internal fun HomeCatalogRow(row: HomeRow, compact: Boolean, television: Boolean, modifier: Modifier,
    focus: (Card) -> Unit, open: (Card) -> Unit, scale: Float = 1f, tablet: Boolean = false, browser: Boolean = false,
    play: (Card) -> Unit = open,
    gutter: Dp = 0.dp,
    seeAllFor: (HomeRow) -> RowSeeAll? = { null }, openSeeAll: (RowSeeAll) -> Unit = {},
    hover: ((Card, Boolean) -> Unit)? = null, entrance: ListEntrance,
    more: ((String) -> Unit)? = null, appending: Boolean = false, appendError: String? = null,
    leaving: LeavingCard? = null, progressCards: Boolean = false) {
    if (row.state == RowState.EMPTY || row.state == RowState.FAILED) return
    val list = rememberPageListState()
    val scope = rememberCoroutineScope()
    val portrait = row.id != CONTINUE_ROW
    val progressCard = !portrait && progressCards
    val radius = when {
        television -> 12.dp * scale
        progressCard && compact -> 12.dp
        progressCard -> 14.dp
        else -> 8.dp
    }
    val textScale = when {
        television -> scale * 22f / 14f
        progressCard -> if (compact) 1f else 16f / 14f
        browser -> 12f / 14f
        else -> 1f
    }
    val select = if (row.id == CONTINUE_ROW) play else null
    val showFocusOutline = television || !compact && !browser
    val width = if (television) ((if (portrait) 240 else 384) * scale).toInt() else homeCardWidth(portrait, compact, tablet, browser, progressCard)
    val cards = remember(row.cards) {
        row.cards.distinctBy(::cardLookupKey).distinctBy { it.title.trim().lowercase() to it.metadata?.year }
    }
    val endCard = seeAllFor(row)
    val trailing = if (appendError == null && more != null && (row.next_cursor != null || appending)) HOME_ROW_TRAILING else 0
    val shownEnd = endCard.takeIf { trailing == 0 }
    // onFocusChanged reports a card's focus only through a focus target in the row's chain: the focusGroup below.
    var rowFocused by remember { mutableStateOf(false) }
    FollowNewFirstCard(list, cards, rowFocused)
    if (leaving != null) ShowReturnedCard(list, cards, leaving)
    val loadPage = rememberUpdatedState(more)
    LaunchedEffect(row.id, row.next_cursor, appending, appendError, cards.size) {
        val request = loadPage.value ?: return@LaunchedEffect
        if (row.next_cursor == null || appending || appendError != null || cards.isEmpty()) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { index -> index > cards.lastIndex }
        request(row.id)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (television) 16.dp * scale else 14.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = gutter).listItemEntrance(0, entrance), verticalAlignment = Alignment.CenterVertically) {
            Text(row.title, Modifier.weight(1f), fontSize = (if (television) 30 * scale else if (tablet) 20f else 18f).sp, lineHeight = (if (television) 36 * scale else if (tablet) 26f else 24f).sp, letterSpacing = (if (television) -0.3f * scale else if (tablet) -0.2f else -0.18f).sp, fontWeight = FontWeight.SemiBold)
            if (endCard != null && !television) {
                var seeAllFocused by remember { mutableStateOf(false) }
                Text("See all", Modifier
                    .onFocusChanged { seeAllFocused = it.isFocused }
                    .insetFocusOutline(seeAllFocused, 6.dp, width = 2.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .pointerClickable(role = androidx.compose.ui.semantics.Role.Button, shape = RoundedCornerShape(6.dp), onClick = { openSeeAll(endCard) })
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                    color = Palette.secondary, fontSize = (if (tablet) 15f else 14f).sp, fontWeight = FontWeight.Medium)
                if (!compact && cards.isNotEmpty()) Spacer(Modifier.width(12.dp))
            }
            if (!compact && !television && cards.isNotEmpty()) {
                CarouselArrows(list)
            }
        }
        when (row.state) {
            RowState.EMPTY, RowState.FAILED -> Unit
            RowState.READY -> LazyRow(Modifier.onFocusChanged { rowFocused = it.hasFocus }.focusGroup(), state = list,
                contentPadding = PaddingValues(horizontal = gutter),
                horizontalArrangement = Arrangement.spacedBy(if (television) 20.dp * scale else homeCardGap(tablet, compact, progressCard))) {
                itemsIndexed(cards, key = { _, card -> cardLookupKey(card) }) { index, card ->
                    // Every platform scrolls a focused card into view: on web the browser focus can land outside the shelf viewport.
                    val bringIntoView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
                    Box(Modifier.bringIntoViewRequester(bringIntoView)
                        .then(leaving?.place(card) ?: Modifier)
                        .listItemEntrance(index, entrance)) {
                        MediaCard(card, width, portrait = portrait,
                            onFocus = {
                                if (!television) scope.launch { bringIntoView.bringIntoView() }
                                focus(card)
                            },
                            onHover = if (row.id == CONTINUE_ROW && hover != null) ({ hover(card, it) }) else null,
                            open = open, select = select, labelScale = textScale,
                            progressCard = progressCard, cornerRadius = radius,
                            focusWidth = if (television) 4.dp * scale else 3.dp,
                            showFocusOutline = showFocusOutline,
                            watchedBadgeSize = if (television) 34.dp * scale else null)
                    }
                }
                if (appendError != null) item(key = "row-append") {
                    RowMessageCard(width, portrait) { more?.invoke(row.id) }
                } else items(trailing, key = { "append-$it" }) {
                    RowSkeletonCard(width, portrait)
                }
                if (shownEnd != null) item(key = seeAllKey(row.id)) {
                    val bringIntoView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
                    SeeAllCard(shownEnd, width, { openSeeAll(shownEnd) }, portrait = portrait,
                        labelScale = textScale, cornerRadius = radius, focusWidth = if (television) 4.dp * scale else 3.dp,
                        showFocusOutline = showFocusOutline,
                        modifier = Modifier.bringIntoViewRequester(bringIntoView).onFocusChanged {
                            if (it.isFocused && !television) scope.launch { bringIntoView.bringIntoView() }
                        })
                }
            }
            RowState.PENDING -> LazyRow(contentPadding = PaddingValues(horizontal = gutter), horizontalArrangement = Arrangement.spacedBy(if (television) 20.dp * scale else homeCardGap(tablet, compact, progressCard))) {
                items(4) { Box(Modifier.width(width.dp).aspectRatio(if (portrait) 2f / 3 else 16f / 9)
                    .clip(RoundedCornerShape(9.dp)).background(Palette.surface)) }
            }
        }
    }
}

internal fun carouselPageTarget(info: LazyListLayoutInfo, forward: Boolean): Int {
    val visible = info.visibleItemsInfo
    if (visible.isEmpty()) return 0
    val whole = visible.filter { it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
    val first = (whole.firstOrNull() ?: visible.first()).index
    val page = whole.size.coerceAtLeast(1)
    return if (forward) (first + page).coerceAtMost(info.totalItemsCount - 1) else (first - page).coerceAtLeast(0)
}

@Composable
private fun RowSkeletonCard(width: Int, portrait: Boolean) {
    Column(Modifier.width(width.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (portrait) 2f / 3 else 16f / 9)
            .clip(RoundedCornerShape(9.dp)).background(Palette.surface))
        Spacer(Modifier.height(9.dp))
        Box(Modifier.fillMaxWidth(0.8f).height(18.dp).clip(RoundedCornerShape(4.dp)).background(Palette.raised))
    }
}

@Composable
private fun RowMessageCard(width: Int, portrait: Boolean, retry: () -> Unit) {
    Box(Modifier.width(width.dp).aspectRatio(if (portrait) 2f / 3 else 16f / 9)
        .clip(RoundedCornerShape(9.dp)).background(Palette.surface).padding(10.dp),
        contentAlignment = Alignment.Center) {
        InlineRetryTile(retry, Modifier.fillMaxWidth(), television = false, scale = 1f)
    }
}

@Composable
internal fun CarouselArrows(row: LazyListState) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CarouselArrow(row, forward = false)
        CarouselArrow(row, forward = true)
    }
}

// The row is measured after this composes, so whether it can move is only known when the arrow is drawn or pressed.
@Composable
private fun CarouselArrow(row: LazyListState, forward: Boolean) {
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalReducedMotion.current
    var focused by remember { mutableStateOf(false) }
    val canMove = { if (forward) row.canScrollForward else row.canScrollBackward }
    val enabled by remember(row) { derivedStateOf { canMove() || row.layoutInfo.totalItemsCount == 0 } }
    Box(Modifier
        .onFocusChanged { focused = it.isFocused }
        .insetFocusOutline(focused, 14.dp, width = 2.dp)
        .pointerClickable(enabled = enabled, shape = CircleShape, onClick = {
            if (canMove()) scope.launch {
                val target = carouselPageTarget(row.layoutInfo, forward)
                if (reduceMotion) row.scrollToItem(target) else row.animateScrollToItem(target)
            }
        }), contentAlignment = Alignment.Center) {
        Box(Modifier.size(28.dp).clip(CircleShape).border(1.dp, Palette.raised, CircleShape), contentAlignment = Alignment.Center) {
            Icon(rememberVectorPainter(if (forward) Lucide.ChevronRight else Lucide.ChevronLeft),
                tint = { Palette.text.copy(alpha = if (canMove()) 1f else 0.4f) },
                contentDescription = if (forward) "Next items" else "Previous items", modifier = Modifier.size(16.dp))
        }
    }
}
