package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlin.test.*
import org.junit.Rule
import org.viptv.app.components.TvNavigation
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvTopBarFontScaleTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val labels = listOf("Home", "Movies", "Series", "Anime", "Live", "Calendar", "My List")

    @Test fun tabsNeverMeetTheAvatarOrWordmarkAtAnyFontScale() {
        val failures = mutableMapOf<String, List<String>>()
        for (scale in listOf(1f, 1.3f, 2f)) for (screen in listOf(Screen.Home, Screen.Library)) {
            topBar(scale, screen).use { page ->
                page.settle()
                val problems = page.problems(labels)
                if (problems.isNotEmpty()) failures["${screen.name} @${scale}x"] = problems
            }
        }
        assertTrue(failures.isEmpty(), failures.entries.joinToString("\n") { (where, found) ->
            "$where: ${found.joinToString("; ")}"
        })
    }

    private fun topBar(scale: Float, screen: Screen): Page {
        val surface = Surfaces.tv
        val scene = ImageComposeScene(surface.width, surface.height, Density(surface.density, scale)) {
            ViptvTheme(true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvNavigation(screen, org.viptv.app.connection.Profile("12", "Parent", null)) {}
                }
            }
        }
        return Page(scene)
    }

    private class Page(private val scene: ImageComposeScene) : AutoCloseable {
        fun settle() {
            scene.renderUntil(what = "the top bar to settle") {
                scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }.any { text(it) == "My List" }
            }
            repeat(4) { scene.render((frame++ + 1) * FRAME_NANOS).close() }
        }

        private var frame = 0L

        fun problems(labels: List<String>): List<String> {
            val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
            val found = labels.mapNotNull { label -> nodes.firstOrNull { text(it) == label }?.let { label to it } }
            val missing = labels - found.map { it.first }.toSet()
            if (missing.isNotEmpty()) return listOf("missing tabs: $missing")
            val avatar = nodes.filter { it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.top < 200f }
                .maxByOrNull { it.boundsInRoot.right }?.boundsInRoot ?: return listOf("no profile avatar")
            val brand = nodes.firstOrNull { text(it) == "VIPTV" }?.boundsInRoot
            val problems = mutableListOf<String>()
            for ((label, node) in found) {
                val bounds = node.boundsInRoot
                if (overlap(bounds, avatar) > 0f) problems += "'$label' $bounds overlaps the avatar $avatar"
                if (bounds.right > avatar.left) problems += "'$label' $bounds crosses the avatar edge ${avatar.left}"
                if (brand != null && overlap(bounds, brand) > 0f) problems += "'$label' $bounds overlaps the wordmark $brand"
                if (bounds.left < 0f || bounds.right > Surfaces.tv.width) problems += "'$label' $bounds is off screen"
            }
            for (i in found.indices) for (j in i + 1 until found.size) {
                if (overlap(found[i].second.boundsInRoot, found[j].second.boundsInRoot) > 0f)
                    problems += "'${found[i].first}' overlaps '${found[j].first}'"
            }
            return problems
        }

        private fun text(node: SemanticsNode): String = listOf(
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty(),
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty(),
        ).filter { it.isNotBlank() }.joinToString(" ")

        private fun overlap(a: Rect, b: Rect): Float =
            maxOf(0f, minOf(a.right, b.right) - maxOf(a.left, b.left)) * maxOf(0f, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))

        override fun close() = scene.close()
    }
}
