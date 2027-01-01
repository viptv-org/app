package org.viptv.app.features.home

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.drawFocusOutline
import org.viptv.app.components.focusLift
import org.viptv.app.components.rememberPictureChoice
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.connection.ViptvClientIdentity
import org.viptv.app.theme.Palette
import org.viptv.app.components.motionSpec
import org.viptv.engine.wire.Card

internal const val TV_HERO_PRIME_TAG = "tv-hero-translation-prime"

@Composable
internal fun TvHomeBackdrop(card: Card?, browsing: Boolean, portrait: Boolean = false, hero: Card? = card, heroReady: (String?) -> Unit = {},
    prepared: TvBillboardSelection? = null, platform: () -> ClientPlatform = { ViptvClientIdentity.platform }) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.background)) {
        val scale = maxWidth / 1920.dp
        var lastPortrait by remember { mutableStateOf<Card?>(null) }
        var lastLandscape by remember { mutableStateOf<Card?>(null) }
        SideEffect {
            if (browsing) {
                if (portrait) lastPortrait = card else lastLandscape = card
            }
        }
        val portraitCard = if (portrait && (browsing || prepared != null)) card else lastPortrait
        val landscapeCard = if (!portrait && (browsing || prepared != null)) card else lastLandscape
        val format = animateFloatAsState(if (portrait) 1f else 0f, motionSpec(tween(180)), label = "Artwork format")
        val motion = animateFloatAsState(if (browsing) 1f else 0f, motionSpec(tween(220, easing = CubicBezierEasing(.2f, 0f, 0f, 1f))), label = "Hero artwork departure")
        // Pixels move in the graphics layers. Invalidate the artwork drawing
        // only when it becomes visible or completely covered.
        val heroVisible by remember(motion) { derivedStateOf { motion.value < 1f } }
        val browseVisible by remember(motion) { derivedStateOf { motion.value > 0f } }
        val landscapeVisible by remember(format) { derivedStateOf { format.value < 1f } }
        val portraitVisible by remember(format) { derivedStateOf { format.value > 0f } }
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = if (heroVisible) 1f else 0f
            translationY = -12.dp.toPx() * scale * motion.value
            clip = true
        }) {
            PremiereArtwork(hero, Modifier.fillMaxSize(), television = true, onReady = heroReady)
        }
        if (!browsing && !browseVisible && prepared == null) return@BoxWithConstraints
        // Render the actual entry art and elevated card behind the opaque
        // hero once. On first use even a decoded image needs a texture,
        // and Android has to compile the rounded shadow shader.
        var primed by remember { mutableStateOf(false) }
        val formatReady by remember(format, portrait) {
            derivedStateOf { format.value == if (portrait) 1f else 0f }
        }
        val prime = !primed && prepared?.artwork != null && formatReady && !browsing && !browseVisible
        if (!primed && (prime || browsing)) LaunchedEffect(Unit) {
            withFrameNanos { }
            withFrameNanos { }
            primed = true
        }
        // The stroke inside the rounded clip uses a separate shader from the
        // shadow. Draw it only in the covered preview, before the first Down.
        val entry = if (!prime) Modifier else Modifier.focusLift(true, 12.dp * scale)
            .clip(RoundedCornerShape(10.dp * scale)).drawWithContent {
                drawContent()
                drawFocusOutline(.5f, 10.dp * scale, 3.dp * scale)
            }
        // Prepare both halves of the fade behind the hero. Blending the
        // solid lower half directly keeps it out of the artwork texture.
        val browseAlpha = { if (prime) .5f else motion.value }
        // Once the hero is gone the root already supplies this opaque colour.
        // Only paint over it during a dissolve, including a format change.
        val coverHero = Modifier.drawBehind { if (heroVisible) drawRect(Palette.background) }
        val artHeight = 620.dp * scale
        Column(Modifier.fillMaxSize().zIndex(if (prime) -1f else 0f)) {
            Box(Modifier.fillMaxWidth().height(artHeight).graphicsLayer {
                alpha = browseAlpha()
                clip = true
            }.drawWithContent { if (prime || browseVisible) drawContent() }.then(coverHero)) {
                if (landscapeCard != null) Box(Modifier.fillMaxWidth().height(artHeight).drawWithContent { if (landscapeVisible) drawContent() }) {
                    val focusedArt = rememberPictureChoice(landscapeCard, PictureFrame.Backdrop)
                    TvBufferedArtwork(focusedArt.art?.url, Modifier.offset(760.dp * scale, 0.dp).size(1160.dp * scale, 620.dp * scale)
                        .then(entry), BiasAlignment(.2f, -.5f),
                        org.viptv.app.images.ImagePriority.Visible, onError = focusedArt::fail, prepared = prepared?.artwork)
                    Box(Modifier.offset(760.dp * scale, 0.dp).size(560.dp * scale, 620.dp * scale)
                        .background(Brush.horizontalGradient(listOf(Palette.background, Palette.background.copy(alpha = 0f)))))
                }
                if (portraitCard != null) Box(Modifier.fillMaxWidth().height(artHeight).graphicsLayer { alpha = format.value; clip = true }
                    .drawWithContent {
                        if (portraitVisible) {
                            if (landscapeVisible) drawRect(Palette.background)
                            drawContent()
                        }
                    }) {
                    SoftArtwork(portraitCard.poster, Modifier.fillMaxWidth().height(artHeight)
                        .graphicsLayer { scaleX = 1.2f; scaleY = 1.2f }, 70.dp * scale, .45f, prepared = prepared?.soft)
                    TvBufferedArtwork(portraitCard.poster, Modifier.offset(1520.dp * scale, 96.dp * scale).size(280.dp * scale, 420.dp * scale)
                        .then(if (prime) entry else Modifier.clip(RoundedCornerShape(12.dp * scale))), prepared = prepared?.artwork)
                }
                Box(Modifier.offset(0.dp, 380.dp * scale).fillMaxWidth().height(240.dp * scale)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Palette.background))))
            }
            Spacer(Modifier.fillMaxWidth().weight(1f).graphicsLayer {
                alpha = browseAlpha()
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }.then(coverHero))
        }
        if (prime && platform() == ClientPlatform.AndroidTv && !LocalReducedMotion.current) {
            PrimeHeroTranslation()
        }
    }
}

// The wash keeps the full-width hero and fading controls in separate texture draws.
@Composable
private fun PrimeHeroTranslation() {
    val width = with(LocalDensity.current) { 64.toDp() }
    Box(Modifier.zIndex(-1f).size(width, 8.dp).testTag(TV_HERO_PRIME_TAG)
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        Box(Modifier.matchParentSize().graphicsLayer { translationY = -.5f; clip = true }.background(Palette.background)) {
            Spacer(Modifier.matchParentSize().graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }.background(Palette.surface))
        }
        Spacer(Modifier.size(8.dp).background(Palette.background.copy(alpha = .5f))
            .graphicsLayer { translationY = .5f; alpha = .5f }.background(Palette.surface))
    }
}
