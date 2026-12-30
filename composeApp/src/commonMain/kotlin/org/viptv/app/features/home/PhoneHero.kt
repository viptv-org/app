package org.viptv.app.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.components.*
import org.viptv.app.components.Button
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import kotlin.math.abs

internal val PhoneHeroMinHeight = 448.dp

private fun phoneShade(extraTextScale: Float) = Brush.verticalGradient(
    0f to Palette.background.copy(.45f),
    .15f to Color.Transparent,
    (.34f - .13f * extraTextScale) to Color.Transparent,
    (.55f - .16f * extraTextScale) to Palette.background.copy(.67f),
    .76f to Palette.background,
)

@Composable
internal fun PhoneHero(card: Card, play: (Card) -> Unit, save: (Card) -> Unit, saved: Boolean,
    carousel: HeroCarousel? = null, open: (Card) -> Unit = {}) {
    val latest by rememberUpdatedState(carousel)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val swipe = if (carousel?.select == null || carousel.count < 2) Modifier else
        Modifier.pointerInput(rtl, carousel.count) {
            val threshold = 40.dp.toPx()
            var travel = 0f
            detectHorizontalDragGestures(onDragStart = { travel = 0f }, onDragEnd = {
                val value = latest ?: return@detectHorizontalDragGestures
                if (abs(travel) >= threshold && value.count > 1) {
                    val step = if ((travel < 0) != rtl) 1 else -1
                    value.select?.invoke((value.index + step + value.count) % value.count)
                }
            }) { _, distance -> travel += distance }
        }
    val url = card.landscape?.takeIf(String::isNotBlank) ?: card.poster?.takeIf(String::isNotBlank)
    var failed by remember(url) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().then(swipe).background(Palette.background)) {
        if (url == null || failed) HeroArtworkFallback(Modifier.matchParentSize())
        else BufferedArtwork(url, Modifier.matchParentSize(), Alignment.TopCenter,
            onReady = { latest?.artworkReady(it) },
            onError = { source, _ -> failed = true; latest?.artworkReady(source) })
        val extra = (LocalDensity.current.fontScale - 1f).coerceIn(0f, 1f)
        Box(Modifier.matchParentSize().background(remember(extra) { phoneShade(extra) }))
        Column(Modifier.fillMaxWidth().heightIn(min = PhoneHeroMinHeight).padding(start = 18.dp, end = 18.dp, top = 158.dp),
            verticalArrangement = Arrangement.Bottom) {
            HeroCopyFade(card, Modifier.fillMaxWidth(), Alignment.BottomStart) { shown ->
                Column {
                    TitleLogo(shown.logo, shown.title, Modifier.heightIn(min = 109.dp),
                        contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart,
                        logoModifier = Modifier.size(292.dp, 109.dp)) {
                        Text(shown.title, Modifier.allowsTruncation("Full title in More info"),
                            fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(16.dp))
                    TvMediaMetadata(shown, .52f, lineHeight = 35f, starColor = PremiereGold)
                    shown.description?.takeIf(String::isNotBlank)?.let { story ->
                        Spacer(Modifier.height(9.dp))
                        Text(story, Modifier.fillMaxWidth().allowsTruncation("Full synopsis in More info")
                            .pointerClickable(onClickLabel = "More info") { open(shown) }, color = Palette.body,
                            fontSize = 13.5.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            PhoneActions(card, play, save, saved, open)
            MutationFailure(saveTarget(card), Modifier.fillMaxWidth())
            if (carousel != null && carousel.count > 1) {
                HeroIndicators(carousel.count, carousel.index, carousel.progress,
                    Modifier.align(Alignment.CenterHorizontally).padding(top = 16.dp, bottom = 8.dp),
                    activeColor = Palette.accent)
            }
        }
    }
}

@Composable
private fun PhoneActions(card: Card, play: (Card) -> Unit, save: (Card) -> Unit, saved: Boolean, open: (Card) -> Unit) {
    val mutations = LocalPendingMutation.current
    val pending = mutations.isPending(saveTarget(card))
    val secondary = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)
    val padding = PaddingValues(horizontal = 5.dp, vertical = 9.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Button({ play(card) }, Modifier.weight(1.07f).heightIn(min = 46.dp), shape = CircleShape, contentPadding = padding,
            colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
            if (card.isPlayPending()) PendingActionSpinner(Modifier.size(17.dp), size = 17.dp, strokeWidth = 2.dp, color = Palette.background)
            else Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
            Text("Play", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Button({ save(card) }, Modifier.weight(1f).heightIn(min = 46.dp).saveActionName(saved), shape = CircleShape,
            colors = secondary, contentPadding = padding) {
            if (pending) MutationSpinner(18.dp)
            else Icon(if (saved) Lucide.Check else Lucide.Plus, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (pending) "Saving…" else "My List", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Button({ open(card) }, Modifier.size(46.dp), shape = CircleShape, contentPadding = PaddingValues(0.dp), colors = secondary) {
            Icon(Lucide.Info, "More info", Modifier.size(21.dp))
        }
    }
}
