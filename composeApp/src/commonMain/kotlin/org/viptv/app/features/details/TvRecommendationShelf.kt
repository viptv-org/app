package org.viptv.app.features.details

import org.viptv.app.components.FocusLazyRow as LazyRow
import org.viptv.app.components.tvListItem
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.features.home.TvCatalogCard
import org.viptv.engine.wire.Card

internal const val TV_DETAIL_RECOMMENDATIONS_TAG = "tv-detail-recommendations"

private fun relatedKey(card: Card) = card.provider_id + ":" + card.identity.kind + ":" + card.identity.id

@Composable
internal fun TvRecommendationShelf(parent: Card, cards: List<Card>, scale: Float, open: (Card) -> Unit, focused: () -> Unit,
    up: () -> Unit = {}, first: FocusRequester? = null, pinned: Boolean = false, pinnedHeight: Dp = 0.dp) {
    val visible = cards.distinctBy { Triple(it.provider_id, it.identity.kind, it.identity.id) }
    val rows = rememberDetailListState(parent)
    var lastFocused by rememberSaveable(parent.provider_id, parent.identity) { mutableStateOf<String?>(null) }
    val landing = visible.indexOfFirst { relatedKey(it) == lastFocused }.coerceAtLeast(0)
    Column(Modifier.fillMaxWidth().heightIn(min = if (pinned) pinnedHeight else 0.dp).testTag(TV_DETAIL_RECOMMENDATIONS_TAG)) {
        if (pinned) TvDetailSectionHeader(parent.title, scale)
        Column(Modifier.padding(top = 20.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            Text(RELATED_HEADING, Modifier.padding(start = 96.dp * scale), fontSize = (30 * scale).sp,
                lineHeight = (36 * scale).sp, letterSpacing = (-0.3f * scale).sp, fontWeight = FontWeight.SemiBold)

            LazyRow(state = rows, modifier = Modifier.focusRestorer().focusGroup().onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp) { up(); true } else false
            }, contentPadding = PaddingValues(start = 96.dp * scale), horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                itemsIndexed(visible, key = { _, card -> relatedKey(card) }) { index, card ->
                    TvCatalogCard(card, scale, portrait = true, Modifier.tvListItem(index).then(if (index == landing && first != null) Modifier.focusRequester(first) else Modifier),
                        focused = { lastFocused = relatedKey(card); focused() }, open = open)
                }
            }
        }
    }
}
