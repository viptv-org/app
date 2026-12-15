package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.ChevronDown
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Play
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.RotateCcw
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.saveActionName
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.heroMetadataParts
import org.viptv.app.components.presentationBadges
import org.viptv.app.theme.Palette
import org.viptv.app.theme.Scrim
import org.viptv.engine.wire.Card
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.Button
import org.viptv.app.state.DetailSourcePreview
import org.viptv.app.state.saveTarget
import org.viptv.app.components.IconButton
import org.viptv.app.components.TitleLogo
import org.viptv.app.features.home.BufferedArtwork
import org.viptv.app.features.home.CHOOSE_SOURCE_LABEL
import org.viptv.app.features.sources.BEST_MATCH_MARKER
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.viptv.app.format.providerText

@Composable
internal fun DesktopDetailHero(card: Card, play: (Card) -> Unit, save: (Card) -> Unit, saved: Boolean,
    playFromStart: ((Card) -> Unit)? = null, chooseSource: (Card) -> Unit = play, sourcePreview: DetailSourcePreview? = null,
    resumeEpisode: Card? = null, downloadEpisodes: List<Card> = emptyList(), downloadSeason: Long? = null) {
    val landscape = card.landscape?.takeIf { it.isNotBlank() }
    val poster = card.poster?.takeIf { it.isNotBlank() }
    val backdrop = landscape ?: poster
    val posterOnly = landscape == null && poster != null
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 880.dp
        val artWidth = ((maxWidth - 80.dp - 48.dp) * 0.50f).coerceIn(280.dp, 682.dp)
        backdrop?.let { url ->
            AsyncImage(url, null, Modifier.matchParentSize().blur(60.dp), contentScale = ContentScale.Crop)
        }
        Box(Modifier.matchParentSize().background(Scrim.desktopDetail))
        if (stacked) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp)) {
                when {
                    landscape != null -> Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp))
                        .background(Palette.surface)) {
                        BufferedArtwork(landscape, Modifier.fillMaxSize())
                    }
                    posterOnly -> Box(Modifier.width(160.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp))
                        .background(Palette.surface)) {
                        BufferedArtwork(poster, Modifier.fillMaxSize())
                    }
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DesktopTitleArt(card)
                    DesktopMetaLine(card)
                    card.description.providerText()?.let { Text(it, Modifier.allowsTruncation("title synopsis clamped to three lines"), fontSize = 15.sp, lineHeight = (15 * 1.45).sp, color = Palette.body,
                        maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    HeroStarring(card, 14.sp, 20.sp)
                    DesktopHeroActions(card, resumeEpisode, play, save, saved, playFromStart, chooseSource, sourcePreview, downloadEpisodes, downloadSeason)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 40.dp),
                horizontalArrangement = Arrangement.spacedBy(48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DesktopTitleArt(card)
                    DesktopMetaLine(card)
                    card.description.providerText()?.let { Text(it, Modifier.allowsTruncation("title synopsis clamped to three lines"), fontSize = 15.sp, lineHeight = (15 * 1.45).sp, color = Palette.body,
                        maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    HeroStarring(card, 14.sp, 20.sp)
                    DesktopHeroActions(card, resumeEpisode, play, save, saved, playFromStart, chooseSource, sourcePreview, downloadEpisodes, downloadSeason)
                }
                when {
                    landscape != null -> Box(Modifier.width(artWidth).aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp))
                        .background(Palette.surface)) {
                        BufferedArtwork(landscape, Modifier.fillMaxSize())
                    }
                    posterOnly -> Box(Modifier.width(200.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp))
                        .background(Palette.surface)) {
                        BufferedArtwork(poster, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopTitleArt(card: Card) {
    TitleLogo(card.logo, card.title, logoModifier = Modifier.widthIn(max = 320.dp).heightIn(max = 132.dp)) {
        Text(card.title, fontSize = 44.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold,
            color = Palette.text, maxLines = if (card.logo != null) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopMetaLine(card: Card) {
    val parts = card.heroMetadataParts()
    val badges = card.presentationBadges()
    if (parts.isEmpty() && badges.isEmpty()) return
    FlowRow(Modifier.wrapContentWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        parts.forEachIndexed { index, part ->
            if (index > 0) Text("·", color = Palette.tertiary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(part, color = Palette.body, fontSize = 14.sp, fontWeight = FontWeight.Medium, softWrap = false)
        }
        badges.forEach { DesktopMetaChip(it) }
    }
}

@Composable
private fun DesktopMetaChip(value: String) {
    Box(Modifier.heightIn(min = 19.dp).padding(horizontal = 2.dp)) {
        Text(value, Modifier.wrapContentSize(Alignment.Center).heightIn(min = 19.dp).padding(horizontal = 4.dp),
            fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.02.sp, color = Palette.body)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopHeroActions(card: Card, resumeEpisode: Card?, play: (Card) -> Unit, save: (Card) -> Unit, saved: Boolean,
    playFromStart: ((Card) -> Unit)?, chooseSource: (Card) -> Unit, sourcePreview: DetailSourcePreview?, downloadEpisodes: List<Card>, downloadSeason: Long?) {
    val actions = rememberDetailHeroActionModel(
        card = card,
        resumeEpisode = resumeEpisode,
        saved = saved,
        canRestart = playFromStart != null,
        sourcePreview = sourcePreview,
    )
    val mutationTarget = saveTarget(card)
    val playInteractions = remember { MutableInteractionSource() }
    val playFocused by playInteractions.collectIsFocusedAsState()
    val saveInteractions = remember { MutableInteractionSource() }
    val saveFocused by saveInteractions.collectIsFocusedAsState()
    val saveHovered by saveInteractions.collectIsHoveredAsState()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            DetailHeroPlayButton(
                actions = actions,
                onClick = { play(actions.playTarget) },
                buttonModifier = Modifier.widthIn(min = 250.dp)
                    .insetFocusOutline(playFocused, 12.dp, width = 2.dp, darkGap = 1.5.dp),
                minHeight = 44.dp,
                minContentWidth = 214.dp,
                horizontalPadding = 18.dp,
                barHorizontalInset = 15.dp,
                barBottomPadding = 4.dp,
                iconSize = 15.dp,
                labelSize = 15.sp,
                remainingSize = 13.sp,
                iconVector = Lucide.Play,
                interactionSource = playInteractions,
            )
            DetailHeroTooltip(
                visible = saveHovered || saveFocused,
                label = if (actions.savePending) "Saving…" else actions.saveLabel,
            ) {
                IconButton(onClick = { save(card) },
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(22.dp))
                        .insetFocusOutline(saveFocused, 22.dp, width = 2.dp)
                        .background(Color.White.copy(alpha = 0.12f)).saveActionName(actions.saved),
                    interactionSource = saveInteractions) {
                    if (actions.savePending) MutationSpinner(22.dp, scale = 1f)
                    else Icon(if (actions.saved) Lucide.Check else Lucide.Plus, null, Modifier.size(22.dp), tint = Palette.text)
                }
            }
            org.viptv.app.features.downloads.TitleDownloadAction(card, downloadEpisodes, downloadSeason,
                org.viptv.app.features.downloads.TitleDownloadStyle.Desktop)
            DesktopHeroRestart(actions, playFromStart)
        }
        MutationFailure(mutationTarget)
        if (!actions.directPlay) DetailSourceSummaryPill(actions.sourcePreview) { chooseSource(actions.playTarget) }
    }
}

@Composable
private fun DesktopHeroRestart(actions: DetailHeroActionModel, playFromStart: ((Card) -> Unit)?) {
    val restart = actions.restartTarget ?: return
    val start = playFromStart ?: return
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    DetailHeroTooltip(visible = hovered || focused, label = RESTART_LABEL) {
        IconButton(onClick = { start(restart) },
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(22.dp))
                .insetFocusOutline(focused, 22.dp, width = 2.dp)
                .background(Color.White.copy(alpha = 0.12f))
                .semantics { contentDescription = RESTART_LABEL },
            interactionSource = interactions) {
            Icon(Lucide.RotateCcw, null, Modifier.size(20.dp), tint = Palette.text)
        }
    }
}
