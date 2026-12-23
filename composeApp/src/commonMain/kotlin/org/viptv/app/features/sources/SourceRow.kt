package org.viptv.app.features.sources

import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Ellipsis
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.HoverFill
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.Motion
import org.viptv.app.components.OwnFocusTreatment
import org.viptv.app.components.holdMenu
import org.viptv.app.components.hoverFill
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerHovered
import org.viptv.app.components.pressScale
import org.viptv.app.components.secondaryClickMenu
import org.viptv.app.components.PendingActionSpinner
import org.viptv.app.components.isPlayPending
import org.viptv.app.features.downloads.DownloadControlState
import org.viptv.app.features.downloads.DownloadGlyph
import org.viptv.app.format.sizeLabel
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.SourceCandidate

private val RowQualityFont = 18.sp
private val RowNameFont = 16.sp
private val RowDetailFont = 12.sp
private val RowDetailLine = 16.sp
private val RowQualityColumn = 70.dp
private val RowQualityWidths = listOf("1080p", "4K", "—")
private val RowTagHeight = 20.dp
private val RowNameLine = 18.sp

@Composable
private fun rowQualityColumnWidth(): Dp {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = RowQualityFont, lineHeight = 22.sp, fontWeight = FontWeight.ExtraBold))
    val widest = RowQualityWidths.maxOf { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width }
    return maxOf(RowQualityColumn, with(LocalDensity.current) { widest.toDp() })
}

internal const val DOWNLOADED_BADGE = "Downloaded"

@Immutable
internal sealed interface SourceRowDownload {
    data class Saved(val bytes: Long?) : SourceRowDownload
    data class Saving(val fraction: Float?, val percent: Int) : SourceRowDownload
    data class Blocked(val reason: String) : SourceRowDownload
}

internal fun savedLine(bytes: Long?): String = listOfNotNull("On this device", bytes?.takeIf { it > 0 }?.let { sizeLabel(it) }).joinToString(" · ")

