package org.viptv.app.features.sources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import org.viptv.app.components.readsInFull
import org.viptv.engine.wire.SourceCandidate

@Composable
internal fun SourceRowText(source: SourceCandidate, badges: SourceBadges, color: Color, name: TextStyle, look: SourceLabelLook, spacing: Dp,
    reading: Boolean, modifier: Modifier = Modifier, details: @Composable () -> Unit) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val plain = LocalTextStyle.current
    val title = plain.merge(name)
    val provider = source.providerLabel()
    BoxWithConstraints(modifier) {
        val beside = with(density) {
            fun width(text: String, style: TextStyle) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
            badgesBesideName(width(provider, title), constraints.maxWidth, look.titleGap.roundToPx(), badges.besideName) { badge ->
                width(badge.text, plain.merge(look.badgeText)) + look.spaceAround(badge, density)
            }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(look.titleGap)) {
                Text(provider, Modifier.weight(1f, fill = false).height(with(density) { name.lineHeight.toDp() }).readsInFull(reading), style = title,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                beside.forEach { SourceBadgeLabel(it, look) }
            }
            details()
            SourceTagLine(source, badges.onTagLine - beside.toSet(), color, look, Modifier.readsInFull(reading))
        }
    }
}

internal fun <T> badgesBesideName(name: Int, room: Int, gap: Int, badges: List<T>, width: (T) -> Int): List<T> {
    var left = room - name
    return badges.filter { badge ->
        val needed = gap + width(badge)
        (needed <= left).also { fits -> if (fits) left -= needed }
    }
}
