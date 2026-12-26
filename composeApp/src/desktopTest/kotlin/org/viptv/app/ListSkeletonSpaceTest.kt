@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.viptv.app.components.ChipSkeleton
import org.viptv.app.components.LOADING_PLACEHOLDER_TAG
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.PosterSkeleton
import org.viptv.app.components.ReleaseRowSkeleton
import org.viptv.app.components.ShelfSkeleton
import org.viptv.app.components.SkeletonCard
import org.viptv.app.components.cutOffBelow

class ListSkeletonSpaceTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val skeletons = listOf<Pair<String, @Composable () -> Unit>>(
        "rows with posters" to { ListRowSkeleton(rows = 6, artwork = 48.dp, artworkRatio = 2f / 3f) },
        "rows with stills" to { ListRowSkeleton(artwork = 160.dp) },
        "rows of text" to { ListRowSkeleton(rows = 6) },
        "poster grid" to { PosterSkeleton(phone = false) },
        "releases" to { ReleaseRowSkeleton(phone = false) },
        "rows on cards" to { ListRowSkeleton(rows = 6, artwork = 48.dp, artworkRatio = 1f,
            card = SkeletonCard(12.dp, PaddingValues(16.dp), 84.dp)) },
        "shelves" to { Column(Modifier.cutOffBelow()) { repeat(2) { ShelfSkeleton(156.dp, 16.dp, 20.sp, 24.sp) } } },
        "chips" to { ChipSkeleton(List(12) { 120.dp }, 36.dp, 18.dp) },
    )

    @Test fun placeholdersNeverOverlapInAShortPage() {
        for (width in listOf(780, 800, 1024, 1280)) for (height in listOf(240, 300, 440, 700)) for ((name, skeleton) in skeletons) {
            val surface = TestSurface("page-${width}x$height", width, height, 1f, FormFactor.Touch)
            val scene = surface.scene(deterministicImages) { surface.Themed { Box(Modifier.fillMaxSize()) { skeleton() } } }
            try {
                repeat(2) { scene.render(it * 16_666_667L).close() }
                val tiles = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .filter { it.config.getOrNull(SemanticsProperties.TestTag) == LOADING_PLACEHOLDER_TAG && it.size.height > 0 }
                    .map { Rect(it.positionInRoot, Size(it.size.width.toFloat(), it.size.height.toFloat())).deflate(.5f) }
                assertTrue(tiles.isNotEmpty(), "$surface $name: draws placeholders")
                val overlaps = tiles.flatMapIndexed { index, one -> tiles.drop(index + 1).filter(one::overlaps).map { "$one covers $it" } }
                assertEquals(emptyList(), overlaps, "$surface $name")
            } finally {
                scene.close()
            }
        }
    }
}
