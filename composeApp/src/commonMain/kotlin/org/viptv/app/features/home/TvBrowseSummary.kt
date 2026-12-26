package org.viptv.app.features.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val TV_BROWSE_SUMMARY_TAG = "tv-browse-summary"

private const val LogoMinScale = 0.6f

@Composable
internal fun TvBrowseSummary(card: Card, scale: Float, maxBottom: Dp) {
    val height = maxBottom.coerceAtLeast(0.dp)
    Box(Modifier.fillMaxWidth().height(height).clipToBounds().testTag(TV_BROWSE_SUMMARY_TAG)) {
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
    SubcomposeLayout(Modifier.fillMaxSize()) { constraints ->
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

        layout(width, height) {
            if (showTitle) title?.placeRelative(horizontal, topInset + (titleBox - titleHeight))
            if (showMeta) meta?.placeRelative(horizontal, topInset + titleBox + gap)
            desc?.placeRelative(horizontal, descTop)
        }
    }
}
