package org.viptv.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Airplay
import com.composables.icons.lucide.Lucide
import org.viptv.app.player.ExternalScreen
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.theme.Palette

internal const val ExternalScreenSubtitles = "These subtitles can’t show on the TV"
internal const val ExternalScreenSubtitleRow = "Not available on the TV"
internal const val ExternalScreenCaptionLook = "Size and background don’t change subtitles on the TV."

internal val ExternalScreen.playingLine: String get() = "Playing on ${name ?: "TV"}"

internal val PlaybackTracks.hasProviderSubtitle: Boolean get() = subtitles.any { it.selected && it.fromProvider }

@Composable
internal fun ExternalScreenBackdrop() = Box(Modifier.fillMaxSize().background(Palette.background))

@Composable
internal fun ExternalScreenHeaderLine(screen: ExternalScreen, providerSubtitle: Boolean) =
    Text(if (providerSubtitle) ExternalScreenSubtitles else screen.playingLine, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = Palette.secondary, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

internal fun Density.externalScreenLabelTop(available: Int, chromeHeight: Dp): Float =
    transportTop(available, TransportHeight.roundToPx(), chromeHeight.roundToPx(), TransportChromeGap.roundToPx()) -
        (TransportLabelGap + maxOf(AirplayGlyph, ScreenLine.toDp()) + LineGap + NoteLine.toDp()).toPx()

@Composable
internal fun ExternalScreenLabel(screen: ExternalScreen, providerSubtitle: Boolean, chromeHeight: Dp) =
    AboveTransport(chromeHeight, Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Column(Modifier.widthIn(max = 460.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(LineGap)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Lucide.Airplay, null, Modifier.size(AirplayGlyph), tint = Palette.text)
                Text(screen.playingLine, Modifier.weight(1f, fill = false), color = Palette.text, fontSize = 16.sp, lineHeight = ScreenLine,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (providerSubtitle) Text(ExternalScreenSubtitles, color = Palette.secondary, fontSize = 13.sp, lineHeight = NoteLine, textAlign = TextAlign.Center)
        }
    }

@Composable
private fun AboveTransport(chromeHeight: Dp, modifier: Modifier, content: @Composable () -> Unit) =
    Layout(content, modifier) { measurables, constraints ->
        val label = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val transport = TransportHeight.roundToPx()
        val transportTop = transportTop(constraints.maxHeight, transport, chromeHeight.roundToPx(), TransportChromeGap.roundToPx())
        layout(constraints.maxWidth, constraints.maxHeight) {
            label.place((constraints.maxWidth - label.width) / 2, (transportTop - TransportLabelGap.roundToPx() - label.height).coerceAtLeast(0))
        }
    }

private val TransportLabelGap = 20.dp
private val AirplayGlyph = 20.dp
private val LineGap = 4.dp
private val ScreenLine = 20.sp
private val NoteLine = 18.sp
