package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
    val art = card.landscape ?: card.poster
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 880.dp
        val artWidth = ((maxWidth - 80.dp - 48.dp) * 0.50f).coerceIn(280.dp, 682.dp)
        art?.let { url ->
            AsyncImage(url, null, Modifier.matchParentSize().blur(60.dp), contentScale = ContentScale.Crop)
        }
        Box(Modifier.matchParentSize().background(Scrim.desktopDetail))
        if (stacked) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp)) {
                art?.let { url ->
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp))
                        .background(Palette.surface)) {
                        BufferedArtwork(url, Modifier.fillMaxSize())
                    }
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    DesktopTitleArt(card)
                    DesktopMetaLine(card)
                    card.description.providerText()?.let { Text(it, fontSize = 15.sp, lineHeight = (15 * 1.45).sp, color = Palette.body,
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
                    card.description.providerText()?.let { Text(it, fontSize = 15.sp, lineHeight = (15 * 1.45).sp, color = Palette.body,
                        maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    HeroStarring(card, 14.sp, 20.sp)
                    DesktopHeroActions(card, resumeEpisode, play, save, saved, playFromStart, chooseSource, sourcePreview, downloadEpisodes, downloadSeason)
                }
                art?.let { url ->
                    Box(Modifier.width(artWidth).aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp))
                        .background(Palette.surface)) {
                        BufferedArtwork(url, Modifier.fillMaxSize())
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
    FlowRow(Modifier.wrapContentWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        parts.forEachIndexed { index, part ->
            if (index > 0) Text("·", color = Palette.tertiary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(part, color = Palette.body, fontSize = 14.sp, fontWeight = FontWeight.Medium, softWrap = false)
        }
        card.presentationBadges().forEach { DesktopMetaChip(it) }
    }
}

@Composable
private fun DesktopMetaChip(value: String) {
    Box(Modifier.heightIn(min = 19.dp).padding(horizontal = 2.dp)) {
        Text(value, Modifier.wrapContentSize(Alignment.Center).heightIn(min = 19.dp).padding(horizontal = 4.dp),
            fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.02.sp, color = Palette.body)
    }
}

@Composable
private fun DesktopHeroActions(card: Card, resumeEpisode: Card?, play: (Card) -> Unit, save: (Card) -> Unit, saved: Boolean,
    playFromStart: ((Card) -> Unit)?, chooseSource: (Card) -> Unit, sourcePreview: DetailSourcePreview?, downloadEpisodes: List<Card>, downloadSeason: Long?) {
    val resumeCard = resumeEpisode ?: card.takeIf(::resuming)
    val progress = resumeCard?.progress
    val partway = resuming(resumeCard)
    val remaining = if (partway) remainingMinutes(resumeCard ?: card) else null
    val pending = (resumeCard ?: card).isPlayPending()
    val mutations = LocalPendingMutation.current
    val mutationTarget = saveTarget(card)
    val playInteractions = remember { MutableInteractionSource() }
    val playFocused by playInteractions.collectIsFocusedAsState()
    val saveInteractions = remember { MutableInteractionSource() }
    val saveFocused by saveInteractions.collectIsFocusedAsState()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Button(onClick = { play(resumeCard ?: card) },
                    modifier = Modifier.width(250.dp).heightIn(min = 44.dp)
                        .insetFocusOutline(playFocused, 12.dp, width = 2.dp, darkGap = 1.5.dp),
                    interactionSource = playInteractions,
                    shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Color(0xFF111113))) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (pending) PendingActionSpinner(Modifier.size(15.dp), size = 15.dp, strokeWidth = 2.dp, color = Color(0xFF111113))
                        else Icon(Lucide.Play, null, Modifier.size(15.dp))
                        Text(heroPlayLabel(resumeCard),
                            fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (remaining != null) {
                            Spacer(Modifier.weight(1f))
                            Text(remaining, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF111113).copy(alpha = 0.7f))
                        }
                    }
                }
                if (partway) {
                    val fraction = progress!!.toFloat().coerceIn(0.02f, 0.98f)
                    Box(Modifier.width(250.dp).padding(start = 15.dp, end = 15.dp, bottom = 4.dp).align(Alignment.BottomStart)
                        .height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x2E111113))) {
                        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(Color(0xFF111113)))
                    }
                }
            }
            IconButton(onClick = { save(card) },
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(22.dp))
                    .insetFocusOutline(saveFocused, 22.dp, width = 2.dp)
                    .background(Color.White.copy(alpha = 0.12f)).saveActionName(saved),
                interactionSource = saveInteractions) {
                if (mutations.isPending(mutationTarget)) MutationSpinner(22.dp, scale = 1f)
                else Icon(if (saved) Lucide.Check else Lucide.Plus, null, Modifier.size(22.dp), tint = Palette.text)
            }
            org.viptv.app.features.downloads.TitleDownloadAction(card, downloadEpisodes, downloadSeason,
                org.viptv.app.features.downloads.TitleDownloadStyle.Desktop)
            DesktopHeroRestart(card, resumeEpisode, playFromStart)
        }
        MutationFailure(mutationTarget)
        DesktopSourceSummaryPill(sourcePreview) { chooseSource(resumeCard ?: card) }
    }
}

@Composable
private fun DesktopHeroRestart(card: Card, resumeEpisode: Card?, playFromStart: ((Card) -> Unit)?) {
    val restart = restartTarget(card, resumeEpisode) ?: return
    val start = playFromStart ?: return
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    IconButton(onClick = { start(restart) },
        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(22.dp))
            .insetFocusOutline(focused, 22.dp, width = 2.dp)
            .background(Color.White.copy(alpha = 0.12f))
            .semantics { contentDescription = RESTART_LABEL },
        interactionSource = interactions) {
        Icon(Lucide.RotateCcw, null, Modifier.size(20.dp), tint = Palette.text)
    }
}

@Composable
private fun DesktopSourceSummaryPill(preview: DetailSourcePreview?, onClick: () -> Unit) {
    val facts = preview?.summaryFacts()
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.heightIn(min = 36.dp)
        .onFocusChanged { focused = it.isFocused }
        .insetFocusOutline(focused, 10.dp, width = 2.dp)
        .clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.12f))
        .pointerClickable(role = Role.Button, shape = RoundedCornerShape(10.dp), onClick = onClick)
        .semantics { contentDescription = CHOOSE_SOURCE_LABEL }
        .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        when {
            facts != null -> {
                SourceQualityBadge(facts.quality)
                val suffix = if (preview.groups.bestMatchId != null) BEST_MATCH_MARKER else facts.count
                Text("${facts.provider} · $suffix", Modifier.weight(1f, fill = false),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            preview != null && !preview.settled && !preview.failed -> {
                SkeletonBlock(38.dp, 17.dp, Color.White.copy(alpha = 0.14f))
                SkeletonBlock(142.dp, 14.dp, Color.White.copy(alpha = 0.14f))
            }
            else -> {
                Text(CHOOSE_SOURCE_LABEL, Modifier.weight(1f, fill = false),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Lucide.ChevronDown, null, Modifier.size(16.dp), tint = Palette.secondary)
    }
}

private fun remainingMinutes(card: Card): String? {
    val progress = card.progress ?: 0.0
    val runtime = card.metadata?.runtime_minutes ?: return null
    val remaining = kotlin.math.round((1.0 - progress) * runtime)
    return if (remaining > 0) "${remaining}m left" else "Almost done"
}
