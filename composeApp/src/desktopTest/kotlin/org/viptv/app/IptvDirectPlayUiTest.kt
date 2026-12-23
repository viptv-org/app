@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.connection.SourceGroups
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.home.CHOOSE_SOURCE_LABEL
import org.viptv.app.features.sources.BEST_MATCH_MARKER
import org.viptv.app.state.DetailSourcePreview
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.ExternalId
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.MetadataOrigin
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IptvDirectPlayUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val iptvOrigin = MetadataOrigin("iptv", connection_id = "iptv:7")
    private val iptvShow = Card(
        identity = MediaIdentity("iptv:7:series:9", "series", emptyList()),
        provider_id = "iptv:7",
        title = "Provider Show",
        badges = emptyList(),
        metadata_origin = iptvOrigin,
        direct_play = true,
    )
    private val iptvEpisode = iptvShow.copy(
        identity = MediaIdentity(
            "iptv:7:series:9:1:1",
            "series",
            listOf(ExternalId("xtream_episode", "77")),
            EpisodeCoordinates("aired", 1, 1),
        ),
        parent_identity = iptvShow.identity,
        title = "Pilot Episode",
        released_at_millis = 1_700_000_000_000,
    )
    private val stremioShow = Card(
        identity = MediaIdentity("tt0903747", "series", listOf(ExternalId("imdb", "tt0903747"))),
        provider_id = "addon:21",
        title = "Catalog Show",
        badges = emptyList(),
        direct_play = false,
    )
    private val stremioEpisode = stremioShow.copy(
        identity = MediaIdentity("tt0903747:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        parent_identity = stremioShow.identity,
        title = "Catalog Pilot",
        released_at_millis = 1_700_000_000_000,
    )
    private val preview = DetailSourcePreview(
        rows = listOf(SourceCandidate("s1", "addon:21", "1080p", quality_height = 1080, presentation = SourcePresentation(provider_name = "Torrentio"))),
        groups = SourceGroups.of(listOf("s1"), "s1"),
        settled = true,
    )

    private val layouts = listOf(
        Surfaces.phone to false,
        Surfaces.tablet to true,
        Surfaces.desktop1280 to false,
        Surfaces.web to false,
        Surfaces.tv to false,
    )

    private fun textOf(node: SemanticsNode): String =
        (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.children.map(::textOf)).joinToString(" ")

    @Test fun directPlayDetailsHidesSourceControlsSuppressesPreviewAndPlaysEpisodesDirectlyAcrossAllLayouts() {
        val detail = DetailSnapshot(iptvShow, episodes = listOf(iptvEpisode))
        for ((surface, tablet) in layouts) {
            val plays = mutableListOf<Card>()
            val chooses = mutableListOf<Card>()
            val previews = mutableListOf<Card>()
            var cancelled = 0
            val scene = surface.scene(deterministicImages, heightDp = if (surface.television) surface.heightDp else 1400) {
                surface.Themed {
                    DetailsScreen(
                        detail = detail,
                        busy = false,
                        error = null,
                        back = {},
                        sources = { plays += it },
                        television = surface.television,
                        tablet = tablet,
                        browser = surface.browser,
                        chooseSource = { chooses += it },
                        sourcePreview = preview,
                        previewSources = { previews += it },
                        cancelSourcesPreview = { cancelled++ },
                    )
                }
            }
            fun merged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            fun unmerged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            fun episodeRow() = unmerged().lastOrNull {
                it.config.contains(SemanticsActions.OnClick) && textOf(it).contains(iptvEpisode.title) && !textOf(it).contains("options", true)
            }
            try {
                scene.renderUntil(what = "${surface.name} IPTV details") {
                    merged().any { it.config.contains(SemanticsActions.OnClick) && textOf(it).trim().startsWith("Play") } &&
                        (surface.television || episodeRow() != null)
                }
                val descriptions = merged().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
                val texts = merged().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
                assertTrue(previews.isEmpty(), "${surface.name}: direct-play must not trigger DetailSourcePreviewEffect")
                assertTrue(cancelled >= 1, "${surface.name}: direct-play cancels any prior preview")
                assertFalse(CHOOSE_SOURCE_LABEL in descriptions, "${surface.name}: source control must be hidden ($descriptions)")
                assertFalse(BEST_MATCH_MARKER in texts, "${surface.name}: Best match button must be hidden ($texts)")

                val play = merged().last { it.config.contains(SemanticsActions.OnClick) && textOf(it).trim().startsWith("Play") }
                assertTrue(play.config[SemanticsActions.OnClick].action!!.invoke(), "${surface.name}: Play activates")
                assertEquals(1, plays.size, "${surface.name}: Play starts direct playback")
                assertTrue(plays.single().direct_play, "${surface.name}: Play target carries direct_play")
                assertTrue(chooses.isEmpty(), "${surface.name}: Play never invokes chooseSource")

                val row = episodeRow()
                if (row != null) {
                    assertTrue(row.config[SemanticsActions.OnClick].action!!.invoke(), "${surface.name}: Episode activates")
                    assertEquals(2, plays.size, "${surface.name}: Episode tap starts direct playback")
                    assertEquals(iptvEpisode.identity, plays.last().identity, "${surface.name}: Episode tap plays clicked episode")
                    assertTrue(plays.last().direct_play, "${surface.name}: Episode target carries direct_play")
                    assertTrue(chooses.isEmpty(), "${surface.name}: Episode tap never invokes chooseSource")
                }
            } finally {
                scene.close()
            }
        }
    }

    @Test fun tvDirectPlayEpisodeShelfPlaysDirectlyWithoutChoosingSource() {
        val detail = DetailSnapshot(iptvShow, episodes = listOf(iptvEpisode))
        val plays = mutableListOf<Card>()
        val chooses = mutableListOf<Card>()
        val scene = Surfaces.tv.scene(deterministicImages, heightDp = 1200) {
            Surfaces.tv.Themed {
                DetailsScreen(
                    detail = detail,
                    busy = false,
                    error = null,
                    back = {},
                    sources = { plays += it },
                    television = true,
                    chooseSource = { chooses += it },
                )
            }
        }
        fun unmerged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        fun episodeRow() = unmerged().lastOrNull {
            it.config.contains(SemanticsActions.OnClick) && textOf(it).contains(iptvEpisode.title)
        }
        try {
            scene.renderUntil(what = "TV IPTV episode card") { episodeRow() != null }
            assertTrue(episodeRow()!!.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf(iptvEpisode), plays)
            assertTrue(chooses.isEmpty())
        } finally {
            scene.close()
        }
    }

    @Test fun standardStremioDetailsKeepsSourceControlsPreviewAndExplicitEpisodeChoice() {
        val detail = DetailSnapshot(stremioShow, episodes = listOf(stremioEpisode))
        for ((surface, tablet) in layouts) {
            val plays = mutableListOf<Card>()
            val chooses = mutableListOf<Card>()
            val previews = mutableListOf<Card>()
            val scene = surface.scene(deterministicImages, heightDp = if (surface.television) surface.heightDp else 1400) {
                surface.Themed {
                    DetailsScreen(
                        detail = detail,
                        busy = false,
                        error = null,
                        back = {},
                        sources = { plays += it },
                        television = surface.television,
                        tablet = tablet,
                        browser = surface.browser,
                        chooseSource = { chooses += it },
                        sourcePreview = preview,
                        previewSources = { previews += it },
                    )
                }
            }
            fun merged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            try {
                scene.renderUntil(what = "${surface.name} Stremio details") {
                    merged().any {
                        it.config.contains(SemanticsActions.OnClick) &&
                            CHOOSE_SOURCE_LABEL in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    }
                }
                assertTrue(previews.isNotEmpty(), "${surface.name}: standard title triggers source preview")
                val sourceControl = merged().firstOrNull {
                    it.config.contains(SemanticsActions.OnClick) &&
                        CHOOSE_SOURCE_LABEL in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                }
                assertNotNull(sourceControl, "${surface.name}: standard title keeps source control")
                assertNull(plays.firstOrNull(), "${surface.name}: rendering never starts playback")
            } finally {
                scene.close()
            }
        }
    }
}
