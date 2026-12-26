package org.viptv.app.features.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import kotlin.math.floor
import kotlin.math.roundToInt


@Composable
internal fun TvBrowseSummary(card: Card, scale: Float, maxBottom: Dp) {
    val height = maxBottom.coerceAtLeast(0.dp)
    Box(Modifier.fillMaxWidth().height(height).clipToBounds()) {
        if (height > 0.dp) BrowseSummaryLayout(card, scale, LocalDensity.current)
    }
}

@Composable
private fun BrowseSummaryTitle(card: Card, widthScale: Float, scale: Float) {
    TitleLogo(card.logo, card.title, Modifier.width(1000.dp * widthScale).heightIn(min = 120.dp * scale),
        contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart,
        logoModifier = Modifier.size(420.dp * scale, 120.dp * scale)) {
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

        fun natural(s: Float, key: String): Pair<Int, Int> {
            val title = subcompose("natural-title-$key") { BrowseSummaryTitle(card, scale, s) }
                .firstOrNull()?.measure(Constraints(maxWidth = width, maxHeight = Constraints.Infinity))
            val meta = subcompose("natural-meta-$key") { TvMediaMetadata(card, s) }
                .firstOrNull()?.measure(Constraints(maxWidth = width, maxHeight = Constraints.Infinity))
            val metaMin = (30f * s * density.density).roundToInt()
            return (title?.height ?: 0) to maxOf(meta?.height ?: 0, metaMin)
        }

        val horizontal = (96f * scale * density.density).roundToInt()
        val baseTop = (96f * scale * density.density).roundToInt()
        val baseGap = (24f * scale * density.density).roundToInt()
        val baseMetaGap = (20f * scale * density.density).roundToInt()
        val baseLine = 38f * scale * density.fontScale * density.density
        val (baseTitle, baseMeta) = natural(scale, "base")
        val required = baseTop + baseTitle + baseGap + baseMeta
        val lines = if (description == null || required >= height) 0 else {
            floor((height - required - baseMetaGap) / baseLine).toInt().coerceIn(0, 3)
        }
        val fit = if (required > height) height.toFloat() / required else 1f
        val s = scale * fit
        val key = s.toRawBits().toString()

        val topInset = (96f * s * density.density).roundToInt()
        val gap = (24f * s * density.density).roundToInt()
        val metaGap = (20f * s * density.density).roundToInt()
        val metaMin = (30f * s * density.density).roundToInt()

        val title = subcompose("placed-title-$key") { BrowseSummaryTitle(card, scale, s) }
            .firstOrNull()?.measure(Constraints(maxWidth = width, maxHeight = (height - topInset).coerceAtLeast(0)))
        val titleHeight = title?.height ?: 0
        val metaTop = topInset + titleHeight + gap
        val metaRoom = (height - metaTop).coerceAtLeast(0)
        val meta = subcompose("placed-meta-$key") { TvMediaMetadata(card, s) }
            .firstOrNull()?.measure(Constraints(maxWidth = width, maxHeight = metaRoom))
        val metaHeight = maxOf(meta?.height ?: 0, metaMin).coerceAtMost(metaRoom)
        val descTop = metaTop + metaHeight + metaGap
        val desc: Placeable? = if (description != null && lines > 0) {
            subcompose("placed-desc-$key-$lines") {
                Text(description, Modifier.width(700.dp * scale), color = Palette.body,
                    fontSize = (26 * s).sp, lineHeight = (38 * s).sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
            }.firstOrNull()?.measure(Constraints(maxWidth = width, maxHeight = (height - descTop).coerceAtLeast(0)))
        } else null

        layout(width, height) {
            title?.placeRelative(horizontal, topInset)
            meta?.placeRelative(horizontal, metaTop)
            desc?.placeRelative(horizontal, descTop)
        }
    }
}
