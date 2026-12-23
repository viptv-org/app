package org.viptv.app.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp

// The body's minHeight is the room the header leaves; a taller body makes the page scroll, header first.
@Composable
internal fun ScrollAwayHeader(page: ScrollState, list: LazyListState, header: @Composable () -> Unit, body: @Composable () -> Unit) {
    val phoneScroll = pagePhoneScroll()
    observePhoneScroll(phoneScroll, page, list)
    val together = remember(page, list, phoneScroll) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0f) return Offset.Zero
                val moved = -page.dispatchRawDelta(-available.y)
                if (moved != 0f) phoneScroll?.onScrollDelta(moved)
                return Offset(0f, moved)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0f && page.maxValue > 0) Offset(0f, -list.dispatchRawDelta(-available.y)) else Offset.Zero
        }
    }
    val fades = LocalBarsFadeContent.current
    Layout(
        contents = listOf(
            { Column { header() } },
            { CompositionLocalProvider(LocalVerticalPage provides true) { Box(propagateMinConstraints = true) { body() } } },
        ),
        modifier = Modifier.fillMaxSize().staysAtItsEnd(page).phoneScrollDirection(phoneScroll).nestedScroll(together)
            .drawWithContent {
                drawContent()
                if (fades) topEdgeFade(minOf(ScrollEdgeFadeHeight.toPx(), page.value.toFloat(), (page.maxValue - page.value).toFloat()))
            }
            .verticalScroll(page),
    ) { (above, below), constraints ->
        val top = above.single().measure(constraints.copy(minHeight = 0))
        val rest = below.single().measure(constraints.copy(minHeight = (constraints.minHeight - top.height).coerceAtLeast(0)))
        layout(constraints.maxWidth, top.height + rest.height) {
            top.place(0, 0)
            rest.place(0, top.height)
        }
    }
}

private fun Modifier.staysAtItsEnd(page: ScrollState): Modifier = layout { measurable, constraints ->
    val ended = Snapshot.withoutReadObservation { page.value > 0 && page.value == page.maxValue }
    val placeable = measurable.measure(constraints)
    if (ended) Snapshot.withoutReadObservation { page.dispatchRawDelta((page.maxValue - page.value).toFloat()) }
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

internal fun Modifier.bodyHeight(of: (left: Int) -> Int): Modifier = layout { measurable, constraints ->
    val height = of(constraints.minHeight)
    val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
    layout(placeable.width, height) { placeable.place(0, 0) }
}

internal fun Modifier.bodyMessage(bars: Dp, centred: Boolean = false): Modifier = layout { measurable, constraints ->
    val left = constraints.minHeight
    val covered = bars.roundToPx()
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    val height = maxOf(left, placeable.height + covered)
    val usual = if (centred) (left - placeable.height) / 2 else 0
    val clear = if (centred) (height - covered - placeable.height) / 2 else 0
    layout(placeable.width, height) { placeable.place(0, if (usual + placeable.height <= left - covered) usual else clear) }
}
