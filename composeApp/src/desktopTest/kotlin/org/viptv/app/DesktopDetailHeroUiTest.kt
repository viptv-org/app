package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Rule
import org.viptv.app.connection.SourceGroups
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.details.RESTART_LABEL
import org.viptv.app.features.home.CHOOSE_SOURCE_LABEL
import org.viptv.app.state.DetailSourcePreview
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.EpisodeSeason
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopDetailHeroUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val series = Card(
        MediaIdentity("tt13207736", "series", emptyList()),
        provider_id = "addon:21",
        title = "Monster: The Jeffrey Dahmer Story",
        description = "This true-crime anthology series delivers a multi-layered psychological study of individuals whose extreme actions shocked society.",
        landscape = "https://images.example/dahmer.jpg",
        poster = "https://images.example/dahmer.jpg",
        badges = listOf("HD", "5.1", "CC"),
        metadata = CardMetadata(
            year = 2022,
            genres = listOf("Biography", "Crime", "Drama"),
            rating = 7.7,
            certification = "TV-MA",
            cast = listOf("Evan Peters", "Richard Jenkins", "Niecy Nash"),
        ),
    )

    private fun episode(number: Long, progress: Double? = null) = series.copy(
        identity = MediaIdentity("tt13207736:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity,
        title = "Episode $number",
        subtitle = "S1 E$number",
        progress = progress,
        metadata = CardMetadata(runtime_minutes = 54),
    )

    private val resumedEpisode = episode(2, progress = 0.3)
    private val detail = DetailSnapshot(
        series,
        episodes = (1L..4L).map { episode(it, if (it == 2L) 0.3 else null) },
        seasons = listOf(EpisodeSeason(1, 4, 0)),
    )
    private val movie = Card(
        MediaIdentity("mononoke", "movie", emptyList()),
        provider_id = "addon:21",
        title = "Princess Mononoke",
        badges = listOf("HD"),
        progress = 0.4,
        metadata = CardMetadata(year = 1997, runtime_minutes = 134, genres = listOf("Anime", "Fantasy"), rating = 8.3),
    )

    private fun source(id: String, provider: String, quality: Long? = 1080) = SourceCandidate(
        id, "addon:$provider", "Source $id",
        quality_height = quality,
        presentation = SourcePresentation(provider_name = provider),
    )

    private fun bestMatchPreview() = DetailSourcePreview(
        rows = listOf(source("a", "LordStreams", 1080), source("b", "LordStreams", 720)),
        groups = SourceGroups.of(listOf("a", "b"), "a"),
        settled = true,
    )

    private fun countOnlyPreview() = DetailSourcePreview(
        rows = listOf(source("a", "Comet", 720), source("b", "Comet", 480)),
        groups = SourceGroups(),
        settled = true,
    )

    private fun onEdt(block: suspend CoroutineScope.() -> Unit) = runBlocking(block = block)

    private inner class Page(
        val width: Int,
        val height: Int,
        initialDetail: DetailSnapshot = detail,
        initialPreview: DetailSourcePreview? = null,
        private val hasPlayFromStart: Boolean = true,
    ) : AutoCloseable {
        var snapshot by mutableStateOf(initialDetail)
        var preview by mutableStateOf(initialPreview)
        val started = mutableListOf<Card>()
        val chosen = mutableListOf<Card>()
        private var frame = 0L

        val scene = ImageComposeScene(width, height, Density(1f)) {
            ViptvTheme(television = false, pointer = true) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    DetailsScreen(
                        snapshot,
                        busy = false,
                        error = null,
                        back = {},
                        sources = {},
                        playFromStart = if (hasPlayFromStart) ({ started += it }) else null,
                        chooseSource = { chosen += it },
                        sourcePreview = preview,
                    )
                }
            }
        }

        suspend fun settle() {
            repeat(12) { scene.render(frame++ * 16_666_667L).close(); yield() }
            delay(200)
            repeat(12) { scene.render(frame++ * 16_666_667L).close(); yield() }
        }

        fun merged(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        fun described(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        fun allTexts() = merged().flatMap(::texts)
        fun clickableByDescription(label: String) = merged().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && label in described(node)
        }
        fun resumeButton() = merged().firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) && texts(node).any { it.startsWith("Resume") }
        }
        fun myListButton() = clickableByDescription("Add to My List")
        fun restartButton() = clickableByDescription(RESTART_LABEL)
        fun sourcePill() = clickableByDescription(CHOOSE_SOURCE_LABEL)

        fun save(name: String) {
            val dir = System.getenv("VIPTV_DESKTOP_HERO_CAPTURE_DIR")?.let(::File) ?: return
            dir.mkdirs()
            scene.render(frame++ * 16_666_667L).use { image ->
                image.encodeToData()!!.use { File(dir, "$name.png").writeBytes(it.bytes) }
            }
        }

        override fun close() = scene.close()
    }

    @Test fun desktopRestartRendersAsCircularIconButtonBesideMyList() = onEdt {
        for ((width, height) in listOf(1280 to 800, 1440 to 900)) {
            Page(width, height, initialPreview = bestMatchPreview()).use { page ->
                page.settle()
                page.save("desktop-hero-${width}-best-match")

                val resume = assertNotNull(page.resumeButton(), "${width}x$height: Resume button present")
                val myList = assertNotNull(page.myListButton(), "${width}x$height: My List button present")
                val restart = assertNotNull(page.restartButton(), "${width}x$height: Restart icon button present")

                assertEquals(44f, restart.boundsInRoot.width, 1f, "${width}x$height: restart button is 44dp wide")
                assertEquals(44f, restart.boundsInRoot.height, 1f, "${width}x$height: restart button is 44dp tall")
                assertTrue(page.texts(restart).isEmpty(), "${width}x$height: circular icon button draws no wrapping text")
                assertTrue(restart.boundsInRoot.left > myList.boundsInRoot.right, "${width}x$height: restart sits to the right of My List")
                assertTrue(restart.boundsInRoot.left > resume.boundsInRoot.right, "${width}x$height: restart sits to the right of Resume")
                assertEquals(myList.boundsInRoot.top, restart.boundsInRoot.top, 1f, "${width}x$height: restart aligns with My List")
                assertTrue(restart.boundsInRoot.right <= width.toFloat(), "${width}x$height: restart stays inside hero bounds")

                assertTrue(restart.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(listOf(resumedEpisode), page.started)
            }
        }
    }

    @Test fun desktopRestartInvokesPlayFromStartForPartWayMovie() = onEdt {
        Page(1280, 800, initialDetail = DetailSnapshot(movie, episodes = emptyList()), initialPreview = bestMatchPreview()).use { page ->
            page.settle()
            val restart = assertNotNull(page.restartButton(), "movie restart button present")
            assertEquals(44f, restart.boundsInRoot.width, 1f)
            assertEquals(44f, restart.boundsInRoot.height, 1f)
            assertTrue(restart.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf(movie), page.started)
        }
    }

    @Test fun desktopRestartIsHiddenWithoutProgressOrAction() = onEdt {
        val unwatched = detail.copy(episodes = (1L..4L).map { episode(it) })
        Page(1280, 800, initialDetail = unwatched).use { page ->
            page.settle()
            assertNull(page.restartButton(), "unwatched title has no restart button")
        }
        Page(1280, 800, hasPlayFromStart = false).use { page ->
            page.settle()
            assertNull(page.restartButton(), "missing playFromStart hides restart button")
        }
    }

    @Test fun desktopSourcePillShowsLiveBestMatchAndNeverAlwaysAsk() = onEdt {
        Page(1280, 800, initialPreview = bestMatchPreview()).use { page ->
            page.settle()
            val texts = page.allTexts()
            assertFalse(texts.any { it.contains("Always ask", ignoreCase = true) }, "never shows Always ask: $texts")
            assertTrue("38m left" in texts, "shows whole-minute remaining label: $texts")
            assertFalse(texts.any { it.contains(".0m left") }, "never shows decimal minutes: $texts")
            assertTrue("1080p" in texts, "shows quality badge: $texts")
            assertTrue("LordStreams · Best match" in texts, "shows provider and Best match: $texts")

            val resume = assertNotNull(page.resumeButton())
            val pill = assertNotNull(page.sourcePill())
            assertTrue(pill.boundsInRoot.top >= resume.boundsInRoot.bottom - 1f, "source pill sits below Resume")
            assertTrue(pill.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf(resumedEpisode), page.chosen, "clicking source pill opens chooser for resumed episode")
        }
    }

    @Test fun desktopSourcePillShowsProviderAndCountWhenNoBestMatchId() = onEdt {
        Page(1280, 800, initialPreview = countOnlyPreview()).use { page ->
            page.settle()
            val texts = page.allTexts()
            assertFalse(texts.any { it.contains("Always ask", ignoreCase = true) }, "never shows Always ask: $texts")
            assertTrue("720p" in texts, "shows quality badge: $texts")
            assertTrue("Comet · 2 sources" in texts, "shows provider and source count: $texts")
        }
    }

    @Test fun desktopSourcePillShowsSkeletonWhileLoading() = onEdt {
        Page(1280, 800, initialPreview = DetailSourcePreview()).use { page ->
            page.settle()
            page.save("desktop-hero-1280-loading")
            val texts = page.allTexts()
            assertFalse(texts.any { it.contains("Always ask", ignoreCase = true) }, "never shows Always ask while loading: $texts")
            assertFalse(CHOOSE_SOURCE_LABEL in texts, "loading state draws skeleton instead of fallback text: $texts")
            val pill = assertNotNull(page.sourcePill(), "loading pill keeps Choose source action")
            assertTrue(pill.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf(resumedEpisode), page.chosen)
        }
    }

    @Test fun desktopSourcePillFallsBackToChooseSourceWhenAbsentEmptyOrFailed() = onEdt {
        val cases = listOf(
            "null" to null,
            "empty" to DetailSourcePreview(settled = true),
            "failed" to DetailSourcePreview(settled = true, failed = true),
        )
        for ((name, previewState) in cases) {
            for ((width, height) in listOf(1280 to 800, 1440 to 900)) {
                Page(width, height, initialPreview = previewState).use { page ->
                    page.settle()
                    if (name == "null") page.save("desktop-hero-${width}-fallback")
                    val texts = page.allTexts()
                    assertFalse(texts.any { it.contains("Always ask", ignoreCase = true) }, "$name ($width): never shows Always ask")
                    assertTrue(CHOOSE_SOURCE_LABEL in texts, "$name ($width): falls back to Choose source: $texts")
                    val pill = assertNotNull(page.sourcePill(), "$name ($width): source pill clickable")
                    assertTrue(pill.config[SemanticsActions.OnClick].action!!.invoke())
                    assertEquals(listOf(resumedEpisode), page.chosen)
                }
            }
        }
    }

    @Test fun desktopDetailsRequestsAndCancelsSourcePreviewForResumeTarget() = onEdt {
        var asked: Card? = null
        var cancelled = 0
        val scene = ImageComposeScene(1280, 800, Density(1f)) {
            ViptvTheme(television = false, pointer = true) {
                DetailsScreen(
                    detail,
                    busy = false,
                    error = null,
                    back = {},
                    sources = {},
                    previewSources = { asked = it },
                    cancelSourcesPreview = { cancelled++ },
                )
            }
        }
        try {
            scene.render(0).close()
            assertEquals(resumedEpisode.identity, asked?.identity, "desktop details previews the resumed episode")
        } finally {
            scene.close()
        }
        assertEquals(1, cancelled, "leaving desktop details cancels the preview")
    }
}
