package org.viptv.app.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

// A title that truncates on one line gives the width it keeps beside the actions as titleMinWidth.
@Composable
internal fun TitleActionRow(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    spacing: Dp = 12.dp,
    stackedSpacing: Dp = 4.dp,
    titleMinWidth: Dp? = null,
    stackedAlignment: Alignment.Horizontal = Alignment.End,
    actionRowSpacing: Dp = 0.dp,
    actionVerticalAlignment: Alignment.Vertical = Alignment.Top,
    actions: @Composable RowScope.() -> Unit,
) {
    Layout(
        contents = listOf(title, { WrappingActions(spacing = spacing, rowSpacing = actionRowSpacing,
            alignment = stackedAlignment, itemVerticalAlignment = actionVerticalAlignment, actions = actions) }),
        modifier = modifier,
    ) { (titleMeasurables, actionMeasurables), constraints ->
        val gap = spacing.roundToPx()
        val stackedGap = stackedSpacing.roundToPx()
        val full = constraints.maxWidth
        val actionPlaceable = actionMeasurables.single().measure(Constraints(maxWidth = full))
        val titleHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
        val titleMin = titleMinWidth?.roundToPx()
            ?: titleMeasurables.maxOfOrNull { it.minIntrinsicWidth(titleHeight) } ?: 0
        val beside = actionPlaceable.width == 0 || titleMin + gap + actionPlaceable.width <= full
        if (beside) {
            val titleMax = (full - actionPlaceable.width - if (actionPlaceable.width == 0) 0 else gap).coerceAtLeast(0)
            val titles = titleMeasurables.map { it.measure(Constraints(maxWidth = titleMax)) }
            val titleWidth = titles.maxOfOrNull { it.width } ?: 0
            val height = constraints.constrainHeight(maxOf(titles.maxOfOrNull { it.height } ?: 0, actionPlaceable.height))
            val width = constraints.constrainWidth(titleWidth + if (actionPlaceable.width == 0) 0 else gap + actionPlaceable.width)
            layout(width, height) {
                titles.forEach { it.placeRelative(0, (height - it.height) / 2) }
                if (actionPlaceable.width > 0) actionPlaceable.placeRelative(width - actionPlaceable.width, (height - actionPlaceable.height) / 2)
            }
        } else {
            val titles = titleMeasurables.map { it.measure(Constraints(maxWidth = full)) }
            val titleH = titles.maxOfOrNull { it.height } ?: 0
            val height = constraints.constrainHeight(titleH + stackedGap + actionPlaceable.height)
            val width = constraints.constrainWidth(full)
            val actionX = when (stackedAlignment) {
                Alignment.Start -> 0
                Alignment.CenterHorizontally -> (width - actionPlaceable.width) / 2
                else -> width - actionPlaceable.width
            }
            layout(width, height) {
                titles.forEach { it.placeRelative(0, 0) }
                actionPlaceable.placeRelative(actionX, titleH + stackedGap)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrappingActions(
    modifier: Modifier = Modifier,
    spacing: Dp = 0.dp,
    rowSpacing: Dp = 0.dp,
    alignment: Alignment.Horizontal = Alignment.End,
    itemVerticalAlignment: Alignment.Vertical = Alignment.Top,
    actions: @Composable RowScope.() -> Unit,
) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing, alignment),
        verticalArrangement = Arrangement.spacedBy(rowSpacing),
        itemVerticalAlignment = itemVerticalAlignment,
    ) { actions() }
}
