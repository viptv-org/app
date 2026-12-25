package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.abs
import org.junit.Rule
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamRefreshCounts
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.settings.KEEP_SAVED_HINT
import org.viptv.app.features.settings.TvSourceIntegrationPage
import org.viptv.app.features.settings.TvSourceIntegrations
import org.viptv.app.features.settings.TvXtreamConnections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class TvTileLabelsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Label(val text: String, val node: SemanticsNode, val layout: TextLayoutResult)

    private val tv1080 = Surfaces.tv
    private val tv720 = TestSurface("tv-720", 640, 360, 2f, FormFactor.Television)
    private val tv1080Large = Surfaces.tvLargeText
    private val tv720Large = TestSurface("tv-720-large", 640, 360, 2f, FormFactor.Television, tvTextScale = 1.3f)
    private val surfaces = listOf(tv1080, tv720, tv1080Large, tv720Large)

    private val choices = listOf(
        "vidlink2" to "VidLink", "playimdb" to "PlayIMDb", "2dhive" to "2Dhive",
        "itachi" to "Itachi", "aniwaves" to "AniWaves", "reanime" to "ReAnime",
        "animekai" to "AnimeKai", "vidsrcsbs" to "VidSrcSbs", "cinewave" to "CineWave",
        "acermovies" to "AcerMovies", "allwish" to "AllWish", "cineby" to "Cineby",
    ).map { (id, label) -> SourceProviderChoice(id, label) }

    private val providers = SourceIntegrationSchema(
        "vsources", "VIPTV Sources", "Ready", runtime_enabled = true,
        credential_fields = listOf(SourceCredentialField("tmdb_api_key", "TMDB API key", required = true, secret = true)),
        connection_id = "vsources:7", provider_choices = choices,
    )

    private val connections = listOf(
        XtreamConnection(1, "Living room", XtreamScopes(true, true, true, true), true,
            XtreamRefresh("succeeded", null, counts = XtreamRefreshCounts(120, 340, 560))),
        XtreamConnection(2, "Bedroom", XtreamScopes(true, true, true, true, filterAdult = false), true,
            XtreamRefresh("succeeded", null, counts = XtreamRefreshCounts(12, 34, 56)), filterAdult = false),
    )

    @Test fun providerTileLabelsNeverBreakInsideAWordAndRowsKeepOneHeight() {
        val categories = setOf("Movies & TV", "Anime", "Movies")
        val tileLabels = categories + "Recommended" + choices.map { it.label }
        for (surface in surfaces) {
            val scene = sceneOf(surface) {
                TvSourceIntegrationPage(providers, false, null, {}, {}, surface.widthDp / 1920f, "Parent")
            }
            try {
                frames(scene)
                val all = labelsOf(scene)
                val labels = all.filter { it.text in tileLabels + "TMDB API key" + KEEP_SAVED_HINT }
                assertEquals(12, labels.count { it.text in categories }, "${surface.name}: ${labels.map { it.text }}")
                assertTrue(labels.any { it.text == "Movies & TV" }, "${surface.name}: the longest category label is missing")
                assertEquals(12, labels.count { it.text in choices.map { choice -> choice.label } }, "${surface.name}: ${labels.map { it.text }}")
                assertEquals(6, labels.count { it.text == "Recommended" }, "${surface.name}: ${labels.map { it.text }}")
                assertSingleLineLabels(surface, labels)
                val hint = all.first { it.text == KEEP_SAVED_HINT }
                val fieldLabel = all.filter { it.text == "TMDB API key" }.minBy { abs(it.node.boundsInRoot.top - hint.node.boundsInRoot.top) }
                assertSameBaseline(surface, "field label and hint", fieldLabel, hint)
                assertTileLabelsInsideTiles(surface, scene, all.filter { it.text in tileLabels })
                assertSameRowHeights(surface, scene)
            } finally { scene.close() }
        }
    }

    @Test fun xtreamTileLabelsNeverBreakInsideAWordAtEitherSizeAndTextScale() {
        val tileLabels = setOf("Living room", "Bedroom", "Default live", "XXX filtered")
        for (surface in surfaces) {
            val scale = surface.widthDp / 1920f
            sceneOf(surface) {
                TvSourceIntegrations(SourceIntegrationSnapshot(), true, false, null, {}, { _, _, _ -> }, {}, scale,
                    remember { FocusRequester() }, remember { FocusRequester() }, "Parent", canManage = true,
                    serverMode = true, connections = connections, connectionsError = null, defaultLive = 1, notice = null, xtreamCanManage = true, manageNote = "",
                    createXtream = { _, _, _, _, _, _ -> }, updateXtream = { _, _, _, _ -> }, replacePassword = { _, _, _ -> },
                    sync = {}, check = {}, setDefault = {}, removeXtream = {})
            }.use { scene ->
                frames(scene)
                val integration = labelsOf(scene).filter { it.text in tileLabels }
                assertEquals(listOf("Default live", "XXX filtered"),
                    integration.map { it.text }.filter { it !in setOf("Living room", "Bedroom") }.sorted(), "${surface.name}: ${integration.map { it.text }}")
                assertSingleLineLabels(surface, integration)
                assertSameBaseline(surface, "connection name and Default live",
                    integration.first { it.text == "Living room" }, integration.first { it.text == "Default live" })
            }
            sceneOf(surface) {
                TvXtreamConnections(connections, 1, false, null, null, true, "", scale,
                    remember { FocusRequester() }, remember { FocusRequester() }, request = {},
                    create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> }, replacePassword = { _, _, _ -> },
                    sync = {}, setDefault = {}, remove = {})
            }.use { scene ->
                frames(scene)
                val list = labelsOf(scene).filter { it.text in tileLabels }
                assertEquals(1, list.count { it.text == "Default live" }, "${surface.name}: ${list.map { it.text }}")
                assertSingleLineLabels(surface, list)
                assertSameBaseline(surface, "connection name and Default live",
                    list.first { it.text == "Living room" }, list.first { it.text == "Default live" })
            }
        }
    }

    private fun providerTiles(scene: ImageComposeScene) = nodesOf(scene).filter { node ->
        node.config.contains(SemanticsActions.OnClick) && choices.any { choice ->
            val label = text(node)
            label == choice.label || label.startsWith(choice.label + " ")
        }
    }

    private fun assertTileLabelsInsideTiles(surface: TestSurface, scene: ImageComposeScene, labels: List<Label>) {
        val tiles = providerTiles(scene)
        assertEquals(12, tiles.size, "${surface.name}: ${tiles.map { text(it) }}")
        val bounds = tiles.map { it.boundsInRoot }
        for (label in labels) {
            val node = label.node.boundsInRoot
            val tile = bounds.firstOrNull { it.contains(node.center) }
            assertTrue(tile != null, "${surface.name}: '${label.text}' at $node is outside every provider tile")
            assertTrue(tile!!.left <= node.left + 1f && tile.right >= node.right - 1f &&
                tile.top <= node.top + 1f && tile.bottom >= node.bottom - 1f,
                "${surface.name}: '${label.text}' at $node is cut off by tile bounds $tile")
        }
    }

    private fun assertSameRowHeights(surface: TestSurface, scene: ImageComposeScene) {
        val tiles = providerTiles(scene)
        assertEquals(12, tiles.size, "${surface.name}: ${tiles.map { text(it) }}")
        val rows = mutableListOf<MutableList<SemanticsNode>>()
        for (node in tiles.sortedBy { it.boundsInRoot.top }) {
            val row = rows.lastOrNull()
            if (row != null && abs(row.first().boundsInRoot.top - node.boundsInRoot.top) <= 1f) row += node
            else rows += mutableListOf(node)
        }
        assertEquals(4, rows.size, "${surface.name}: ${rows.size} tile rows")
        rows.forEachIndexed { index, row ->
            assertEquals(3, row.size, "${surface.name}: row $index has ${row.size} tiles")
            val heights = row.map { it.boundsInRoot.height }
            val bottoms = row.map { it.boundsInRoot.bottom }
            assertTrue(heights.max() - heights.min() <= 1f && bottoms.max() - bottoms.min() <= 1f,
                "${surface.name}: row $index tiles do not share one height ($heights)")
        }
    }

    private fun assertSameBaseline(surface: TestSurface, what: String, first: Label, second: Label) {
        val firstBaseline = first.node.boundsInRoot.top + first.layout.firstBaseline
        val secondBaseline = second.node.boundsInRoot.top + second.layout.firstBaseline
        assertTrue(abs(firstBaseline - secondBaseline) <= 1f,
            "${surface.name}: $what baselines differ by ${abs(firstBaseline - secondBaseline)}px " +
                "('${first.text}' $firstBaseline vs '${second.text}' $secondBaseline)")
    }

    private fun assertSingleLineLabels(surface: TestSurface, labels: List<Label>) {
        assertTrue(labels.isNotEmpty(), "${surface.name}: no labels found")
        val broken = labels.mapNotNull { label ->
            val layout = label.layout
            when {
                layout.lineCount > 1 -> {
                    val content = layout.layoutInput.text.text
                    val split = (1 until layout.lineCount).firstOrNull { line ->
                        val at = layout.getLineEnd(line - 1)
                        at in 1 until content.length && content[at - 1].isLetterOrDigit() && content[at].isLetterOrDigit()
                    }
                    "${label.text} splits into ${layout.lineCount} lines" + (split?.let { " mid-word at line $it" } ?: "")
                }
                (0 until layout.lineCount).any { layout.isLineEllipsized(it) } || layout.multiParagraph.didExceedMaxLines -> "${label.text} is ellipsized"
                layout.overflowsWidth() -> "${label.text} overflows width"
                layout.size.height + 1f < layout.multiParagraph.height -> "${label.text} is vertically cut"
                else -> null
            }
        }
        assertTrue(broken.isEmpty(), "${surface.name}: $broken")
    }

    private fun sceneOf(surface: TestSurface, content: @Composable () -> Unit): ImageComposeScene =
        surface.scene(deterministicImages) { surface.Themed { content() } }

    private inline fun <T> ImageComposeScene.use(block: (ImageComposeScene) -> T): T = try { block(this) } finally { close() }

    private fun labelsOf(scene: ImageComposeScene): List<Label> =
        scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }.mapNotNull { node ->
            val label = text(node)
            if (label.isBlank()) return@mapNotNull null
            val layout = layout(node) ?: return@mapNotNull null
            Label(label, node, layout)
        }

    private fun layout(node: SemanticsNode): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.singleOrNull()
    }

    private fun frames(scene: ImageComposeScene) = repeat(16) { scene.render(it * 16_666_667L).close() }
    private fun nodesOf(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
