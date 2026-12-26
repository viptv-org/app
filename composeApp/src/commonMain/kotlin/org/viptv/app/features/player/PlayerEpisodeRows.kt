package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.CardPicture
import org.viptv.app.components.LocalTvScale
import org.viptv.app.components.FocusLazyColumn
import org.viptv.app.components.InputPopup
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TextButton
import org.viptv.app.components.TvAction
import org.viptv.app.components.dismissScrim
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberArriveFade
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.tvSurfaceInk
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.episodeUpcoming
import org.viptv.app.connection.lastReleasedOrder
import org.viptv.app.features.details.EpisodeFillerTag
import org.viptv.app.connection.epochMillis
import org.viptv.app.state.isFinished
import org.viptv.app.state.resumableFraction
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal enum class EpisodePickerLayout { Phone, Desktop, Television }

@Composable
internal fun PlayerEpisodeRows(current: Card?, episodes: List<Card>, layout: EpisodePickerLayout, scale: Float,
    show: String?, insets: WindowInsets, memory: EpisodePickerMemory, status: EpisodeMetadataState, pending: String?, failed: String?,
    choose: (Card) -> Unit, close: () -> Unit, retry: () -> Unit) {
    val television = layout == EpisodePickerLayout.Television
    val phone = layout == EpisodePickerLayout.Phone
    val currentKey = current?.let(::cardLookupKey)
    val initialKey = remember(episodes.isEmpty()) {
        listOfNotNull(memory.browsed, failed, currentKey).firstOrNull { candidate ->
            episodes.any { cardLookupKey(it) == candidate }
        } ?: episodes.firstOrNull()?.let(::cardLookupKey)
    }
    val list = key(initialKey) {
        val initialIndex = remember { episodes.indexOfFirst { cardLookupKey(it) == initialKey }.coerceAtLeast(0) }
        rememberPageListState(initialIndex)
    }
    val initial = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val reveal = rememberArriveFade()
    val now = remember { epochMillis() }
    val latestReleased = remember(episodes, now) { lastReleasedOrder(episodes, now) }
    var upcomingNotice by remember { mutableStateOf<String?>(null) }
    val heading = (if (television) 34 else 21).sp * scale
    val label = (if (television) 22 else 14).sp * scale
    InputPopup(onDismissRequest = close) {
        BoxWithConstraints(Modifier.fillMaxSize().alpha(reveal)) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .2f)).dismissScrim(close))
            val padding = (if (television) 32 else if (phone) 16 else 24).dp * scale
            val end = (if (television) 96 else if (phone) 16 else 24).dp * scale
            val top = (if (television) 54 else 16).dp * scale
            val bottom = (if (television) 54 else if (phone) 16 else 104).dp * scale
            val maximum = if (phone) maxHeight * .8f else (maxHeight - top - bottom).coerceAtLeast(0.dp)
            val width = (if (television) 720 else if (phone) 480 else 460).dp * scale
            Column(Modifier.align(if (phone) Alignment.BottomCenter else Alignment.TopEnd)
                .windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(start = if (phone) 16.dp else 0.dp, end = end, top = if (phone) 0.dp else top, bottom = bottom)
                .widthIn(max = width).fillMaxWidth().heightIn(max = maximum)
                .clip(RoundedCornerShape(16.dp * scale)).background(Palette.surface)
                .then(if (television) Modifier.repeatPlayerRows() else Modifier)
                .focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
                .semantics { paneTitle = "Episodes" }
                .padding(horizontal = padding, vertical = if (phone) 8.dp else 12.dp * scale),
                verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Episodes", Modifier.semantics { heading() }, color = Palette.text, fontSize = heading, fontWeight = FontWeight.SemiBold)
                        if (!show.isNullOrBlank()) Text(show, color = Palette.secondary, fontSize = label,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (television) TvAction(Modifier.size(64.dp * scale).semantics { contentDescription = "Close episodes" },
                        scale, round = true, requester = closeFocus, activate = close) { ink ->
                        Icon(Lucide.X, null, Modifier.size(26.dp * scale), ink)
                    } else AccessibleIconButton(Lucide.X, "Close episodes", close, modifier = Modifier.focusRequester(closeFocus),
                        iconSize = 20.dp, wash = null)
                }
                if (episodes.isEmpty()) when (status) {
                    EpisodeMetadataState.Ready -> Text("No episodes available", fontSize = label, color = Palette.secondary)
                    EpisodeMetadataState.Failed -> {
                        Text("Couldn't load episodes. Try again.", fontSize = label, color = Palette.danger)
                        if (television) TvAction(Modifier.heightIn(min = 64.dp * scale), scale, activate = retry) { ink -> Text("Try again", color = ink, fontSize = label) }
                        else TextButton(retry) { Text("Try again") }
                    }
                    EpisodeMetadataState.Loading -> Column(Modifier.semantics { contentDescription = "Loading episodes" },
                        verticalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                        repeat(3) {
                            Box(Modifier.fillMaxWidth().height((if (television) 108 else 64).dp * scale)
                                .clip(RoundedCornerShape(8.dp * scale)).background(Palette.raised))
                        }
                    }
                } else FocusLazyColumn(Modifier.weight(1f, fill = false), state = list, tvScale = if (television) scale else LocalTvScale.current,
                    topEdgeFade = false, contentPadding = PaddingValues(top = 4.dp * scale, bottom = 12.dp * scale),
                    verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
                    items(episodes, key = ::cardLookupKey) { episode ->
                        val key = cardLookupKey(episode)
                        val playing = key == currentKey
                        val upcoming = !playing && episodeUpcoming(episode, latestReleased, now)
                        PlayerEpisodeRow(episode, playing, upcoming, key == upcomingNotice, pending == key, failed == key,
                            layout, scale, initial.takeIf { key == initialKey }, focused = { memory.browsed = key }) {
                            when {
                                playing -> close()
                                upcoming -> upcomingNotice = key
                                pending == null -> choose(episode)
                            }
                        }
                    }
                    if (status == EpisodeMetadataState.Failed) item(key = "failed-metadata") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp * scale)) {
                            Text("Couldn't load episodes. Try again.", fontSize = label, color = Palette.danger)
                            if (television) TvAction(Modifier.heightIn(min = 64.dp * scale), scale, activate = retry) { ink -> Text("Try again", color = ink, fontSize = label) }
                            else TextButton(retry) { Text("Try again") }
                        }
                    }
                }
            }
        }
        LaunchedEffect(initialKey) {
            if (episodes.isEmpty() || !initial.focusWhenPlaced()) closeFocus.focusWhenPlaced()
        }
    }
}

