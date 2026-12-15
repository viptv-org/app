package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Plus
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.allowsTruncation
import org.viptv.app.components.MediaMetadata
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.saveActionLabel
import org.viptv.app.components.TitleLogo
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.features.home.BufferedArtwork
import org.viptv.app.format.providerText
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.app.theme.Scrim
import org.viptv.app.state.DetailSourcePreview
import org.viptv.engine.wire.Card
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.Button
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending

private val PhoneHeroArt = 300.dp
private val PhoneHeroHeader = 76.dp
private val PhoneHeroMetaLine = 19.dp

@Composable
internal fun PhoneDetailHero(card: Card, play: (Card) -> Unit, save: (Card) -> Unit = {}, saved: Boolean = false,
    resumeEpisode: Card? = null, sourcePreview: DetailSourcePreview? = null, chooseSource: (Card) -> Unit = play,
    playFromStart: ((Card) -> Unit)? = null, downloadEpisodes: List<Card> = emptyList(), downloadSeason: Long? = null) {
    val art = (card.landscape ?: card.poster)?.takeIf { it.isNotBlank() }
    Column(verticalArrangement = Arrangement.spacedBy((-60).dp)) {
        Box(Modifier.fillMaxWidth().height(PhoneHeroArt)) {
            if (art != null) {
                BufferedArtwork(art, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Scrim.phoneDetailArt))
            } else Box(Modifier.fillMaxSize().background(Palette.raised))
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val titleArea = Modifier.heightIn(min = PhoneHeroHeader)
            TitleLogo(card.logo, card.title, Modifier.fillMaxWidth().then(titleArea),
                logoModifier = Modifier.width(240.dp).height(PhoneHeroHeader)) {
                Text(card.title, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
            }
            Box(Modifier.fillMaxWidth().heightIn(min = PhoneHeroMetaLine)) { MediaMetadata(card, fontSize = 13f, lineHeight = 19f, kindFirst = true) }
            val resume = resumeEpisode ?: card.takeIf(::resuming)
            val progress = resume?.progress?.takeIf { resuming(resume) }
            val remaining = resume?.takeIf(::resuming)?.let(::remainingMinutesLabel)
            val label = heroPlayLabel(resume)
            val pending = (resume ?: card).isPlayPending()
            Box(Modifier.fillMaxWidth()) {
                Button(onClick = { play(resume ?: card) }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 19.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Color(0xFF111113))) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (remaining != null) Arrangement.SpaceBetween else Arrangement.Center) {
                        Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (pending) PendingActionSpinner(Modifier.size(16.dp), size = 16.dp, strokeWidth = 2.dp, color = Color(0xFF111113))
                            else Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(16.dp))
                            Text(label, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                        if (remaining != null) {
                            Spacer(Modifier.width(8.dp))
                            Text(remaining, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF111113).copy(alpha = .7f), maxLines = 1, softWrap = false)
                        }
                    }
                }
                progress?.let { fraction ->
                    Box(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, bottom = 5.dp)
                        .fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x2E111113))) {
                        Box(Modifier.fillMaxWidth(fraction.toFloat().coerceIn(.02f, .98f)).fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp)).background(Color(0xFF111113)))
                    }
                }
            }
            HeroRestart(card, resumeEpisode, playFromStart, fontSize = 14.sp)
            DetailSourceSummary(sourcePreview, open = { chooseSource(resume ?: card) })
            val mutations = LocalPendingMutation.current
            val mutationTarget = saveTarget(card)
            val saveLabel = saveActionLabel(saved)
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(76.dp)
                    .pointerClickable(role = Role.Button) { save(card) }
                    .semantics { contentDescription = saveLabel }, horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(44.dp).background(Color.White.copy(alpha = .08f), CircleShape), contentAlignment = Alignment.Center) {
                        if (mutations.isPending(mutationTarget)) MutationSpinner(22.dp)
                        else Icon(if (saved) Lucide.Check else Lucide.Plus, null, Modifier.size(22.dp), tint = Palette.text)
                    }
                    Text(if (mutations.isPending(mutationTarget)) "Saving…" else "My List", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Palette.body)
                }
                org.viptv.app.features.downloads.TitleDownloadAction(card, downloadEpisodes, downloadSeason,
                    org.viptv.app.features.downloads.TitleDownloadStyle.Phone)
            }
            MutationFailure(mutationTarget, Modifier.fillMaxWidth())
            card.description.providerText()?.let { Text(it, Modifier.allowsTruncation("title synopsis clamped to three lines"), fontSize = 14.sp, lineHeight = 21.sp, color = Palette.body,
                maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
            HeroStarring(card, 14.sp, 21.sp)
        }
    }
}
