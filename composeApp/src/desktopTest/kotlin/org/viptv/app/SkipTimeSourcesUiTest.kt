@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Rule
import org.viptv.app.components.TvFocusColumn
import org.viptv.app.features.settings.ODBL_URL
import org.viptv.app.features.settings.SKIP_TIME_SOURCE_LICENCE
import org.viptv.app.features.settings.SettingsScreen
import org.viptv.app.features.settings.TvAboutSettings
import org.viptv.app.features.settings.skipTimeSourceLicenceText
import org.viptv.app.features.settings.skipTimeSourceLine
import org.viptv.app.features.settings.skipTimeSourceText
import org.viptv.app.features.settings.skipTimeSources
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SkipTimeSourcesUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private data class Layout(val name: String, val width: Int, val height: Int, val fontScale: Float = 1f,
        val desktop: Boolean = false, val browser: Boolean = false, val television: Boolean = false, val tvScale: Float = 1f)

    private val layouts = listOf(
        Layout("phone", 390, 844),
        Layout("phone-large", 390, 844, fontScale = 1.3f),
        Layout("phone-320", 320, 700, fontScale = 1.3f),
        Layout("tablet", 834, 1000),
        Layout("desktop", 1280, 800, desktop = true),
        Layout("web", 1440, 900, browser = true),
        Layout("tv", 1920, 1080, television = true),
        Layout("tv-large", 1920, 1080, television = true, tvScale = 1.3f),
    )

    private val opened = RecordedList<String>()
    private val uriHandler = object : UriHandler {
        override fun openUri(uri: String) { opened += uri }
    }

    private class Scene(val width: Int, val height: Int, private val scene: ImageComposeScene) : AutoCloseable {
        private var frame = 0L
        fun render(count: Int = 20) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun unmerged(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
        fun scrollToEnd() {
            val scrollable = nodes().filter { it.config.contains(SemanticsActions.ScrollBy) }.maxByOrNull { it.boundsInRoot.width * it.boundsInRoot.height }
            scrollable?.config?.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, 100000f)
            render(40)
        }
        fun focus(label: String): Boolean {
            val node = nodes().firstOrNull { label in text(it) && it.config.contains(SemanticsActions.RequestFocus) } ?: return false
            val took = node.config[SemanticsActions.RequestFocus].action?.invoke() == true
            render(40)
            return took
        }
        fun layout(node: SemanticsNode): TextLayoutResult? {
            val results = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            return results.singleOrNull()
        }
        fun capture(file: File) {
            file.parentFile?.mkdirs()
            scene.render(frame++ * 16_666_667L).use { image ->
                image.encodeToData(EncodedImageFormat.PNG)!!.use { file.writeBytes(it.bytes) }
            }
        }
        override fun close() = scene.close()
    }

    private fun scene(layout: Layout, content: @Composable () -> Unit): Scene {
        val scene = uiScene(layout.width, layout.height, Density(1f, layout.fontScale)) {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                ViptvTheme(television = layout.television, pointer = layout.desktop) { content() }
            }
        }
        return Scene(layout.width, layout.height, scene)
    }

    private fun aboutScene(layout: Layout): Scene = scene(layout) {
        Box(Modifier.fillMaxSize().background(Palette.background)) {
            if (layout.television) {
                TvFocusColumn(Modifier.fillMaxSize()) {
                    TvAboutSettings(local = false, address = "https://viptv.example/", profileName = "Alex", addonCount = 3,
                        enabledCount = 2, error = null, notice = null, scale = layout.tvScale, initial = FocusRequester(), sidebar = FocusRequester())
                }
            } else {
                SettingsScreen(local = false, addons = emptyList(), enabledAddonIds = emptySet(), busy = false, error = null,
                    sessionNotice = null, install = {}, toggle = { _, _ -> }, remove = {}, profiles = {}, leave = {},
                    initialSection = "About", desktop = layout.desktop, browser = layout.browser,
                    serverAddress = "https://viptv.example/")
            }
        }
    }

    private fun assertCreditNode(scene: Scene, layout: Layout, node: SemanticsNode?, text: String) {
        assertTrue(node != null, "${layout.name}: missing '$text'")
        val result = checkNotNull(scene.layout(node)) { "${layout.name}: no text layout for '$text'" }
        assertFalse(result.overflowsWidth(), "${layout.name}: '$text' overflows its width")
        assertFalse(result.multiParagraph.didExceedMaxLines, "${layout.name}: '$text' exceeds max lines")
        assertFalse((0 until result.lineCount).any { result.isLineEllipsized(it) }, "${layout.name}: '$text' is ellipsized")
        assertTrue(result.size.height >= result.multiParagraph.height - 1f, "${layout.name}: '$text' is cut vertically")
        assertTrue(node.boundsInRoot.height >= node.size.height - 1f, "${layout.name}: '$text' is clipped by its container")
        val screen = Rect(0f, 0f, layout.width.toFloat(), layout.height.toFloat())
        assertTrue(node.boundsInRoot.top >= -0.5f && node.boundsInRoot.bottom <= screen.bottom + 0.5f,
            "${layout.name}: '$text' is outside the screen (${node.boundsInRoot})")
    }

    private fun forEachLayout(check: (Layout, Scene) -> Unit) = layouts.forEach { layout ->
        aboutScene(layout).use { scene ->
            scene.render()
            if (layout.television) assertTrue(scene.focus("Open-source licences"), "${layout.name}: focused the last About row")
            else scene.scrollToEnd()
            check(layout, scene)
        }
    }

    @Test fun everyAboutLayoutShowsTheSkipTimeSourcesAndTheOdbLCredit() = forEachLayout { layout, scene ->
        val sourceLine = skipTimeSourceLine()
        val nodes = scene.unmerged()
        val source = nodes.firstOrNull { scene.text(it) == sourceLine }
        val licence = nodes.firstOrNull { scene.text(it) == SKIP_TIME_SOURCE_LICENCE }
        assertCreditNode(scene, layout, source, sourceLine)
        assertCreditNode(scene, layout, licence, SKIP_TIME_SOURCE_LICENCE)
        if (layout.television) {
            assertTrue(source!!.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .all { it.getLinkAnnotations(0, it.length).isEmpty() }, "${layout.name}: TV credit is plain")
            assertFalse(source.config.contains(SemanticsActions.OnClick), "${layout.name}: TV source line is not clickable")
            assertFalse(licence!!.config.contains(SemanticsActions.OnClick), "${layout.name}: TV licence line is not clickable")
        }
    }

    @Test fun phoneLinksOpenEachProjectAndTheOdbLLicence() = aboutScene(layouts.first()).use { scene ->
        scene.render()
        scene.scrollToEnd()
        val credit = scene.unmerged().single { scene.text(it) == skipTimeSourceLine() }
        val licence = scene.unmerged().single { scene.text(it) == SKIP_TIME_SOURCE_LICENCE }
        val sourceLinks = links(credit)
        assertEquals(skipTimeSources.map { it.url }, sourceLinks.map { it.url })
        assertEquals(skipTimeSources.map { it.name },
            sourceLinks.map { credit.config[SemanticsProperties.Text].first().text.substring(it.first, it.second) })
        val licenceLinks = links(licence)
        assertEquals(listOf(ODBL_URL), licenceLinks.map { it.url })
        (sourceLinks + licenceLinks).forEach { link ->
            opened.clear()
            link.listener?.onClick(link.annotation)
            assertEquals(listOf(link.url), opened)
        }
    }

    private data class TestLink(val annotation: LinkAnnotation.Url, val url: String, val first: Int, val second: Int,
        val listener: LinkInteractionListener?)

    private fun links(node: SemanticsNode): List<TestLink> {
        val annotated = node.config[SemanticsProperties.Text].first()
        return annotated.getLinkAnnotations(0, annotated.length).map { range ->
            val annotation = range.item as LinkAnnotation.Url
            TestLink(annotation, annotation.url, range.start, range.end, annotation.linkInteractionListener)
        }
    }

    @Test fun sourceAndLicenceTextLinkEveryNameInTheRightPlace() {
        assertEquals(listOf("AniSkip", "Anime Skip", "TheIntroDB"), skipTimeSources.map { it.name })
        val text = skipTimeSourceText { }
        assertEquals("Skip times from AniSkip, Anime Skip and TheIntroDB.", text.text)
        assertEquals(text.text, skipTimeSourceLine())
        val sourceLinks = text.getLinkAnnotations(0, text.length).map { it.item as LinkAnnotation.Url }
        assertEquals(skipTimeSources.map { it.url }, sourceLinks.map { it.url })
        val licence = skipTimeSourceLicenceText { }
        assertEquals("AniSkip data is available under the ODbL 1.0.", licence.text)
        assertEquals(licence.text, SKIP_TIME_SOURCE_LICENCE)
        assertEquals(listOf(ODBL_URL), licence.getLinkAnnotations(0, licence.length).map { (it.item as LinkAnnotation.Url).url })
    }

    @Test fun captureAboutWhenRequested() {
        val dir = System.getenv("VIPTV_SKIP_SOURCES_CAPTURE_DIR")?.let(::File) ?: return
        for (layout in listOf(layouts[0], layouts[1], layouts[6], layouts[7])) {
            aboutScene(layout).use { scene ->
                scene.render()
                if (layout.television) assertTrue(scene.focus("Open-source licences"), "${layout.name}: focused the last About row")
                else scene.scrollToEnd()
                scene.capture(File(dir, "about_${layout.name}.png"))
            }
        }
    }
}
