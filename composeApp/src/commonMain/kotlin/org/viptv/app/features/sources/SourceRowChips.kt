package org.viptv.app.features.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.CloudOff
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.TvRowInk
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.SourceCandidate

@Immutable
internal data class SourceBadge(val text: String, val color: Color, val fill: Color? = null, val icon: ImageVector? = null)

@Immutable
internal data class SourceBadges(val cache: SourceBadge?, val marks: List<SourceBadge>) {
    val besideName: List<SourceBadge> get() = listOfNotNull(cache) + marks
    val onTagLine: List<SourceBadge> get() = marks + listOfNotNull(cache)
}

@Immutable
internal data class SourceLabelLook(val fontSize: TextUnit, val badgeLine: TextUnit, val padH: Dp, val badgePadV: Dp, val badgeRadius: Dp, val titleGap: Dp,
    val tagGap: Dp, val tagHeight: Dp, val tagRadius: Dp, val outline: Dp, val iconSize: Dp = 0.dp, val iconGap: Dp = 0.dp) {
    fun spaceAround(badge: SourceBadge, density: Density): Int = with(density) {
        (if (badge.fill != null) padH.roundToPx() * 2 else 0) + (if (badge.icon != null) iconSize.roundToPx() + iconGap.roundToPx() else 0)
    }
}

@Composable
internal fun SourceLabelLook.badgeStyle(): TextStyle =
    LocalTextStyle.current.merge(TextStyle(fontSize = fontSize, lineHeight = badgeLine, fontWeight = FontWeight.Bold))

@Composable
internal fun cacheBadge(cache: CacheChip, ink: TvRowInk): SourceBadge {
    val service = cache.service?.let { " · $it" }.orEmpty()
    return when (cache.kind) {
        CacheKind.Instant -> SourceBadge("⚡ Instant$service", Palette.segmentCredits, ink.badgeFill(Palette.segmentCredits))
        CacheKind.NotCached -> SourceBadge("Not cached$service", Palette.accent, ink.badgeFill(Palette.accent), Lucide.CloudOff)
    }
}

@Composable
internal fun SourceBadgeLabel(badge: SourceBadge, look: SourceLabelLook, onTagLine: Boolean = false) {
    val shape = RoundedCornerShape(look.badgeRadius)
    Row(Modifier.then(if (badge.fill != null) Modifier.background(badge.fill, shape) else Modifier)
        .then(if (onTagLine) Modifier.heightIn(min = look.tagHeight) else Modifier)
        .then(if (badge.fill != null) Modifier.padding(horizontal = look.padH, vertical = if (onTagLine) 0.dp else look.badgePadV) else Modifier),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(look.iconGap)) {
        badge.icon?.let { Icon(it, null, Modifier.size(look.iconSize), tint = badge.color) }
        Text(badge.text, color = badge.color, style = look.badgeStyle().let { if (onTagLine) it.copy(lineHeight = look.fontSize * ChipLine) else it },
            maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun SourceTagLine(source: SourceCandidate, badges: List<SourceBadge>, color: Color, look: SourceLabelLook, modifier: Modifier = Modifier) {
    val tags = source.sourceTags()
    val size = source.rowSizeLabel()
    FlowRow(modifier.heightIn(min = look.tagHeight), horizontalArrangement = Arrangement.spacedBy(look.tagGap), verticalArrangement = Arrangement.spacedBy(look.tagGap),
        itemVerticalAlignment = Alignment.CenterVertically, maxLines = 1) {
        badges.forEach { SourceBadgeLabel(it, look, onTagLine = true) }
        tags.forEach { tag ->
            Box(Modifier.heightIn(min = look.tagHeight).border(look.outline, color.copy(alpha = .5f), RoundedCornerShape(look.tagRadius)).padding(horizontal = look.padH),
                contentAlignment = Alignment.Center) {
                Text(tag, fontSize = look.fontSize, lineHeight = look.fontSize * ChipLine, color = color, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
        size?.let { Text(it, fontSize = look.fontSize, lineHeight = look.fontSize * ChipLine, color = color.copy(alpha = .75f), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) }
    }
}

internal const val ChipLine = 1.25f
