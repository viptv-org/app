@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.viptv.app.features.live.liveChannelMonogram
import org.viptv.app.preview.PreviewTvLive
import org.viptv.app.preview.UiPreview
import org.viptv.app.state.Screen

class TvLiveChannelColumnTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun referenceChannelNamesAndMonogramsFitTheChannelColumnAt1080p() {
        guide().use { page ->
            page.capture("tv-live-1920")
            for (name in PreviewTvLive.referenceNames) {
                val node = assertNotNull(page.nodes().firstOrNull { page.text(it) == name && it.boundsInRoot.bottom <= 1080f }, "'$name' is drawn in the 1080p guide")
                val layout = assertNotNull(page.layoutOf(node))
                assertTrue(!layout.truncated(), "'$name' is truncated in the ${node.size.width}px channel column")
                val monogram = assertNotNull(liveChannelMonogram(name))
                page.nodes().filter { page.text(it) == monogram }.forEach { tile ->
                    val drawn = assertNotNull(page.layoutOf(tile))
                    assertTrue(!drawn.truncated() && drawn.size.width >= drawn.multiParagraph.intrinsics.maxIntrinsicWidth - 0.5f && tile.boundsInRoot.width >= tile.size.width - 0.5f, "the '$monogram' logo initials are cut")
                }
            }
        }
    }

    @Test fun theFullGuideKeepsAboutEightRowsAt1080p() {
        guide().use { page ->
            val full = assertNotNull(page.nodes().firstOrNull { page.text(it) == "Full guide" && it.config.contains(SemanticsActions.OnClick) }
                ?: page.nodes().firstOrNull { node -> node.config.contains(SemanticsActions.OnClick) && node.children.any { page.text(it) == "Full guide" } })
            full.config[SemanticsActions.OnClick].action!!.invoke()
            page.frames(30)
            page.capture("tv-live-1920-full-guide")
            val numbers = PreviewTvLive.channels.mapNotNull { it.number }.toSet()
            val rows = page.nodes().filter { page.text(it) in numbers && it.boundsInRoot.bottom <= 1080f && it.boundsInRoot.height > 0f }.map(page::text).toSet()
            assertTrue(rows.size >= 8, "the full guide shows ${rows.size} whole rows at 1080p: $rows")
        }
    }

    private fun guide() = Page(ImageComposeScene(1920, 1080, Density(1f)) {
        UiPreview(television = true, screen = Screen.Live, tvDetailVariant = "Guide")
    })

    private fun TextLayoutResult.truncated() = (0 until lineCount).any { isLineEllipsized(it) } || multiParagraph.didExceedMaxLines

    private class Page(private val scene: ImageComposeScene) : AutoCloseable {
        private var frame = 0L

        init { frames(30) }

        fun frames(count: Int) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }

        fun layoutOf(node: SemanticsNode): TextLayoutResult? {
            val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return null
            val results = mutableListOf<TextLayoutResult>()
            action.action?.invoke(results)
            return results.singleOrNull()
        }

        fun capture(name: String) = System.getenv("VIPTV_INTEGRATION_CAPTURE_DIR")?.let { path ->
            File(path).mkdirs()
            scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { File(path, "$name.png").writeBytes(it.bytes) } }
        }

        override fun close() = scene.close()
    }
}
