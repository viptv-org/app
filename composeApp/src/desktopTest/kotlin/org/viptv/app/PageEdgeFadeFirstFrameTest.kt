package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.FocusLazyColumn
import org.viptv.app.components.FocusLazyVerticalGrid
import org.viptv.app.components.LocalBarsFadeContent
import org.viptv.app.components.ScrollEdgeFadeHeight
import org.viptv.app.features.sources.TvSourcesScreen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PageEdgeFadeFirstFrameTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val fade = ScrollEdgeFadeHeight.value.roundToInt()
    private val background = Palette.background.toArgb()
    private val raised = Palette.raised.toArgb()

    private var frame = 0L

    @Test fun theTopFadeOfARestoredPageIsInItsFirstFrame() {
        val failures = listOf(Page.Phone, Page.Tablet).flatMap { layout ->
            PageKind.entries.mapNotNull { kind -> restoredPage(layout, kind) }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun theBottomFadeOfTheTvSourceListIsInItsFirstFrame() {
        var sources by mutableStateOf(tvSources(3))
        val scene = uiScene(1920, 1080, Density(2f)) {
            ViptvTheme(television = true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                TvSourcesScreen(null, sources, busy = false, error = null, choose = {}, back = {})
            } }
        }
        try {
            settle(scene, 60)
            sources = tvSources(30)
            val first = shot(scene, "tv-sources-first")
            settle(scene, 60)
            val settled = shot(scene, "tv-sources-settled")
            assertTrue(distance(settled.last(), TV_PANEL) <= 3,
                "the list's bottom edge does not meet the panel colour once settled: ${settled.map(::hex)}")
            assertTrue(distance(settled.first(), settled.last()) > 8,
                "the settled fade is missing: ${settled.map(::hex)}")
            assertEquals(settled, first, "the rows arrive without their bottom fade: ${first.map(::hex)}, settled ${settled.map(::hex)}")
        } finally { scene.close() }
    }

    private fun restoredPage(layout: Page, kind: PageKind): String? {
        var visiting by mutableStateOf(true)
        var barBottom = 0f
        val scene = uiScene(layout.width, layout.height, Density(1f)) {
            ViptvTheme(false) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                CompositionLocalProvider(LocalBarsFadeContent provides true) {
                    val routes = rememberSaveableStateHolder()
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().height(56.dp).background(Palette.background)
                            .onGloballyPositioned { barBottom = it.boundsInRoot().bottom })
                        Box(Modifier.weight(1f)) {
                            if (visiting) routes.SaveableStateProvider("page") { kind.content() }
                        }
                    }
                }
            } }
        }
        val where = "${kind.label} on ${layout.label}"
        try {
            settle(scene, 30)
            scrollPage(scene, 900f)
            settle(scene, 60)
            visiting = false
            settle(scene, 12)
            visiting = true
            val strip = { name: String -> shot(scene, "$where $name".lowercase().replace(' ', '-'), 20, barBottom.roundToInt() + 1, fade) }
            val first = strip("first")
            settle(scene, 60)
            val settled = strip("settled")
            if (distance(settled.first(), background) > 3) return "$where: the settled fade does not start at the background: ${settled.map(::hex)}"
            if (distance(settled.last(), raised) > 3) return "$where: the settled fade does not reach the content colour: ${settled.map(::hex)}"
            if (first != settled) return "$where: Back shows ${first.map(::hex)} in its first frame, settled ${settled.map(::hex)}"
            return null
        } finally { scene.close() }
    }

    private enum class Page(val label: String, val width: Int, val height: Int) {
        Phone("Phone", 393, 852), Tablet("Tablet", 834, 1112)
    }

    private enum class PageKind(val label: String) {
        Column("FocusLazyColumn"), Grid("FocusLazyVerticalGrid");

        @Composable fun content() = when (this) {
            Column -> FocusLazyColumn(Modifier.fillMaxSize()) {
                items(60) { Box(Modifier.fillMaxWidth().height(60.dp).background(Palette.raised)) }
            }
            Grid -> FocusLazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize()) {
                items(90) { Box(Modifier.fillMaxWidth().height(180.dp).background(Palette.raised)) }
            }
        }
    }

    private fun tvSources(count: Int) = (1..count).map { n ->
        SourceCandidate("s$n", "addon:$n", "Source $n\n1080p", detail = "Episode 14 source $n\n👤 ${40 - n} 💾 1.2 GB ⚙️ Site",
            quality_height = 1080, presentation = SourcePresentation(provider_name = "Source $n"))
    }

    private fun settle(scene: ImageComposeScene, count: Int) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }

    private fun shot(scene: ImageComposeScene, name: String, x: Int = TV_X, fromY: Int = TV_FROM, rows: Int = TV_ROWS): List<Int> {
        val out = mutableListOf<Int>()
        scene.render(frame++ * FRAME_NANOS).use { image ->
            System.getenv(CAPTURE_DIR)?.let { dir ->
                File(dir).mkdirs()
                image.encodeToData()!!.use { File(File(dir), "$name.png").writeBytes(it.bytes) }
            }
            Bitmap.makeFromImage(image).use { pixels -> (0 until rows).forEach { row -> out += pixels.getColor(x, fromY + row) } }
        }
        pumpSceneEvents()
        return out
    }

    private fun scrollPage(scene: ImageComposeScene, by: Float) {
        val scroller = nodes(scene).filter { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            .maxByOrNull { it.boundsInRoot.height } ?: error("no scrolling page")
        scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, by)
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun distance(a: Int, b: Int) = (0..2).maxOf { abs(((a shr (it * 8)) and 0xFF) - ((b shr (it * 8)) and 0xFF)) }
    private fun hex(color: Int) = "#" + color.toUInt().toString(16).padStart(8, '0')

    private companion object {
        const val CAPTURE_DIR = "VIPTV_EDGE_FADE_CAPTURE_DIR"
        val TV_PANEL = 0xFF161618.toInt()
        const val TV_X = 1700
        const val TV_FROM = 950
        const val TV_ROWS = 128
    }
}
