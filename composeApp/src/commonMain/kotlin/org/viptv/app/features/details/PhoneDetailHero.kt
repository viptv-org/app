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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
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
import org.viptv.app.components.hasMediaMetadata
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
    playFromStart: ((Card) -> Unit)? = null, downloadEpisodes: List<Card> = emptyList(), downloadSeason: Long? = null,
    busy: Boolean = false) {
    val landscape = card.landscape?.takeIf { it.isNotBlank() }
    val poster = card.poster?.takeIf { it.isNotBlank() }
    val posterOnly = landscape == null && poster != null
    val overlapHeader = landscape != null || (poster == null && busy)
    val hasMetadata = card.hasMediaMetadata(kindFirst = true)
    Column(verticalArrangement = Arrangement.spacedBy(if (overlapHeader) (-60).dp else 16.dp)) {
        when {
            landscape != null -> Box(Modifier.fillMaxWidth().height(PhoneHeroArt)) {
                BufferedArtwork(landscape, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Scrim.phoneDetailArt))
            }
            posterOnly -> Box(Modifier.fillMaxWidth().height(264.dp)) {
                AsyncImage(poster, null, Modifier.fillMaxSize().blur(40.dp), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Scrim.phoneDetailArt))
                Box(Modifier.align(Alignment.BottomCenter).padding(top = 60.dp, bottom = 12.dp)
                    .height(192.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Palette.surface)) {
                    BufferedArtwork(poster, Modifier.fillMaxSize())
                }
            }
            busy -> Box(Modifier.fillMaxWidth().height(PhoneHeroArt).background(Palette.raised))
            else -> Spacer(Modifier.height(60.dp))
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val titleArea = if (busy || card.logo != null) Modifier.heightIn(min = PhoneHeroHeader) else Modifier
            TitleLogo(card.logo, card.title, Modifier.fillMaxWidth().then(titleArea),
                logoModifier = Modifier.width(240.dp).height(PhoneHeroHeader)) {
                Text(card.title, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold)
            }
            if (hasMetadata || busy) {
                Box(Modifier.fillMaxWidth().then(if (busy) Modifier.heightIn(min = PhoneHeroMetaLine) else Modifier)) {
                    MediaMetadata(card, fontSize = 13f, lineHeight = 19f, kindFirst = true)
                }
            }
            val actions = rememberDetailHeroActionModel(
                card = card,
                resumeEpisode = resumeEpisode,
                saved = saved,
                canRestart = playFromStart != null,
                sourcePreview = sourcePreview,
            )
            DetailHeroPlayButton(
                actions = actions,
                onClick = { play(actions.playTarget) },
                modifier = Modifier.fillMaxWidth(),
                buttonModifier = Modifier.fillMaxWidth(),
                minHeight = 50.dp,
                horizontalPadding = 19.dp,
                barHorizontalInset = 16.dp,
                barBottomPadding = 5.dp,
                iconSize = 16.dp,
                labelSize = 16.sp,
                remainingSize = 14.sp,
                fillWidth = true,
                centeredWithoutRemaining = true,
            )
            HeroRestart(actions, playFromStart, fontSize = 14.sp)
            if (!actions.directPlay) DetailSourceSummary(actions.sourcePreview, open = { chooseSource(actions.playTarget) })
            val mutationTarget = saveTarget(card)
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(76.dp)
                    .pointerClickable(role = Role.Button) { save(card) }
                    .semantics { contentDescription = actions.saveLabel }, horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(44.dp).background(Color.White.copy(alpha = .08f), CircleShape), contentAlignment = Alignment.Center) {
                        if (actions.savePending) MutationSpinner(22.dp)
                        else Icon(if (actions.saved) Lucide.Check else Lucide.Plus, null, Modifier.size(22.dp), tint = Palette.text)
                    }
                    Text(if (actions.savePending) "Saving…" else "My List", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Palette.body)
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
