package org.viptv.app.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Play
import com.composables.icons.lucide.Plus
import com.composables.icons.lucide.Check
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.TitleLogo
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.app.theme.Scrim
import org.viptv.app.components.MediaMetadata
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.engine.wire.Card
import org.viptv.app.components.Button
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending

private val HeroPadding = 16.dp
private val ScrimAboveCopy = 104.dp

@Composable
internal fun PhoneHero(card: Card, play: (Card) -> Unit, save: (Card) -> Unit, saved: Boolean, carousel: HeroCarousel? = null) {
    val density = LocalDensity.current
    var copyTop by remember { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxWidth().heightIn(min = 470.dp).clip(RoundedCornerShape(16.dp)).background(Palette.surface)) {
        // The artwork and scrim are static while the list scrolls: composite them once and translate the cached layer.
        Box(Modifier.matchParentSize()) {
            val art = (card.landscape ?: card.poster)?.takeIf { it.isNotBlank() }
            if (art == null) HeroArtworkFallback(Modifier.fillMaxSize())
            else BufferedArtwork(art, Modifier.fillMaxSize(), onReady = { carousel?.artworkReady(it) },
                onError = { url, _ -> carousel?.artworkReady(url) })
            Box(Modifier.fillMaxSize().then(if (density.fontScale <= 1f) Modifier.background(Scrim.phoneHero)
                else Modifier.drawBehind { drawRect(Scrim.phoneHeroText(copyTop, ScrimAboveCopy.toPx(), size.height)) }))
        }
        Column(Modifier.fillMaxWidth().heightIn(min = 470.dp).padding(HeroPadding), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
            HeroCopyFade(card, Modifier.fillMaxWidth().onPlaced { copyTop = it.positionInParent().y + with(density) { HeroPadding.toPx() } },
                Alignment.BottomCenter) { shown ->
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val logoUrl = shown.logo?.takeIf { it.isNotBlank() }
                    TitleLogo(
                        logo = logoUrl,
                        title = shown.title,
                        contentAlignment = Alignment.BottomCenter,
                        logoModifier = Modifier.width(180.dp).heightIn(min = 100.dp, max = 120.dp),
                        logoAlignment = Alignment.BottomCenter,
                        contentScale = ContentScale.Fit,
                    ) {
                        Text(
                            shown.title,
                            fontSize = 28.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    MediaMetadata(shown, fontSize = 13f, lineHeight = 19f)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { play(shown) }, modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
                            if (shown.isPlayPending()) PendingActionSpinner(Modifier.size(16.dp), size = 16.dp, strokeWidth = 2.dp, color = Palette.background)
                            else Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Play", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                        val mutations = LocalPendingMutation.current
                        val target = saveTarget(shown)
                        val pending = mutations.isPending(target)
                        Button(onClick = { save(shown) }, modifier = Modifier.weight(1f).heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)) {
                            if (pending) MutationSpinner(18.dp) else Icon(if (saved) Lucide.Check else Lucide.Plus, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (pending) "Saving…" else "My List", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    MutationFailure(saveTarget(shown), Modifier.fillMaxWidth())
                }
            }
            carousel?.let { HeroIndicators(it.count, it.index, it.progress) }
        }
    }
}
