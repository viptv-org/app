package org.viptv.app.features.player

import androidx.compose.foundation.layout.*
import androidx.compose.animation.core.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvActionPadding
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import org.viptv.app.connection.seasonNumber

@Composable
internal fun TvNextEpisode(current: Card?, next: Card, scale: Float, play: () -> Unit, keepWatching: () -> Unit,
    creditsLabel: String? = null, countdown: NextEpisodeCountdown = remember { NextEpisodeCountdown() }, ended: Boolean = false,
    reduceMotion: Boolean = false, backToDetails: () -> Unit = keepWatching) {
    val initial = remember { FocusRequester() }
    val arrival = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(Unit) { arrival.animateTo(1f, tween(450, delayMillis = 350, easing = CubicBezierEasing(.2f, 0f, 0f, 1f))) }
    LaunchedEffect(Unit) { initial.requestFocus() }
    val motion = Modifier.graphicsLayer { alpha = arrival.value; translationY = 16.dp.toPx() * scale * (1f - arrival.value) }
    val fixedLines = LocalTextStyle.current.copy(lineHeightStyle = LineHeightStyle(
        LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None, LineHeightStyle.Mode.Fixed))
    val heading = next.identity.episode?.let { "${it.episode}. ${next.title}" } ?: next.title
    var headingLines by remember(heading) { mutableIntStateOf(1) }
    var actionsWidth by remember { mutableIntStateOf(0) }
    val columnWidth = 784.dp * scale
    val overflow = with(LocalDensity.current) { (actionsWidth - columnWidth.roundToPx()).coerceAtLeast(0).toDp() }
    Box(Modifier.fillMaxSize().cancelsCountdown(countdown)) {
        val caption = creditsLabel ?: listOfNotNull(current?.title, if (ended) null else "Credits").joinToString(" · ")
        if (caption.isNotEmpty()) Text(caption, Modifier.offset(96.dp * scale, 616.dp * scale).then(motion),
            fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp, color = Palette.secondary)
        Column(Modifier.offset(1040.dp * scale - overflow, 120.dp * scale).width(columnWidth + overflow).then(motion), verticalArrangement = Arrangement.spacedBy(18.dp * scale)) {
            Text("Next episode", color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (35 * scale).sp, fontWeight = FontWeight.SemiBold)
            Text(heading, Modifier.height((59.8f * headingLines).dp * scale).wrapContentHeight(Alignment.CenterVertically, unbounded = true),
                onTextLayout = { headingLines = it.lineCount },
                fontSize = (52 * scale).sp, lineHeight = (59.8f * scale).sp, letterSpacing = (-1.04f * scale).sp, fontWeight = FontWeight.Bold, style = fixedLines)
            TvMediaMetadata(next, scale = scale, lineHeight = 30f, subtitleParts = listOfNotNull(
                next.identity.episode?.let { "S${it.seasonNumber()} E${it.episode}" }, next.subtitle))
            next.description?.ifBlank { null }?.let { Text(it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, color = Palette.body, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            Spacer(Modifier.height(2.dp * scale))
            Row(Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(maxWidth = Constraints.Infinity))
                if (actionsWidth != placeable.width) actionsWidth = placeable.width
                layout(placeable.width.coerceAtMost(constraints.maxWidth), placeable.height) { placeable.place(0, 0) }
            }, horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                TvAction(Modifier.heightIn(min = 72.dp * scale), scale, primary = true, requester = initial, activate = play,
                    contentPadding = PaddingValues(horizontal = TvActionPadding * scale)) {
                    val ink = it
                    NextEpisodeCountdownRing(countdown, ink, 40.dp * scale, 3.dp * scale, reduceMotion) {
                        Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size((if (countdown.running && !reduceMotion) 18 else 24).dp * scale), ink)
                    }
                    Spacer(Modifier.width(14.dp * scale))
                    Text(if (countdown.running) "Next episode in ${countdown.secondsLeft}" else "Play next episode", color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
                }
                if (!ended) TvGlassAction(Modifier.widthIn(min = 340.dp * scale).heightIn(min = 72.dp * scale), scale, activate = keepWatching,
                    contentPadding = PaddingValues(horizontal = TvActionPadding * scale)) {
                    Text("Keep watching credits", color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
                } else TvGlassAction(Modifier.heightIn(min = 72.dp * scale), scale, activate = backToDetails,
                    contentPadding = PaddingValues(horizontal = TvActionPadding * scale)) {
                    Text(PlaybackEndDetailsLabel, color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
