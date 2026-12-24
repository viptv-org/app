package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.RotateCcw
import org.viptv.app.components.Button
import org.viptv.app.components.ButtonLabel
import org.viptv.app.components.PageMessage
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvActionPadding
import org.viptv.app.components.rememberArriveFade
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal const val PlaybackEndPanelTag = "playback-end-panel"
internal const val PlaybackEndReplayLabel = "Replay"
internal const val PlaybackEndDetailsLabel = "Back to details"
internal const val PlaybackEndMoreLikeThisLabel = "More like this"

internal enum class PlaybackEndLayout { Phone, Desktop, Tv }

internal data class PlaybackEndStyle(
    val layout: PlaybackEndLayout,
    val scale: Float = 1f,
    val scrim: Float,
    val eyebrowSize: TextUnit,
    val eyebrowLine: TextUnit,
    val titleSize: TextUnit,
    val titleLine: TextUnit,
    val titleTracking: TextUnit = 0.sp,
    val subtitleSize: TextUnit,
    val subtitleLine: TextUnit,
    val gap: Dp,
    val actionTop: Dp,
    val actionGap: Dp,
    val actionHeight: Dp,
    val actionText: TextUnit,
    val actionLine: TextUnit,
    val actionIcon: Dp,
    val actionIconGap: Dp,
    val actionPadding: Dp,
    val actionShadow: Dp? = null,
    val actionLift: Dp = 0.dp,
    val maxWidth: Dp,
    val corner: Dp,
)

internal val PhoneEndStyle = PlaybackEndStyle(
    layout = PlaybackEndLayout.Phone,
    scrim = .78f,
    eyebrowSize = 12.sp,
    eyebrowLine = 16.sp,
    titleSize = 22.sp,
    titleLine = 28.sp,
    subtitleSize = 13.sp,
    subtitleLine = 19.sp,
    gap = 8.dp,
    actionTop = 14.dp,
    actionGap = 10.dp,
    actionHeight = 44.dp,
    actionText = 14.sp,
    actionLine = 20.sp,
    actionIcon = 18.dp,
    actionIconGap = 8.dp,
    actionPadding = 16.dp,
    maxWidth = 650.dp,
    corner = 12.dp,
)

internal val DesktopEndStyle = PlaybackEndStyle(
    layout = PlaybackEndLayout.Desktop,
    scrim = .8f,
    eyebrowSize = 13.sp,
    eyebrowLine = 18.sp,
    titleSize = 28.sp,
    titleLine = 34.sp,
    titleTracking = (-.52).sp,
    subtitleSize = 15.sp,
    subtitleLine = 22.sp,
    gap = 10.dp,
    actionTop = 16.dp,
    actionGap = 12.dp,
    actionHeight = 44.dp,
    actionText = 14.sp,
    actionLine = 20.sp,
    actionIcon = 17.dp,
    actionIconGap = 8.dp,
    actionPadding = 18.dp,
    maxWidth = 860.dp,
    corner = 12.dp,
)

internal fun tvEndStyle(scale: Float) = PlaybackEndStyle(
    layout = PlaybackEndLayout.Tv,
    scale = scale,
    scrim = .82f,
    eyebrowSize = (24 * scale).sp,
    eyebrowLine = (35 * scale).sp,
    titleSize = (52 * scale).sp,
    titleLine = (59.8f * scale).sp,
    titleTracking = (-1.04f * scale).sp,
    subtitleSize = (26 * scale).sp,
    subtitleLine = (37.7f * scale).sp,
    gap = 14.dp * scale,
    actionTop = 22.dp * scale,
    actionGap = 16.dp * scale,
    actionHeight = 72.dp * scale,
    actionText = (26 * scale).sp,
    actionLine = (37.7f * scale).sp,
    actionIcon = 26.dp * scale,
    actionIconGap = 12.dp * scale,
    actionPadding = TvActionPadding * scale,
    actionShadow = 50.dp * scale,
    actionLift = 18.dp * scale,
    maxWidth = 1400.dp * scale,
    corner = 12.dp * scale,
)

