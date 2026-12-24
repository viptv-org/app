package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import org.viptv.app.components.FocusLazyVerticalGrid
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals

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

    @Test fun aGridShowsTheNewSizeInTheFirstFrameAfterAResize() = followsAResize { width ->
        FocusLazyVerticalGrid(GridCells.Fixed(1)) { item { Text(width) } }
    }

    @Test fun aScrolledRowComposesItemsAsBefore() {
        val wrapped = scrollCompositions { state, content -> FocusLazyRow(state = state, content = content) }
        val plain = scrollCompositions { state, content -> LazyRow(state = state, content = content) }
        assertEquals(plain, wrapped)
    }

    private fun scrollCompositions(row: @Composable (LazyListState, LazyListScope.() -> Unit) -> Unit): Int {
        val state = LazyListState()
        var composed = 0
        val scene = uiScene(400, 120) { ViptvTheme {
            row(state) {
                items(60, key = { it }, contentType = { if (it % 2 == 0) "wide" else "portrait" }) { index ->
                    composed++
                    Box(Modifier.width(40.dp)) { Text("$index") }
                }
            }
        } }
        try {
            scene.renderFrame(0)
            var frame = 1L
            for (target in 1..30) {
                Snapshot.withMutableSnapshot { state.requestScrollToItem(target) }
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
            return composed
        } finally { scene.close() }
    }

    private fun followsAResize(list: @Composable (String) -> Unit) {
        val scene = uiScene(400, 300) { ViptvTheme { BoxWithConstraints { list("${constraints.maxWidth} wide") } } }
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
}
