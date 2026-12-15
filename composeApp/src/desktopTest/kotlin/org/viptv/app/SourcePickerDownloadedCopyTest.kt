package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.File
import org.junit.Rule
import org.viptv.app.FakeDownloads.Companion.GIB
import org.viptv.app.FakeDownloads.Companion.episode
import org.viptv.app.FakeDownloads.Companion.item
import org.viptv.app.connection.SourceGroups
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.player.PlayerSourcePicker
import org.viptv.app.features.sources.*
import org.viptv.app.state.ApplicationState
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class SourcePickerDownloadedCopyTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Layout(val name: String, val width: Int, val height: Int, val density: Float, val television: Boolean = false,
        val tablet: Boolean = false, val player: Boolean = false)

    private val layouts = listOf(
        Layout("phone", 390, 844, 1f),
        Layout("tablet", 1024, 768, 1f, tablet = true),
        Layout("desktop", 1280, 800, 1f),
        Layout("desktop-wide", 1440, 900, 1f),
        Layout("television", 1920, 1080, 2f, television = true),
        Layout("player-phone", 390, 844, 1f, player = true),
        Layout("player-tablet", 1024, 768, 1f, tablet = true, player = true),
        Layout("player-television", 1920, 1080, 2f, television = true, player = true),
    )

    private val card = episode(1, 3)
    private val sources = listOf(source("s1", "Torrentio"), source("s2", "Comet"), source("s3", "MediaFusion"), source("s4", "Jackettio"))
    private val saved = item(card, DownloadState.Completed, done = 2 * GIB)
    private val groups = SourceGroups(bestMatches = listOf("s1", "s2"), bestMatchId = "s1")

    @Test fun everyPickerLayoutPinsTheDownloadedCopyUnderDownloadedAndLabelsItOnThisDevice() = layouts.forEach { layout ->
        val scene = render(layout)
        try {
            val shown = texts(scene)
            val pinned = shown.indexOf(DOWNLOADED_HEADER.uppercase())
            val best = shown.indexOf(BEST_MATCHES_HEADER.uppercase())
            assertTrue(pinned >= 0 && pinned < best, "${layout.name}: Downloaded is pinned above Best matches: $shown")
            assertTrue(shown.indexOf("MediaFusion") in pinned until best, "${layout.name}: the downloaded copy is the pinned row: $shown")
            assertTrue(DOWNLOADED_BADGE in shown, "${layout.name}: the pinned row carries the Downloaded badge: $shown")
            assertTrue("On this device · 2.0 GB" in shown, "${layout.name}: the pinned row reads On this device: $shown")
            if (layout.television) {
                val focused = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.flatMap { strings(it) }
                assertTrue("MediaFusion" in focused, "${layout.name}: focus starts on the downloaded copy that is about to play: $focused")
            }
        } finally { scene.close() }
    }

    @Test fun everyPickerCallSiteSaysWhichDownloadsItPins() {
        val root = File("src/commonMain/kotlin")
        val calls = root.walkTopDown().filter { it.extension == "kt" && "/preview/" !in it.path }.flatMap { file ->
            val text = file.readText()
            Regex("""(?<![\w.])(Tv)?SourcesScreen\(""").findAll(text)
                .filterNot { "fun " in text.substring(text.lastIndexOf('\n', it.range.first) + 1, it.range.first) }
                .map { file.name to argumentsOf(text, it.range.last) }
        }.toList()
        assertTrue(calls.size >= 4, "found the picker call sites: ${calls.map { it.first }}")
        calls.forEach { (file, args) -> assertTrue("downloadedSources =" in args, "$file opens a source picker without downloadedSources") }
    }

    private fun argumentsOf(text: String, open: Int): String {
        var depth = 0
        for (index in open until text.length) {
            when (text[index]) { '(' -> depth++; ')' -> if (--depth == 0) return text.substring(open, index + 1) }
        }
        fail("unbalanced call at $open")
    }

    private fun render(layout: Layout): ImageComposeScene {
        val scene = ImageComposeScene(layout.width, layout.height, Density(layout.density)) {
            ViptvTheme(television = layout.television) {
                Box(Modifier.fillMaxSize().background(Palette.background)) { picker(layout) }
            }
        }
        scene.renderUntil(what = "${layout.name}: the pinned row") {
            texts(scene).contains("Jackettio") && (!layout.television ||
                nodes(scene).any { it.config.getOrNull(SemanticsProperties.Focused) == true && "MediaFusion" in strings(it) })
        }
        repeat(30) { scene.render(it * 16_666_667L).close() }
        return scene
    }

    @Composable private fun picker(layout: Layout) {
        if (layout.player) PlayerSourcePicker(ApplicationState(sourceTitle = card, sources = sources, sourceGroups = groups,
            downloadedSources = mapOf("s3" to saved.id), downloads = listOf(saved)), layout.television, layout.tablet, browser = false,
            choose = {}, close = {}, retry = {})
        else SourcesScreen(card, sources, false, null, {}, {}, television = layout.television, tablet = layout.tablet, groups = groups,
            downloadedSources = mapOf("s3" to saved))
    }

    private fun source(id: String, provider: String) = SourceCandidate(id, "addon:${provider.lowercase()}", "$provider 1080p",
        "Severance.S01E03.1080p.WEB-DL-$provider", quality_height = 1080,
        presentation = SourcePresentation(provider_name = provider, size_bytes = 2 * GIB))

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun strings(node: SemanticsNode): List<String> = flatten(node).flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
    private fun texts(scene: ImageComposeScene) = nodes(scene).flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
}
