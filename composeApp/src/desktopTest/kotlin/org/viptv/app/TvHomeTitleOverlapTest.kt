@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, coil3.annotation.DelicateCoilApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import kotlinx.coroutines.Dispatchers
import okio.Buffer
import org.jetbrains.skia.Color
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.Surface
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.OfflineStatus
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.components.TITLE_LOGO_TAG
import org.viptv.app.components.TvOfflineBanner
import org.viptv.app.connection.Profile
import org.viptv.app.features.home.TvBrowseSummary
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.FailureKind
import org.viptv.app.state.MutationPhase
import org.viptv.app.state.OfflineCause
import org.viptv.app.state.PendingMutation
import org.viptv.app.state.PendingMutations
import org.viptv.app.state.WriteFailure
import org.viptv.app.state.saveTarget
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.HomeRow
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.RowState
import org.viptv.engine.wire.Scope
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

data class TitleOverlapCase(val banner: Boolean, val failure: Boolean, val description: Boolean, val textScale: Float) {
    override fun toString() = listOf(
        if (banner) "banner" else "no-banner",
        if (failure) "failure" else "no-failure",
        if (description) "description" else "no-description",
        "text-$textScale",
    ).joinToString(" ")
}

private data class TextStyleMeasure(val fontSize: Float, val lineHeight: Float, val height: Int)

private data class TitleBaseline(val title: TextStyleMeasure, val metadata: Map<String, TextStyleMeasure>)

private const val SUMMARY_TAG = "tv-browse-summary"

