package org.viptv.app.features.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.motionSpec
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val TV_BROWSE_SUMMARY_TAG = "tv-browse-summary"

private const val LogoMinScale = 0.6f

// Reuse both layouts across moves instead of creating a subcomposition and
// measuring a new tree for every title. Only the current card is accessible.
@Composable
internal fun TvBrowseSummarySwap(card: Card, scale: Float, maxBottom: Dp) {
    val slots = remember { listOf(mutableStateOf<Card?>(card), mutableStateOf<Card?>(null)) }
    val blend = remember { Animatable(0f) }
    var front by remember { mutableIntStateOf(0) }
    val spec = motionSpec<Float>(tween(160))
    LaunchedEffect(card, spec) {
        if (slots[front].value?.identity != card.identity) front = 1 - front
        slots[front].value = card
        if (blend.value != front.toFloat()) blend.animateTo(front.toFloat(), spec)
    }
    Box {
        slots.forEachIndexed { index, slot ->
            val title = slot.value ?: return@forEachIndexed
            val order = if (front == index) Modifier.zIndex(1f) else Modifier.clearAndSetSemantics { }
            Box(order.graphicsLayer {
                // Title, metadata and description occupy disjoint line boxes.
                // Their fades need no screen-sized intermediate surface.
                compositingStrategy = CompositingStrategy.ModulateAlpha
                alpha = if (index == 0) 1f - blend.value else blend.value
            }) {
                TvBrowseSummary(title, scale, maxBottom)
            }
        }
    }
}

@Composable
internal fun TvBrowseSummary(card: Card, scale: Float, maxBottom: Dp) {
    val height = maxBottom.coerceAtLeast(0.dp)
    Box(Modifier.heightIn(max = height).clipToBounds().testTag(TV_BROWSE_SUMMARY_TAG)) {
        if (height > 0.dp) BrowseSummaryLayout(card, scale, LocalDensity.current)
    }
}

@Composable
private fun BrowseSummaryTitle(card: Card, scale: Float, logoScale: Float) {
    TitleLogo(card.logo, card.title, Modifier.width(1000.dp * scale),
        contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart,
        logoModifier = Modifier.size(420.dp * scale * logoScale, 120.dp * scale * logoScale)) {
        Text(card.title, fontSize = (48 * scale).sp, lineHeight = (58 * scale).sp, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun BrowseSummaryLayout(card: Card, scale: Float, density: Density) {
    val description = card.description?.ifBlank { null }
    SubcomposeLayout { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        if (width <= 0 || height <= 0) return@SubcomposeLayout layout(width, 0) {}

        fun dp(value: Float) = (value * scale * density.density).roundToInt()
        val horizontal = dp(96f)
        val topMax = dp(96f)
        val topMin = dp(24f)
        val titleBoxMin = dp(120f)
        val gap = dp(24f)
        val metaGap = dp(20f)
        val metaSlot = dp(30f)
        val logoMax = dp(120f)
        val logoMin = logoMax * LogoMinScale
        val lineHeight = ceil(38f * scale * density.fontScale * density.density).toInt().coerceAtLeast(1)

        val meta = subcompose("meta") { TvMediaMetadata(card, scale) }
            .firstOrNull()?.measure(Constraints(maxWidth = width, maxHeight = Constraints.Infinity))
        val metaHeight = meta?.height ?: 0
        val metaPresent = metaHeight > 0

        val logoExists = !card.logo.isNullOrBlank()
        val logoScale = if (!logoExists) 1f else {
            val withMeta = height - topMin - (if (metaPresent) gap + metaHeight else 0)
            val withoutMeta = height - topMin
            val room = if (withMeta >= logoMin) withMeta else withoutMeta
            if (room < logoMin) 1f else (room.toFloat() / logoMax).coerceIn(LogoMinScale, 1f)
        }

        val title = subcompose("title") { BrowseSummaryTitle(card, scale, logoScale) }
            .firstOrNull()?.measure(Constraints(maxWidth = width, maxHeight = Constraints.Infinity))
        val titleHeight = title?.height ?: 0

        val normalBox = maxOf(titleBoxMin, titleHeight)
        val normalUsed = topMax + normalBox + (if (metaPresent) gap + metaHeight else 0)

        var topInset = topMax
        var titleBox = normalBox
        var showTitle = true
        var showMeta = metaPresent
        var descTop = 0
        var lines = 0

        if (normalUsed <= height) {
            val metaBottom = topMax + normalBox + gap + (if (metaPresent) metaHeight else metaSlot)
            descTop = metaBottom + metaGap
            lines = if (description == null) 0 else floor((height - descTop).toFloat() / lineHeight).toInt().coerceIn(0, 3)
        } else {
            val neededWithMeta = titleHeight + (if (metaPresent) gap + metaHeight else 0)
            val insetWithMeta = height - neededWithMeta
            if (insetWithMeta >= topMin) {
                topInset = insetWithMeta.coerceAtMost(topMax)
                titleBox = titleHeight
            } else {
                val insetTitleOnly = height - titleHeight
                if (insetTitleOnly >= topMin) {
                    topInset = insetTitleOnly.coerceAtMost(topMax)
                    titleBox = titleHeight
                    showMeta = false
                } else {
                    showTitle = false
                    showMeta = false
                }
            }
        }

        val desc: Placeable? = if (description != null && lines > 0) {
            subcompose("desc-$lines") {
                Text(description, Modifier.width(700.dp * scale), color = Palette.body,
                    fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
            }.firstOrNull()?.measure(Constraints(maxWidth = width, maxHeight = Constraints.Infinity))
        } else null

        // Measure with all the available room so type sizes and wrapping
        // stay the same. The dissolve only needs the occupied area plus
        // margins for glyphs and badges, including at large text scales.
        val contentWidth = maxOf(
            if (showTitle) title?.width ?: 0 else 0,
            if (showMeta) meta?.width ?: 0 else 0,
            desc?.width ?: 0,
        )
        val bottom = maxOf(
            if (showTitle) topInset + titleBox else 0,
            if (showMeta) topInset + titleBox + gap + metaHeight else 0,
            if (desc != null) descTop + desc.height else 0,
        )
        val fadeWidth = (contentWidth + horizontal * 2).coerceIn(constraints.minWidth, width)
        val fadeHeight = (bottom + gap).coerceIn(constraints.minHeight, height)
        layout(fadeWidth, fadeHeight) {
            if (showTitle) title?.placeRelative(horizontal, topInset + (titleBox - titleHeight))
            if (showMeta) meta?.placeRelative(horizontal, topInset + titleBox + gap)
            desc?.placeRelative(horizontal, descTop)
        }
    }
}
