package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import com.composables.icons.lucide.ChevronDown
import com.composables.icons.lucide.Lucide
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.Button
import org.viptv.app.components.InputPopup
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.isPlayPending
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.saveActionLabel
import org.viptv.app.features.home.CHOOSE_SOURCE_LABEL
import org.viptv.app.features.sources.BEST_MATCH_MARKER
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.state.DetailSourcePreview
import org.viptv.app.state.resumableFraction
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

private val HeroPlayInk = Color(0xFF111113)
private val HeroPlayBarTrack = Color(0x2E111113)

internal data class DetailHeroActionModel(
    val title: Card,
    val playTarget: Card,
    val playLabel: String,
    val remainingLabel: String?,
    val resumeProgress: Float?,
    val playPending: Boolean,
    val restartTarget: Card?,
    val saved: Boolean,
    val saveLabel: String,
    val savePending: Boolean,
    val sourcePreview: DetailSourcePreview?,
    val directPlay: Boolean = false,
)

internal fun detailHeroActionModel(
    card: Card,
    resumeEpisode: Card? = null,
    saved: Boolean = false,
    playPending: Boolean = false,
    savePending: Boolean = false,
    canRestart: Boolean = false,
    sourcePreview: DetailSourcePreview? = null,
    playLabelOverride: String? = null,
    remainingOverride: String? = null,
): DetailHeroActionModel {
    val resume = resumeEpisode ?: card.takeIf(::resuming)
    val partway = resuming(resume)
    val playTarget = resume ?: card
    val directPlay = card.direct_play || playTarget.direct_play
    val progress = resume?.resumableFraction()?.toFloat()
    val remaining = remainingOverride ?: if (partway) remainingMinutesLabel(playTarget) else null
    val restart = if (canRestart) restartTarget(card, resumeEpisode) else null
    return DetailHeroActionModel(
        title = card,
        playTarget = if (directPlay && !playTarget.direct_play) playTarget.copy(direct_play = true) else playTarget,
        playLabel = playLabelOverride ?: heroPlayLabel(resume),
        remainingLabel = remaining,
        resumeProgress = progress,
        playPending = playPending,
        restartTarget = restart,
        saved = saved,
        saveLabel = saveActionLabel(saved),
        savePending = savePending,
        sourcePreview = if (directPlay) null else sourcePreview,
        directPlay = directPlay,
    )
}

@Composable
internal fun rememberDetailHeroActionModel(
    card: Card,
    resumeEpisode: Card? = null,
    saved: Boolean = false,
    canRestart: Boolean = false,
    sourcePreview: DetailSourcePreview? = null,
    playLabelOverride: String? = null,
    remainingOverride: String? = null,
): DetailHeroActionModel {
    val playTarget = (resumeEpisode ?: card.takeIf(::resuming)) ?: card
    val playPending = playTarget.isPlayPending()
    val savePending = LocalPendingMutation.current.isPending(saveTarget(card))
    return detailHeroActionModel(
        card = card,
        resumeEpisode = resumeEpisode,
        saved = saved,
        playPending = playPending,
        savePending = savePending,
        canRestart = canRestart,
        sourcePreview = sourcePreview,
        playLabelOverride = playLabelOverride,
        remainingOverride = remainingOverride,
    )
}

@Composable
internal fun DetailHeroResumeBar(
    progress: Float,
    modifier: Modifier = Modifier,
    trackColor: Color = HeroPlayBarTrack,
    fillColor: Color = HeroPlayInk,
    height: Dp = 3.dp,
    cornerRadius: Dp = 2.dp,
    minVisualFraction: Float = 0.02f,
    maxVisualFraction: Float = 0.98f,
) {
    val clamped = progress.coerceIn(0f, 1f)
    val visual = clamped.coerceIn(minVisualFraction, maxVisualFraction)
    Box(
        modifier
            .height(height)
            .clip(RoundedCornerShape(cornerRadius))
            .background(trackColor)
            .progressSemantics(clamped)
    ) {
        Box(
            Modifier
                .fillMaxWidth(visual)
                .fillMaxHeight()
                .clip(RoundedCornerShape(cornerRadius))
                .background(fillColor)
        )
    }
}

