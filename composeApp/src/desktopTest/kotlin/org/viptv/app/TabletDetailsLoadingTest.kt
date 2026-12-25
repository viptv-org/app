@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.viptv.app.components.LOADING_PLACEHOLDER_TAG
import org.viptv.app.features.details.DetailsScreen
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity

class TabletDetailsLoadingTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val synopsis = "A lighthouse keeper finds a second light answering across the water."
    private val longSynopsis = "A lighthouse keeper on an empty coast finds a second light answering across the water every night at the same hour. " +
        "When a storm takes the mainland cable down, the only way to learn who is out there is to row towards it."
    private val failed = "The provider took too long to answer."

    private fun shell(kind: String, id: String, title: String) = Card(
        identity = MediaIdentity(id, kind, emptyList()),
        provider_id = "addon:21",
        title = title,
        badges = emptyList(),
        poster = "https://images.example/$id.jpg",
        metadata = CardMetadata(year = 2024, rating = 7.9),
    )

    private fun full(card: Card) = card.copy(
        landscape = "https://images.example/${card.identity.id}-wide.jpg",
        logo = "https://images.example/${card.identity.id}-logo.png",
        description = synopsis,
        metadata = card.metadata?.copy(cast = listOf("Ada Finch", "Omar Vale")),
    )

    private fun episode(series: Card, number: Long) = series.copy(
        identity = MediaIdentity("${series.identity.id}:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity,
        title = "Chapter $number",
        description = "The tide turns.",
    )

    private val related = listOf("Salt Road", "Night Ferry", "Paper Harbour").mapIndexed { index, title -> shell("movie", "related-$index", title) }
    private val movie = shell("movie", "movie-1", "The Far Lamp")
    private val series = shell("series", "series-1", "Harbour Lights")

    private inner class Title(val name: String, val card: Card, episodes: List<Card>) {
        val loading = DetailSnapshot(card, episodes = emptyList())
        val loaded = DetailSnapshot(full(card), episodes = episodes)
        val withRelated = loaded.copy(recommendations = related)
        val isSeries = card.identity.kind == "series"
    }

    private val titles = listOf(
        Title("movie", movie, emptyList()),
        Title("series", series, (1L..6L).map { episode(series, it) }),
        Title("series without a season", series, emptyList()),
    )

    private val sizes = listOf(800 to 1280, 960 to 600, 1024 to 768, 1280 to 800)
    private val tablets = sizes.flatMap { (width, height) ->
        listOf(1f, 1.3f).map { scale -> TestSurface("tablet-${width}x$height@$scale", width, height, 1f, FormFactor.Touch, fontScale = scale) }
    }

    private class Box(val what: String, val bounds: Rect)
    private class Positions(val title: Rect, val metadata: Rect, val play: Rect, val myList: Rect)

    private inner class Page(val surface: TestSurface, title: Title, tablet: Boolean = true) : AutoCloseable {
        var detail by mutableStateOf<DetailSnapshot?>(title.loading)
        var busy by mutableStateOf(true)
        var error by mutableStateOf<String?>(null)
        var loaded by mutableStateOf(true)
        private val name = title.card.title
        private var frame = 0L
        private val scene = surface.scene(deterministicImages) {
            surface.Themed {
                DetailsScreen(detail, busy, error, back = {}, sources = {}, television = surface.television, tablet = tablet, browser = surface.browser, retry = {}, loaded = loaded)
            }
        }

        fun show(detail: DetailSnapshot?, busy: Boolean = false, error: String? = null, loaded: Boolean = !busy && error == null) {
            this.detail = detail
            this.busy = busy
            this.error = error
            this.loaded = loaded
            repeat(SETTLE_FRAMES) { scene.render(frame++ * 16_666_667L).close() }
        }

        private fun nodes(merged: Boolean) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }
        private fun ownText(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        private fun unclipped(node: SemanticsNode) = Rect(node.positionInRoot, androidx.compose.ui.geometry.Size(node.size.width.toFloat(), node.size.height.toFloat()))
        private fun textAt(what: String, matches: (String) -> Boolean) =
            unclipped(nodes(false).firstOrNull { matches(ownText(it)) } ?: error("$surface: no $what on the page"))
        private fun controlAt(label: String) = unclipped(nodes(true).firstOrNull { it.config.contains(SemanticsActions.OnClick) &&
            label in ownText(it) } ?: error("$surface: no $label on the page"))

        fun placeholders() = nodes(false).filter { it.config.getOrNull(SemanticsProperties.TestTag) == LOADING_PLACEHOLDER_TAG }
            .map { Box("placeholder", unclipped(it)) }

        private fun content() = nodes(true).filter { it.config.contains(SemanticsActions.OnClick) }.map { Box("control ${ownText(it)}", unclipped(it)) } +
            nodes(false).filter { ownText(it).isNotEmpty() }.map { Box("text ${ownText(it)}", unclipped(it)) }

        fun overlaps(): List<String> {
            val placeholders = placeholders()
            return placeholders.flatMapIndexed { index, one ->
                (placeholders.drop(index + 1) + content()).filter { other -> one.bounds.deflate(.5f).overlaps(other.bounds.deflate(.5f)) }
                    .map { "${one.bounds} covers ${it.what} ${it.bounds}" }
            }
        }

        fun offscreen() = placeholders().filter { it.bounds.left < -.5f || it.bounds.right > surface.width + .5f || it.bounds.width < 1f }.map { "${it.bounds}" }

        fun noEpisodes() = nodes(false).filter { ownText(it) == "No episodes found." }.map(::unclipped)
        fun failure(): Pair<Rect, Rect> = textAt("failure") { it == failed } to controlAt("Try again")

        fun textTop() = textAt("description") { it == synopsis }.top
        fun positions() = Positions(textAt("title") { it == name }, textAt("metadata") { "2024" in it }, controlAt("Play"), controlAt("My List"))

        override fun close() = scene.close()
    }

    private fun onEveryTablet(width: Int? = null, check: (Page, Title, String) -> Unit) = tablets.filter { width == null || it.widthDp == width }.forEach { surface ->
        titles.forEach { title -> Page(surface, title).use { check(it, title, "$surface ${title.name}") } }
    }

    private fun assertSame(expected: Positions, actual: Positions, what: String) {
        fun compare(part: String, one: Rect, other: Rect) = assertTrue(abs(one.left - other.left) <= 1f && abs(one.top - other.top) <= 1f,
            "$what: $part moved from ${one.topLeft} to ${other.topLeft}")
        compare("the title", expected.title, actual.title)
        compare("the metadata", expected.metadata, actual.metadata)
        compare("Play", expected.play, actual.play)
        compare("My List", expected.myList, actual.myList)
    }

    @Test fun placeholdersKeepTheirOwnSpaceAndStayOnTheScreen() = onEveryTablet { page, title, what ->
        page.show(title.loading, busy = true)
        assertTrue(page.placeholders().isNotEmpty(), "$what: the loading page draws placeholders")
        assertEquals(emptyList(), page.overlaps(), "$what: a placeholder covers something")
        assertEquals(emptyList(), page.offscreen(), "$what: a placeholder leaves the screen sideways")
    }

    @Test fun contentArrivingMovesNothingAt800() = contentArrivingMovesNothing(800)
    @Test fun contentArrivingMovesNothingAt960() = contentArrivingMovesNothing(960)
    @Test fun contentArrivingMovesNothingAt1024() = contentArrivingMovesNothing(1024)
    @Test fun contentArrivingMovesNothingAt1280() = contentArrivingMovesNothing(1280)

    private fun contentArrivingMovesNothing(width: Int) = onEveryTablet(width) { page, title, what ->
        page.show(title.loading, busy = true)
        val loading = page.positions()
        val firstLine = page.placeholders().map { it.bounds }.filter { it.top > loading.metadata.bottom && it.left < loading.play.right }.minByOrNull { it.top }
        assertNotNull(firstLine, "$what: no placeholder stands in for the text")
        page.show(title.loaded)
        assertSame(loading, page.positions(), "$what loaded")
        assertTrue(abs(page.textTop() + 11 * surfaceScale(page) - firstLine.center.y) <= 1.5f,
            "$what: the description starts at ${page.textTop()}, its placeholder at $firstLine")
        page.show(title.withRelated)
        assertSame(loading, page.positions(), "$what with related titles")
        assertEquals(emptyList(), page.placeholders().map { it.bounds }, "$what: the loaded page keeps no placeholder")
        if (page.surface.fontScale == 1f) {
            page.show(title.withRelated.copy(item = title.withRelated.item.copy(description = longSynopsis)))
            assertSame(loading, page.positions(), "$what with a longer text")
        }
    }

    @Test fun aFailureMovesNothingAt800() = aFailureMovesNothing(800)
    @Test fun aFailureMovesNothingAt960() = aFailureMovesNothing(960)
    @Test fun aFailureMovesNothingAt1024() = aFailureMovesNothing(1024)
    @Test fun aFailureMovesNothingAt1280() = aFailureMovesNothing(1280)

    private fun aFailureMovesNothing(width: Int) = onEveryTablet(width) { page, title, what ->
        page.show(title.loading, busy = true)
        val loading = page.positions()
        page.show(title.loading, error = failed)
        assertSame(loading, page.positions(), "$what failed")
        assertEquals(emptyList(), page.placeholders().map { it.bounds }, "$what: the failed page keeps no placeholder")
        val (message, again) = page.failure()
        if (title.isSeries) {
            assertTrue(message.left >= loading.play.right && again.left >= loading.play.right, "$what: the failure at $message is not where the episodes would be")
            assertTrue(again.bottom <= page.surface.heightDp && message.right <= page.surface.widthDp, "$what: the failure at $message, $again leaves the screen")
        } else if (page.surface.heightDp >= 700) {
            assertTrue(message.top >= loading.myList.bottom && message.left == loading.play.left, "$what: the failure at $message is not below the actions at ${loading.myList}")
            assertTrue(again.bottom <= page.surface.heightDp, "$what: Try again at $again leaves the screen")
        }
        page.show(title.loading, busy = true)
        assertSame(loading, page.positions(), "$what tried again")
    }

    @Test fun aSeriesWithoutEpisodesSaysSoWhereTheyWouldBe() = onEveryTablet { page, title, what ->
        page.show(title.loading, busy = true)
        assertEquals(emptyList(), page.noEpisodes(), "$what is still loading")
        page.show(title.loading, loaded = false)
        assertEquals(emptyList(), page.noEpisodes(), "$what never loaded")
        page.show(title.loading, error = failed)
        assertEquals(emptyList(), page.noEpisodes(), "$what failed")
        page.show(title.withRelated)
        val lines = page.noEpisodes()
        assertEquals(if (title.isSeries && title.loaded.episodes.isEmpty()) 1 else 0, lines.size, "$what loaded")
        lines.forEach { assertTrue(it.left >= page.positions().play.right && it.right <= page.surface.widthDp && it.top >= 0f && it.bottom <= page.surface.heightDp,
            "$what: the line at $it is not where the episodes would be") }
    }

    @Test fun playStaysPutHoweverLongTheTextIs() = onEveryTablet { page, title, what ->
        if (page.surface.heightDp < 700) return@onEveryTablet
        page.show(title.loading, busy = true)
        val play = page.positions().play
        for (text in listOf(null, synopsis, synopsis.repeat(if (page.surface.fontScale > 1f) 3 else 4))) {
            page.show(title.withRelated.copy(item = title.withRelated.item.copy(description = text)))
            assertTrue(abs(play.top - page.positions().play.top) <= 1f, "$what: Play moved from ${play.top} to ${page.positions().play.top} with ${text?.length ?: 0} characters")
        }
    }

    @Test fun placeholdersCoverNothingOnTheOtherDetailsLayouts() {
        val landscapePhone = TestSurface("phone-landscape", 780, 360, 1f, FormFactor.Touch)
        for (surface in Surfaces.all + landscapePhone) for (title in titles) Page(surface, title, tablet = surface == Surfaces.tablet).use { page ->
            for (detail in listOf(title.loading, null)) {
                page.show(detail, busy = true)
                assertEquals(emptyList(), page.overlaps(), "$surface ${title.name}: a placeholder covers something")
            }
        }
    }

    private fun surfaceScale(page: Page) = page.surface.fontScale * page.surface.density

    private companion object {
        const val SETTLE_FRAMES = 4
    }
}
