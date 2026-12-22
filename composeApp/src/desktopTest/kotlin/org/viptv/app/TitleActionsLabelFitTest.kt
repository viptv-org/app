@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.downloads.DownloadItem
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.details.DetailsScreen
import org.viptv.app.features.downloads.LocalDownloadActions
import org.viptv.app.features.downloads.LocalDownloadIndex
import org.viptv.app.features.downloads.rememberDownloadIndex
import org.viptv.app.state.PendingMutations
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.CardMetadata
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertTrue

class TitleActionsLabelFitTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val movie = Card(MediaIdentity("tt-movie", "movie", emptyList()), provider_id = "addon:cinemeta",
        title = "Arrival", badges = emptyList(), direct_play = true,
        metadata = CardMetadata(year = 2016, runtime_minutes = 116))
    private val series = Card(MediaIdentity("tt-series", "series", emptyList()), provider_id = "addon:cinemeta",
        title = "Severance", badges = emptyList(), direct_play = true)
    private val episode = Card(MediaIdentity("tt-series:1:1", "series", emptyList(), EpisodeCoordinates("aired", 1, 1)),
        parent_identity = series.identity, provider_id = "addon:cinemeta", title = "Good News About Hell", badges = emptyList(),
        direct_play = true)

    private class Case(val name: String, val card: Card, val episodes: List<Card> = emptyList(), val item: DownloadItem? = null,
        val fraction: Double? = null, val requested: Boolean = false, val saved: Boolean = false, val pending: Boolean = false,
        val expected: Set<String>)

    private fun downloadItem(card: Card, state: DownloadState, fraction: Double? = null): DownloadItem {
        val total = 1_000L
        return FakeDownloads.item(card, state, done = fraction?.let { (total * it).toLong() } ?: 0L, total = total)
    }

    private fun cases(): List<Case> {
        val result = mutableListOf<Case>()
        for (saved in listOf(false, true)) result += Case(
            name = "my list ${if (saved) "saved" else "unsaved"} $saved",
            card = movie, saved = saved, expected = setOf("My List", "Download"))
        result += Case(name = "my list pending", card = movie, pending = true, expected = setOf("Saving…", "Download"))
        result += Case(name = "download requested", card = movie, requested = true, expected = setOf("My List", "Queued"))
        result += Case(name = "download queued", card = movie, item = downloadItem(movie, DownloadState.Queued),
            expected = setOf("My List", "Queued"))
        result += Case(name = "download resolving", card = movie, item = downloadItem(movie, DownloadState.Resolving),
            expected = setOf("My List", "0%"))
        result += Case(name = "download 42%", card = movie, item = downloadItem(movie, DownloadState.Downloading, 0.42),
            expected = setOf("My List", "42%"))
        result += Case(name = "download 100%", card = movie, item = downloadItem(movie, DownloadState.Downloading, 1.0),
            expected = setOf("My List", "100%"))
        for (state in listOf(DownloadState.Paused, DownloadState.WaitingForNetwork, DownloadState.WaitingForSpace)) {
            result += Case(name = "download halted $state", card = movie, item = downloadItem(movie, state, 0.42),
                expected = setOf("My List", "42%"))
        }
        result += Case(name = "download completed", card = movie, item = downloadItem(movie, DownloadState.Completed),
            expected = setOf("My List", "Downloaded"))
        result += Case(name = "download failed", card = movie, item = downloadItem(movie, DownloadState.Failed),
            expected = setOf("My List", "Download"))
        result += Case(name = "series download", card = series, episodes = listOf(episode), expected = setOf("My List", "Download"))
        return result
    }

    @Test fun everyTitleActionLabelFitsEveryPhoneWidthAndFontScale() {
        val failures = mutableListOf<String>()
        for (case in cases()) for (width in listOf(320, 360, 393, 411)) for (scale in listOf(1f, 1.3f)) {
            check(case, width, scale, failures)
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private fun check(case: Case, width: Int, scale: Float, failures: MutableList<String>) {
        val fake = FakeDownloads(listOfNotNull(case.item))
        val actions = fake.actions()
        if (case.requested) actions.title(case.card)
        val mutations = if (case.pending) PendingMutations().starting(saveTarget(case.card)) else PendingMutations()
        val detail = DetailSnapshot(case.card, episodes = case.episodes, seasons = emptyList())
        val scene = ImageComposeScene(width, 900, Density(1f, scale)) {
            CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(pending = mutations)) {
                ViptvTheme(false) {
                    val index = rememberDownloadIndex(actions)
                    CompositionLocalProvider(LocalDownloadActions provides actions, LocalDownloadIndex provides index) {
                        Box(Modifier.fillMaxSize().background(Palette.background)) {
                            DetailsScreen(detail, busy = false, error = null, back = {}, sources = {}, saved = case.saved)
                        }
                    }
                }
            }
        }
        val where = "${case.name} at ${width}dp x$scale"
        try {
            repeat(20) { scene.render((it + 1) * 16_666_667L).close() }
            val nodes = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            for (expected in case.expected) {
                val matches = nodes.filter { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == expected &&
                        node.config.contains(SemanticsActions.GetTextLayoutResult)
                }
                if (matches.isEmpty()) {
                    failures += "$where: no layout for \"$expected\""
                    continue
                }
                for (node in matches) {
                    val layout = node.layout()
                    if (layout == null) {
                        failures += "$where: cannot read layout for \"$expected\""
                        continue
                    }
                    val problems = buildList {
                        if (layout.lineCount != 1) add("wraps onto ${layout.lineCount} lines")
                        if (layout.multiParagraph.didExceedMaxLines) add("exceeds max lines")
                        if ((0 until layout.lineCount).any { layout.isLineEllipsized(it) }) add("is ellipsized")
                        if (layout.multiParagraph.intrinsics.maxIntrinsicWidth > layout.size.width + 1f)
                            add("needs ${layout.multiParagraph.intrinsics.maxIntrinsicWidth}px, has ${layout.size.width}px")
                        if (layout.size.height < layout.multiParagraph.height - 1f)
                            add("cut vertically ${layout.size.height} of ${layout.multiParagraph.height}")
                    }
                    if (problems.isNotEmpty()) failures += "$where: \"$expected\" ${problems.joinToString(", ")}"
                }
            }
            val actionLabels = nodes.filter { node ->
                val label = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
                label in case.expected && node.config.contains(SemanticsActions.GetTextLayoutResult)
            }
            val overlapped = actionLabels.flatMap { a -> actionLabels.filter { b -> a !== b }.map { b -> a to b } }
                .filter { (a, b) -> a.boundsInRoot.overlaps(b.boundsInRoot) }
            if (overlapped.isNotEmpty()) failures += "$where: action labels overlap"
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.layout(): TextLayoutResult? {
        val results = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.singleOrNull()
    }
}