@Composable
internal fun PlaybackEndPanel(
    style: PlaybackEndStyle,
    title: Card?,
    replay: () -> Unit,
    backToDetails: () -> Unit,
    moreLikeThis: (() -> Unit)? = null,
    insets: WindowInsets = WindowInsets(0, 0, 0, 0),
) {
    val initial = remember { FocusRequester() }
    val reveal = if (style.layout == PlaybackEndLayout.Tv) 1f else rememberArriveFade()
    val television = style.layout == PlaybackEndLayout.Tv
    PageMessage(
        Modifier.fillMaxSize().testTag(PlaybackEndPanelTag).alpha(reveal)
            .background(Color.Black.copy(alpha = style.scrim)).windowInsetsPadding(insets),
        restsIn = PaddingValues(0.dp),
        scrolls = !television,
    ) {
        Column(
            Modifier.widthIn(max = style.maxWidth).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(style.gap),
        ) {
            Text(
                "Finished watching",
                fontSize = style.eyebrowSize,
                lineHeight = style.eyebrowLine,
                fontWeight = FontWeight.SemiBold,
                color = Palette.secondary,
                textAlign = TextAlign.Center,
            )
            title?.title?.takeIf { it.isNotBlank() }?.let { heading ->
                Text(
                    heading,
                    fontSize = style.titleSize,
                    lineHeight = style.titleLine,
                    letterSpacing = style.titleTracking,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = if (television) 2 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            title?.subtitle?.takeIf { it.isNotBlank() }?.let { subtitle ->
                Text(
                    subtitle,
                    fontSize = style.subtitleSize,
                    lineHeight = style.subtitleLine,
                    color = Palette.secondary,
                    textAlign = TextAlign.Center,
                    maxLines = if (television) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val actions: @Composable () -> Unit = {
                PlaybackEndAction(style, PlaybackEndReplayLabel, Lucide.RotateCcw, primary = true, requester = initial, activate = replay)
                PlaybackEndAction(style, PlaybackEndDetailsLabel, icon = null, primary = false, requester = null, activate = backToDetails)
                moreLikeThis?.let { openRelated ->
                    PlaybackEndAction(style, PlaybackEndMoreLikeThisLabel, icon = null, primary = false, requester = null, activate = openRelated)
                }
            }
            if (style.layout == PlaybackEndLayout.Tv) {
                Row(Modifier.padding(top = style.actionTop), horizontalArrangement = Arrangement.spacedBy(style.actionGap)) {
                    actions()
                }
            } else {
                FlowRow(
                    Modifier.padding(top = style.actionTop).wrapContentWidth(),
                    horizontalArrangement = Arrangement.spacedBy(style.actionGap, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(style.actionGap),
                ) {
                    actions()
                }
            }
        }
    }
    LaunchedEffect(Unit) { initial.requestFocus() }
}

@Composable
private fun PlaybackEndAction(
    style: PlaybackEndStyle,
    label: String,
    icon: ImageVector?,
    primary: Boolean,
    requester: FocusRequester?,
    activate: () -> Unit,
) {
    val size = Modifier.heightIn(min = style.actionHeight)
    val ink: @Composable (Color) -> Unit = { color ->
        icon?.let { Icon(it, null, Modifier.size(style.actionIcon), tint = color); Spacer(Modifier.width(style.actionIconGap)) }
        ButtonLabel(label, color, style.actionText, lineHeight = style.actionLine,
            maxLines = if (style.layout == PlaybackEndLayout.Tv) 1 else Int.MAX_VALUE)
    }
    if (style.layout == PlaybackEndLayout.Tv) {
        val modifier = size.then(style.actionShadow?.let { radius ->
            Modifier.dropShadow(
                RoundedCornerShape(style.corner),
                Shadow(radius = radius, color = Color.Black.copy(alpha = .45f), offset = DpOffset(0.dp, style.actionLift)),
            )
        } ?: Modifier)
        val padding = PaddingValues(horizontal = style.actionPadding)
        if (primary) TvAction(modifier, style.scale, primary = true, requester = requester, activate = activate, contentPadding = padding) { color -> ink(color) }
        else TvGlassAction(modifier, style.scale, requester = requester, activate = activate, contentPadding = padding, background = Color.White.copy(alpha = .16f)) { color -> ink(color) }
    } else {
        val shape = RoundedCornerShape(style.corner)
        val modifier = size.then(requester?.let { Modifier.focusRequester(it) } ?: Modifier)
        val padding = PaddingValues(horizontal = style.actionPadding)
        val colors = if (primary) ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)
        else ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)
        Button(activate, modifier, shape = shape, contentPadding = padding, colors = colors) { ink(LocalContentColor.current) }
    }
}
