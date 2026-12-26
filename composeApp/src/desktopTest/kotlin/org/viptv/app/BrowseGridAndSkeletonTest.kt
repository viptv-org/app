package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.junit.Rule
import org.viptv.app.components.LOADING_ROW_TAG
import org.viptv.app.components.ListsLoading
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.browse.BrowseScreen
import org.viptv.app.features.browse.BrowserBrowseScreen
import org.viptv.app.features.library.LibraryScreen
import org.viptv.app.features.search.SearchScreen
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class BrowseGridAndSkeletonTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val captureDir = System.getenv("VIPTV_BROWSE_CAPTURE_DIR")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }

    private val sampleCards = (1..48).map { i ->
        Card(
            MediaIdentity("movie-$i", "movie", emptyList()),
            provider_id = "addon:1",
            title = "Movie $i",
            subtitle = "${2000 + (i % 25)}",
            badges = emptyList(),
        )
    }

    private fun render(width: Int, height: Int, reducedMotion: Boolean = true, content: @Composable () -> Unit): ImageComposeScene {
        val scene = ImageComposeScene(width, height, Density(1f)) {
            CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
                ViptvTheme(false) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) { content() }
                }
            }
        }
        repeat(16) { scene.render(it * 16_666_667L).close() }
        return scene
    }

    private fun capture(scene: ImageComposeScene, name: String): Image {
        val image = scene.render(20 * 16_666_667L)
        captureDir?.let { dir ->
            image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) }
        }
        return image
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> =
        listOf(node) + node.children.flatMap(::flatten)

    private fun cardBounds(scene: ImageComposeScene): List<Rect> =
        nodes(scene)
            .filter { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.startsWith("Movie ") }
            }
            .map { it.boundsInRoot }
            .filter { it.width > 10f && it.height > 10f }

    private fun skeletonBounds(scene: ImageComposeScene): Rect =
        nodes(scene)
            .first { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(ListsLoading) }
            .boundsInRoot

    private fun readPixels(image: Image): Bitmap {
        val bmp = Bitmap()
        bmp.allocPixels(ImageInfo(image.width, image.height, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
        assertTrue(image.readPixels(bmp, 0, 0), "readPixels succeeded")
        return bmp
    }

    private fun isBackground(pixel: Int, bgArgb: Int): Boolean {
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        val br = (bgArgb ushr 16) and 0xFF
        val bg = (bgArgb ushr 8) and 0xFF
        val bb = bgArgb and 0xFF
        return abs(r - br) <= 2 && abs(g - bg) <= 2 && abs(b - bb) <= 2
    }

    private data class Span(val start: Int, val end: Int) {
        val length get() = end - start + 1
    }

    private fun horizontalSpans(bmp: Bitmap, y: Int, left: Int, right: Int, bgArgb: Int): List<Span> {
        val spans = mutableListOf<Span>()
        var start = -1
        for (x in left..right) {
            val lit = !isBackground(bmp.getColor(x, y), bgArgb)
            if (lit && start < 0) start = x
            else if (!lit && start >= 0) {
                spans += Span(start, x - 1)
                start = -1
            }
        }
        if (start >= 0) spans += Span(start, right)
        return spans.filter { it.length >= 16 }
    }

    private fun verticalSpans(bmp: Bitmap, x: Int, top: Int, bottom: Int, bgArgb: Int): List<Span> {
        val spans = mutableListOf<Span>()
        var start = -1
        for (y in top..bottom) {
            val lit = !isBackground(bmp.getColor(x, y), bgArgb)
            if (lit && start < 0) start = y
            else if (!lit && start >= 0) {
                spans += Span(start, y - 1)
                start = -1
            }
        }
        if (start >= 0) spans += Span(start, bottom)
        return spans.filter { it.length >= 16 }
    }

    private fun measureSkeletonGrid(scene: ImageComposeScene, captureName: String): Triple<List<Span>, List<Span>, Rect> {
        val region = skeletonBounds(scene)
        val bgArgb = Palette.background.toArgb()
        capture(scene, captureName).use { image ->
            val bmp = readPixels(image)
            val left = region.left.roundToInt().coerceIn(0, image.width - 1)
            val right = (region.right.roundToInt() - 1).coerceIn(left, image.width - 1)
            val top = region.top.roundToInt().coerceIn(0, image.height - 1)
            val bottom = (region.bottom.roundToInt() - 1).coerceIn(top, image.height - 1)
            val sampleY = (top + 24).coerceAtMost(bottom)
            val cols = horizontalSpans(bmp, sampleY, left, right, bgArgb)
            assertTrue(cols.isNotEmpty(), "$captureName: expected skeleton columns at y=$sampleY in $region")
            val sampleX = (cols.first().start + cols.first().end) / 2
            val rows = verticalSpans(bmp, sampleX, top, bottom, bgArgb)
            return Triple(cols, rows, region)
        }
    }

    @Test fun browseGridUsesAdaptiveDesktopColumnsAndNeverStretchesOnWideWindows() {
        data class Case(val w: Int, val h: Int, val minCols: Int, val maxCardWidth: Float, val name: String)
        val cases = listOf(
            Case(390, 844, minCols = 3, maxCardWidth = 130f, name = "browse-content-390x844"),
            Case(1101, 719, minCols = 5, maxCardWidth = 220f, name = "browse-content-1101x719"),
            Case(1440, 900, minCols = 7, maxCardWidth = 220f, name = "browse-content-1440x900"),
            Case(2560, 1080, minCols = 13, maxCardWidth = 220f, name = "browse-content-2560x1080"),
            Case(3431, 1372, minCols = 14, maxCardWidth = 220f, name = "browse-content-3431x1372"),
        )
        for (c in cases) {
            val scene = render(c.w, c.h) {
                BrowseScreen(Screen.Movies, null, television = false, open = {}, loadedCards = sampleCards, busy = false)
            }
            try {
                capture(scene, c.name).close()
                val bounds = cardBounds(scene)
                assertTrue(bounds.isNotEmpty(), "${c.name}: cards rendered")
                val topRowY = bounds.minOf { it.top }
                val firstRow = bounds.filter { abs(it.top - topRowY) <= 2f }.sortedBy { it.left }
                val actualCols = firstRow.size
                val maxW = firstRow.maxOf { it.width }
                if (c.w < 640) {
                    assertEquals(3, actualCols, "${c.name}: phone shows 3 columns (got $actualCols, widths=${firstRow.map { it.width }})")
                } else {
                    assertTrue(actualCols >= c.minCols, "${c.name}: expected >= ${c.minCols} columns, got $actualCols (maxW=$maxW)")
                }
                assertTrue(maxW <= c.maxCardWidth, "${c.name}: card width $maxW exceeded ${c.maxCardWidth}dp (cols=$actualCols)")
            } finally { scene.close() }
        }
    }

    @Test fun browsePosterSkeletonKeepsTwoToThreeAspectAndMatchesAdaptiveColumns() {
        data class Case(val w: Int, val h: Int, val expectedGap: Int, val name: String)
        val cases = listOf(
            Case(390, 844, expectedGap = 14, name = "browse-loading-390x844"),
            Case(1101, 719, expectedGap = 20, name = "browse-loading-1101x719"),
            Case(1440, 900, expectedGap = 20, name = "browse-loading-1440x900"),
            Case(2560, 1080, expectedGap = 20, name = "browse-loading-2560x1080"),
            Case(3431, 1372, expectedGap = 20, name = "browse-loading-3431x1372"),
        )
        for (c in cases) {
            val contentScene = render(c.w, c.h) {
                BrowseScreen(Screen.Movies, null, television = false, open = {}, loadedCards = sampleCards, busy = false)
            }
            val expectedCols = try {
                val bounds = cardBounds(contentScene)
                val topRowY = bounds.minOf { it.top }
                bounds.filter { abs(it.top - topRowY) <= 2f }.size
            } finally { contentScene.close() }

            val loadingScene = render(c.w, c.h) {
                BrowseScreen(Screen.Movies, null, television = false, open = {}, loadedCards = emptyList(), busy = true)
            }
            try {
                val (cols, rows, region) = measureSkeletonGrid(loadingScene, c.name)
                val tileW = cols.first().length
                val row0H = rows.first().length
                val expectedH = (tileW * 1.5f).roundToInt()
                assertEquals(expectedCols, cols.size, "${c.name}: skeleton cols=${cols.size} != grid cols=$expectedCols (region=$region, tileW=$tileW, rows=$rows)")
                assertTrue(abs(row0H - expectedH) <= 3, "${c.name}: row0 height=$row0H should be ~2:3 ($expectedH for width=$tileW), rows=$rows, region=$region")
                assertTrue(rows.size >= 2, "${c.name}: expected at least 2 visible rows separated by a gap, got rows=$rows in $region")
                val rowGap = rows[1].start - rows[0].end - 1
                assertTrue(abs(rowGap - c.expectedGap) <= 2, "${c.name}: expected row gap ~${c.expectedGap}px, got $rowGap (rows=$rows)")
            } finally { loadingScene.close() }
        }
    }

    @Test fun searchPlaceholdersAreTwoShelvesOfTwoToThreePostersOnAShortWindow() {
        val scene = render(1101, 719) {
            SearchScreen("dune", emptyList(), emptyList(), busy = true, error = null, desktop = true, query = {}, open = {}, editQuery = {},
                searchRows = listOf(SearchResultRow("addon:1", "Fast", "stremio", addon_id = 1, state = "Loading")))
        }
        try {
            val posters = scene.everyNode().filter { it.config.getOrNull(SemanticsProperties.TestTag) == LOADING_ROW_TAG }
            val shelves = posters.groupBy { it.positionInRoot.y }
            assertEquals(2, shelves.size, "one shelf per kind of title")
            for (poster in posters) assertTrue(abs(poster.size.height - poster.size.width * 1.5f) <= 1f, "a ${poster.size} placeholder is not a poster")
            for (shelf in shelves.values) assertTrue(shelf.maxOf { it.positionInRoot.x + it.size.width } >= 1101f, "the shelf reaches the edge of the window")
        } finally { scene.close() }
    }

    @Test fun otherDesktopPosterSkeletonsKeepTwoToThreeAspectOnShortWindows() {
        val screens: List<Pair<String, @Composable () -> Unit>> = listOf(
            "browser-browse-1101x719" to {
                BrowserBrowseScreen(Screen.Movies, emptyList(), null, BrowseQuery("movie"), busy = true, error = null,
                    more = null, open = {}, changed = { _, _ -> }, multipleChanged = { _, _ -> }, applyQuery = {})
            },
            "library-1101x719" to {
                LibraryScreen(emptyList(), available = true, television = false, open = {}, history = {}, home = {},
                    snapshot = null, busy = true)
            },
        )
        for ((name, content) in screens) {
            val scene = render(1101, 719, content = content)
            try {
                val (cols, rows, region) = measureSkeletonGrid(scene, name)
                val tileW = cols.first().length
                val row0H = rows.first().length
                val expectedH = (tileW * 1.5f).roundToInt()
                assertTrue(cols.size >= 5, "$name: expected >= 5 adaptive columns, got ${cols.size}")
                assertTrue(abs(row0H - expectedH) <= 3, "$name: row0 height=$row0H should be ~2:3 ($expectedH for width=$tileW), rows=$rows, region=$region")
                assertTrue(rows.size >= 2, "$name: expected at least 2 rows with a gap, got rows=$rows")
                val rowGap = rows[1].start - rows[0].end - 1
                assertTrue(rowGap in 8..24, "$name: expected clean row gap, got $rowGap (rows=$rows)")
            } finally { scene.close() }
        }
    }
}
