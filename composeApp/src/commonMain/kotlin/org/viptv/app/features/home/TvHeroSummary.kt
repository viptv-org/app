package org.viptv.app.features.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.TitleLogo
import org.viptv.app.components.TvHeroTitleScaleCap
import org.viptv.app.components.textScaleCapped
import org.viptv.app.components.TvMediaMetadata
import org.viptv.app.components.allowsTruncation
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.Card
import kotlin.math.roundToInt

@Composable
private fun TvHeroTitle(card: Card, scale: Float) {
    TitleLogo(card.logo, card.title, Modifier.heightIn(min = 160.dp * scale).width(800.dp * scale),
        contentAlignment = Alignment.BottomStart, logoAlignment = Alignment.BottomStart,
        logoModifier = Modifier.height(160.dp * scale).width(410.dp * scale)) {
        CompositionLocalProvider(LocalDensity provides textScaleCapped(TvHeroTitleScaleCap)) {
            Text(card.title, fontSize = (48 * scale).sp, lineHeight = (56 * scale).sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun TvHeroSummary(card: Card, scale: Float) {
    val description = card.description?.ifBlank { null }
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val width = constraints.maxWidth
        val limit = constraints.maxHeight
        if (width <= 0) return@SubcomposeLayout layout(width, 0) {}
        fun px(value: Float) = (value * scale * density).roundToInt()
        val titleGap = px(28f)
        val metaGap = px(20f)
        val descMin = px(76f)
        val descWidth = px(780f)

        val title = subcompose("title") { TvHeroTitle(card, scale) }
            .first().measure(Constraints(maxWidth = width, maxHeight = Constraints.Infinity))
        val meta = subcompose("meta") { TvMediaMetadata(card, scale) }
            .first().measure(Constraints(maxWidth = width, maxHeight = Constraints.Infinity))
        val metaPresent = meta.height > 0

        fun descriptionAt(lines: Int): Placeable? =
            if (description == null || lines <= 0) null else
                subcompose("desc-$lines") {
                    Box(Modifier.width(780.dp * scale).heightIn(min = 76.dp * scale)) {
                        Text(description, Modifier.allowsTruncation("TV hero synopsis clamped to two lines"), fontSize = (26 * scale).sp,
                            lineHeight = (38 * scale).sp, color = Palette.body, maxLines = lines, overflow = TextOverflow.Ellipsis)
                    }
                }.firstOrNull()?.measure(Constraints(maxWidth = descWidth, maxHeight = Constraints.Infinity))

        val withMeta = title.height + titleGap + meta.height
        val fullDesc = descriptionAt(2)
        val fullDescHeight = fullDesc?.height ?: descMin
        val fullHeight = withMeta + metaGap + fullDescHeight

        if (fullHeight <= limit) {
            return@SubcomposeLayout layout(width, fullHeight) {
                title.placeRelative(0, 0)
                if (metaPresent) meta.placeRelative(0, title.height + titleGap)
                fullDesc?.placeRelative(0, withMeta + metaGap)
            }
        }

        val oneLine = descriptionAt(1)
        if (oneLine != null) {
            val oneHeight = withMeta + metaGap + oneLine.height
            if (oneHeight <= limit) return@SubcomposeLayout layout(width, oneHeight) {
                title.placeRelative(0, 0)
                if (metaPresent) meta.placeRelative(0, title.height + titleGap)
                oneLine.placeRelative(0, withMeta + metaGap)
            }
        }

        if (withMeta <= limit) return@SubcomposeLayout layout(width, withMeta) {
            title.placeRelative(0, 0)
            if (metaPresent) meta.placeRelative(0, title.height + titleGap)
        }

        layout(width, title.height.coerceAtMost(limit)) {
            title.placeRelative(0, 0)
        }
    }
}
