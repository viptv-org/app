package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.components.LocalTvTabFocus
import org.viptv.app.components.TvTabFocus
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.SearchResultRow
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.TvCalendarScreen
import org.viptv.app.features.details.TvDetailExtras
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.features.search.TvSearchScreen
import org.viptv.app.preview.PreviewTvCalendar
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvLostTitleFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun card(id: Int, kind: String = "movie") =
        Card(MediaIdentity("t$id", kind, emptyList()), provider_id = "fixture", title = "Title $id", badges = emptyList())

    private class Page(val name: String, val content: @Composable (List<Int>) -> Unit)

    private val pages = listOf(
        Page("Home") { ids ->
            val rows = listOf(ids, listOf(91, 92, 93)).filter { it.isNotEmpty() }.map { row ->
                HomeRow(id = "row${row.first() / 90}", title = "Row", provider_id = "fixture", state = RowState.READY, cards = row.map { card(it) })
            }
            TvHomeScreen(HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = card(90), featured = emptyList(), rows = rows, complete = true),
                open = {}, play = {}, retry = {}, navigate = {}, profile = null, busy = false)
        },
        Page("Browse") { ids -> TvBrowseScreen(ids.map { card(it) }, false, {}, controls = TvCardFixtures.controls) },
        Page("My List") { ids -> TvLibraryScreen(ids.map { card(it) }, true, {}, {}, remove = {}) },
        Page("Search") { ids ->
            val rows = listOf(SearchResultRow("r", "Row", "fixture", cards = ids.map { card(it) }))
            TvSearchScreen("title", rows.flatMap { it.cards }, emptyList(), false, null, {}, {}, { it("title") }, searchRows = rows)
        },
        Page("Trending searches") { ids ->
            TvSearchScreen("", emptyList(), emptyList(), false, null, {}, {}, {}, trendingSearches = ids.map { "Title $it" })
        },
        Page("History") { ids ->
            TvHistoryScreen(ids.map { HistoryDisplay(HistoryEntry(card(it), it.toLong()), "Today") }, busy = false, error = null, open = {}, clear = {})
        },
        Page("Calendar") { ids ->
            TvCalendarScreen(PreviewTvCalendar.days, ids.map { CalendarEntry("show-$it", "14", "9:00 PM", card(it, "series"), "S1 E$it") },
                {}, {}, controls = true)
        },
        Page("Title page") { ids ->
            TvDetailsScreen(TvCardFixtures.detail(false).copy(episodes = emptyList()), busy = false, error = null, sources = {},
                extras = TvDetailExtras(recommendations = ids.map { card(it) }))
        },
    )

    private class Shown(val scene: ImageComposeScene, val titles: (List<Int>) -> Unit) {
        private var frame = 0L
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        private fun titled(title: String) =
            nodes().firstOrNull { label(it).contains(title) && it.config.contains(SemanticsActions.RequestFocus) }
        fun focused() = nodes().lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let(::label)

        suspend fun until(what: String, condition: () -> Boolean) { frame = scene.awaitRender(from = frame, what = what, condition = condition) }
        suspend fun focuses(title: String) {
            until("a page with $title") { titled(title) != null }
            until("an idle page") { !scene.hasInvalidations() }
            until("focus on $title") {
                (focused()?.contains(title) == true).also { if (!it) titled(title)?.config?.get(SemanticsActions.RequestFocus)?.action?.invoke() }
            }
            until("an idle page") { !scene.hasInvalidations() }
        }
        suspend fun staysOn(what: String, landed: (String?) -> Boolean): String? {
            try { until("focus on $what") { titled("Title 5") == null && landed(focused()) } }
            catch (_: AssertionError) { return "expected focus on $what, got '${focused()}'" }
            frame = scene.renderFor(300.milliseconds, frame)
            return if (landed(focused())) null else "focus left $what for '${focused()}'"
        }
    }

    private fun onEveryPage(left: List<Int>, what: String, landed: (String?) -> Boolean) = runBlocking {
        val failures = pages.mapNotNull { page ->
            val ids = mutableStateOf((1..8).toList())
            val scene = Surfaces.tv.scene(deterministicImages) {
                Surfaces.tv.Themed {
                    CompositionLocalProvider(LocalTvTabFocus provides remember { TvTabFocus() }) {
                        Box(Modifier.fillMaxSize().background(Palette.background)) { page.content(ids.value) }
                    }
                }
            }
            try {
                val shown = Shown(scene) { ids.value = it }
                shown.focuses("Title 5")
                shown.titles(left)
                shown.staysOn(what, landed)?.let { "${page.name}: $it" }
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun theTitleNowInItsPlaceTakesTheFocusOfOneThatWentAway() =
        onEveryPage(listOf(1, 2, 3, 4, 6, 7, 8), "Title 6") { it?.contains("Title 6") == true }

    @Test fun theLastTitleLeftTakesTheFocusWhenTheListGotShorter() =
        onEveryPage(listOf(1, 2), "Title 2") { it?.contains("Title 2") == true }

    @Test fun aListThatLostEveryTitleLeavesTheRemoteOnThePage() =
        onEveryPage(emptyList(), "something on the page") { it != null }
}