@Composable
private fun PlayerEpisodeRow(episode: Card, playing: Boolean, upcoming: Boolean, explainUpcoming: Boolean, pending: Boolean, failed: Boolean,
    layout: EpisodePickerLayout, scale: Float, requester: FocusRequester?, focused: () -> Unit, choose: () -> Unit) {
    val phone = layout == EpisodePickerLayout.Phone
    val tv = layout == EpisodePickerLayout.Television
    val minimum = (if (tv) 136 else if (phone) 88 else 96).dp * scale
    val artWidth = (if (tv) 192 else if (phone) 112 else 128).dp * scale
    val gap = (if (tv) 24 else if (phone) 12 else 16).dp * scale
    val title = (if (tv) 26 else 16).sp * scale
    val meta = (if (tv) 22 else 13).sp * scale
    var onRow by remember { mutableStateOf(false) }
    val decoration = Modifier.semantics { selected = playing }
    val content: @Composable RowScope.(Color, Color) -> Unit = { ink, secondary ->
        Box(Modifier.width(artWidth).aspectRatio(16f / 9).clip(RoundedCornerShape(7.dp * scale)).background(Palette.raised)) {
            CardPicture(episode, null)
            EpisodeFillerTag(episode, television = tv, scale = scale)
            episode.resumableFraction()?.toFloat()?.let { progress ->
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height((if (tv) 4 else 3).dp * scale)
                    .progressSemantics(progress).background(Color.White.copy(alpha = .3f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Palette.accent))
                }
            }
        }
        Spacer(Modifier.width(gap))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp * scale)) {
            episode.identity.episode?.let { number ->
                val coordinates = number.season?.let { "S$it E${number.episode}" } ?: "E${number.episode}"
                Text(coordinates, fontSize = meta, lineHeight = meta * 1.25f, color = secondary)
            }
            Text(episode.title, fontWeight = FontWeight.SemiBold, fontSize = title, lineHeight = title * 1.25f,
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink)
            val labels = listOfNotNull("Playing".takeIf { playing }, "Watched".takeIf { episode.isFinished() }, "Upcoming".takeIf { upcoming })
            if (labels.isNotEmpty()) Text(labels.joinToString(" · "), fontSize = meta, lineHeight = meta * 1.25f,
                color = if (playing && !onRow) Palette.accent else secondary)
            if (pending) Text("Opening episode…", fontSize = meta, color = secondary)
            if (failed) Text("Couldn't play this episode. Try again.", fontSize = meta, lineHeight = meta * 1.25f, color = if (tv) tvSurfaceInk().danger else Palette.danger)
            if (explainUpcoming) Text("This episode isn't out yet.", fontSize = meta, lineHeight = meta * 1.25f, color = secondary)
        }
        if (pending) MutationSpinner(20.dp * scale, color = ink)
    }
    if (tv) TvAction(decoration.fillMaxWidth().heightIn(min = minimum), scale, requester = requester, activate = choose,
        onFocusedChanged = { onRow = it; if (it) focused() }, arrangement = Arrangement.Start,
        background = if (playing) Palette.raised else Color.Transparent, contentPadding = PaddingValues(horizontal = 8.dp * scale)) { ink ->
        content(ink, tvSurfaceInk().secondary)
    } else Row(decoration.fillMaxWidth().heightIn(min = minimum)
        .then(requester?.let { Modifier.focusRequester(it) } ?: Modifier)
        .onFocusLook { onRow = it; if (it) focused() }.insetFocusOutline(onRow, 8.dp, width = 2.dp)
        .clip(RoundedCornerShape(8.dp)).background(if (playing) Palette.raised else Color.Transparent)
        .pointerClickable(role = Role.Button, onClick = choose).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) { content(Palette.text, Palette.secondary) }
}
