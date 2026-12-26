package org.viptv.app.features.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.onFocusLook
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.tvHold
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.viptv.app.components.tvRowInk
import org.viptv.engine.wire.SourceCandidate

private val TvQualitySize = 30.sp
private val TvQualityLine = 36.sp
private val TvQualityColumn = 110.dp
private val TvQualityWidths = listOf("1080p", "4K", "—")
private val TvNameSize = 26.sp
private val TvNameLine = 34.sp
private val TvDetailSize = 18.sp
private val TvDetailLine = 24.sp
private val TvLabelSize = 18.sp
private val TvTagHeight = 30.dp
private val TvSourceRowHeight = 112.dp

@Composable
internal fun tvSourceRowHeight(scale: Float): Dp = TvSourceRowHeight * scale

@Composable
private fun tvQualityColumnWidth(scale: Float): Dp {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = (TvQualitySize.value * scale).sp, lineHeight = (TvQualityLine.value * scale).sp,
        fontWeight = FontWeight.ExtraBold))
    val widest = TvQualityWidths.maxOf { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width }
    return maxOf(TvQualityColumn * scale, with(LocalDensity.current) { widest.toDp() })
}

@Composable
internal fun TvSourceRow(source: SourceCandidate, info: TvSourceInfo?, scale: Float, requester: FocusRequester?,
    enabled: Boolean, choose: (SourceCandidate) -> Unit, up: FocusRequester? = null, focusedSource: (String) -> Unit = {},
    selected: Boolean = false, header: String? = null, bestMatch: Boolean = false, didntStart: Boolean = false, headerMeasured: (Int) -> Unit = {},
    details: ((SourceCandidate) -> Unit)? = null, menu: SourceRowMenuActions? = null, playing: Boolean = false,
    download: SourceRowDownload? = null) {
    var focused by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val ink = tvRowInk(focused)
    val interaction = remember { MutableInteractionSource() }
    val labelSize = (TvLabelSize.value * scale).sp
    val tagHeight = maxOf(TvTagHeight * scale, with(LocalDensity.current) { (labelSize * ChipLine).toDp() })
    val look = SourceLabelLook(labelSize, badgeLine = labelSize * ChipLine, padH = 8.dp * scale, badgePadV = 4.dp * scale, badgeRadius = 6.dp * scale,
        titleGap = 6.dp * scale, tagGap = 6.dp * scale, tagHeight = tagHeight, tagRadius = 6.dp * scale, outline = 1.5.dp * scale,
        iconSize = 14.dp * scale, iconGap = 4.dp * scale)
    val status = if (ink.focused) ink.text else ink.highlight
    val badges = SourceBadges(source.cacheStatus()?.let { cacheBadge(it, ink) }, listOfNotNull(
        SourceBadge(BEST_MATCH_MARKER, ink.highlight, ink.badgeFill(ink.highlight)).takeIf { bestMatch },
        SourceBadge(DOWNLOADED_BADGE, ink.fill, status).takeIf { download is SourceRowDownload.Saved },
        SourceBadge(DIDNT_START_LABEL, ink.danger).takeIf { didntStart },
        SourceBadge(PLAYING_MARKER, status).takeIf { playing }))
    Box(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .focusProperties { if (up != null) this.up = up }
            .onFocusLook { focused = it }.onFocusChanged { if (it.isFocused) focusedSource(source.id) }
            .tvHold(enabled = menu != null && enabled) { menuOpen = true }
            .pointerClickable(interaction, indication = null, enabled = enabled, onClick = { choose(source) })) {
            header?.let { SourceGroupHeader(it, (22 * scale).sp, Modifier.padding(start = 4.dp * scale, top = 14.dp * scale, bottom = 12.dp * scale), measured = headerMeasured) }
            Row(Modifier.fillMaxWidth().heightIn(min = tvSourceRowHeight(scale)).clip(RoundedCornerShape(12.dp * scale))
                .background(ink.fill)
                .padding(horizontal = 24.dp * scale, vertical = 14.dp * scale), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp * scale)) {
                Column(Modifier.width(tvQualityColumnWidth(scale))) {
                    Text(info?.quality ?: "—", color = ink.text, fontSize = (TvQualitySize.value * scale).sp, lineHeight = (TvQualityLine.value * scale).sp,
                        fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
                }
                SourceRowText(source, badges, ink.text, TextStyle(color = ink.text, fontSize = (TvNameSize.value * scale).sp, lineHeight = (TvNameLine.value * scale).sp,
                    fontWeight = FontWeight.SemiBold), look, spacing = 6.dp * scale, reading = focused, modifier = Modifier.weight(1f)) {
                    if (download is SourceRowDownload.Saved) Text(download.line, color = if (download.endsAtMillis == null) status else ink.danger,
                        fontSize = (TvDetailSize.value * scale).sp, lineHeight = (TvDetailLine.value * scale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    SourceTextWindow(source.addonText(), active = focused,
                        style = LocalTextStyle.current.merge(TextStyle(fontSize = (TvDetailSize.value * scale).sp, lineHeight = (TvDetailLine.value * scale).sp,
                            color = ink.muted)))
                }
                if (source.isPlayPending()) PendingActionSpinner(Modifier.size(28.dp * scale), size = 28.dp * scale, strokeWidth = 3.dp * scale, color = ink.text)
                else if (selected) Box(Modifier.size(28.dp * scale).clip(CircleShape).background(ink.text), contentAlignment = Alignment.Center) {
                    Icon(Lucide.Check, "Selected source", Modifier.size(18.dp * scale), tint = ink.fill)
                }
            }
        }
        if (menu != null) SourceRowMenu(menu, menuOpen, scale = scale, television = true, onDismiss = { menuOpen = false },
            onPlay = { choose(source) }, onDetails = details?.let { { it(source) } })
    }
}
