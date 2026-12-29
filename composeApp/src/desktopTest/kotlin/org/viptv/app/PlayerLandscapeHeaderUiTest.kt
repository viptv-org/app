@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TransportChromeGap
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.player.PlayerFact
import org.viptv.app.preview.PreviewData
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

internal class PlayerLandscapeHeaderUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Layout(val name: String, val width: Int, val height: Int, val fontScale: Float)
    private val layouts = listOf(
        Layout("phone-landscape-1.0", 568, 320, 1f),
        Layout("phone-landscape-1.3", 568, 320, 1.3f),
        Layout("phone-landscape-2.0", 568, 320, 2f),
    )

    private var frame = 0L
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
    private fun text(ns: List<SemanticsNode>, value: String) = ns.firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true
    }
    private fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") { it }
        ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
    private fun capture(scene: ImageComposeScene, layout: Layout) {
        val dir = System.getenv("VIPTV_PLAYER_HEADER_RENDER_DIR")?.let(::File)?.also { it.mkdirs() } ?: return
        scene.render(1_000_000_000L).use { image -> File(dir, "${layout.name}.png").writeBytes(image.encodeToData()!!.bytes) }
    }
    private fun overlaps(a: Rect, b: Rect) = minOf(a.right, b.right) - maxOf(a.left, b.left) > .5f &&
        minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) > .5f

    @Test fun thePlayerHeaderStaysClearOfTheTransportOnASmallLandscapePhone() {
        val failures = mutableListOf<String>()
        for (layout in layouts) {
            val density = 2f
            val scene = uiScene(layout.width * density.toInt(), layout.height * density.toInt(), Density(density, layout.fontScale)) {
                ViptvTheme(pointer = false) {
                    val facts = MutableStateFlow<PlayerFact>(PlayerFact.Progress(842_000, 3_132_000))
                    PlayerScreen(null, true, {}, {}, {}, title = PreviewData.playerTitle, phone = true,
                        preview = PlayerFact.Progress(842_000, 3_132_000),
                        tvExtras = TvPlaybackExtras(episodes = PreviewData.playerEpisodes, nextEpisode = PreviewData.playerNextEpisode),
                        playEpisode = {}, chooseSources = {}, externalFacts = facts, canvasColor = Palette.background, toggleFullscreen = {})
                }
            }
            try {
                repeat(40) { scene.renderFrame(frame++ * 16_666_667L) }
                capture(scene, layout)
                val ns = nodes(scene)
                val at = layout.name
                fun check(ok: Boolean, message: String) { if (!ok) failures += message }
                val title = text(ns, PreviewData.playerTitle.title)
                val subtitle = text(ns, PreviewData.playerTitle.subtitle!!)
                if (title == null) failures += "$at: the title is drawn"
                if (subtitle == null) failures += "$at: the subtitle is drawn"
                val controls = listOf("Back 10 seconds", "Play", "Pause", "Forward 10 seconds").mapNotNull { name ->
                    val node = ns.firstOrNull { node -> label(node) == name } ?: return@mapNotNull null
                    val control = generateSequence(node) { it.parent }.firstOrNull { it.config.contains(SemanticsActions.OnClick) } ?: node
                    name to control.boundsInRoot
                }
                check(controls.isNotEmpty(), "$at: the transport controls are drawn")
                if (layout.fontScale == 1f) {
                    val chromeTop = ns.first { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag }.boundsInRoot.top
                    val lowest = controls.maxOf { (_, bounds) -> bounds.bottom }
                    check(lowest == chromeTop - TransportChromeGap.value * density, "$at: the transport keeps its place above the timeline, $lowest over $chromeTop")
                }
                val header = listOfNotNull(title, subtitle).map { it to it.boundsInRoot }
                for ((name, bounds) in controls) for ((node, textBounds) in header) {
                    check(!overlaps(textBounds, bounds), "$at: “${label(node)}” at $textBounds overlaps $name at $bounds")
                }
                for ((node, bounds) in header) {
                    val screenH = layout.height * density
                    check(bounds.top >= 0f && bounds.bottom <= screenH + .5f, "$at: “${label(node)}” is on screen: $bounds")
                }
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
