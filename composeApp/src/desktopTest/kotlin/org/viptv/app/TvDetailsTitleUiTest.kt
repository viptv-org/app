@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.io.File
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.getAllSemanticsNodes
import org.junit.runner.RunWith
import org.viptv.app.components.saveActionLabel
import org.viptv.app.features.details.RESTART_LABEL
import org.viptv.app.features.details.TvDetailExtras
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewTvDetails
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.DetailSnapshot

@TestTimeout(300)
@RunWith(CaseRunner::class)
class TvDetailsTitleUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Pinned(val name: String, val detail: DetailSnapshot, val downs: Int)

    private val surfaces = listOf(1f, 1.3f).map { TestSurface("tv", 960, 540, 2f, FormFactor.Television, tvTextScale = it) }

    private val rows = listOf(
        Pinned("movie-hero", PreviewTvDetails.movie, 0),
        Pinned("movie-more-like-this", PreviewTvDetails.movie, 1),
        Pinned("series-hero", PreviewTvDetails.series, 0),
        Pinned("series-episodes", PreviewTvDetails.series, 1),
        Pinned("series-more-like-this", PreviewTvDetails.series, 2),
    )

    private val rowNames = rows.map { it.name }

    private fun DetailSnapshot.titled(blank: Boolean) = if (blank) copy(item = item.copy(title = "")) else this

    private var focusManager: FocusManager? = null

    @Composable private fun Page(row: Pinned, blank: Boolean) = Box(Modifier.fillMaxSize().background(Palette.background)) {
        focusManager = LocalFocusManager.current
        TvDetailsScreen(row.detail.titled(blank), busy = false, error = null, sources = {}, extras = PreviewTvDetails.movieExtras)
    }

    private fun focusedText(scene: androidx.compose.ui.ImageComposeScene): String = TvCardScenes.nodes(scene)
        .firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let { node ->
            listOfNotNull(node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).joinToString(" ")
        }.orEmpty()

    private fun onScreen(scene: androidx.compose.ui.ImageComposeScene, surface: TestSurface): Map<String, Boolean> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }.mapNotNull { node ->
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: return@mapNotNull null
            val b = node.boundsInRoot
            text to (b.width > 0f && b.top >= -0.5f && b.bottom <= surface.height + 0.5f && b.left >= -0.5f && b.right <= surface.width + 0.5f)
        }.groupBy({ it.first }, { it.second }).mapValues { (_, seen) -> seen.any { it } }

    private suspend fun render(surface: TestSurface, row: Pinned, blank: Boolean, capture: String?): Bitmap {
        val scene = surface.scene(deterministicImages) { surface.Themed { Page(row, blank) } }
        try {
            var frame = scene.awaitRender(what = "${row.name} hero focus") { focusedText(scene).contains("Play") }
            repeat(row.downs) {
                val before = focusedText(scene)
                if (!scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown)))
                    requireNotNull(focusManager).moveFocus(FocusDirection.Down)
                scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
                frame = scene.awaitRender(from = frame, what = "${row.name} focus moved down") { focusedText(scene).let { it.isNotEmpty() && it != before } }
                frame = scene.renderFor(800.milliseconds, frame)
            }
            frame = scene.renderFor(2000.milliseconds, frame)
            capture?.takeIf { !blank }?.let { dir ->
                File(dir).mkdirs()
                scene.render(frame * FRAME_NANOS).use { image ->
                    File(dir, "${row.name}-${surface.tvTextScale}x.png").writeBytes(requireNotNull(image.encodeToData()).bytes)
                }
            }
            return scene.render(frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }
        } finally { scene.close() }
    }

    private fun differing(a: Bitmap, b: Bitmap): Int {
        var count = 0
        for (y in 0 until a.height) for (x in 0 until a.width) if (a.getColor(x, y) != b.getColor(x, y)) count++
        return count
    }

    @Test @Each("rowNames") fun everyPinnedTvDetailRowDrawsThePageTitleAsText(row: String) = drawsThePageTitle(row, surfaces.first())

    @Test @Each("rowNames") fun everyPinnedTvDetailRowDrawsThePageTitleInALargerText(row: String) = drawsThePageTitle(row, surfaces.last())

    private fun drawsThePageTitle(name: String, surface: TestSurface) = runBlocking {
        val row = rows.single { it.name == name }
        val named = render(surface, row, blank = false, capture = System.getenv("VIPTV_TV_DETAIL_TITLE_CAPTURE"))
        val blank = render(surface, row, blank = true, capture = null)
        val changed = differing(named, blank)
        assertTrue(changed >= 400, "$name @${surface.tvTextScale}x: the title's text is not drawn on screen ($changed px differ)")
    }

    @Test fun heroActionsNameThemselvesWithoutFocus() = runBlocking {
        val surface = surfaces.first()
        val scene = surface.scene(deterministicImages) {
            surface.Themed {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvDetailsScreen(PreviewTvDetails.series, busy = false, error = null, sources = {},
                        extras = TvDetailExtras(PreviewTvDetails.episodes[1], "Resume S1 E2", "38m left", PreviewTvDetails.recommendations),
                        playFromStart = {})
                }
            }
        }
        try {
            val labels = listOf(saveActionLabel(false), RESTART_LABEL)
            var frame = scene.awaitRender(what = "hero") { onScreen(scene, surface)["Resume S1 E2"] == true }
            frame = scene.renderFor(500.milliseconds, frame)
            val shown = onScreen(scene, surface)
            assertTrue(labels.all { shown[it] == true }, "unfocused hero actions show no label: ${labels.filter { shown[it] != true }}")
        } finally { scene.close() }
    }
}
