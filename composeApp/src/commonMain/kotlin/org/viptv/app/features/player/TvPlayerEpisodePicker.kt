package org.viptv.app.features.player

import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.FocusLazyRow as LazyRow
import org.viptv.app.components.requestPlacedFocus
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import org.viptv.app.features.details.TvEpisodeCard
import org.viptv.engine.wire.Card

@Composable
internal fun TvPlayerEpisodePicker(episodes: List<Card>, scale: Float, current: Card?, choose: (Card) -> Unit, close: () -> Unit) {
    val initial = remember { FocusRequester() }
    val currentIndex = episodes.indexOfFirst { current != null && it.provider_id == current.provider_id && it.identity.id == current.identity.id }
    val list = rememberPageListState()
    org.viptv.app.components.InputPopup(onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(min = 540.dp * scale).background(Color(0xFF191818))
                .padding(top = 48.dp * scale, bottom = 40.dp * scale),
                verticalArrangement = Arrangement.spacedBy(30.dp * scale)) {
                Text("Episodes", Modifier.padding(start = 96.dp * scale), fontSize = (36 * scale).sp, fontWeight = FontWeight.Bold)
                LazyRow(state = list, contentPadding = PaddingValues(start = 96.dp * scale), horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                    itemsIndexed(episodes, key = { _, card -> card.provider_id + ":" + card.identity.id }) { index, card ->
                        TvEpisodeCard(card, scale, play = { choose(card) }, onFocus = {},
                            requester = if (index == currentIndex.coerceAtLeast(0)) initial else null,
                            up = FocusRequester.Default, playing = index == currentIndex, showAirDate = false)
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            if (episodes.isEmpty()) return@LaunchedEffect
            if (currentIndex > 0) list.requestScrollToItem(currentIndex)
            repeat(30) {
                if (initial.requestPlacedFocus()) return@LaunchedEffect
                withFrameNanos { }
            }
        }
    }
}
