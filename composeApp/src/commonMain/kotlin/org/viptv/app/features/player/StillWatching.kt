package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil3.compose.AsyncImage
import kotlin.time.TimeSource
import org.viptv.app.components.Button
import org.viptv.app.components.TvAction
import org.viptv.app.connection.cardLookupKey
import org.viptv.app.connection.seasonNumber
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal const val StillWatchingIdleMillis = 90 * 60_000L
internal const val StillWatchingDefaultEpisodes = 3
internal const val StillWatchingPromptTag = "still-watching"
internal val stillWatchingChoices = listOf(0 to "Off", 2 to "After 2 episodes", 3 to "After 3 episodes", 5 to "After 5 episodes")
internal fun stillWatchingLabel(episodes: Int): String =
    stillWatchingChoices.firstOrNull { it.first == episodes }?.second ?: "After $episodes episodes"

private val monotonicOrigin = TimeSource.Monotonic.markNow()

class StillWatching(private val now: () -> Long = { monotonicOrigin.elapsedNow().inWholeMilliseconds }) {
    private var advances = 0
    private var lastInput = now()
    private var playing: String? = null
    private var advancingTo: String? = null

    fun input() { advances = 0; lastInput = now(); advancingTo = null }

    fun playing(card: Card?) {
        val key = card?.let(::cardLookupKey) ?: return
        if (key == playing) return
        if (key != advancingTo) input()
        playing = key; advancingTo = null
    }

    fun autoAdvanced(to: Card) { advances++; advancingTo = cardLookupKey(to) }

    fun asks(episodes: Int): Boolean = episodes > 0 && (advances >= episodes || now() - lastInput >= StillWatchingIdleMillis)
}

@Composable
internal fun rememberStillWatchingAsk(stillWatching: StillWatching?, episodes: Int, autoplay: Boolean, key: Any?): Boolean =
    remember(key, autoplay) { autoplay && stillWatching?.asks(episodes) == true }

internal fun Modifier.reportsInput(report: () -> Unit): Modifier =
    onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) report(); false }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val type = awaitPointerEvent(PointerEventPass.Initial).type
                    if (type == PointerEventType.Press || type == PointerEventType.Scroll) report()
                }
            }
        }

internal fun stillWatchingQuestion(show: String?): String =
    show?.takeIf { it.isNotBlank() }?.let { "Are you still watching $it?" } ?: "Are you still watching?"

internal fun stillWatchingEpisodeLine(next: Card): String =
    listOfNotNull(next.identity.episode?.let { "S${it.seasonNumber()} E${it.episode}" }, next.title).joinToString(" · ")

@Composable
private fun StillWatchingBackdrop(next: Card) {
    Box(Modifier.fillMaxSize().background(Palette.background)) {
        (next.landscape ?: next.poster)?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = .62f), 1f to Color.Black.copy(alpha = .88f))))
    }
}

@Composable
internal fun StillWatchingPrompt(show: String?, next: Card, keepWatching: () -> Unit, back: () -> Unit, insets: WindowInsets) {
    val initial = remember { FocusRequester() }
    Popup(onDismissRequest = back, properties = PopupProperties(focusable = true)) {
        BoxWithConstraints(Modifier.fillMaxSize().testTag(StillWatchingPromptTag)
            .onPreviewKeyEvent { it.key == Key.Escape && it.type == KeyEventType.KeyDown && run { back(); true } }) {
            StillWatchingBackdrop(next)
            val stacked = maxWidth < 560.dp
            Column(Modifier.align(Alignment.Center).windowInsetsPadding(insets).padding(horizontal = 24.dp).widthIn(max = if (stacked) 560.dp else 760.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stillWatchingQuestion(show), fontSize = if (stacked) 24.sp else 30.sp, lineHeight = if (stacked) 30.sp else 36.sp,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(stillWatchingEpisodeLine(next), color = Palette.secondary, fontSize = 15.sp, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(14.dp))
                val actions: @Composable (Modifier) -> Unit = { modifier ->
                    Button(keepWatching, modifier.height(48.dp).focusRequester(initial), shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background),
                        contentPadding = PaddingValues(horizontal = 20.dp)) { Text("Continue watching", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                    Button(back, modifier.height(48.dp), shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text),
                        contentPadding = PaddingValues(horizontal = 20.dp)) { Text("Back to the show", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                }
                if (stacked) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) { actions(Modifier.fillMaxWidth()) }
                else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { actions(Modifier) }
            }
        }
        LaunchedEffect(Unit) { initial.requestFocus() }
    }
}

@Composable
internal fun TvStillWatching(show: String?, next: Card, scale: Float, keepWatching: () -> Unit, back: () -> Unit) {
    val initial = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().testTag(StillWatchingPromptTag)) {
        StillWatchingBackdrop(next)
        Column(Modifier.align(Alignment.Center).width(1200.dp * scale), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp * scale)) {
            Text(stillWatchingQuestion(show), fontSize = (52 * scale).sp, lineHeight = (59.8f * scale).sp, letterSpacing = (-1.04f * scale).sp,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stillWatchingEpisodeLine(next), color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(20.dp * scale))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                TvAction(Modifier.heightIn(min = 72.dp * scale), scale, primary = true, requester = initial, activate = keepWatching,
                    contentPadding = PaddingValues(horizontal = 32.dp * scale)) {
                    Text("Continue watching", color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
                }
                TvGlassAction(Modifier.heightIn(min = 72.dp * scale), scale, activate = back, contentPadding = PaddingValues(horizontal = 32.dp * scale)) {
                    Text("Back to the show", color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    LaunchedEffect(Unit) { initial.requestFocus() }
}
