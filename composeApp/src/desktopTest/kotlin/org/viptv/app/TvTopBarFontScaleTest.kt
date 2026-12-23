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
import kotlin.math.floor
import kotlin.math.roundToInt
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

    @Test fun theFocusedLastTabKeepsItsRingAtEveryFontScale() {
        val failures = mutableMapOf<String, List<String>>()
        for (scale in listOf(1f, 1.3f, 2f)) {
            topBar(scale, Screen.Library).use { page ->
                page.settle()
                page.settleFocus()
                val problems = page.ringProblems("My List")
                if (problems.isNotEmpty()) failures["Library @${scale}x"] = problems
            }
        }
        assertTrue(failures.isEmpty(), failures.entries.joinToString("\n") { (where, found) ->
            "$where: ${found.joinToString("; ")}"
        })
    }

    @Test fun aScrollingRowFadesItemsAtItsEdgesInsteadOfCuttingThem() {
        val long = org.viptv.app.connection.Profile("13", "Grandma Josephine", null)
        val failures = mutableMapOf<String, List<String>>()
        for ((screen, profile) in listOf(Screen.Home to null, Screen.Library to long, Screen.Calendar to long)) {
            topBar(2f, screen, profile).use { page ->
                page.settle()
                if (screen != Screen.Home) page.settleFocus()
                val problems = page.edgeProblems()
                if (problems.isNotEmpty()) failures["${screen.name} ${profile?.name ?: "no profile"} @2.0x"] = problems
            }
        }
        assertTrue(failures.isEmpty(), failures.entries.joinToString("\n") { (where, found) ->
            "$where: ${found.joinToString("; ")}"
        })
    }

    @Test fun aFocusedTabInsideAScrollingRowStaysClearOfTheFade() {
        val long = org.viptv.app.connection.Profile("13", "Grandma Josephine", null)
        topBar(2f, Screen.Calendar, long).use { page ->
            page.settle()
            page.settleFocus()
            val problems = page.ringProblems("Calendar", bright = 235)
            assertTrue(problems.isEmpty(), problems.joinToString("; "))
        }
    }

    @Test fun everyTopBarControlNamesItselfInVisibleText() {
        val failures = mutableMapOf<String, List<String>>()
        val profiles = listOf(org.viptv.app.connection.Profile("12", "Parent", null), null)
        for (scale in listOf(1f, 1.3f, 2f)) for (profile in profiles) {
            topBar(scale, Screen.Home, profile).use { page ->
                page.settle()
                val problems = page.unlabelledControls(profile?.name ?: "Profile")
                if (problems.isNotEmpty()) failures["${profile?.name ?: "no profile"} @${scale}x"] = problems
            }
        }
        assertTrue(failures.isEmpty(), failures.entries.joinToString("\n") { (where, found) ->
            "$where: ${found.joinToString("; ")}"
        })
    }

    private fun topBar(scale: Float, screen: Screen, profile: org.viptv.app.connection.Profile? = org.viptv.app.connection.Profile("12", "Parent", null)): Page {
        val surface = Surfaces.tv
        val scene = ImageComposeScene(surface.width, surface.height, Density(surface.density, scale)) {
            ViptvTheme(true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TvNavigation(screen, profile) {}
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

        fun settleFocus() {
            scene.renderUntil(from = frame, what = "the last tab to take focus") {
                scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
                    .any { it.config.getOrNull(SemanticsProperties.Focused) == true }
            }
            repeat(4) { scene.render((frame++ + 1) * FRAME_NANOS).close() }
        }

        fun edgeProblems(): List<String> {
            val viewport = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
                .firstOrNull { it.config.contains(SemanticsProperties.HorizontalScrollAxisRange) && it.boundsInRoot.top < 200f }
                ?.boundsInRoot ?: return listOf("the tab row does not scroll")
            val image = scene.render((frame++) * FRAME_NANOS)
            try {
                val bitmap = org.jetbrains.skia.Bitmap.makeFromImage(image)
                fun brightest(x: Int) = (viewport.top.roundToInt() until viewport.bottom.roundToInt()).maxOf { y ->
                    val c = bitmap.getColor(x, y)
                    maxOf(c shr 16 and 0xff, c shr 8 and 0xff, c and 0xff)
                }
                return buildList {
                    val left = brightest(floor(viewport.left).toInt() + 1)
                    val right = brightest(floor(viewport.right).toInt() - 2)
                    if (left > 90) add("an item is cut at the left edge of $viewport (brightness $left)")
                    if (right > 90) add("an item is cut at the right edge of $viewport (brightness $right)")
                }
            } finally { image.close() }
        }

        fun ringProblems(label: String, bright: Int = 180): List<String> {
            val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
            val textNode = nodes.firstOrNull { text(it) == label } ?: return listOf("no '$label' text")
            val tab = generateSequence(textNode.parent) { it.parent }.firstOrNull { it.config.contains(SemanticsActions.OnClick) }
                ?: return listOf("no '$label' tab")
            val bounds = tab.boundsInRoot
            val image = scene.render((frame++) * FRAME_NANOS)
            try {
                val bitmap = org.jetbrains.skia.Bitmap.makeFromImage(image)
                val y = bounds.center.y.roundToInt()
                val rightStart = floor(bounds.right).toInt() + 1
                val rightEdge = (rightStart..rightStart + 8).any { x ->
                    (-1..1).any { dy ->
                        val c = bitmap.getColor(x, y + dy)
                        (c shr 16 and 0xff) > bright && (c shr 8 and 0xff) > bright && (c and 0xff) > bright
                    }
                }
                val leftStart = floor(bounds.left).toInt() - 1
                val leftEdge = (leftStart - 8..leftStart).any { x ->
                    (-1..1).any { dy ->
                        val c = bitmap.getColor(x, y + dy)
                        (c shr 16 and 0xff) > bright && (c shr 8 and 0xff) > bright && (c and 0xff) > bright
                    }
                }
                return buildList {
                    if (!rightEdge) add("'$label' focus ring is clipped at the right edge of $bounds")
                    if (!leftEdge) add("'$label' focus ring is clipped at the left edge of $bounds")
                }
            } finally { image.close() }
        }

        private var frame = 0L

        fun unlabelledControls(profileLabel: String): List<String> {
            val controls = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
                .filter { it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.top < 200f }
            if (controls.isEmpty()) return listOf("no top bar controls")
            val problems = controls.filter { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().none { it.text.isNotBlank() } }
                .map { "${text(it).ifBlank { "a control" }} at ${it.boundsInRoot} shows no text" }.toMutableList()
            val labels = controls.map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } }
            if (labels.none { it == "Search" }) problems += "no control reads 'Search'"
            if (labels.none { profileLabel in it }) problems += "no control shows the profile name '$profileLabel'"
            return problems
        }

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
