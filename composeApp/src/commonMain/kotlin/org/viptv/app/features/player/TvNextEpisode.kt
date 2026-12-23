package org.viptv.app.features.player

import androidx.compose.foundation.layout.*
import androidx.compose.animation.core.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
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

private const val KeepWatchingCreditsLabel = "Keep watching credits"
private val BaseColumnWidth = 784.dp
private val ColumnStart = 1040.dp
private val ActionGap = 16.dp
private val PrimaryIconSlot = 40.dp
private val PrimaryRing = 40.dp
private val PrimaryIconGap = 14.dp
private val KeepWatchingMinWidth = 340.dp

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
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val actionStyle = LocalTextStyle.current.merge(TextStyle(fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold))
    val labelWidth: (String) -> Dp = { label ->
        with(density) { measurer.measure(label, actionStyle, softWrap = false, constraints = Constraints()).size.width.toDp() }
    }
    val padding = TvActionPadding * scale
    val primaryLabels = remember(countdown.totalSeconds) {
        (1..countdown.totalSeconds.coerceAtLeast(1)).map(::nextEpisodeCountdownLabel) + PlayNextEpisodeLabel
    }
    val widestLabel = remember(primaryLabels, actionStyle, density) { primaryLabels.maxOf { labelWidth(it).value }.dp }
    val primaryWidth = widestLabel + padding * 2 + PrimaryIconSlot * scale + PrimaryIconGap * scale
    val secondaryLabel = if (ended) PlaybackEndDetailsLabel else KeepWatchingCreditsLabel
    val secondaryWidth = remember(secondaryLabel, ended, actionStyle, density, scale) {
        maxOf(if (ended) 0.dp else KeepWatchingMinWidth * scale, labelWidth(secondaryLabel) + padding * 2)
    }
    val columnWidth = maxOf(BaseColumnWidth * scale, primaryWidth + ActionGap * scale + secondaryWidth)
    val overflow = columnWidth - BaseColumnWidth * scale
    Box(Modifier.fillMaxSize().cancelsCountdown(countdown)) {
        val caption = creditsLabel ?: listOfNotNull(current?.title, if (ended) null else "Credits").joinToString(" · ")
        if (caption.isNotEmpty()) Text(caption, Modifier.offset(96.dp * scale, 616.dp * scale).then(motion),
            fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp, color = Palette.secondary)
        Column(Modifier.offset(ColumnStart * scale - overflow, 120.dp * scale).width(columnWidth).then(motion), verticalArrangement = Arrangement.spacedBy(18.dp * scale)) {
            Text("Next episode", color = Palette.secondary, fontSize = (24 * scale).sp, lineHeight = (35 * scale).sp, fontWeight = FontWeight.SemiBold)
            Text(heading, Modifier.height((59.8f * headingLines).dp * scale).wrapContentHeight(Alignment.CenterVertically, unbounded = true),
                onTextLayout = { headingLines = it.lineCount },
                fontSize = (52 * scale).sp, lineHeight = (59.8f * scale).sp, letterSpacing = (-1.04f * scale).sp, fontWeight = FontWeight.Bold, style = fixedLines)
            TvMediaMetadata(next, scale = scale, lineHeight = 30f, subtitleParts = listOfNotNull(
                next.identity.episode?.let { "S${it.seasonNumber()} E${it.episode}" }, next.subtitle))
            next.description?.ifBlank { null }?.let { Text(it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, color = Palette.body, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            Spacer(Modifier.height(2.dp * scale))
            Row(horizontalArrangement = Arrangement.spacedBy(ActionGap * scale)) {
                TvAction(Modifier.width(primaryWidth).heightIn(min = 72.dp * scale), scale, primary = true, requester = initial, activate = play,
                    contentPadding = PaddingValues(horizontal = padding)) {
                    val ink = it
                    Box(Modifier.width(PrimaryIconSlot * scale), contentAlignment = Alignment.Center) {
                        NextEpisodeCountdownRing(countdown, ink, PrimaryRing * scale, 3.dp * scale, reduceMotion) {
                            Icon(painterResource(Res.drawable.ic_play_zip), null,
                                Modifier.size((if (countdown.running && !reduceMotion) 18 else 24).dp * scale), ink)
                        }
                    }
                    Spacer(Modifier.width(PrimaryIconGap * scale))
                    Text(if (countdown.running) nextEpisodeCountdownLabel(countdown.secondsLeft) else PlayNextEpisodeLabel,
                        Modifier.widthIn(min = widestLabel), color = it, fontSize = (26 * scale).sp,
                        lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
                if (!ended) TvGlassAction(Modifier.width(secondaryWidth).heightIn(min = 72.dp * scale), scale, activate = keepWatching,
                    contentPadding = PaddingValues(horizontal = padding)) {
                    Text(KeepWatchingCreditsLabel, color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
                } else TvGlassAction(Modifier.width(secondaryWidth).heightIn(min = 72.dp * scale), scale, activate = backToDetails,
                    contentPadding = PaddingValues(horizontal = padding)) {
                    Text(PlaybackEndDetailsLabel, color = it, fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
