package org.viptv.app.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp

@Composable
internal fun FittedText(text: String, style: TextStyle, maxLines: Int, modifier: Modifier = Modifier) {
    val fit = rememberTextFit(style, maxLines)
    val fitted = remember(text, fit) { FittedTextPolicy(text, fit) }
    Layout(modifier.laidOut(text) { fitted.shown }, fitted)
}

@Composable
internal fun FittedPair(title: String, line: String, fit: PairFit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val shown = remember(title, line, fit, constraints) { fit.fitted(title, line, constraints) }
        Column { listOf(title, line).zip(shown).forEach { (text, layout) -> LaidOutText(text, layout) } }
    }
}

@Composable
private fun LaidOutText(text: String, shown: TextLayoutResult) =
    Layout(Modifier.laidOut(text) { shown }) { _, _ -> layout(shown.size.width, shown.size.height) {} }

private fun Modifier.laidOut(text: String, shown: () -> TextLayoutResult?) = drawBehind { shown()?.let { drawText(it) } }
    .semantics {
        this.text = AnnotatedString(text)
        getTextLayoutResult { results -> shown()?.let(results::add) ?: false }
    }

@Composable
internal fun rememberTextFit(style: TextStyle, maxLines: Int): TextFit {
    val measurer = rememberTextMeasurer()
    val merged = LocalTextStyle.current.merge(style)
    val least = with(LocalDensity.current) { minOf(merged.fontSize.value, merged.fontSize.value.dp.toSp().value).sp }
    return remember(merged, maxLines, least, measurer) { TextFit(merged, maxLines, least, measurer) }
}

// Not TextAutoSize: it only shrinks for an ellipsis on Android and never grows back when there is more height.
internal class TextFit(style: TextStyle, val maxLines: Int, private val least: TextUnit, private val measurer: TextMeasurer) {
    private val full = style.fontSize
    private val style = style.copy(lineHeight = style.lineHeight.inEm(), letterSpacing = style.letterSpacing.inEm())

    private fun TextUnit.inEm() = if (isSpecified && isSp) (value / full.value).em else this
    private fun styled(step: Int) = style.copy(fontSize = (full.value + (least.value - full.value) * step / SHRINK_STEPS).sp)
    private fun step(texts: List<String>, constraints: Constraints) = largest { step -> texts.all { sized(it, step, constraints).isWhole } }

    fun sized(text: String, step: Int, constraints: Constraints, lines: Int = maxLines): TextLayoutResult =
        measurer.measure(text, styled(step), TextOverflow.Ellipsis, maxLines = lines, constraints = constraints)

    fun seenOnOneLine(text: String, width: Int): String =
        text.take(measurer.measure(text, styled(SHRINK_STEPS), softWrap = false, maxLines = 1).getOffsetForPosition(Offset(width.toFloat(), 0f)))
    fun whole(text: String, constraints: Constraints): TextLayoutResult = sized(text, 0, constraints)
    fun fitted(text: String, constraints: Constraints): TextLayoutResult = sized(text, step(listOf(text), constraints), constraints)
    fun styleFor(texts: List<String>, constraints: Constraints): TextStyle = styled(step(texts, constraints))
}

internal class PairFit(private val title: TextFit, private val line: TextFit) {
    fun fitted(title: String, line: String, constraints: Constraints): List<TextLayoutResult> {
        val room = Constraints(maxWidth = constraints.maxWidth)
        fun sized(step: Int, lines: Int) = listOf(this.title.sized(title, step, room, lines), this.line.sized(line, step, room, lines))
        fun List<TextLayoutResult>.fit() = sumOf { it.size.height } <= constraints.maxHeight
        fun largest(lines: Int): List<TextLayoutResult> {
            val needed = if (sized(SHRINK_STEPS, lines).first().isWhole) title else this.title.seenOnOneLine(title, constraints.maxWidth)
            return sized(largest { step -> this.title.sized(needed, step, room, lines).isWhole && sized(step, lines).let { it.last().isWhole && it.fit() } }, lines)
        }
        return largest(this.title.maxLines).takeIf { it.fit() } ?: largest(lines = 1)
    }
}

private inline fun largest(fits: (step: Int) -> Boolean): Int {
    var step = SHRINK_STEPS
    var larger = 0
    while (larger < step) {
        val middle = (larger + step) / 2
        if (fits(middle)) step = middle else larger = middle + 1
    }
    return step
}

private val TextLayoutResult.isWhole get() = !hasVisualOverflow && (lineCount == 0 || !isLineEllipsized(lineCount - 1))

private class FittedTextPolicy(private val text: String, private val fit: TextFit) : MeasurePolicy {
    var shown by mutableStateOf<TextLayoutResult?>(null)
        private set

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val fitted = fit.fitted(text, constraints)
        shown = fitted
        return layout(fitted.size.width, fitted.size.height) {}
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
        fit.whole(text, Constraints(maxWidth = width)).size.height

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
        minIntrinsicHeight(measurables, width)
}

private const val SHRINK_STEPS = 16
