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

    @Test fun providerTileLabelsNeverBreakInsideAWordAtEitherTextSize() {
        val categories = setOf("Movies & TV", "Anime", "Movies")
        val checked = categories + "Recommended" + choices.map { it.label } + "TMDB API key" + KEEP_SAVED_HINT
        for (surface in listOf(Surfaces.tv, Surfaces.tvLargeText)) {
            val labels = labelsOf(surface) {
                TvSourceIntegrationPage(providers, false, null, {}, {}, surface.widthDp / 1920f, "Parent")
            }.filter { it.first in checked }
            assertEquals(12, labels.count { it.first in categories }, "${surface.name}: $labels")
            assertEquals(12, labels.count { it.first in choices.map { choice -> choice.label } }, "${surface.name}: $labels")
            assertEquals(6, labels.count { it.first == "Recommended" }, "${surface.name}: $labels")
            assertSingleLineLabels(surface, labels)
        }
    }

    @Test fun xtreamTileLabelsNeverBreakInsideAWordAtEitherTextSize() {
        val tileLabels = setOf("Living room", "Bedroom", "Default live", "XXX filtered")
        for (surface in listOf(Surfaces.tv, Surfaces.tvLargeText)) {
            val scale = surface.widthDp / 1920f
            val integration = labelsOf(surface) {
                TvSourceIntegrations(SourceIntegrationSnapshot(), false, null, {}, { _, _ -> }, {}, scale,
                    remember { FocusRequester() }, remember { FocusRequester() }, "Parent", canManage = true,
                    connections = connections, defaultLive = 1, notice = null, xtreamCanManage = true, manageNote = "",
                    createXtream = { _, _, _, _, _ -> }, updateXtream = { _, _, _ -> }, replacePassword = { _, _ -> },
                    sync = {}, check = {}, setDefault = {}, removeXtream = {})
            }.filter { it.first in tileLabels }
            assertEquals(listOf("Default live", "XXX filtered"), integration.map { it.first }.filter { it !in setOf("Living room", "Bedroom") }.sorted(),
                "${surface.name}: $integration")
            assertSingleLineLabels(surface, integration)
            val list = labelsOf(surface) {
                TvXtreamConnections(connections, 1, false, null, null, true, "", scale,
                    remember { FocusRequester() }, remember { FocusRequester() }, request = {},
                    create = { _, _, _, _, _ -> }, update = { _, _, _ -> }, replacePassword = { _, _ -> },
                    sync = {}, setDefault = {}, remove = {})
            }.filter { it.first in tileLabels }
            assertEquals(1, list.count { it.first == "Default live" }, "${surface.name}: $list")
            assertSingleLineLabels(surface, list)
        }
    }

    private fun assertSingleLineLabels(surface: TestSurface, labels: List<Pair<String, TextLayoutResult>>) {
        assertTrue(labels.isNotEmpty(), "${surface.name}: no labels found")
        val broken = labels.mapNotNull { (label, layout) ->
            when {
                layout.lineCount > 1 -> {
                    val content = layout.layoutInput.text.text
                    val split = (1 until layout.lineCount).firstOrNull { line ->
                        val at = layout.getLineEnd(line - 1)
                        at in 1 until content.length && content[at - 1].isLetterOrDigit() && content[at].isLetterOrDigit()
                    }
                    "$label splits into ${layout.lineCount} lines" + (split?.let { " mid-word at line $it" } ?: "")
                }
                (0 until layout.lineCount).any { layout.isLineEllipsized(it) } || layout.multiParagraph.didExceedMaxLines -> "$label is ellipsized"
                else -> null
            }
        }
        assertTrue(broken.isEmpty(), "${surface.name}: $broken")
    }

    private fun labelsOf(surface: TestSurface, content: @Composable () -> Unit): List<Pair<String, TextLayoutResult>> {
        val scene = surface.scene(deterministicImages) { surface.Themed { content() } }
        return try {
            frames(scene)
            scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }.mapNotNull { node ->
                val label = text(node)
                if (label.isBlank()) return@mapNotNull null
                val layout = layout(node) ?: return@mapNotNull null
                label to layout
            }
        } finally { scene.close() }
    }

    private fun layout(node: SemanticsNode): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.singleOrNull()
    }

    private fun frames(scene: ImageComposeScene) = repeat(16) { scene.render(it * 16_666_667L).close() }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