@TestTimeout(600)
@RunWith(CaseRunner::class)
class TvHomeTitleOverlapTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val cases = buildList {
        for (banner in listOf(false, true)) for (failure in listOf(false, true)) for (description in listOf(false, true))
            for (textScale in listOf(1f, 1.3f, 2f)) add(TitleOverlapCase(banner, failure, description, textScale))
    }

    private val descriptionText = "Two old friends return to the coast and find the harbour they left is not the one they remember, and the ferry home stopped running years ago."
    private val titleText = "Harbor Lights 1"
    private val metadataTexts = setOf("2024", "·", "1h 44m", "Drama")

    private fun card(id: String, title: String, description: String?, logo: String? = null) = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "fixture",
        title = title, badges = emptyList(), description = description, logo = logo,
        metadata = CardMetadata(year = 2024, runtime_minutes = 104, genres = listOf("Drama")))

    private fun snapshot(description: String?, title: String = titleText, logo: String? = null): Pair<HomeSnapshot, Card> {
        val first = card("p1", title, description, logo)
        val row = HomeRow(id = "popular", title = "Popular", provider_id = "fixture", state = RowState.READY,
            cards = listOf(first) + listOf(2, 3, 4).map { card("p$it", "Harbor Lights $it", description) })
        return HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = first, featured = listOf(first), rows = listOf(row), complete = true) to first
    }

    private fun failures(first: Card, failed: Boolean) = if (!failed) PendingMutations() else PendingMutations(mapOf(
        saveTarget(first) to PendingMutation(MutationPhase.Failed,
            WriteFailure("Could not reach your server. Check the connection and try again.", FailureKind.NoAnswer))))

    private fun scene(surface: TestSurface, snapshot: HomeSnapshot, showBanner: () -> Boolean, mutations: PendingMutations,
        summaryCards: Map<String, Card> = emptyMap()) =
        surface.scene(deterministicImages) { surface.Themed {
            CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(mutations)) {
                Column(Modifier.fillMaxSize()) {
                    if (showBanner()) TvOfflineBanner(OfflineStatus(OfflineCause.ServerUnreachable, retry = {}), null)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        TvHomeScreen(snapshot, open = {}, play = {}, retry = {}, navigate = {}, profile = Profile("12", "Parent", null), busy = false,
                            summaryCards = summaryCards)
                    }
                }
            }
        } }

    private fun surface(textScale: Float) = TestSurface("tv-$textScale", 960, 540, 2f, FormFactor.Television, tvTextScale = textScale)

    private fun ImageComposeScene.summaryScene(surface: TestSurface, card: Card, maxBottom: Dp) =
        surface.scene(deterministicImages) { surface.Themed {
            Box(Modifier.fillMaxSize()) { TvBrowseSummary(card, 0.5f, maxBottom) }
        } }

    private fun ImageComposeScene.nodes(): List<SemanticsNode> = semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }

    private fun ImageComposeScene.unmerged(): List<SemanticsNode> = semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }

    private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() +
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun SemanticsNode.inside(ancestor: SemanticsNode): Boolean =
        generateSequence(parent) { it.parent }.any { it.id == ancestor.id }

    private fun ImageComposeScene.block(): SemanticsNode? = unmerged().firstOrNull {
        it.config.getOrNull(SemanticsProperties.TestTag) == SUMMARY_TAG && it.layoutInfo.isPlaced
    }

    private fun ImageComposeScene.blockNodes(): List<SemanticsNode> {
        val block = block() ?: return emptyList()
        return unmerged().filter { it.id != block.id && it.inside(block) && it.layoutInfo.isPlaced }
    }

    private fun ImageComposeScene.titleTextNode(title: String = titleText): SemanticsNode? =
        blockNodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == title } == true }

    private fun ImageComposeScene.metadataNodes(): List<SemanticsNode> =
        blockNodes().filter { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text in metadataTexts } == true }

    private fun ImageComposeScene.descriptionNode(): SemanticsNode? =
        blockNodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == descriptionText } == true }

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val action = config.getOrNull(SemanticsActions.GetTextLayoutResult) ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action.action?.invoke(results)
        return results.firstOrNull()
    }

    private fun SemanticsNode.measure(): TextStyleMeasure? {
        val layout = layout() ?: return null
        val input = layout.layoutInput
        return TextStyleMeasure(with(input.density) { input.style.fontSize.toPx() },
            with(input.density) { input.style.lineHeight.toPx() }, size.height)
    }

    private fun ImageComposeScene.baseline(titleName: String = titleText): TitleBaseline {
        val title = assertNotNull(titleTextNode(titleName)?.measure(), "the normal layout draws the title")
        val metadata = metadataNodes().mapNotNull { node ->
            val text = node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text ?: return@mapNotNull null
            text to assertNotNull(node.measure(), "the normal layout draws '$text'")
        }.toMap()
        return TitleBaseline(title, metadata)
    }

    private fun ImageComposeScene.renderFrames(from: Long, count: Int): Long {
        var frame = from
        repeat(count) { renderFrame((frame++) * FRAME_NANOS) }
        return frame
    }

    private fun ImageComposeScene.focusFirstCard(from: Long, title: String = titleText): Long {
        val shown = renderUntil(from = from, what = "the first row's first card") {
            nodes().any { node -> texts(node).any { it.contains(title) } && node.config.contains(SemanticsActions.RequestFocus) }
        }
        val ready = renderUntil(from = shown, what = "the page's initial focus") {
            nodes().any { it.config.getOrNull(SemanticsProperties.Focused) == true }
        }
        val first = nodes().first { node -> texts(node).any { it.contains(title) } && node.config.contains(SemanticsActions.RequestFocus) }
        assertTrue(first.config[SemanticsActions.RequestFocus].action?.invoke() == true, "$title takes focus")
        val browsing = renderUntil(from = ready, what = "the first card focused while browsing") {
            nodes().any { node -> node.config.getOrNull(SemanticsProperties.Focused) == true && texts(node).any { it.contains(title) } } &&
                nodes().any { node -> texts(node).any { it == "Popular" } }
        }
        return renderFrames(browsing, 60)
    }

    private fun ImageComposeScene.heading(): SemanticsNode =
        nodes().first { node -> texts(node).any { it == "Popular" } }

    private fun checkTitleBlockDoesNotCoverFirstRow(scene: ImageComposeScene, label: String) {
        val heading = scene.heading().boundsInRoot
        val block = assertNotNull(scene.block(), "$label: the title block is drawn")
        assertTrue(block.boundsInRoot.bottom <= heading.top + .5f,
            "$label: the title block ends at ${block.boundsInRoot.bottom} over the first row heading at ${heading.top}")
        for (node in scene.blockNodes()) {
            val bounds = node.boundsInRoot
            assertTrue(bounds.bottom <= heading.top + .5f,
                "$label: '${texts(node).joinToString(" ").ifBlank { "title logo" }}' ends at ${bounds.bottom} over the first row heading at ${heading.top}")
        }
    }

    private fun checkNothingIsCutByBlock(scene: ImageComposeScene, label: String) {
        val block = assertNotNull(scene.block(), "$label: the title block is drawn").boundsInRoot
        val drawn = scene.blockNodes().filter { node ->
            node.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG ||
                node.config.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true
        }
        for (node in drawn) {
            val bounds = node.boundsInRoot
            val what = texts(node).joinToString(" ").ifBlank { "title logo" }
            assertTrue(bounds.top >= block.top - .5f && bounds.left >= block.left - .5f &&
                bounds.right <= block.right + .5f && bounds.bottom <= block.bottom + .5f,
                "$label: '$what' at $bounds is outside the block at $block")
            assertTrue(bounds.height >= node.size.height - .5f && bounds.width >= node.size.width - .5f,
                "$label: '$what' at $bounds is clipped from its ${node.size}")
            val layout = node.layout()
            if (layout != null) assertTrue(layout.multiParagraph.height <= layout.size.height + .5f,
                "$label: '$what' lays out ${layout.multiParagraph.height} in ${layout.size.height}")
        }
    }

    private fun checkSameTextSize(scene: ImageComposeScene, baseline: TitleBaseline, label: String, title: String = titleText) {
        scene.titleTextNode(title)?.let { node ->
            val measure = assertNotNull(node.measure(), "$label: the title has a text layout")
            assertEquals(baseline.title, measure, "$label: the title text size matches the normal layout")
        }
        for (node in scene.metadataNodes()) {
            val text = node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text ?: continue
            val expected = baseline.metadata[text] ?: continue
            assertEquals(expected, assertNotNull(node.measure(), "$label: '$text' has a text layout"),
                "$label: the metadata text size matches the normal layout")
        }
    }

    private fun ImageComposeScene.stage(surface: TestSurface): String {
        val block = block() ?: return "none"
        val title = titleTextNode() ?: blockNodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG }
        val meta = metadataNodes().isNotEmpty()
        val scale = surface.widthDp / 1920f
        return when {
            title == null && !meta -> "d"
            title != null && !meta -> "c"
            title != null && meta -> {
                val fullBottom = block.boundsInRoot.top + (96f + 120f) * scale * surface.density
                if (abs(title.boundsInRoot.bottom - fullBottom) <= .5f) "full" else "b"
            }
            else -> "none"
        }
    }

    private fun capture(scene: ImageComposeScene, case: TitleOverlapCase, dir: String, frame: Long, stage: String) {
        val suffix = listOf(
            if (case.banner) "banner" else "online",
            if (case.failure) "failure" else "ok",
            if (case.description) "description" else "plain",
            "text-${case.textScale}",
        ).joinToString("-")
        File(dir).mkdirs()
        scene.render(frame * FRAME_NANOS).use { image ->
            image.encodeToData()!!.use { File(dir, "$suffix.png").writeBytes(it.bytes) }
        }
        File(dir, "stages.txt").appendText("$case -> $stage\n")
    }

    @Test @Each("cases") fun theTitleBlockNeverCoversTheFirstRowHeading(case: TitleOverlapCase) {
        val surface = surface(case.textScale)
        val description = if (case.description) descriptionText else null
        val (snapshot, first) = snapshot(description)
        val scene = scene(surface, snapshot, { case.banner }, failures(first, case.failure))
        try {
            var frame = scene.focusFirstCard(0)
            System.getenv("VIPTV_TITLE_OVERLAP_CAPTURE")?.let { dir ->
                frame = scene.renderFrames(frame, 1)
                capture(scene, case, dir, frame, scene.stage(surface))
            }
            checkTitleBlockDoesNotCoverFirstRow(scene, case.toString())
            checkNothingIsCutByBlock(scene, case.toString())
            val baselineScene = scene(surface, snapshot, { false }, failures(first, false))
            val baseline = try {
                baselineScene.focusFirstCard(0)
                baselineScene.baseline()
            } finally { baselineScene.close() }
            checkSameTextSize(scene, baseline, case.toString())
        } finally { scene.close() }
    }

    @Test fun aTwoLineTitleKeepsItsSizeAndStaysInsideTheBlock() {
        val title = "The Remarkably Long Night of the Very Last Train Out of Town"
        for (case in listOf(TitleOverlapCase(false, false, true, 1f), TitleOverlapCase(true, true, true, 1f),
            TitleOverlapCase(false, false, true, 1.3f), TitleOverlapCase(false, false, true, 2f))) {
            val surface = surface(case.textScale)
            val (snapshot, first) = snapshot(descriptionText, title = title)
            val scene = scene(surface, snapshot, { case.banner }, failures(first, case.failure))
            try {
                scene.focusFirstCard(0, title)
                val lines = assertNotNull(scene.titleTextNode(title)?.layout()?.lineCount, "two-line $case: the title is drawn")
                assertEquals(2, lines, "two-line $case: the title wraps to two lines")
                checkTitleBlockDoesNotCoverFirstRow(scene, "two-line $case")
                checkNothingIsCutByBlock(scene, "two-line $case")
                val baselineScene = scene(surface, snapshot, { false }, failures(first, false))
                val baseline = try {
                    baselineScene.focusFirstCard(0, title)
                    baselineScene.baseline(title)
                } finally { baselineScene.close() }
                checkSameTextSize(scene, baseline, "two-line $case", title)
            } finally { scene.close() }
        }
    }

    @Test fun aLogoStaysInsideTheBlock() {
        val url = "https://fixture.test/title-logo.png"
        val surface = surface(1f)
        val (snapshot, first) = snapshot(descriptionText)
        val summaryCards = mapOf(first.identity.id to first.copy(logo = url))
        val scene = scene(surface, snapshot, { true }, failures(first, true), summaryCards)
        try {
            var frame = scene.focusFirstCard(0)
            frame = scene.renderFrames(frame, 30)
            val logo = assertNotNull(scene.blockNodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG },
                "the title logo is drawn inside the block")
            assertTrue(logo.boundsInRoot.bottom <= scene.heading().boundsInRoot.top + .5f, "the title logo stays above the first row")
            checkTitleBlockDoesNotCoverFirstRow(scene, "logo banner failure")
            checkNothingIsCutByBlock(scene, "logo banner failure")
        } finally { scene.close() }
    }

    @Test fun theTitleLogoStartsOneImageRequest() {
        val url = "https://fixture.test/title-logo.png"
        val surface = surface(1f)
        val (_, first) = snapshot(descriptionText)
        val card = first.copy(logo = url)
        withCountingLoader(url) { requests ->
            val scene = summaryScene(surface, card, 400.dp)
            try {
                val shown = scene.renderUntil(what = "the title logo") {
                    scene.unmerged().any { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG }
                }
                scene.renderFrames(shown, 30)
                assertEquals(1, requests(), "the title logo starts one image request")
            } finally { scene.close() }
        }
    }

    @Test fun theTitleIsComposedOncePerCard() {
        val surface = surface(1f)
        val (_, first) = snapshot(descriptionText)
        val scene = summaryScene(surface, first, 400.dp)
        try {
            scene.renderFrames(0, 10)
            val titles = scene.unmerged().filter { it.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG }
            assertEquals(1, titles.size, "the browse summary composes the title once per card")
        } finally { scene.close() }
    }

    private fun logoPng(): ByteArray {
        val surface = Surface.makeRasterN32Premul(600, 200)
        return surface.use { raster ->
            raster.canvas.clear(0)
            raster.canvas.drawRect(SkiaRect(40f, 40f, 560f, 160f), Paint().apply { color = Color.makeRGB(255, 0, 255) })
            raster.makeImageSnapshot().use { it.encodeToData()!!.bytes }
        }
    }

    private fun withCountingLoader(url: String, block: (() -> Int) -> Unit) {
        val context = PlatformContext.INSTANCE
        val previous = SingletonImageLoader.get(context)
        val count = AtomicInteger()
        val bytes = logoPng()
        val loader = ImageLoader.Builder(context)
            .coroutineContext(Dispatchers.Unconfined)
            .fetcherCoroutineContext(Dispatchers.Unconfined)
            .decoderCoroutineContext(Dispatchers.Unconfined)
            .memoryCache(null)
            .components { add(Fetcher.Factory<coil3.Uri> { data, options, _ ->
                Fetcher {
                    if (data.toString() == url) count.incrementAndGet()
                    SourceFetchResult(ImageSource(Buffer().write(bytes), options.fileSystem), "image/png", DataSource.NETWORK)
                }
            }) }
            .build()
        SingletonImageLoader.setUnsafe(loader)
        try { block { count.get() } } finally {
            loader.shutdown()
            SingletonImageLoader.setUnsafe(previous)
        }
    }

    @Test fun theRowAndTheRemoteStayStillWhenTheBannerComesAndGoes() {
        val surface = surface(1.3f)
        val (snapshot, first) = snapshot(descriptionText)
        var banner by mutableStateOf(false)
        val scene = scene(surface, snapshot, { banner }, failures(first, true))
        try {
            var frame = scene.focusFirstCard(0)
            fun settled(bounds: () -> Rect, key: () -> Any): Rect {
                var last = bounds()
                var lastKey = key()
                repeat(40) {
                    frame = scene.renderFrames(frame, 1)
                    val now = bounds()
                    val nowKey = key()
                    if (abs(now.top - last.top) <= .5f && abs(now.left - last.left) <= .5f && nowKey == lastKey) return now
                    last = now
                    lastKey = nowKey
                }
                return last
            }
            val headingBefore = settled({ scene.heading().boundsInRoot }, { scene.heading().id })
            val focusedBefore = settled({ scene.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.boundsInRoot },
                { scene.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.id })
            banner = true
            frame = scene.renderFrames(frame, 2)
            val headingUp = settled({ scene.heading().boundsInRoot }, { scene.heading().id })
            val focusedUp = settled({ scene.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.boundsInRoot },
                { scene.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.id })
            assertTrue(abs(headingUp.top - headingBefore.top) <= 1f, "the row jumps when the banner comes: ${headingBefore.top} to ${headingUp.top}")
            assertTrue(abs(focusedUp.top - focusedBefore.top) <= 1f && abs(focusedUp.left - focusedBefore.left) <= 1f,
                "the remote moves when the banner comes: $focusedBefore to $focusedUp")
            checkTitleBlockDoesNotCoverFirstRow(scene, "banner up")
            checkNothingIsCutByBlock(scene, "banner up")
            banner = false
            frame = scene.renderFrames(frame, 2)
            val headingGone = settled({ scene.heading().boundsInRoot }, { scene.heading().id })
            val focusedGone = settled({ scene.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.boundsInRoot },
                { scene.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.id })
            assertTrue(abs(headingGone.top - headingBefore.top) <= 1f, "the row jumps when the banner goes: ${headingBefore.top} to ${headingGone.top}")
            assertTrue(abs(focusedGone.top - focusedBefore.top) <= 1f && abs(focusedGone.left - focusedBefore.left) <= 1f,
                "the remote moves when the banner goes: $focusedBefore to $focusedGone")
            checkTitleBlockDoesNotCoverFirstRow(scene, "banner gone")
            checkNothingIsCutByBlock(scene, "banner gone")
        } finally { scene.close() }
    }
}
