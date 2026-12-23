package org.viptv.app.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.viptv.app.state.AppNotice
import org.viptv.app.state.NoticeAction
import org.viptv.app.theme.Palette

internal const val NOTICE_MILLIS = 5_000L
internal const val NOTICE_WITH_UNDO_MILLIS = 8_000L
internal const val NOTICE_UNDO_LABEL = "Undo"

internal fun noticeMillis(notice: AppNotice): Long =
    if (notice.action != null) NOTICE_WITH_UNDO_MILLIS else NOTICE_MILLIS

internal class TvNoticeFocus {
    val requester = FocusRequester()
    val focused = mutableStateOf(false)
}

// components.md §9: P above the nav, D bottom-centre 24 from the edge, T top-centre; surface-3, radius 20.
@Composable
internal fun NoticeToast(notice: AppNotice, television: Boolean, aboveNav: Boolean,
    undo: () -> Unit, dismiss: () -> Unit, focus: TvNoticeFocus? = null,
    durationMillis: Long = noticeMillis(notice)) {
    LaunchedEffect(notice.serial) {
        frameDelay(durationMillis)
        dismiss()
    }
    if (television) TvNotice(notice, undo, dismiss, focus) else NoticeCard(notice, aboveNav, undo)
}

@Composable
private fun NoticeCard(notice: AppNotice, aboveNav: Boolean, undo: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(horizontal = NoticeGutter)) {
        Surface(Modifier.noticePlace(rememberNoticeSpace(), NoticeLayer.Toast, DockEdge.Bottom, margin = if (aboveNav) 116.dp else 24.dp,
            inset = LocalBottomInset.current, shrinks = true).fillMaxWidth().testTag("notice-toast"),
            RoundedCornerShape(20.dp), color = Palette.surface3, contentColor = Palette.text, shadowElevation = 20.dp) {
            Row(Modifier.padding(start = 18.dp, end = if (notice.action != null) 8.dp else 18.dp).shrinkingPadding(most = 14.dp, least = 2.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NoticeText(notice.text, Modifier.weight(1f))
                if (notice.action == NoticeAction.Undo) NoticeUndo(undo)
            }
        }
    }
}

@Composable
internal fun NoticeText(text: String, modifier: Modifier = Modifier, color: Color = LocalContentColor.current, fontWeight: FontWeight? = null) {
    val measurer = rememberTextMeasurer()
    val inherited = LocalTextStyle.current
    val style = inherited.merge(color = color, fontSize = 14.sp, fontWeight = fontWeight, lineHeight = (20f / 14f).em,
        letterSpacing = inherited.letterSpacing.let { if (it.isSp) (it.value / 14f).em else it })
    val unscaled = with(LocalDensity.current) { 14.dp.toSp() }
    val fitted = remember(text, style, unscaled, measurer) { FittedText(text, style, unscaled, measurer) }
    Layout(modifier.drawBehind { fitted.shown?.let { drawText(it) } }
        .semantics {
            this.text = AnnotatedString(text)
            getTextLayoutResult { results -> fitted.shown?.let(results::add) ?: false }
        }, fitted)
}

// Not TextAutoSize: it only shrinks for an ellipsis on Android and never grows back when there is more height.
private class FittedText(private val text: String, private val style: TextStyle, private val least: TextUnit,
    private val measurer: TextMeasurer) : MeasurePolicy {
    var shown by mutableStateOf<TextLayoutResult?>(null)
        private set

    private fun sized(step: Int, constraints: Constraints) = measurer.measure(text, constraints = constraints, maxLines = 5, overflow = TextOverflow.Ellipsis,
        style = style.copy(fontSize = (style.fontSize.value + (least.value - style.fontSize.value) * step / SHRINK_STEPS).sp))

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        var step = SHRINK_STEPS
        var larger = 0
        while (larger < step) {
            val middle = (larger + step) / 2
            if (sized(middle, constraints).isWhole) step = middle else larger = middle + 1
        }
        val text = sized(step, constraints)
        shown = text
        return layout(text.size.width, text.size.height) {}
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
        sized(0, Constraints(maxWidth = width)).size.height

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
        minIntrinsicHeight(measurables, width)

    private val TextLayoutResult.isWhole get() = !hasVisualOverflow && (lineCount == 0 || !isLineEllipsized(lineCount - 1))
}

private const val SHRINK_STEPS = 16

@Composable
private fun NoticeUndo(undo: () -> Unit) {
    TextButton(onClick = undo, colors = ButtonDefaults.textButtonColors(contentColor = Palette.accent),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
        Text(NOTICE_UNDO_LABEL, color = Palette.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TvNotice(notice: AppNotice, undo: () -> Unit, dismiss: () -> Unit, focus: TvNoticeFocus?) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = maxWidth / 1920.dp
        // The TV top navigation owns the band above 96.
        Row(Modifier.noticePlace(rememberNoticeSpace(), NoticeLayer.Toast, DockEdge.Top, margin = 96.dp * scale, clear = 20.dp * scale, maxWidth = 980.dp * scale)
            .testTag("notice-toast")
            .clip(RoundedCornerShape(20.dp * scale)).background(Palette.surface3)
            .padding(start = 34.dp * scale, end = if (notice.action != null) 12.dp * scale else 34.dp * scale,
                top = 20.dp * scale, bottom = 20.dp * scale)
            .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            Text(notice.text, Modifier.weight(1f), fontSize = (24 * scale).sp, lineHeight = (32 * scale).sp,
                color = Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (notice.action == NoticeAction.Undo) TvAction(Modifier.heightIn(min = 64.dp * scale)
                .onFocusChanged { focus?.focused?.value = it.isFocused },
                scale, requester = focus?.requester,
                contentPadding = PaddingValues(horizontal = 24.dp * scale), activate = { undo(); dismiss() }) {
                Text(NOTICE_UNDO_LABEL, color = it, fontSize = (24 * scale).sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
