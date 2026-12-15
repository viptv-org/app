@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.features.details.DetailsScreen
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SparseDetailsLayoutUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val sparseMovie = Card(
        identity = MediaIdentity("iptv:7:movie:100", "movie", emptyList()),
        provider_id = "iptv:7",
        title = "Sparse Feature",
        badges = emptyList(),
        metadata_origin = MetadataOrigin("iptv", connection_id = "iptv:7"),
        direct_play = true,
    )

    private val posterOnlyMovie = sparseMovie.copy(
        identity = MediaIdentity("iptv:7:movie:101", "movie", emptyList()),
        title = "Poster Only Feature",
        poster = "https://images.example/poster-only.jpg",
    )

    private val fullMovie = Card(
        identity = MediaIdentity("tt0903747", "movie", emptyList()),
        provider_id = "addon:21",
        title = "Full Metadata Feature",
        description = "Line one of a full synopsis that spans multiple lines to verify spacing against sparse titles.\nLine two of the synopsis.\nLine three of the synopsis.",
        landscape = "https://images.example/backdrop.jpg",
        poster = "https://images.example/poster.jpg",
        badges = listOf("4K"),
        metadata = CardMetadata(
            year = 2026,
            runtime_minutes = 118,
            genres = listOf("Drama", "Thriller"),
            rating = 8.4,
            cast = listOf("Lena Ortiz", "Marcus Reid", "Piper Chan"),
        ),
    )

    private val sparseSeries = Card(
        identity = MediaIdentity("iptv:7:series:200", "series", emptyList()),
        provider_id = "iptv:7",
        title = "Sparse Series",
        badges = emptyList(),
        metadata_origin = MetadataOrigin("iptv", connection_id = "iptv:7"),
        direct_play = true,
    )

    private val sparseEpisode = sparseSeries.copy(
        identity = MediaIdentity("iptv:7:series:200:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        parent_identity = sparseSeries.identity,
        title = "Episode One",
        released_at_millis = 1_700_000_000_000,
    )

    private fun textOf(node: SemanticsNode): String =
        (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.children.map(::textOf)).joinToString(" ").trim()

    @Test fun tvSparseDetailsEliminatesEmptyDescriptionVoidAndDoubleMetadataSpacer() {
        fun measureTitleToPlayGapDp(card: Card): Float {
            val scene = Surfaces.tv.scene(deterministicImages) {
                Surfaces.tv.Themed {
                    DetailsScreen(DetailSnapshot(card, episodes = emptyList()), busy = false, error = null, back = {}, sources = {}, television = true)
                }
            }
            fun merged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            try {
                scene.renderUntil(what = "TV details for ${card.title}") {
                    merged().any { textOf(it) == card.title } &&
                        merged().any { it.config.contains(SemanticsActions.OnClick) && textOf(it).startsWith("Play") }
                }
                val title = merged().first { textOf(it) == card.title }
                val play = merged().first { it.config.contains(SemanticsActions.OnClick) && textOf(it).startsWith("Play") }
                return (play.boundsInRoot.top - title.boundsInRoot.bottom) / Surfaces.tv.density
            } finally {
                scene.close()
            }
        }

        val sparseGap = measureTitleToPlayGapDp(sparseMovie)
        val fullGap = measureTitleToPlayGapDp(fullMovie)
        assertTrue(sparseGap < 36f, "sparse TV hero must collapse empty metadata/description voids (gap was ${sparseGap}dp)")
        assertTrue(fullGap - sparseGap > 50f, "full TV hero keeps room for metadata+description+cast while sparse collapses it (full=${fullGap}dp, sparse=${sparseGap}dp)")
    }

    @Test fun webSparseDetailsOmitsEmptyInfoGapAndGiantNoArtworkBox() {
        fun renderWeb(detail: DetailSnapshot): Pair<Float, Float?> {
            val scene = Surfaces.web.scene(deterministicImages) {
                Surfaces.web.Themed {
                    DetailsScreen(detail, busy = false, error = null, back = {}, sources = {}, browser = true)
                }
            }
            fun merged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            try {
                scene.renderUntil(what = "Web details for ${detail.item.title}") {
                    merged().any { it.config.contains(SemanticsActions.OnClick) && textOf(it).startsWith("Play") }
                }
                val play = merged().first { it.config.contains(SemanticsActions.OnClick) && textOf(it).startsWith("Play") }
                val season = merged().firstOrNull { textOf(it).contains("Season 1") }
                return play.boundsInRoot.top to season?.boundsInRoot?.top
            } finally {
                scene.close()
            }
        }

        val (sparsePlayTop, sparseSeasonTop) = renderWeb(DetailSnapshot(sparseSeries, episodes = listOf(sparseEpisode)))
        val (fullPlayTop, _) = renderWeb(DetailSnapshot(fullMovie, episodes = emptyList()))

        assertTrue(sparsePlayTop < fullPlayTop - 80f,
            "sparse web title without artwork must not render a giant blank hero box (sparsePlayTop=$sparsePlayTop, fullPlayTop=$fullPlayTop)")
        assertNotNull(sparseSeasonTop, "sparse series renders its season picker")
        val gapToSeason = sparseSeasonTop - sparsePlayTop
        assertTrue(gapToSeason < 180f,
            "sparse web series omits the 40dp empty information gap before episodes (gapToSeason=$gapToSeason)")
    }

    @Test fun phoneAndTabletSparseDetailsOmitGiantBlankArtworkBlocks() {
        val phoneScene = Surfaces.phone.scene(deterministicImages) {
            Surfaces.phone.Themed {
                DetailsScreen(DetailSnapshot(sparseMovie, episodes = emptyList()), busy = false, error = null, back = {}, sources = {})
            }
        }
        try {
            fun merged() = phoneScene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            phoneScene.renderUntil(what = "sparse phone details") {
                merged().any { textOf(it) == sparseMovie.title }
            }
            val titleTopDp = merged().first { textOf(it) == sparseMovie.title }.boundsInRoot.top / Surfaces.phone.density
            assertTrue(titleTopDp < 120f, "settled sparse phone title without artwork omits 300dp blank box (titleTop=${titleTopDp}dp)")
        } finally {
            phoneScene.close()
        }

        val tabletScene = Surfaces.tablet.scene(deterministicImages) {
            Surfaces.tablet.Themed {
                DetailsScreen(DetailSnapshot(sparseMovie, episodes = emptyList()), busy = false, error = null, back = {}, sources = {}, tablet = true)
            }
        }
        try {
            fun merged() = tabletScene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            tabletScene.renderUntil(what = "sparse tablet details") {
                merged().any { textOf(it) == sparseMovie.title }
            }
            val titleTopDp = merged().first { textOf(it) == sparseMovie.title }.boundsInRoot.top / Surfaces.tablet.density
            assertTrue(titleTopDp < 180f, "settled sparse tablet title without artwork aligns near top instead of bottom of blank pane (titleTop=${titleTopDp}dp)")
        } finally {
            tabletScene.close()
        }
    }

    @Test fun posterOnlyAndTitleOnlyRenderCleanlyAcrossAllFiveLayouts() {
        val surfaces = listOf(
            Surfaces.phone to false,
            Surfaces.tablet to true,
            Surfaces.desktop1280 to false,
            Surfaces.web to false,
            Surfaces.tv to false,
        )
        for (card in listOf(sparseMovie, posterOnlyMovie)) {
            for ((surface, tablet) in surfaces) {
                val scene = surface.scene(deterministicImages) {
                    surface.Themed {
                        DetailsScreen(
                            DetailSnapshot(card, episodes = emptyList()),
                            busy = false,
                            error = null,
                            back = {},
                            sources = {},
                            television = surface.television,
                            tablet = tablet,
                            browser = surface.browser,
                        )
                    }
                }
                fun merged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                try {
                    scene.renderUntil(what = "${surface.name} ${card.title}") {
                        merged().any { textOf(it) == card.title } &&
                            merged().any { it.config.contains(SemanticsActions.OnClick) && textOf(it).startsWith("Play") }
                    }
                    val title = merged().first { textOf(it) == card.title }
                    val play = merged().first { it.config.contains(SemanticsActions.OnClick) && textOf(it).startsWith("Play") }
                    assertTrue(title.boundsInRoot.top >= 0f && title.boundsInRoot.right <= surface.width + 1f,
                        "${surface.name} ${card.title}: title stays on screen (${title.boundsInRoot})")
                    assertTrue(play.boundsInRoot.top >= title.boundsInRoot.bottom - 1f && play.boundsInRoot.bottom <= surface.height + 1f,
                        "${surface.name} ${card.title}: Play sits cleanly below title (${play.boundsInRoot})")
                } finally {
                    scene.close()
                }
            }
        }
    }
}
