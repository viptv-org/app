@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import org.jetbrains.skia.Bitmap
import org.viptv.app.components.TopNavigation
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.Profile
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.continuewatching.ContinueWatchingPage
import org.viptv.app.features.details.TvDetailExtras
import org.viptv.app.features.details.TvDetailsScreen
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.features.library.ContinueWatchingSection
import org.viptv.app.features.library.MyListSegment
import org.viptv.app.features.library.TvLibraryScreen
import org.viptv.app.preview.PreviewTvDetails
import org.viptv.app.resources.Res
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.*

internal object TvCardFixtures {
    const val LONG_TITLE = "The Remarkably Long Night of the Very Last Train Out of Town"
    const val PENDING = "pending://fixture/logo.png"
    private const val MISSING = "https://fixture.invalid/"
    private fun art(name: String) = Res.getUri("files/ui-preview/$name")

    private val posterTitles = listOf("Project Hail Mary", "Mayday", LONG_TITLE, "The Whisper Man", "The Invite",
        "The End of Oak Street", "Pressure", "One Night Only", "Those Who Wish Me Dead", "Backrooms", "Practical Magic",
        "The Ministry of Ungentlemanly Warfare", "Tony", "Obsession")

    fun posters(blank: Boolean = false): List<Card> = posterTitles.mapIndexed { index, title ->
        Card(MediaIdentity("p$index", "movie", emptyList()), provider_id = "fixture", title = if (blank) "" else title,
            poster = if (index == 2) MISSING + "poster-2.jpg" else art("tv-movie-$index.jpg"),
            badges = if (index == 0) listOf("New") else emptyList(),
            metadata = CardMetadata(year = 2026L - index, runtime_minutes = 90L + index,
                certification = if (index % 3 == 0) "PG-13" else null))
    }

    fun wide(blank: Boolean = false): List<Card> = listOf(
        Triple("The End of Oak Street", art("tv3movie-0.jpg"), art("tv3movie-1.png")),
        Triple("The Muppet Show", art("muppets.jpg"), PENDING),
        Triple("In the Grey", art("tv-continue-grey.jpg"), MISSING + "logo-2.png"),
        Triple("Mayday", MISSING + "still-3.jpg", null),
        Triple(LONG_TITLE, art("landscape.jpg"), null),
        Triple("Practical Magic", art("practical-magic.jpg"), null),
    ).mapIndexed { index, (title, landscape, logo) ->
        Card(MediaIdentity("w$index", "movie", emptyList()), provider_id = "fixture", title = if (blank) "" else title,
            subtitle = listOf("S1 E2 · 38m left", "Up next · S4 E16", "1h 40m left", "1h 12m left", "36m left", "52m left")[index],
            landscape = landscape, logo = logo, progress = listOf(.30, null, .03, .18, .64, .41)[index], badges = emptyList())
    }

    val profile = Profile("12", "Parent", null)

    private val genre = QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false,
        listOf("Action", "Comedy", "Drama", "Horror").map { Choice(it.lowercase(), it) })
    private val popular = DiscoveryCatalog("top", "Popular", "movie", "c1", controls = listOf(genre), connection_name = "Cinemeta")
    val controls = DiscoveryControls("stremio", listOf("movie"), emptyList(), catalogs = listOf(popular),
        discovery = FeatureAvailability("Available"), search = FeatureAvailability("Available"),
        filters = FeatureAvailability("Available"), calendar = FeatureAvailability("Unsupported"))

    const val SYNOPSIS = "The Platt family bands together to navigate their new surroundings after a cosmic event transports their " +
        "neighborhood to someplace unknown, where every road leads back to the same quiet street and the same locked door."

    fun home(blank: Boolean, shelfFirst: Boolean): HomeSnapshot {
        val continueRow = HomeRow(id = "continue", title = "Continue Watching", provider_id = "fixture", state = RowState.READY, cards = wide(blank))
        val shelf = HomeRow(id = "new", title = "New this week", provider_id = "fixture", state = RowState.READY, cards = posters(blank))
        return HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = posters(blank)[10], featured = emptyList(), complete = true,
            rows = if (shelfFirst) listOf(shelf, continueRow) else listOf(continueRow, shelf))
    }

    fun summaries(blank: Boolean) = (wide(blank) + posters(blank)).associate { it.identity.id to it.copy(description = SYNOPSIS) }

    fun detail(blank: Boolean) = PreviewTvDetails.movie.copy(item = PreviewTvDetails.movie.item.copy(title = if (blank) "" else "Severance"))
}

internal class TvCardPage(val name: String, val focusFirstOf: ((Boolean) -> Card)?, val content: @Composable (blank: Boolean) -> Unit)

internal object TvCardPages {
    @Composable private fun Tab(screen: Screen, content: @Composable () -> Unit) {
        Column(Modifier.fillMaxSize().background(Palette.background)) {
            TopNavigation(screen, true, {}, TvCardFixtures.profile)
            Box(Modifier.fillMaxWidth().weight(1f)) { content() }
        }
    }

    @Composable private fun Home(blank: Boolean, shelfFirst: Boolean) = Box(Modifier.fillMaxSize().background(Palette.background)) {
        TvHomeScreen(TvCardFixtures.home(blank, shelfFirst), open = {}, play = {}, retry = {}, navigate = {}, profile = TvCardFixtures.profile,
            summaryCards = TvCardFixtures.summaries(blank), busy = false)
    }

