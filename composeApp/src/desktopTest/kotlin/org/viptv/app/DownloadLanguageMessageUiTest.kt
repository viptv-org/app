package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.FakeDownloads.Companion.GIB
import org.viptv.app.FakeDownloads.Companion.episode
import org.viptv.app.FakeDownloads.Companion.item
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.downloads.DownloadItem
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.DownloadTrack
import org.viptv.app.features.downloads.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DownloadLanguageMessageUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val english = ProfilePreferences(preferred_audio_language = "en", preferred_subtitle_language = "en", subtitle_mode = "foreign")
    private val chineseOnly = saved(1, "chi")
    private val replacing = saved(2, "chi").copy(replacing = true)
    private val followed = saved(3, "eng")
    private val untagged = saved(4, null)
    private val unread = saved(5, "chi").copy(tracksKnown = false)
    private val items = listOf(chineseOnly, replacing, followed, untagged, unread)

    @Test fun theRowSaysWhichSubtitlesAreMissingOnlyWhenTheTracksProveIt() = LAYOUTS.forEach { layout ->
        layout.scene(items, english).use { scene ->
            assertEquals(listOf(MISSING, TRYING), scene.messages().map(scene::text), layout.name)
            scene.messages().forEach { assertFitsWithin(scene, it, layout) }
        }
    }

    @Test fun detailsRepeatTheMessageAndOfferAnotherSource() = LAYOUTS.forEach { layout ->
        listOf(chineseOnly to MISSING, replacing to TRYING).forEach { (item, message) ->
            layout.scene(listOf(item), english).use { scene ->
                scene.openDetails()
                assertEquals(listOf(message, message), scene.messages().map(scene::text), "${layout.name}: the row and its details")
                scene.messages().forEach { assertFitsWithin(scene, it, layout) }
                scene.clickable { it == CHANGE_SOURCE }
                scene.clickable { it == "Play" }
            }
        }
        layout.scene(listOf(followed), english).use { scene ->
            scene.openDetails()
            assertTrue(scene.messages().isEmpty(), layout.name)
        }
    }

    @Test fun captureTheMessage() {
        val directory = System.getenv("VIPTV_DOWNLOAD_LANGUAGE_CAPTURE_DIR")?.let(::File) ?: return
        directory.mkdirs()
        LAYOUTS.forEach { layout ->
            mapOf("before" to null, "after" to english).forEach { (stage, preferences) ->
                layout.scene(items.take(3), preferences).use { it.save(File(directory, "${layout.name}-downloads-$stage.png")) }
                mapOf("missing" to chineseOnly, "trying" to replacing).forEach { (name, item) ->
                    layout.scene(listOf(item), preferences).use { scene ->
                        scene.openDetails()
                        scene.save(File(directory, "${layout.name}-details-$name-$stage.png"))
                    }
                }
            }
        }
    }

    private fun assertFitsWithin(scene: Scene, node: SemanticsNode, layout: Layout) {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        assertFalse(results.single().multiParagraph.didExceedMaxLines, "${layout.name}: '${scene.text(node)}' is cut off")
        assertTrue(node.boundsInRoot.left >= 0 && node.boundsInRoot.right <= layout.width, "${layout.name}: ${node.boundsInRoot}")
    }

    private fun saved(number: Long, subtitle: String?): DownloadItem =
        item(episode(1, number, "The Cartographer Who Walked Beyond the Northern Sea and Came Back With Another Name"), DownloadState.Completed,
            done = 2 * GIB, seriesTitle = "The Extraordinarily Long Journey of the Wandering Cartographers of the Northern Sea").copy(
            sourceProvider = "Community Anime Simulcast and Archive Mirror", format = "mkv",
            sourceLabel = "Community Anime Simulcast and Archive Mirror\n1080p WEB-DL",
            sourceDetail = "[ExampleGroup] The.Extraordinarily.Long.Journey.of.the.Wandering.Cartographers.S01E0$number.1080p.WEB-DL.AAC2.0.H.264.CHS.mkv\n2 GB",
            tracks = listOf(DownloadTrack("audio", "jpn", null, embedded = true), DownloadTrack("subtitle", subtitle, null, embedded = true)),
            tracksKnown = true, subtitlesListed = true)

    private class Layout(val name: String, val width: Int, val height: Int, val density: Float, val television: Boolean = false) {
        fun scene(items: List<DownloadItem>, preferences: ProfilePreferences?) = Scene(this, items, preferences)
    }

    private class Scene(layout: Layout, items: List<DownloadItem>, preferences: ProfilePreferences?) : AutoCloseable {
        private val actions = FakeDownloads(items).actions()
        private var frame = 0L
        private val scene = ImageComposeScene(layout.width, layout.height, Density(layout.density)) { ViptvTheme(layout.television) {
            CompositionLocalProvider(LocalDownloadActions provides actions, LocalDownloadIndex provides rememberDownloadIndex(actions)) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    DownloadsScreen(actions, offline = false, browse = {}, showTitle = layout.name != "phone", preferences = preferences)
                }
            }
        } }

        init { frames() }

        private fun frames() = repeat(30) { scene.render(frame++ * 16_666_667L).close() }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        private fun merged() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun messages() = nodes().filter { text(it).startsWith(MISSING) }
        fun clickable(match: (String) -> Boolean) = merged().lastOrNull { match(text(it)) && it.config.contains(SemanticsActions.OnClick) }
            ?: fail("no match in ${merged().map(::text)}")
        fun openDetails() {
            clickable { "Cartographer Who" in it }.config[SemanticsActions.OnClick].action!!.invoke()
            frames()
            assertTrue(nodes().any { text(it) == DOWNLOAD_DETAILS_TITLE })
        }
        fun save(file: File) = scene.render(frame++ * 16_666_667L).use { image -> image.encodeToData()!!.use { file.writeBytes(it.bytes) } }
        override fun close() = scene.close()
    }

    private companion object {
        const val MISSING = "No English subtitles"
        const val TRYING = "No English subtitles. Trying another source."
        val LAYOUTS = listOf(Layout("phone", 780, 1688, 2f), Layout("tablet", 1668, 2388, 2f), Layout("desktop", 1440, 900, 1f),
            Layout("tv", 1920, 1080, 2f, television = true))
    }
}
