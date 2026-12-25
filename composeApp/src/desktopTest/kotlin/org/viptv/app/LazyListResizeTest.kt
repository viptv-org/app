package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.components.FocusLazyColumn
import org.viptv.app.components.FocusLazyRow
import org.viptv.app.components.LocalWindowWidth
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class LazyListResizeTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun aColumnShowsTheNewSizeInTheFirstFrameAfterAResize() = followsAResize { width ->
        FocusLazyColumn { item { Text(width) } }
    }

    @Test fun aRowShowsTheNewSizeInTheFirstFrameAfterAResize() = followsAResize { width ->
        FocusLazyRow { item { Text(width) } }
    }

    @Test fun shrinkingTheHeightDoesNotRecomposeItemsMoreOftenThanAPlainColumn() {
        val wrapped = heightShrinkCompositions { state, content -> FocusLazyColumn(state = state, content = content) }
        val plain = heightShrinkCompositions { state, content -> LazyColumn(state = state, content = content) }
        assertTrue(wrapped <= plain, "wrapped composed $wrapped items while the height shrank; plain composed $plain")
    }

    @Test fun scrollingAColumnOfRowsComposesAsManyCardsAsAPlainList() {
        val wrapped = nestedCardCompositions(
            column = { state, content -> FocusLazyColumn(state = state, content = content) },
            row = { content -> FocusLazyRow(content = content) },
        )
        val plain = nestedCardCompositions(
            column = { state, content -> LazyColumn(state = state, content = content) },
            row = { content -> LazyRow(content = content) },
        )
        assertEquals(plain, wrapped)
    }

    private fun followsAResize(list: @Composable (String) -> Unit) {
        val scene = uiScene(400, 300) { ViptvTheme {
            BoxWithConstraints {
                CompositionLocalProvider(LocalWindowWidth provides constraints.maxWidth) {
                    list("${constraints.maxWidth} wide")
                }
            }
        } }
        fun shown() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        try {
            repeat(4) { scene.renderFrame(it * FRAME_NANOS) }
            assertEquals(listOf("400 wide"), shown())
            scene.constraints = Constraints.fixed(200, 300)
            scene.renderFrame(4 * FRAME_NANOS)
            assertEquals(listOf("200 wide"), shown())
        } finally { scene.close() }
    }

    private fun heightShrinkCompositions(column: @Composable (LazyListState, LazyListScope.() -> Unit) -> Unit): Int {
        val state = LazyListState()
        var composed = 0
        val scene = uiScene(400, 300) { ViptvTheme {
            BoxWithConstraints {
                CompositionLocalProvider(LocalWindowWidth provides constraints.maxWidth) {
                    column(state) {
                        items(40, key = { it }) { index ->
                            composed++
                            Box(Modifier.width(400.dp).height(30.dp)) { Text("$index") }
                        }
                    }
                }
            }
        } }
        try {
            scene.renderFrame(0)
            var frame = 1L
            for (height in 290 downTo 200 step 10) {
                scene.constraints = Constraints.fixed(400, height)
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
            return composed
        } finally { scene.close() }
    }

    private fun nestedCardCompositions(
        column: @Composable (LazyListState, LazyListScope.() -> Unit) -> Unit,
        row: @Composable (LazyListScope.() -> Unit) -> Unit,
    ): Int {
        val state = LazyListState()
        var cards = 0
        val scene = uiScene(400, 320) { ViptvTheme {
            BoxWithConstraints {
                CompositionLocalProvider(LocalWindowWidth provides constraints.maxWidth) {
                    column(state) {
                        items(20, key = { it }) { rowIndex ->
                            Box(Modifier.height(100.dp)) {
                                row {
                                    items(12, key = { it }) { cardIndex ->
                                        cards++
                                        Box(Modifier.width(70.dp).height(80.dp)) { Text("$rowIndex-$cardIndex") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } }
        try {
            scene.renderFrame(0)
            var frame = 1L
            for (target in 1..15) {
                Snapshot.withMutableSnapshot { state.requestScrollToItem(target) }
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
            return cards
        } finally { scene.close() }
    }
}
