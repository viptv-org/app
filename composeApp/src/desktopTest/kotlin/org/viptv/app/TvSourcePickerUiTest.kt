@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.pow
import kotlin.test.*
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.Rule
import org.viptv.app.connection.SourceGroups
import org.viptv.app.features.details.TvDetailExtras
import org.viptv.app.features.details.TvDetailHero
import org.viptv.app.features.details.heroPlayLabel
import org.viptv.app.features.details.remainingMinutesLabel
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourcesScreen
import org.viptv.app.features.sources.addonText
import org.viptv.app.features.sources.qualityLabel
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation

class TvSourcePickerUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun everyRowElementIsReadableOnItsRowFocusedOrNot() = TV_TEXT_SCALES.forEach { textScale ->
        picker(textScale) { scene, rows ->
            listOf(0L, 2_400L, 5_000L, 9_000L).forEach { millis ->
                val image = scene.at(millis)
                rows().filter { it.clearOfListEndFade() }.forEach { row ->
                    val fill = row.fill(image)
                    texts(row).forEach { text ->
                        val ink = text.region(image)
                        assertTrue(ink.contrast() >= 4.5, "text scale $textScale at ${millis}ms: \"${text.label()}\" reads at ${"%.2f".format(ink.contrast())}:1 on a row filled ${fill.hex()}")
                    }
                }
                image.close()
            }
        }
    }

    @Test fun noRowContentIsClippedAtAnyTvTextScale() = TV_TEXT_SCALES.forEach { textScale ->
        picker(textScale) { scene, rows ->
            scene.at(9_000L).close()
            val shown = rows().filter { it.fullyShown() }
            assertTrue(shown.size >= 3, "text scale $textScale: at least three whole rows fit on screen, got ${shown.size}")
            shown.forEach { row ->
                texts(row).filterNot { it.scrollingWindow(row) || it.config.contains(SemanticsProperties.Heading) }.forEach { text ->
                    val layout = text.layout()
                    assertTrue(layout.fitsWidth(), "text scale $textScale: \"${text.label()}\" overflows its width")
                    assertTrue(layout.size.height >= layout.multiParagraph.height - 1f, "text scale $textScale: \"${text.label()}\" is cut vertically (${layout.size.height} of ${layout.multiParagraph.height})")
                    assertTrue(text.boundsInRoot.height >= text.size.height - 1f, "text scale $textScale: \"${text.label()}\" is clipped by its container")
                    assertTrue(text.boundsInRoot.bottom <= row.boundsInRoot.bottom + 0.5f, "text scale $textScale: \"${text.label()}\" spills below its row")
                }
            }
        }
    }

    @Test fun focusedRowScrollsItsReleaseTextWithoutEmptyLines() = TV_TEXT_SCALES.forEach { textScale ->
        picker(textScale) { scene, rows ->
            var scrolled = 0f
            (0L..12_000L step 250L).forEach { millis ->
                scene.at(millis).close()
                val row = rows().first()
                val window = texts(row).singleOrNull { it.scrollingWindow(row) } ?: fail("no release text window in ${texts(row).map { it.label() }} focused=${row.focusedRow()}")
                val layout = window.layout()
                val visibleTop = window.boundsInRoot.top - window.positionInRoot.y
                val lastLineBottom = layout.getLineBottom(layout.lineCount - 1)
                scrolled = maxOf(scrolled, visibleTop)
                assertTrue(lastLineBottom >= visibleTop + window.boundsInRoot.height - 1f,
                    "text scale $textScale at ${millis}ms: the window scrolled past the last line, leaving ${visibleTop + window.boundsInRoot.height - lastLineBottom}px empty")
            }
            assertTrue(scrolled > 0f, "text scale $textScale: the focused row never scrolled its long release text")
        }
    }

    @Test fun resumeActionKeepsItsLabelAndRemainingTimeOnOneLine() = TV_TEXT_SCALES.forEach { textScale ->
        val episode = resumeEpisode()
        val extras = TvDetailExtras(resume = episode, resumeLabel = heroPlayLabel(episode), remaining = remainingMinutesLabel(episode))
        val scene = ImageComposeScene(1920, 1080, Density(2f)) {
            tv(textScale) { Box(Modifier.width(960.dp)) {
                TvDetailHero(seriesCard(), extras, 0.5f, play = {}, save = {}, trailer = {}, restart = {},
                    first = FocusRequester(), down = null, requestInitialFocus = false)
            } }
        }
        try {
            scene.at(1_000L).close()
            capture(scene, "hero-resume-text-${textScale}")
            listOf(extras.resumeLabel!!, extras.remaining!!).forEach { label ->
                val node = nodes(scene).single { it.label() == label }
                assertEquals(1, node.layout().lineCount, "text scale $textScale: \"$label\" wraps")
                assertTrue(node.layout().fitsWidth(), "text scale $textScale: \"$label\" is cut")
            }
        } finally { scene.close() }
    }

    @Test fun headerNeverBreaksAddOnsInsideTheWord() = TV_TEXT_SCALES.forEach { textScale ->
        picker(textScale) { scene, _ ->
            val header = nodes(scene).first { node ->
                val label = node.label()
                "sources from" in label && "add" in label && "ons" in label
            }
            val layout = header.layout()
            val content = layout.layoutInput.text.text
            val start = content.indexOf("add", content.indexOf("from"))
            val end = content.indexOf("ons", start) + "ons".length
            assertEquals(layout.getLineForOffset(start), layout.getLineForOffset(end - 1),
                "text scale $textScale: add-ons breaks across lines in \"$content\"")
        }
    }

    @Test fun tvSourceRowTakesEveryColorFromItsRowInk() {
        val row = File("src/commonMain/kotlin/org/viptv/app/features/sources/TvSourceRow.kt").readText()
        assertFalse("Palette." in row || "Color(" in row, "TvSourceRow colors its content only through tvRowInk, so focus restyles every element")
    }

    private fun picker(textScale: Float, check: (ImageComposeScene, () -> List<SemanticsNode>) -> Unit) {
        val sources = fixture()
        val scene = ImageComposeScene(1920, 1080, Density(2f)) {
            tv(textScale) {
                TvSourcesScreen(spiceAndWolf(), sources, busy = false, error = null, choose = {}, back = {},
                    info = sources.associate { it.id to TvSourceInfo(it.qualityLabel()) },
                    groups = SourceGroups.of(sources.take(3).map { it.id }, sources.first().id))
            }
        }
        try {
            scene.renderUntil(what = "a focused source row") { rows(scene).firstOrNull()?.focusedRow() == true }
            capture(scene, "picker-text-$textScale")
            check(scene) { rows(scene) }
        } finally { scene.close() }
    }

    @Composable private fun tv(textScale: Float, content: @Composable () -> Unit) =
        CompositionLocalProvider(LocalTvTextScale provides textScale) {
            ViptvTheme(television = true) { Surface(Modifier.fillMaxSize(), color = Palette.background) { content() } }
        }

    private fun ImageComposeScene.at(millis: Long): Image = render((1_000L + millis) * 1_000_000L)

    private fun rows(scene: ImageComposeScene): List<SemanticsNode> =
        nodes(scene).filter { node -> node.config.contains(SemanticsProperties.Focused) && flatten(node).any { it.config.contains(SemanticsActions.OnClick) } && flatten(node).any { it.label() == "Torrentio" || it.label() == "Comet" || it.label() == "MediaFusion" } }
            .sortedBy { it.boundsInRoot.top }

    private fun SemanticsNode.focusedRow() = config.getOrNull(SemanticsProperties.Focused) == true

    private fun SemanticsNode.fullyShown() = boundsInRoot.height >= size.height - 0.5f && boundsInRoot.bottom <= 1080f

    private fun SemanticsNode.clearOfListEndFade() = fullyShown() && boundsInRoot.bottom <= 1080f - LIST_END_FADE_PX

    private fun texts(row: SemanticsNode): List<SemanticsNode> = flatten(row).drop(1)
        .filter { it.config.contains(SemanticsProperties.Text) && it.label().isNotBlank() && it.boundsInRoot.height > 0f }

    private fun SemanticsNode.scrollingWindow(row: SemanticsNode) = row.focusedRow() && fixture().any { it.addonText() == label() }

    private fun SemanticsNode.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    private fun TextLayoutResult.fitsWidth() = (0 until lineCount).all { getLineRight(it) <= size.width + 1f }

    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private class Pixels(val argb: IntArray) {
        fun contrast(): Double {
            val lums = argb.map(::luminance)
            val low = lums.min(); val high = lums.max()
            return (high + 0.05) / (low + 0.05)
        }
    }

    private fun SemanticsNode.region(image: Image): Pixels = image.pixels(boundsInRoot)

    private fun SemanticsNode.fill(image: Image): Int {
        val bitmap = Bitmap.makeFromImage(image)
        return bitmap.getColor(boundsInRoot.left.toInt() + 8, boundsInRoot.bottom.toInt() - 8).also { bitmap.close() }
    }

    private fun Image.pixels(bounds: Rect): Pixels {
        val bitmap = Bitmap.makeFromImage(this)
        val left = bounds.left.toInt().coerceIn(0, width - 1); val right = bounds.right.toInt().coerceIn(left + 1, width)
        val top = bounds.top.toInt().coerceIn(0, height - 1); val bottom = bounds.bottom.toInt().coerceIn(top + 1, height)
        val out = IntArray((right - left) * (bottom - top))
        var i = 0
        for (y in top until bottom) for (x in left until right) out[i++] = bitmap.getColor(x, y)
        bitmap.close()
        return Pixels(out)
    }

    private fun Int.hex() = "#%06X".format(this and 0xFFFFFF)

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun capture(scene: ImageComposeScene, variant: String) {
        val dir = System.getenv("VIPTV_TV_SOURCES_CAPTURE_DIR") ?: return
        File(dir).mkdirs()
        scene.at(9_000L).use { image -> image.encodeToData()!!.use { File(dir, "$variant.png").writeBytes(it.bytes) } }
    }

    private fun spiceAndWolf() = Card(MediaIdentity("tt-sw", "series", emptyList()), provider_id = "cinemeta",
        title = "Spice and Wolf: Merchant Meets the Wise Wolf", badges = emptyList())

    private fun seriesCard() = spiceAndWolf().copy(description = "Merchant Kraft Lawrence discovers a wolf deity named Holo sleeping in his cart. She offers to lend her wisdom to boost his profits if he takes her on his travels.",
        metadata = CardMetadata(year = 2024, runtime_minutes = 24, genres = listOf("Animation", "Adventure", "Drama"), rating = 7.4))

    private fun resumeEpisode() = Card(MediaIdentity("tt-sw", "series", emptyList(), episode = EpisodeCoordinates("aired", season = 1, episode = 14)),
        provider_id = "cinemeta", title = "Episode 14", badges = emptyList(), progress = 0.02,
        metadata = CardMetadata(runtime_minutes = 24), parent_identity = MediaIdentity("tt-sw", "series", emptyList()))

    private fun fixture(): List<SourceCandidate> = listOf(
        source("s1", "[TB+] Torrentio\n1080p", "[SubsPlease] Spice and Wolf - Merchant Meets the Wise Wolf - 14 (1080p) [F00DCAFE].mkv Ookami to Koushinryou MERCHANT MEETS THE WISE WOLF S01E14 BD 1080p x265 HEVC OPUS AAC Dual Audio\n👤 42 💾 2.3 GB ⚙️ Site",
            audio = listOf("dubbed", "dual")),
        source("s2", "[TB+] Torrentio\n1080p", "[neoDESU] Spice and Wolf: Merchant Meets the Wise Wolf (2024) [Season 1] [BD 1080p x265 HEVC OPUS AAC] [Dual Audio] Ookami to Koushinryou\n👤 18 💾 226.95 MB ⚙️ Site",
            audio = listOf("dubbed", "dual")),
        source("s3", "[TB+] Torrentio\n1080p", "[LostYears] Spice and Wolf - Merchant Meets the Wise Wolf - S01E14 (WEB 1080p x265 10-bit AAC E-AC-3) [Dual Audio] | (Ookami to Koushinryou)\n👤 9 💾 1.35 GB ⚙️ Site",
            audio = listOf("dubbed", "dual"), hdr = true),
        source("s4", "[TB download] Torrentio\n2160p", "Spice.and.Wolf.Merchant.Meets.the.Wise.Wolf.S01E14.2160p.CR.WEB-DL.REMUX.DV.HDR\n👤 3 💾 4.1 GB ⚙️ Site",
            release = "remux", hdr = true, dv = true, delivery = "torrent"),
        source("s5", "Comet\n720p", "Spice and Wolf S01E14 720p", subbed = true),
        source("s6", "MediaFusion", "Spice and Wolf S01E14 CAM\n💾 700 MB", release = "cam"),
    )

    private fun source(id: String, label: String, detail: String, audio: List<String> = emptyList(), release: String? = null,
        hdr: Boolean = false, dv: Boolean = false, subbed: Boolean = false, delivery: String = "direct") =
        SourceCandidate(id, "addon:${id}", label, detail = detail, quality_height = if ("2160" in label) 2160 else if ("720" in label) 720 else 1080,
            audio_flags = audio, release_type = release, subbed = subbed, delivery = delivery,
            dynamic_range = listOfNotNull("hdr".takeIf { hdr }, "dv".takeIf { dv }),
            presentation = SourcePresentation(provider_name = label.substringBefore('\n').substringAfter("] "), quality = null))

    private companion object {
        val TV_TEXT_SCALES = listOf(1f, 1.3f)
        const val LIST_END_FADE_PX = 120f

        fun luminance(argb: Int): Double {
            fun channel(shift: Int): Double {
                val c = ((argb shr shift) and 0xFF) / 255.0
                return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
    }
}
