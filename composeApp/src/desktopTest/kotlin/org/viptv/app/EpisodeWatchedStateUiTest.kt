package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.jetbrains.skia.EncodedImageFormat
import org.viptv.app.features.details.DesktopEpisodeRow
import org.viptv.app.features.details.DetailEpisodeCard
import org.viptv.app.features.details.TvEpisodeCard
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import java.io.File
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class EpisodeWatchedStateUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private fun episode(number: Long, badges: List<String> = emptyList(), progress: Double? = null) = Card(
        MediaIdentity("tt38262097:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        provider_id = "addon:4", title = "Episode $number", badges = badges, progress = progress)
    private val episodes = listOf(episode(1, listOf("Watched")), episode(2, listOf("Watched")), episode(3, progress = 0.65), episode(4))

    private fun texts(scene: ImageComposeScene): List<String> = nodes(scene)
        .flatMap { node: SemanticsNode -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners
        .flatMap { it.getAllSemanticsNodes(false) }

    private fun watchedBadges(scene: ImageComposeScene): List<SemanticsNode> = nodes(scene).filter { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == "Watched" } == true
    }

    private fun render(scene: ImageComposeScene, name: String) {
        repeat(4) { scene.render(it * 16_666_667L).close() }
        val image = scene.render(100_000_000L)
        File("build/reports/episode-watched").apply { mkdirs() }.resolve(name)
            .writeBytes(requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).bytes)
        image.close()
    }

    private fun assertWatchedPills(scene: ImageComposeScene, platform: String) {
        val all = texts(scene)
        assertEquals(2, all.count { it == "Watched" }, "$platform: E1 and E2 carry the pill, E3/E4 do not: $all")
    }

    private fun assertWatchedBadges(scene: ImageComposeScene, platform: String, artworkRight: Float) {
        val all = texts(scene)
        assertEquals(0, all.count { it == "Watched" }, "$platform: watched must not add inline text while the badge is on the artwork: $all")
        val badges = watchedBadges(scene)
        assertEquals(2, badges.size, "$platform: E1 and E2 carry the artwork badge, E3/E4 do not")
        badges.forEach { badge ->
            val bounds = badge.boundsInRoot
            assertTrue(bounds.width > 0f && bounds.height > 0f, "$platform: the watched badge must be visible: $bounds")
            assertTrue(bounds.right <= artworkRight, "$platform: the watched badge must sit on the artwork, not beside the caption: $bounds")
        }
    }

    @Test fun phoneAndWebEpisodeListsShowWatchedForFinishedEpisodesOnly() {
        val phone = ImageComposeScene(390, 760, Density(1f)) { ViptvTheme {
            Column(Modifier.fillMaxSize().background(Palette.background).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                episodes.forEach { DetailEpisodeCard(it, true, {}, Modifier.fillMaxWidth()) }
            }
        } }
        try { render(phone, "phone-episodes.png"); assertWatchedBadges(phone, "phone", artworkRight = 160f) } finally { phone.close() }
        val web = ImageComposeScene(1000, 700, Density(1f)) { ViptvTheme {
            Column(Modifier.fillMaxSize().background(Palette.background)) {
                episodes.forEach { DesktopEpisodeRow(it, {}, browser = true) }
            }
        } }
        try { render(web, "web-episodes.png"); assertWatchedBadges(web, "web", artworkRight = 240f) } finally { web.close() }
    }

    @Test fun desktopEpisodeRowsOverlayTheWatchedBadgeAndKeepTheRuntimeColumn() {
        val row1 = episode(1, listOf("Watched")).copy(metadata = CardMetadata(runtime_minutes = 52))
        val row2 = episode(2).copy(metadata = CardMetadata(runtime_minutes = 41))
        val scene = ImageComposeScene(1000, 300, Density(1f)) { ViptvTheme {
            Column(Modifier.fillMaxSize().background(Palette.background)) {
                DesktopEpisodeRow(row1, {})
                DesktopEpisodeRow(row2, {})
            }
        } }
        try {
            render(scene, "desktop-episodes.png")
            val all = texts(scene)
            assertEquals(0, all.count { it == "Watched" }, "desktop: watched must not replace the runtime column: $all")
            assertTrue("52m" in all, "desktop: watched row keeps its runtime: $all")
            assertTrue("41m" in all, "desktop: unwatched row keeps its runtime: $all")
            val badges = watchedBadges(scene)
            assertEquals(1, badges.size, "desktop: only the finished episode carries the artwork badge")
            // 16 dp row padding + 32 dp number column + 18 dp gap + 220 dp artwork.
            assertTrue(badges.single().boundsInRoot.right <= 286f, "desktop: the watched badge must sit on the artwork")
        } finally { scene.close() }
    }

    @Test fun episodeSynopsesClampToOneLine() {
        val description = "A very long episode synopsis that keeps going with enough words to wrap across several lines on any screen, even a wide desktop row with the episode artwork taking plenty of room beside it."
        val described = episode(1).copy(description = description)
        fun assertOneLine(scene: ImageComposeScene, platform: String) {
            try {
                render(scene, "$platform-synopsis.png")
                val node = assertNotNull(nodes(scene).firstOrNull { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == description } == true
                }, "$platform: no synopsis text")
                val results = mutableListOf<TextLayoutResult>()
                assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
                val layout = results.single()
                assertEquals(1, layout.lineCount, "$platform: episode synopsis clamps to one line")
                assertTrue(layout.multiParagraph.didExceedMaxLines, "$platform: long episode synopsis ellipsizes on that line")
            } finally { scene.close() }
        }
        assertOneLine(ImageComposeScene(390, 300, Density(1f)) { ViptvTheme {
            Column(Modifier.fillMaxSize().background(Palette.background).padding(16.dp)) { DetailEpisodeCard(described, true, {}, Modifier.fillMaxWidth()) }
        } }, "phone")
        assertOneLine(ImageComposeScene(1000, 300, Density(1f)) { ViptvTheme {
            Column(Modifier.fillMaxSize().background(Palette.background)) { DesktopEpisodeRow(described, {}, browser = true) }
        } }, "web")
    }

    @Test fun tvEpisodeShelfShowsWatchedPillAndKeepsTheBarForThePartialEpisode() {
        val up = FocusRequester()
        val tv = ImageComposeScene(1920, 520, Density(1f)) { ViptvTheme(true) {
            Row(Modifier.fillMaxSize().background(Palette.background).padding(48.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                episodes.forEach { TvEpisodeCard(it, 0.95f, {}, {}, null, up) }
            }
        } }
        try {
            render(tv, "tv-episodes.png")
            assertWatchedPills(tv, "tv")
            assertTrue(texts(tv).none { it == "Simkl" })
        } finally { tv.close() }
    }
}