    @Composable private fun Browse(blank: Boolean) = Tab(Screen.Movies) {
        TvBrowseScreen(TvCardFixtures.posters(blank), false, {}, controls = TvCardFixtures.controls)
    }

    @Composable private fun Saved(blank: Boolean) = Tab(Screen.Library) {
        TvLibraryScreen(TvCardFixtures.posters(blank), true, {}, {})
    }

    @Composable private fun Continue(blank: Boolean) = Tab(Screen.Library) {
        TvLibraryScreen(emptyList(), true, {}, {}, segment = MyListSegment.Continue,
            continueWatching = ContinueWatchingSection(ContinueWatchingPage(TvCardFixtures.wide(blank), loaded = true), {}, null, {}, null, {}))
    }

    @Composable private fun Details(blank: Boolean) = Box(Modifier.fillMaxSize().background(Palette.background)) {
        TvDetailsScreen(TvCardFixtures.detail(blank), busy = false, error = null, sources = {},
            extras = TvDetailExtras(recommendations = TvCardFixtures.posters(blank)))
    }

    val all = listOf(
        TvCardPage("home-continue", { TvCardFixtures.wide(it)[0] }) { Home(it, shelfFirst = false) },
        TvCardPage("home-shelf", { TvCardFixtures.posters(it)[0] }) { Home(it, shelfFirst = true) },
        TvCardPage("movies", null) { Browse(it) },
        TvCardPage("movies-card0", { TvCardFixtures.posters(it)[0] }) { Browse(it) },
        TvCardPage("my-list", null) { Saved(it) },
        TvCardPage("my-list-card0", { TvCardFixtures.posters(it)[0] }) { Saved(it) },
        TvCardPage("continue-watching", null) { Continue(it) },
        TvCardPage("continue-watching-card0", { TvCardFixtures.wide(it)[0] }) { Continue(it) },
        TvCardPage("details", { TvCardFixtures.posters(it)[0] }) { Details(it) },
    )
}

internal class CardBox(val description: String, val position: Rect, val visible: Rect, val focused: Boolean) {
    val portrait get() = position.height > position.width
    val artBottom get() = position.top + position.width * (if (portrait) 1.5f else 9f / 16f)
}

internal class RenderedPage(val cards: List<CardBox>, val texts: Map<String, Rect>, val bitmap: Bitmap, val width: Int, val height: Int)

internal object TvCardScenes {
    fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }

    private fun description(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()

    fun cards(scene: ImageComposeScene): List<CardBox> = nodes(scene)
        .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Button && it.config.contains(SemanticsProperties.Focused) }
        .filter { description(it).contains(", ") }
        .map { node ->
            val at = node.positionInRoot
            CardBox(description(node), Rect(at.x, at.y, at.x + node.size.width, at.y + node.size.height), node.boundsInRoot,
                node.config.getOrNull(SemanticsProperties.Focused) == true)
        }
        .filter { it.position.width > 150f && it.position.height > 200f }

    fun texts(scene: ImageComposeScene): Map<String, Rect> = nodes(scene).mapNotNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }?.let { it to node.boundsInRoot }
    }.toMap()

    fun card(scene: ImageComposeScene, card: Card, blank: Boolean): SemanticsNode? {
        val prefix = if (blank) "" else card.title
        val meta = card.subtitle ?: card.metadata?.year?.toString() ?: return null
        return nodes(scene).firstOrNull { node ->
            val text = description(node)
            text.startsWith("$prefix, ") && text.contains(meta) && node.config.contains(SemanticsActions.RequestFocus)
        }
    }

    suspend fun render(images: DeterministicImageLoaderRule, surface: TestSurface, page: TvCardPage, blank: Boolean, settle: (ImageComposeScene) -> Boolean = { true },
        capture: String? = null): RenderedPage {
        val scene = surface.scene(images) { surface.Themed { page.content(blank) } }
        try {
            var frame = scene.awaitRender(what = "${page.name} cards") { cards(scene).isNotEmpty() }
            page.focusFirstOf?.let { first ->
                val target = first(blank)
                frame = scene.awaitRender(from = frame, what = "${page.name} first card") { card(scene, target, blank) != null }
                val node = requireNotNull(card(scene, target, blank))
                node.config[SemanticsActions.RequestFocus].action?.invoke()
                frame = scene.awaitRender(from = frame, what = "${page.name} first card focused") {
                    cards(scene).any { it.focused && it.description.startsWith((if (blank) "" else target.title) + ", ") }
                }
            }
            frame = scene.renderFor(1500.milliseconds, frame)
            var last: List<Rect>? = null
            frame = scene.awaitRender(from = frame, what = "${page.name} settled") {
                val now = cards(scene).map { it.position }
                (now == last && settle(scene)).also { last = now }
            }
            frame = scene.renderFor(300.milliseconds, frame)
            val bitmap = scene.render(frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }
            capture?.let { dir ->
                File(dir).mkdirs()
                scene.render(frame * FRAME_NANOS).use { image ->
                    File(dir, "${page.name}-${surface.fontScale}x.png").writeBytes(requireNotNull(image.encodeToData()).bytes)
                }
            }
            return RenderedPage(cards(scene), texts(scene), bitmap, surface.width, surface.height)
        } finally { scene.close() }
    }
}