@Composable
internal fun SourceRow(source: SourceCandidate, television: Boolean, choose: (SourceCandidate) -> Unit, enabled: Boolean = true, selected: Boolean = false,
    header: String? = null, bestMatch: Boolean = false, didntStart: Boolean = false, focusChanged: (Boolean) -> Unit = {}, headerMeasured: (Int) -> Unit = {},
    details: ((SourceCandidate) -> Unit)? = null, requester: FocusRequester? = null,
    menu: SourceRowMenuActions? = null, download: SourceRowDownload? = null, playing: Boolean = false) {
    var focused by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val pointer = LocalPointerHover.current
    val providerHeight = with(LocalDensity.current) { RowNameLine.toDp() }
    val inverted = focused || selected
    val foreground = (if (inverted) Palette.background else Palette.text).let { if (download is SourceRowDownload.Blocked) it.copy(alpha = .5f) else it }
    val interaction = remember { MutableInteractionSource() }
    // The fill is the row's focus treatment; Material's focus layer would double it.
    OwnFocusTreatment { Box(Modifier.fillMaxWidth()) { Column(Modifier.fillMaxWidth().then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
        .secondaryClickMenu(menu != null && pointer && enabled) { menuOpen = true }
        .onFocusChanged { if (focused != it.isFocused) { focused = it.isFocused; focusChanged(it.isFocused) } }
        .pointerClickable(interaction, indication = null, enabled = enabled, onClick = { choose(source) })
        .holdMenu(menu != null && enabled && !pointer && !television) { menuOpen = true }) {
        header?.let { SourceGroupHeader(it, if (television) 16.sp else 11.sp, Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp), measured = headerMeasured) }
        val rowShape = RoundedCornerShape(if (television) 0.dp else 10.dp)
        val restBg = if (television) Palette.raised else Color(0xFF222222)
        val rowBg = if (inverted) Palette.text else if (pointer && enabled) hoverFill(interaction, restBg, HoverFill.surface4) else restBg
        Row(Modifier.fillMaxWidth().clip(rowShape).heightIn(min = 72.dp)
            .background(rowBg)
            .indication(interaction, LocalIndication.current)
            .padding(horizontal = if (television) 28.dp else 16.dp, vertical = if (television) 14.dp else 10.dp),
            verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(if (television) 20.dp else 13.dp)) {
            Column(Modifier.width(rowQualityColumnWidth())) {
                Text(source.qualityLabel() ?: "—", fontSize = RowQualityFont, lineHeight = 22.sp, fontWeight = FontWeight.ExtraBold, color = foreground,
                    maxLines = 1, softWrap = false)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(source.providerLabel(), Modifier.weight(1f, fill = false).height(providerHeight), fontSize = RowNameFont, lineHeight = RowNameLine, fontWeight = FontWeight.SemiBold,
                        color = foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (bestMatch) Text(BEST_MATCH_MARKER, Modifier.background(if (inverted) Palette.background else foreground.copy(alpha = foreground.alpha * .16f), RoundedCornerShape(if (television) 0.dp else 4.dp)).padding(horizontal = 7.dp, vertical = 2.dp),
                        color = if (inverted) Palette.text else Palette.accent, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    if (download is SourceRowDownload.Saved) Text(DOWNLOADED_BADGE, Modifier.background(if (inverted) Palette.background else Palette.accent, RoundedCornerShape(if (television) 0.dp else 4.dp)).padding(horizontal = 7.dp, vertical = 2.dp),
                        color = if (inverted) Palette.text else Palette.background, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    if (didntStart) Text(DIDNT_START_LABEL, color = if (inverted) Palette.background else Palette.danger, fontSize = 11.sp, lineHeight = 14.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    if (playing) Text(PLAYING_MARKER, color = if (inverted) Palette.background else Palette.accent, fontSize = 11.sp, lineHeight = 14.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                }
                when (download) {
                    is SourceRowDownload.Saved -> Text(savedLine(download.bytes), color = if (inverted) Palette.background else Palette.accent,
                        fontSize = RowDetailFont, lineHeight = RowDetailLine, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    is SourceRowDownload.Blocked -> Text(download.reason, color = if (inverted) Palette.background else Palette.secondary,
                        fontSize = RowDetailFont, lineHeight = RowDetailLine, fontWeight = FontWeight.SemiBold)
                    else -> Unit
                }
                SourceTextWindow(source.addonText(), active = focused || (pointer && interaction.pointerHovered()),
                    style = LocalTextStyle.current.merge(TextStyle(fontSize = RowDetailFont, lineHeight = RowDetailLine, color = foreground.copy(alpha = foreground.alpha * .7f))))
                SourceTagLine(source, foreground, 11.sp, RowTagHeight, 7.dp, 6.dp, 1.dp, 4.dp)
            }
            if (download is SourceRowDownload.Saving) Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Downloading ${download.percent}%" },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DownloadGlyph(DownloadControlState.Downloading, download.fraction, 22.dp)
                Text("${download.percent}%", color = foreground, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
            if (source.isPlayPending()) PendingActionSpinner(Modifier.size(22.dp), size = 22.dp, strokeWidth = 2.dp, color = foreground)
            else if (selected) Box(Modifier.size(22.dp).clip(CircleShape).background(Palette.background), contentAlignment = Alignment.Center) {
                Icon(Lucide.Check, if (playing) PLAYING_MARKER else "Selected source", Modifier.size(14.dp), tint = Palette.text)
            }
            if (menu != null && pointer && enabled) {
                val more = remember { MutableInteractionSource() }
                Box(Modifier.size(44.dp).pressScale(more, Motion.button).clip(CircleShape)
                    .background(hoverFill(more, Color.Transparent, HoverFill.wash))
                    .pointerClickable(interactionSource = more, indication = null, role = Role.Button,
                        onClickLabel = SOURCE_MENU_TARGET_LABEL, shape = CircleShape) { menuOpen = true }
                    .semantics { contentDescription = SOURCE_MENU_TARGET_LABEL }, contentAlignment = Alignment.Center) {
                    Icon(Lucide.Ellipsis, null, Modifier.size(20.dp), tint = foreground)
                }
            }
        }
    }
    if (menu != null) SourceRowMenu(menu, menuOpen, onDismiss = { menuOpen = false },
        onPlay = { choose(source) }, onDetails = details?.let { { it(source) } })
    } }
}
