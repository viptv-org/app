package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.PopoverMenu
import org.viptv.app.components.PopoverMenuDivider
import org.viptv.app.components.PopoverMenuItem
import org.viptv.app.features.downloads.OFFLINE_ACTION_REASON
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PopoverMenuRowWrapUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val rows = listOf("Download details", "Change source", "Delete download")

    @Test fun everyMenuRowReadsItsLabelInFullAtALargeTextSize() {
        for ((name, width, height, fontScale) in listOf(
            Layout("phone 200%", 390, 844, 2f),
            Layout("phone 130%", 390, 844, 1.3f),
            Layout("desktop 1280 200%", 1280, 800, 2f),
            Layout("desktop 1440 200%", 1440, 900, 2f),
        )) {
            val scene = scene(width, height, fontScale)
            try {
                frames(scene, 30)
                var wrapped = 0
                for (label in rows) {
                    val layout = layout(scene, label)
                    assertEquals(label.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true),
                        "$name: '$label' reads in full, no ellipsis (${layout.lineCount} lines)")
                    if (layout.lineCount > 1) wrapped++
                    val bounds = row(scene, label).boundsInRoot
                    assertTrue(bounds.left >= 0f && bounds.right <= width && bounds.top >= 0f && bounds.bottom <= height,
                        "$name: '$label' stays inside the window: $bounds")
                }
                if (fontScale >= 2f) assertTrue(wrapped >= 2, "$name: long labels wrap onto a second line, $wrapped of ${rows.size} did")
            } finally { scene.close() }
        }
    }

    @Test fun theRowGrowsWithItsLabelAndTheRowsDoNotOverlap() {
        val single = scene(390, 844, 1f)
        val large = scene(390, 844, 2f)
        try {
            frames(single, 30); frames(large, 30)
            val oneLine = row(single, "Download details").boundsInRoot
            val twoLines = row(large, "Download details").boundsInRoot
            assertTrue(twoLines.height > oneLine.height, "the row grows for its second line: ${oneLine.height} -> ${twoLines.height}")
            assertTrue(oneLine.height >= 44f, "a one-line row keeps its minimum height: ${oneLine.height}")
            val tops = rows.map { row(large, it).boundsInRoot }.sortedBy { it.top }
            for ((above, below) in tops.zipWithNext()) assertTrue(below.top >= above.bottom - 0.5f,
                "the rows stay apart: $above then $below")
        } finally { single.close(); large.close() }
    }

    @Test fun theTvMenuRowsReadInFullAtEveryTextSize() {
        for ((name, fontScale) in listOf("tv 100%" to 1f, "tv 130%" to 1.3f)) {
            val scene = scene(1920, 1080, fontScale, television = true)
            try {
                frames(scene, 30)
                for (label in rows) {
                    val layout = layout(scene, label)
                    assertEquals(label.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true),
                        "$name: '$label' reads in full (${layout.lineCount} lines)")
                }
            } finally { scene.close() }
        }
    }

    @Test fun aMenuTallerThanTheWindowStaysInsideItAndScrolls() {
        val width = 844
        val height = 390
        val many = (1..12).map { "Row $it of the download menu" }
        val scene = uiScene(width, height, Density(1f, 2f)) {
            ViptvTheme { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).size(44.dp)) {
                        PopoverMenu(expanded = true, onDismissRequest = {}, paneTitle = "Download actions") {
                            many.forEach { label -> PopoverMenuItem(label, onClick = {}) }
                            PopoverMenuDivider()
                            PopoverMenuItem("Cancel", onClick = {})
                        }
                    }
                }
            } }
        }
        try {
            frames(scene, 30)
            val bounds = pane(scene, "Download actions").boundsInRoot
            assertTrue(bounds.top >= 0f && bounds.bottom <= height + 0.5f,
                "a menu near the bottom edge stays inside the ${height}px window: $bounds")
            val scroll = merged(scene).firstOrNull { node ->
                node.config.contains(SemanticsActions.ScrollBy) &&
                    node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { it.maxValue() > 0f } == true
            } ?: fail("the menu taller than the window scrolls")
            val before = rowOrNull(scene, "Cancel")?.boundsInRoot
            assertTrue(before == null || before.height == 0f || before.bottom > height + 0.5f,
                "the last row is out of view before it scrolls: $before")
            scroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f)
            frames(scene, 10)
            val after = row(scene, "Cancel").boundsInRoot
            assertTrue(after.height > 0f && after.bottom <= height + 0.5f && after.top >= bounds.top - 0.5f,
                "the last row scrolls into view inside the menu: $after in $bounds")
            scroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f, -4000f)
            frames(scene, 10)
            val back = row(scene, many.first()).boundsInRoot
            assertTrue(back.height > 0f && back.top >= bounds.top - 0.5f, "the first row comes back: $back")
        } finally { scene.close() }
    }

    @Test fun theFocusFillCoversTheWholeGrownRow() {
        val requester = FocusRequester()
        val label = "Remove from Continue Watching"
        val scene = scene(1920, 1080, 2f, television = true, rows = listOf(label), focus = requester)
        try {
            frames(scene, 20)
            requester.requestFocus()
            frames(scene, 40)
            val grown = row(scene, label).boundsInRoot
            assertTrue(layout(scene, label).lineCount > 1, "the row wraps onto more than one line")
            val pixels = Bitmap.makeFromImage(scene.render(frame++ * FRAME_NANOS))
            val x = (grown.left + 9f).toInt()
            for (y in listOf(grown.top + 9f, grown.center.y, grown.bottom - 9f)) {
                assertEquals(Palette.raised.toArgb(), pixels.getColor(x, y.toInt()),
                    "the focused row's fill covers it at ($x, ${y.toInt()}) of ${grown.top.toInt()}..${grown.bottom.toInt()}")
            }
        } finally { scene.close() }
    }

    @Test fun aNoteUnderAWrappedLabelAlsoReadsInFull() {
        val scene = scene(390, 844, 2f) {
            PopoverMenu(expanded = true, onDismissRequest = {}) {
                PopoverMenuItem("Change source", enabled = false, note = OFFLINE_ACTION_REASON, onClick = {})
                PopoverMenuDivider()
                PopoverMenuItem("Cancel", onClick = {})
            }
        }
        try {
            frames(scene, 30)
            val layout = layout(scene, OFFLINE_ACTION_REASON)
            assertEquals(OFFLINE_ACTION_REASON.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true),
                "the note reads in full: ${layout.lineCount} lines")
        } finally { scene.close() }
    }

    @Test fun captureEveryLayout() {
        val dir = System.getenv("VIPTV_MENU_WRAP_CAPTURE_DIR") ?: return
        for ((name, width, height, fontScale, television) in listOf(
            Shot("phone-390-200pct", 390, 844, 2f, false),
            Shot("phone-390-130pct", 390, 844, 1.3f, false),
            Shot("desktop-1280-200pct", 1280, 800, 2f, false),
            Shot("desktop-1440-200pct", 1440, 900, 2f, false),
            Shot("tv-1920-100pct", 1920, 1080, 1f, true),
            Shot("tv-1920-130pct", 1920, 1080, 1.3f, true),
        )) {
            val scene = scene(width, height, fontScale, television = television)
            try {
                frames(scene, 30)
                File(dir).mkdirs()
                scene.render(frame++ * FRAME_NANOS).use { image ->
                    image.encodeToData()!!.use { File(dir, "${name}.png").writeBytes(it.bytes) }
                }
            } finally { scene.close() }
        }
    }

    private data class Layout(val name: String, val width: Int, val height: Int, val fontScale: Float)
    private data class Shot(val name: String, val width: Int, val height: Int, val fontScale: Float, val television: Boolean)

    private fun scene(width: Int, height: Int, fontScale: Float, television: Boolean = false,
        rows: List<String> = this.rows, focus: FocusRequester? = null, content: (@Composable () -> Unit)? = null): ImageComposeScene {
        frame = 0
        return uiScene(width, height, Density(1f, fontScale)) {
            ViptvTheme(television) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                Box(Modifier.fillMaxSize()) {
                    if (content != null) content() else PopoverMenu(expanded = true, onDismissRequest = {}, television = television, paneTitle = "Download actions") {
                        rows.forEach { label -> PopoverMenuItem(label, requester = focus?.takeIf { label == rows.first() }, onClick = {}) }
                        PopoverMenuDivider()
                        PopoverMenuItem("Cancel", onClick = {})
                    }
                }
            } }
        }
    }

    private var frame = 0L
    private fun frames(scene: ImageComposeScene, count: Int = 20) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
    private fun unmerged(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun merged(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
    private fun node(scene: ImageComposeScene, label: String) =
        unmerged(scene).firstOrNull { text(it) == label && it.boundsInRoot.height > 0f } ?: fail("no text '$label' in ${unmerged(scene).map(::text)}")
    private fun rowOrNull(scene: ImageComposeScene, label: String) =
        merged(scene).firstOrNull { label in text(it) && it.config.contains(SemanticsActions.OnClick) }
    private fun row(scene: ImageComposeScene, label: String) =
        rowOrNull(scene, label) ?: fail("no row '$label' in ${merged(scene).map(::text)}")
    private fun pane(scene: ImageComposeScene, title: String) =
        merged(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == title } ?: fail("no menu '$title'")

    private fun layout(scene: ImageComposeScene, label: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(node(scene, label).config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results), "text layout of '$label'")
        return results.single()
    }
}
