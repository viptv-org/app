@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.TopNavigation
import org.viptv.app.connection.Profile
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.features.calendar.TvCalendarScreen
import org.viptv.app.features.continuewatching.ContinueWatchingPage
import org.viptv.app.features.details.TvEpisodeShelf
import org.viptv.app.features.details.TvRecommendationShelf
import org.viptv.app.features.details.TvSeasonSelector
import org.viptv.app.features.entry.TvProfiles
import org.viptv.app.features.home.TvHomeShelf
import org.viptv.app.features.library.ContinueWatchingSection
import org.viptv.app.features.library.MyListSegment
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.features.live.TvLiveOrganizeScreen
import org.viptv.app.features.player.TvPlayerEpisodePicker
import org.viptv.app.features.search.TvSearchScreen
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.features.settings.TvVodMatchesSettings
import org.viptv.app.state.LiveOrganizeState
import org.viptv.app.state.RowSeeAll
import org.viptv.app.state.Screen
import org.viptv.app.state.VodMatchProvider
import org.viptv.app.state.VodMatchesState
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState

// AND-TV-ROW-EDGE-001: a focused card or chip shows its whole ring at both ends of every TV row and on the first line of every TV grid.
@RunWith(CaseRunner::class)
class TvFocusRingRoomTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private enum class Art { Portrait, Wide, Square, Channel, Chip, RingedChip, EpisodeRow }

    private class Case(val name: String, val first: String, val art: Art, val left: Float, val right: Float? = null, val top: Float? = null, val content: @Composable () -> Unit)

    private fun title(index: Int) = "Invented title $index"

    private fun cards(count: Int, kind: String = "movie") = (1..count).map { index ->
        Card(MediaIdentity("$kind-$index", kind, emptyList()), provider_id = "fixture", title = title(index), badges = emptyList())
    }

    private val show = Card(MediaIdentity("show", "series", emptyList()), provider_id = "fixture", title = "Invented show", badges = emptyList())

    private fun episodes(count: Int) = (1..count).map { number ->
        show.copy(title = "Part $number", identity = MediaIdentity("episode-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number.toLong())))
    }

    private fun home(id: String, heading: String, count: Int, seeAll: RowSeeAll? = null): @Composable () -> Unit = {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
            TvHomeShelf(HomeRow(id = id, title = heading, provider_id = "fixture", state = RowState.READY, cards = cards(count)), .5f,
                remember { FocusRequester() }, up = {}, focus = {}, open = {}, modifier = Modifier.padding(bottom = 24.dp), seeAllFor = { seeAll })
        }
    }

    @Composable private fun Page(screen: Screen, content: @Composable () -> Unit) = Column(Modifier.fillMaxSize()) {
        TopNavigation(screen, true, {}, Profile("1", "Parent", null))
        Box(Modifier.fillMaxWidth().weight(1f)) { content() }
    }

    private fun mediaRows(count: Int): List<Case> {
        fun end(first: Float, width: Float, gap: Float, stops: Int = count) = minOf(1920f, first + width * stops + gap * (stops - 1))
        return listOf(
            Case("continue-watching", title(1), Art.Wide, 96f, end(96f, 422f, 20f), content = home("continue", "Continue Watching", count)),
            Case("my-list-row", title(1), Art.Portrait, 96f, end(96f, 255f, 16f), content = home("my-list", "My List", count)),
            Case("continue-watching-see-all", title(1), Art.Wide, 96f, end(96f, 422f, 20f, count + 1),
                content = home("continue", "Continue Watching", count, RowSeeAll(Screen.ContinueWatching, "Continue Watching", "Everything in progress"))),
            Case("catalog-row-see-all", title(1), Art.Portrait, 96f, end(96f, 255f, 16f, count + 1),
                content = home("popular", "Popular Movies", count, RowSeeAll(Screen.Movies, "Popular Movies", "Browse and filter"))),
            Case("related", title(1), Art.Portrait, 96f, end(96f, 232f, 16f)) {
                TvRecommendationShelf(show, cards(count), .5f, open = {}, focused = {})
            },
            Case("episodes", "1. Part 1", Art.Wide, 96f, end(96f, 448f, 24f)) {
                TvEpisodeShelf(show, episodes(count), .5f, play = {}, focused = {}, expanded = true, resume = null, returnToHero = {})
            },
            Case("search-titles", title(1), Art.Portrait, 96f, end(96f, 212f, 16f)) { Search(cards(count)) },
            Case("search-channels", "Ch 1", Art.Channel, 96f, end(96f, 356f, 20f)) { Search(cards(count, "channel").mapIndexed { index, card -> card.copy(title = "Ch ${index + 1}") }) },
        )
    }

    @Composable private fun Search(results: List<Card>) =
        TvSearchScreen("invented", results, emptyList(), false, null, query = {}, open = {}, editQuery = {})

    private fun organize(): @Composable () -> Unit = {
        TvLiveOrganizeScreen(LiveOrganizeState(loaded = true), onClose = {}, onRefresh = {}, onUpdateSettings = {}, onToggleCategory = { _, _, _ -> },
            onBulkSetHidden = { _, _ -> }, onPreviewLineup = { _, _, _ -> }, onApplyLineup = { _, _, _ -> }, onStartHealthCheck = {},
            onRefreshHealthCheck = {}, onPollHealthCheck = {}, onRunEpgHeal = {})
    }

    private val month = (1..30).map { day -> CalendarDay("$day", "Mon", "$day", "Mon $day", "June $day", 1) }

    private fun chipRows() = listOf(
        Case("seasons", "Season 1", Art.Chip, 96f, 1824f) {
            TvSeasonSelector((1L..14L).toList(), 1L, .5f, remember { FocusRequester() }, { false }, {}, {}, {})
        },
        Case("search-filters", "All", Art.Chip, 96f) { Search(cards(3)) },
        Case("vod-filters", "Search", Art.Chip, 640f, 1824f) {
            Settings(TvSettingsSection.VodMatches)
        },
        Case("addon-filters", "Search", Art.Chip, 640f) { Settings(TvSettingsSection.Addons) },
        Case("organizer-tabs", "Mode", Art.RingedChip, 96f, content = organize()),
        Case("browse-filters", "Catalog", Art.RingedChip, 96f) { Browse(3) },
        Case("calendar-days", "Mon 1", Art.RingedChip, 96f, 1824f) {
            TvCalendarScreen(month, emptyList(), {}, {}, controls = true, monthLabel = "June 2026", monthChanged = {})
        },
        Case("profiles", "Ada", Art.Square, 604f, 1316f) { Profiles(3) },
    )

    @Composable private fun Profiles(count: Int) = TvProfiles(listOf("Ada", "Ben", "Cleo", "Dee", "Eli", "Fay", "Gus", "Hal", "Ida", "Jo").take(count)
        .mapIndexed { index, name -> Profile("$index", name, null) }, false, null, false, false, {}, {}, {}, {}, {})

    @Composable private fun Settings(section: TvSettingsSection) {
        val addons = (1..6).map {
            IntegrationConnection("addon:$it", "stremio", "7", null, "Invented add-on $it", true, 1,
                if (it % 2 == 0) listOf(Capability.SOURCES) else listOf(Capability.SUBTITLES))
        }
        TvSettingsFixture(false, addons, emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, null, initialSection = section,
            vodMatches = { first, sidebar, scale ->
                TvVodMatchesSettings(VodMatchesState(providers = (1L..9L).map { VodMatchProvider(it, "Invented library $it") }, loaded = true), scale,
                    first, sidebar, {}, {}, {}, {}, {}, {}, {}, {}, {})
            })
    }

    @Composable private fun Browse(count: Int) = Page(Screen.Movies) {
        TvBrowseScreen(cards(count), false, {}, controls = TvCardFixtures.controls)
    }

    private fun grids() = listOf(
        Case("browse", title(1), Art.Portrait, 96f, 1816f, 260f) { Browse(16) },
        Case("my-list", title(1), Art.Portrait, 96f, 1816f, 322f) { Page(Screen.Library) { TvLibraryScreen(cards(16), true, {}, {}) } },
        Case("my-list-one", title(1), Art.Portrait, 96f, 328f, 322f) { Page(Screen.Library) { TvLibraryScreen(cards(1), true, {}, {}) } },
        Case("continue-page", title(1), Art.Wide, 96f, 1824f, 228f) {
            Page(Screen.Library) {
                TvLibraryScreen(emptyList(), true, {}, {}, segment = MyListSegment.Continue,
                    continueWatching = ContinueWatchingSection(ContinueWatchingPage(cards(12), loaded = true), {}, null, {}, null, {}))
            }
        },
    )

    private inner class Ui(private val case: Case) : AutoCloseable {
        private var frame = 0L
        val scene: ImageComposeScene = uiScene(1920, 1080, Density(2f)) {
            ViptvTheme(true) { Surface(Modifier.fillMaxSize(), color = Palette.background) { case.content() } }
        }
        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        private fun label(node: SemanticsNode) = (node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ")
        private fun place(node: SemanticsNode) = node.positionInRoot.let { Rect(it.x, it.y, it.x + node.size.width, it.y + node.size.height) }
        private fun controls() = nodes().filter { it.config.contains(SemanticsActions.RequestFocus) }
        private fun isFocused(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Focused) == true
        fun focused(): SemanticsNode? = controls().firstOrNull(::isFocused)
        fun focusedPlace(): Rect = place(requireNotNull(focused()) { "${case.name}: nothing holds focus" })
        fun focusedLabel(): String = focused()?.let(::label).orEmpty()

        private fun next(): SemanticsNode? {
            val at = focused()?.let(::place) ?: return null
            return controls().filter { abs(place(it).top - at.top) <= 2f && place(it).left > at.left + 1f }.minByOrNull { place(it).left }
        }
        private suspend fun focus(node: SemanticsNode) {
            val id = node.id
            assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke(), "${case.name}: '${label(node)}' refused focus")
            frame = scene.awaitRender(from = frame, what = "${case.name} focus") { focused()?.id == id }
        }
        private suspend fun settle(until: () -> Boolean = { false }) {
            var last: Rect? = null
            var still = 0
            frame = scene.awaitRender(from = frame, what = "${case.name} at rest") {
                val now = focused()?.let(::place)
                still = if (now == last) still + 1 else 0
                last = now
                until() || still >= 16
            }
        }
        suspend fun focusFirst(settled: Boolean = true) {
            fun first() = controls().filter { case.first in label(it) }.minByOrNull { place(it).left }
            frame = scene.awaitRender(from = frame, what = "${case.name} first item") { first() != null }
            if (settled) settle()
            focus(requireNotNull(first()))
            if (settled) settle()
        }
        suspend fun focusLast() {
            repeat(60) {
                settle { next() != null }
                focus(next() ?: return)
            }
            fail("${case.name} never ended")
        }
        suspend fun reachEpisode(number: Int) {
            if (number > 1) {
                scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(Key.DirectionDown, KeyEventType.KeyUp))
            }
            val expected = "S1 E$number Part $number"
            frame = scene.awaitRender(from = frame, what = "${case.name} focus on $expected") {
                expected in focusedLabel()
            }
            settle()
        }
        fun picture(): Bitmap = scene.render(frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }
        suspend fun advance(frames: Int) = repeat(frames) { scene.renderFrame(frame++ * FRAME_NANOS) }
        fun capture(name: String) {
            val dir = System.getenv("VIPTV_RING_CAPTURE_DIR") ?: return
            File(dir).mkdirs()
            scene.render(frame * FRAME_NANOS).use { image -> image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) } }
        }
        override fun close() = scene.close()
    }

    private fun artOf(kind: Art, at: Rect) = at.copy(bottom = when (kind) {
        Art.Portrait -> at.top + at.width * 1.5f
        Art.Wide -> at.top + at.width * 9f / 16f
        Art.Square -> at.top + at.width
        Art.Channel -> at.top + 200f
        Art.Chip, Art.RingedChip, Art.EpisodeRow -> at.bottom
    })

    private class Ring(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        private val sides = listOf(left, top, right, bottom)
        val whole get() = sides.min() >= 2 && sides.max() - sides.min() <= 1
        override fun toString() = "left $left, top $top, right $right, bottom $bottom"
    }

    private fun brightness(picture: Bitmap, x: Int, y: Int): Int {
        if (x !in 0 until picture.width || y !in 0 until picture.height) return 0
        val color = picture.getColor(x, y)
        return minOf(color shr 16 and 0xff, color shr 8 and 0xff, color and 0xff)
    }

    // Bright pixels across each side's middle: a side cut by a clip loses the ones beyond it.
    private fun ring(picture: Bitmap, art: Rect, bright: Int = 128, inside: Int = 6): Ring {
        fun lit(x: Int, y: Int) = brightness(picture, x, y) >= bright
        val reach = 1 - inside..14
        val x = art.center.x.roundToInt()
        val y = art.center.y.roundToInt()
        return Ring(reach.count { lit(art.left.roundToInt() - it, y) }, reach.count { lit(x, art.top.roundToInt() - it) },
            reach.count { lit(art.right.roundToInt() - 1 + it, y) }, reach.count { lit(x, art.bottom.roundToInt() - 1 + it) })
    }

    private suspend fun inspect(case: Case, suffix: String, problems: MutableList<String>) = Ui(case).use { ui ->
        fun check(end: String) {
            val at = ui.focusedPlace()
            val ring = ring(ui.picture(), artOf(case.art, at), inside = if (case.art == Art.RingedChip) 0 else 6)
            ui.capture("${case.name}$suffix-$end")
            if (!ring.whole) problems += "${case.name}$suffix $end '${ui.focusedLabel()}' is cut: $ring"
            case.top?.let { if (abs(at.top - it) > 1f) problems += "${case.name}$suffix $end moved to $at, not top $it" }
        }
        ui.focusFirst()
        check("first")
        ui.focusedPlace().let { if (abs(it.left - case.left) > 1f) problems += "${case.name}$suffix first moved to $it, not left ${case.left}" }
        ui.focusLast()
        check("last")
        ui.focusedPlace().let { at ->
            case.right?.let { if (abs(at.right - it) > 1f) problems += "${case.name}$suffix last moved to $at, not right $it" }
        }
    }

    @Test fun aFocusedCardIsNeverCutInAnyMediaRow() = onEdt {
        val problems = mutableListOf<String>()
        for ((suffix, count) in listOf("-1" to 1, "-2" to 2, "-many" to 12)) for (case in mediaRows(count)) inspect(case, suffix, problems)
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    private val episodeCounts = listOf(1, 2, 12)

    @Test @Each("episodeCounts") fun theVerticalPlayerPickerShowsTheWholeFocusRingThroughTheLastEpisode(count: Int) = onEdt {
        val picker = Case("player-episodes", "S1 E1 Part 1", Art.EpisodeRow, 1136f, 1792f) {
            TvPlayerEpisodePicker(episodes(count), .5f, null, choose = {}, close = {})
        }
        Ui(picker).use { ui ->
            for (number in 1..count) {
                ui.reachEpisode(number)
                val at = ui.focusedPlace()
                val outline = ring(ui.picture(), artOf(picker.art, at), inside = 0)
                ui.capture("player-episodes-$count-$number")
                assertTrue(outline.whole, "Episode $number of $count at $at has a cut ring: $outline")
                assertEquals(picker.left, at.left, 1f)
                assertEquals(requireNotNull(picker.right), at.right, 1f)
                assertTrue(at.top >= 54f && at.bottom <= 1026f, "Episode $number outside TV insets: $at")
            }
        }
    }

    @Test fun aFocusedChipIsNeverCutInAnyScrollingChipRow() = onEdt {
        val problems = mutableListOf<String>()
        for (case in chipRows()) inspect(case, "", problems)
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test fun aRowThatIsStillFadingInDoesNotCutItsFocusedCard() = onEdt {
        val state = mutableStateOf(RowState.PENDING)
        val case = Case("fading", title(1), Art.Portrait, 96f) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
                TvHomeShelf(HomeRow(id = "my-list", title = "My List", provider_id = "fixture", state = state.value, cards = cards(3)), .5f,
                    remember { FocusRequester() }, up = {}, focus = {}, open = {}, modifier = Modifier.padding(bottom = 24.dp))
            }
        }
        Ui(case).use { ui ->
            ui.advance(5)
            state.value = RowState.READY
            ui.focusFirst(settled = false)
            ui.advance(3)
            val at = artOf(case.art, ui.focusedPlace())
            val picture = ui.picture()
            ui.capture("fading")
            val peak = (-5..14).maxOf { brightness(picture, at.center.x.roundToInt(), at.bottom.roundToInt() - 1 + it) }
            assertTrue(peak in 40..220, "the row is mid-fade, its ring at $peak")
            val ring = ring(picture, at, bright = peak / 2)
            assertTrue(ring.whole, "a fading row cuts its focused card: $ring")
        }
    }

    @Test fun theFirstLineOfEveryGridShowsTheWholeRing() = onEdt {
        val problems = mutableListOf<String>()
        for (case in grids()) inspect(case, "", problems)
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }
}
