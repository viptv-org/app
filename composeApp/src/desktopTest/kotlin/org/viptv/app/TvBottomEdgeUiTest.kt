package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.CalendarScreen
import org.viptv.app.features.calendar.CalendarSource
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveClock
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LocalLiveClock
import org.viptv.app.features.live.TvLiveScreen
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvBottomEdgeUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val surface = Surfaces.tv
    private val cards = (1..42).map {
        Card(MediaIdentity("edge-$it", "movie", emptyList()), provider_id = "addon:1", title = "Fixture title $it", badges = emptyList())
    }
    private val channels = (1..48).map {
        LiveChannel(Card(MediaIdentity("ch-$it", "live", emptyList()), provider_id = "xtream:1", title = "Channel $it", badges = emptyList()),
            number = "${100 + it}", category = "Sports", id = "ch-$it",
            programs = listOf(LiveProgram("p$it-a", "Match day $it", -20, 40), LiveProgram("p$it-b", "Studio $it", 40, 120)))
    }
    private val days = (1..7).map { CalendarDay("d$it", "Day", "$it", if (it == 1) "Today" else "Day $it", "Oct $it") }
    private val entries = days.flatMap { day -> (1..12).map { n ->
        CalendarEntry("${day.id}-$n", day.id, "$n PM", cards[(n + day.number.toInt()) % cards.size].copy(
            identity = MediaIdentity("cal-${day.id}-$n", "series", emptyList()), title = "Release ${day.number}.$n"), subtitle = "S1 E$n")
    } }

    private class Page(val name: String, val content: @Composable () -> Unit)

    private fun pages() = listOf(
        Page("live") {
            CompositionLocalProvider(LocalLiveClock provides LiveClock(1_796_869_800_000, 1_796_871_240_000)) {
                TvLiveScreen(channels, 24, {}, favoritesFilter = {}, favoriteChanged = {})
            }
        },
        Page("movies") { TvBrowseScreen(cards, false, {}) },
        Page("my list") { TvLibraryScreen(cards, true, {}, {}) },
        Page("calendar") { CalendarScreen(days, entries, television = true, open = {}, manage = {}) },
    )

    @Test fun everyTvPageRunsItsContentUnderTheBottomEdge() {
        val short = pages().mapNotNull { page ->
            var lowest = 0f
            var viewports = emptyList<Float>()
            render(page) { scene ->
                lowest = clickable(scene).maxOf(::bottom)
                viewports = scrollers(scene).filter { it.size.height > surface.height / 3 }.map { it.boundsInRoot.bottom }
            }
            listOfNotNull("${page.name} has too little content to scroll".takeIf { viewports.isEmpty() },
                "${page.name} content ends at $lowest".takeIf { lowest < surface.height - 1f },
                "${page.name} scrolls inside a viewport ending at $viewports".takeIf { viewports.any { it < surface.height - 1f } })
        }.flatten()
        assertTrue(short.isEmpty(), "every TV page's content runs under the bottom edge at ${surface.height}: $short")
    }

    @Test fun aCalendarPreviewTallerThanThePageRunsUnderTheBottomEdge() {
        val long = entries.map { it.copy(card = it.card.copy(title = "The Long Way Round the Quiet Harbour"), source = CalendarSource.Library,
            description = "The harbour freezes over and the last ferry has to find another way home before the night is out. ".repeat(3)) }
        val largeText = TestSurface("tv-text-2.0", 960, 540, 2f, FormFactor.Television, tvTextScale = 2f)
        render(Page("calendar long preview") { CalendarScreen(days, long, television = true, open = {}, manage = {}, controls = true) }, largeText) { scene ->
            val preview = scrollers(scene).filter { it.positionInRoot.x > surface.width / 2 }
            assertEquals(listOf(surface.height.toFloat()), preview.map { it.boundsInRoot.bottom }, "the preview scrolls inside a viewport that ends at the edge")
        }
    }

    @Test fun theLiveGuideKeepsTheFocusedRowFullyInViewAtTheEdge() = render(pages().first()) { scene ->
        repeat(24) { press(scene, Key.DirectionDown) }
        val row = clickable(scene).filter { label(it).contains("Channel 25") }.maxByOrNull(::bottom) ?: fail("row 25 isn't shown")
        assertTrue(bottom(row) <= surface.height + .5f, "the focused row ends at ${bottom(row)}, under the edge at ${surface.height}")
        assertTrue(clickable(scene).any { label(it).contains("Channel 26") && bottom(it) > surface.height },
            "the next row peeks under the edge")
    }

    private fun render(page: Page, surface: TestSurface = this.surface, check: (ImageComposeScene) -> Unit) {
        val scene = surface.scene(deterministicImages) { surface.Themed { Box(Modifier.fillMaxSize()) { page.content() } } }
        try {
            scene.renderUntil(what = "${page.name} content") { clickable(scene).size > 6 }
            repeat(20) { scene.render(it * 16_666_667L).close() }
            System.getenv("VIPTV_TV_EDGE_RENDERS")?.let { dir ->
                File(dir).mkdirs()
                scene.render(400 * 16_666_667L).use { image ->
                    image.encodeToData()!!.use { File(dir, "tv-${page.name.replace(' ', '-')}.png").writeBytes(it.bytes) }
                }
            }
            check(scene)
        } finally { scene.close() }
    }

    private fun press(scene: ImageComposeScene, key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        scene.render().close()
    }

    private fun bottom(node: SemanticsNode) = node.positionInRoot.y + node.size.height
    private fun label(node: SemanticsNode): String = flatten(node).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }.joinToString(" ")
    private fun scrollers(scene: ImageComposeScene) = nodes(scene)
        .filter { node -> node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { it.maxValue() > 0f } == true }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun clickable(scene: ImageComposeScene) = nodes(scene)
        .filter { it.config.contains(SemanticsActions.OnClick) && it.layoutInfo.isPlaced && it.size.height in 1 until surface.height / 2 }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
