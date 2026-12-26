package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.*
import com.composables.icons.lucide.*
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TvRetryLabel
import org.viptv.app.components.TvRetryPadding
import org.viptv.app.components.saveActionName
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.TvAction
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.tvHold
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.hasTvMediaMetadata
import org.viptv.app.theme.LocalShowRatings
import org.viptv.app.features.home.CHOOSE_SOURCE_LABEL
import org.viptv.app.features.sources.BEST_MATCH_MARKER
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.state.DetailSourcePreview
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card

internal const val TV_DETAIL_HERO_TAG = "tv-detail-hero"
internal const val TV_DETAIL_HERO_ACTIONS_TAG = "tv-detail-hero-actions"

@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun TvDetailHero(card: Card, extras: TvDetailExtras, scale: Float, play: () -> Unit,
    save: () -> Unit, trailer: () -> Unit, restart: (() -> Unit)?, first: FocusRequester, down: FocusRequester?, requestInitialFocus: Boolean,
    saved: Boolean = false, downAction: (() -> Unit)? = null, hold: (() -> Unit)? = null,
    chooseSource: (() -> Unit)? = null, sourcePreview: DetailSourcePreview? = null) {
    val series = card.identity.kind == "series"
    val actions = rememberDetailHeroActionModel(
        card = card,
        resumeEpisode = extras.resume,
        saved = saved,
        canRestart = restart != null,
        sourcePreview = sourcePreview,
        playLabelOverride = extras.resumeLabel,
        remainingOverride = extras.remaining,
    )
    val mutations = LocalPendingMutation.current
    val mutationTarget = saveTarget(card)
    val failure = mutations.failure(mutationTarget)
    org.viptv.app.components.TvRequestedFocus(first, card.identity, requestInitialFocus)
    Column(Modifier.fillMaxWidth().heightIn(min = 816.dp * scale).testTag(TV_DETAIL_HERO_TAG).clipToBounds().padding(start = 96.dp * scale).onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionDown && downAction != null) {
            downAction(); true
        } else false
    }) {
        val logo = !card.logo.isNullOrBlank()
        Spacer(Modifier.height(((if (series) 250 else 220) - if (logo) 56 else 0).dp * scale))
        Box(Modifier.width(800.dp * scale).heightIn(min = (if (series) 134 else 190).dp * scale), contentAlignment = Alignment.BottomStart) {
            TitleLogo(card.logo, card.title,
                Modifier.fillMaxWidth(),
                contentAlignment = Alignment.BottomStart,
                logoModifier = Modifier.width((if (series) 460 else 260).dp * scale).height((if (series) 134 else 190).dp * scale),
                logoAlignment = Alignment.BottomStart) {
                if (!logo) Text(card.title, fontSize = (52 * scale).sp, lineHeight = (60 * scale).sp,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (logo) {
            Spacer(Modifier.height(12.dp * scale))
            TvDetailTitleText(card.title, scale, Modifier.width(800.dp * scale))
        }
        val hasMetadata = card.hasTvMediaMetadata(includeRating = LocalShowRatings.current)
        val description = card.description?.ifBlank { null }
        val hasStarring = card.heroStarring() != null
        if (hasMetadata) {
            Spacer(Modifier.height((if (series) 26 else 22).dp * scale))
            TvDetailMetadata(card, scale)
        }
        if (description != null) {
            Spacer(Modifier.height(20.dp * scale))
            Box(Modifier.width(800.dp * scale)) {
                Text(description, Modifier.allowsTruncation("TV title synopsis clamped to three lines"),
                    fontSize = (26 * scale).sp, lineHeight = (37.7f * scale).sp, color = Palette.body,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (hasStarring) {
            Spacer(Modifier.height(13.dp * scale))
            HeroStarring(card, (22 * scale).sp, (30 * scale).sp, Modifier.width(800.dp * scale))
        }
        Spacer(Modifier.height(32.dp * scale))
        FlowRow(
            Modifier.testTag(TV_DETAIL_HERO_ACTIONS_TAG).padding(end = 96.dp * scale),
            horizontalArrangement = Arrangement.spacedBy(20.dp * scale),
            verticalArrangement = Arrangement.spacedBy(16.dp * scale),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TvAction(Modifier.widthIn(min = (if (extras.resume != null) 420 else 260).dp * scale).width(IntrinsicSize.Max).heightIn(min = 72.dp * scale)
                .then(if (!actions.directPlay && hold != null) Modifier.tvHold(onHold = hold) else Modifier)
                .focusProperties { if (down != null) this.down = down; left = FocusRequester.Cancel },
                scale = scale, primary = true, ring = false, requester = first, activate = play,
                contentPadding = PaddingValues(horizontal = 28.dp * scale)) { tint ->
                Box(Modifier.fillMaxWidth().heightIn(min = 52.dp * scale)) {
                    Row(Modifier.align(Alignment.Center).fillMaxWidth().padding(vertical = (if (actions.resumeProgress == null) 0 else 10).dp * scale),
                        if (actions.remainingLabel == null) Arrangement.Center else Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (actions.playPending) PendingActionSpinner(Modifier.size(24.dp * scale), size = 24.dp * scale, strokeWidth = 3.dp * scale, color = tint)
                            else Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(24.dp * scale), tint)
                            Spacer(Modifier.width(12.dp * scale))
                            Text(actions.playLabel, color = tint, fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                        actions.remainingLabel?.let { Text(it, Modifier.padding(start = 54.dp * scale), color = tint.copy(alpha = 0.7f), fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) }
                    }
                    actions.resumeProgress?.let { progress ->
                        // Drawn, not a Material indicator: that one inflates its box to 24 and draws through the label.
                        DetailHeroResumeBar(
                            progress = progress,
                            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
                            trackColor = tint.copy(alpha = 0.2f),
                            fillColor = tint,
                            height = 4.dp * scale,
                            cornerRadius = 2.dp * scale,
                            minVisualFraction = 0f,
                            maxVisualFraction = 1f,
                        )
                    }
                }
            }
            if (!actions.directPlay && chooseSource != null) {
                TvAction(
                    Modifier.heightIn(min = 72.dp * scale).semantics { contentDescription = CHOOSE_SOURCE_LABEL },
                    scale = scale,
                    ring = false,
                    activate = chooseSource,
                    contentPadding = PaddingValues(horizontal = 24.dp * scale),
                ) { ink ->
                    Icon(Lucide.Server, null, Modifier.size(24.dp * scale), ink)
                    Spacer(Modifier.width(12.dp * scale))
                    Text(
                        BEST_MATCH_MARKER,
                        color = ink,
                        fontSize = (24 * scale).sp,
                        lineHeight = (30 * scale).sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            val retry = mutations.canRetry(mutationTarget)
            // One control through every state, so the remote stays on it.
            TvAction(
                modifier = Modifier.heightIn(min = 72.dp * scale).then(if (retry) Modifier else Modifier.saveActionName(actions.saved)),
                scale = scale,
                cornerRadius = 36.dp * scale,
                ring = false,
                activate = { if (retry) mutations.retry(mutationTarget) else save() },
                contentPadding = PaddingValues(horizontal = TvRetryPadding * scale),
            ) { ink ->
                if (retry) TvRetryLabel(ink, scale)
                else if (actions.savePending) MutationSpinner(30.dp, scale = scale, strokeWidth = 3.dp)
                else Icon(if (actions.saved) Lucide.Check else Lucide.Plus, null, Modifier.size(30.dp * scale), ink)
                Spacer(Modifier.width(12.dp * scale))
                TvHeroActionLabel(if (actions.savePending) "Saving…" else actions.saveLabel, ink, scale)
            }
            if (actions.restartTarget != null && restart != null) {
                TvAction(
                    modifier = Modifier.heightIn(min = 72.dp * scale).semantics { contentDescription = RESTART_LABEL },
                    scale = scale,
                    cornerRadius = 36.dp * scale,
                    ring = false,
                    activate = restart,
                    contentPadding = PaddingValues(horizontal = 24.dp * scale),
                ) { ink ->
                    Icon(Lucide.RotateCcw, null, Modifier.size(30.dp * scale), ink)
                    Spacer(Modifier.width(12.dp * scale))
                    TvHeroActionLabel(RESTART_LABEL, ink, scale)
                }
            }
        }
        failure?.let {
            Spacer(Modifier.height(14.dp * scale))
            MutationFailure(mutationTarget, Modifier.width(800.dp * scale), scale = scale * 1.7f, retry = false)
        }
        Spacer(Modifier.height(32.dp * scale))
    }
}

@Composable
private fun TvHeroActionLabel(label: String, ink: androidx.compose.ui.graphics.Color, scale: Float) {
    Text(label, color = ink, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Bold,
        maxLines = 1, softWrap = false)
}
