package org.viptv.app.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

// A title with its actions beside it keeps them beside only while the title's longest word still fits; otherwise
// the title takes the full width and the actions move under it, wrapping onto more lines instead of being cut.
// A title that truncates on one line gives the width it keeps beside the actions as titleMinWidth.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleActionRow(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    spacing: Dp = 12.dp,
    stackedSpacing: Dp = 4.dp,
    titleMinWidth: Dp? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    SubcomposeLayout(modifier) { constraints ->
        val gap = spacing.roundToPx()
        val stackedGap = stackedSpacing.roundToPx()
        val full = constraints.maxWidth
        val actionPlaceable = subcompose("actions") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) { actions() }
        }.single().measure(Constraints(maxWidth = full))
        val titleMeasurables = subcompose("title") { title() }
        val titleHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
        val titleMin = titleMinWidth?.roundToPx()
            ?: titleMeasurables.maxOfOrNull { it.minIntrinsicWidth(titleHeight) } ?: 0
        val beside = actionPlaceable.width == 0 || titleMin + gap + actionPlaceable.width <= full
        if (beside) {
            val titleMax = (full - actionPlaceable.width - if (actionPlaceable.width == 0) 0 else gap).coerceAtLeast(0)
            val titles = titleMeasurables.map { it.measure(Constraints(maxWidth = titleMax)) }
            val titleWidth = titles.maxOfOrNull { it.width } ?: 0
            val height = maxOf(titles.maxOfOrNull { it.height } ?: 0, actionPlaceable.height)
            val width = constraints.constrainWidth(titleWidth + if (actionPlaceable.width == 0) 0 else gap + actionPlaceable.width)
            layout(width, constraints.constrainHeight(height)) {
                titles.forEach { it.placeRelative(0, (height - it.height) / 2) }
                if (actionPlaceable.width > 0) actionPlaceable.placeRelative(width - actionPlaceable.width, (height - actionPlaceable.height) / 2)
            }
        } else {
            val titles = titleMeasurables.map { it.measure(Constraints(maxWidth = full)) }
            val titleHeight = titles.maxOfOrNull { it.height } ?: 0
            val height = titleHeight + stackedGap + actionPlaceable.height
            layout(constraints.constrainWidth(full), constraints.constrainHeight(height)) {
                titles.forEach { it.placeRelative(0, 0) }
                actionPlaceable.placeRelative(full - actionPlaceable.width, titleHeight + stackedGap)
            }
        }
    }
}

// A row of actions on its own line: end aligned while they fit, wrapped onto more lines when they do not.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrappingActions(modifier: Modifier = Modifier, spacing: Dp = 0.dp, actions: @Composable RowScope.() -> Unit) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) { actions() }
}