@Composable
internal fun DetailHeroPlayButton(
    actions: DetailHeroActionModel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    buttonModifier: Modifier = Modifier,
    minHeight: Dp = 44.dp,
    minContentWidth: Dp = 0.dp,
    horizontalPadding: Dp = 18.dp,
    barHorizontalInset: Dp = 15.dp,
    barBottomPadding: Dp = 4.dp,
    iconSize: Dp = 15.dp,
    labelSize: TextUnit = 15.sp,
    remainingSize: TextUnit = 13.sp,
    fillWidth: Boolean = false,
    centeredWithoutRemaining: Boolean = false,
    iconVector: ImageVector? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    val verticalPadding = if (actions.resumeProgress != null) 10.dp else 8.dp
    Box(modifier) {
        Button(
            onClick = onClick,
            modifier = buttonModifier.heightIn(min = minHeight),
            interactionSource = interactionSource,
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(start = horizontalPadding, end = horizontalPadding, top = 8.dp, bottom = verticalPadding),
            colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = HeroPlayInk),
        ) {
            val rowModifier = when {
                fillWidth -> Modifier.fillMaxWidth()
                minContentWidth > 0.dp -> Modifier.defaultMinSize(minWidth = minContentWidth)
                else -> Modifier
            }
            val spread = fillWidth || minContentWidth > 0.dp
            Row(
                rowModifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = when {
                    spread && actions.remainingLabel != null -> Arrangement.SpaceBetween
                    spread && centeredWithoutRemaining -> Arrangement.Center
                    spread -> Arrangement.Start
                    else -> Arrangement.spacedBy(8.dp)
                },
            ) {
                Row(
                    if (fillWidth) Modifier.weight(1f, fill = false) else Modifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (actions.playPending) {
                        PendingActionSpinner(Modifier.size(iconSize), size = iconSize, strokeWidth = 2.dp, color = HeroPlayInk)
                    } else if (iconVector != null) {
                        Icon(iconVector, null, Modifier.size(iconSize))
                    } else {
                        Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(iconSize))
                    }
                    Text(
                        keepEpisodeOnOneLine(actions.playLabel),
                        Modifier.semantics { text = AnnotatedString(actions.playLabel) },
                        fontSize = labelSize,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                actions.remainingLabel?.let { remaining ->
                    Spacer(Modifier.width(if (fillWidth) 8.dp else 16.dp))
                    Text(
                        remaining,
                        fontSize = remainingSize,
                        fontWeight = FontWeight.SemiBold,
                        color = HeroPlayInk.copy(alpha = 0.7f),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        actions.resumeProgress?.let { progress ->
            Box(Modifier.matchParentSize()) {
                DetailHeroResumeBar(
                    progress = progress,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = barHorizontalInset, end = barHorizontalInset, bottom = barBottomPadding)
                        .fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
internal fun DetailSourceSummaryPill(
    preview: DetailSourcePreview?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val facts = preview?.summaryFacts()
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .heightIn(min = 36.dp)
            .onFocusChanged { focused = it.isFocused }
            .insetFocusOutline(focused, 10.dp, width = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .pointerClickable(role = Role.Button, shape = RoundedCornerShape(10.dp), onClick = onClick)
            .semantics { contentDescription = CHOOSE_SOURCE_LABEL }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            facts != null -> {
                SourceQualityBadge(facts.quality)
                val suffix = if (preview.groups.bestMatchId != null) BEST_MATCH_MARKER else facts.count
                Text(
                    "${facts.provider} · $suffix",
                    Modifier.weight(1f, fill = false),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            preview != null && !preview.settled && !preview.failed -> {
                SkeletonBlock(38.dp, 17.dp, Color.White.copy(alpha = 0.14f))
                SkeletonBlock(142.dp, 14.dp, Color.White.copy(alpha = 0.14f))
            }
            else -> {
                Text(
                    CHOOSE_SOURCE_LABEL,
                    Modifier.weight(1f, fill = false),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(Lucide.ChevronDown, null, Modifier.size(16.dp), tint = Palette.secondary)
    }
}

@Composable
internal fun DetailHeroTooltip(
    visible: Boolean,
    label: String,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    Box {
        content()
        if (visible) {
            InputPopup(
                onDismissRequest = {},
                alignment = Alignment.TopCenter,
                offset = IntOffset(0, -with(density) { 36.dp.roundToPx() }),
                properties = PopupProperties(focusable = false),
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Palette.dialog)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        label,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Palette.text,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
