package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.FakeDownloads.Companion.GIB
import org.viptv.app.FakeDownloads.Companion.episode
import org.viptv.app.FakeDownloads.Companion.item
import org.viptv.app.connection.SourceGroups
import org.viptv.app.downloads.DOWNLOAD_NEEDS_CONVERSION
import org.viptv.app.downloads.DOWNLOAD_TORRENT_ONLY
import org.viptv.app.downloads.DownloadItem
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.sources.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DownloadSourcesUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val card = episode(1, 3)
    private val sources = PROVIDERS.mapIndexed { index, provider -> source("s${index + 1}", provider) }
    private val saved = item(card, DownloadState.Completed, done = 2 * GIB)
    private val saving = item(card, DownloadState.Downloading, done = GIB).copy(id = "other")
    private val groups = SourceGroups(bestMatches = listOf("s1"), bestMatchId = "s1")
    private var frame = 0L

    @Test fun aDownloadedSourceIsPinnedAboveBestMatchAndADownloadingOneShowsItsProgress() {
        val chosen = mutableListOf<String>()
        val scene = sources(forDownload = false, downloaded = mapOf("s3" to saved, "s2" to saving)) { chosen += it.id }
        try {
            val shown = texts(scene)
            val pinned = shown.indexOfFirst { it.equals(DOWNLOADED_HEADER, ignoreCase = true) }
            val best = shown.indexOfFirst { it.equals(BEST_MATCHES_HEADER, ignoreCase = true) }
            assertTrue(pinned in 0 until best, "Downloaded is pinned above Best matches: $shown")
            assertTrue(shown.indexOfFirst { it.contains("MediaFusion") } < shown.indexOfFirst { it.contains("Torrentio") },
                "the downloaded source is the first row: $shown")
            assertTrue(shown.any { it.contains(DOWNLOADED_BADGE) } && shown.any { it.contains("On this device · 2 GB") }, "$shown")
            assertTrue(nodes(scene).any { description(it) == "Downloading 50%" }, "the downloading source shows its progress")
            click(row(scene, "MediaFusion"))
            assertEquals(listOf("s3"), chosen, "the downloaded row stays selectable outside download mode")
        } finally { scene.close() }
    }

    @Test fun downloadModeDisablesTakenAndBlockedSourcesWithTheirReasons() {
        val chosen = mutableListOf<String>()
        val reason = "Needs the server to convert"
        val scene = sources(forDownload = true, downloaded = mapOf("s3" to saved, "s2" to saving),
            blocked = mapOf("s1" to null, "s4" to reason)) { chosen += it.id }
        try {
            val shown = texts(scene)
            assertTrue(CHOOSE_DOWNLOAD_SOURCE in shown, "$shown")
            assertTrue(shown.any { it.contains(reason) }, "a blocked source shows why: $shown")
            listOf("MediaFusion", "Comet", "Jackettio").forEach { name ->
                assertTrue(row(scene, name).config.contains(SemanticsProperties.Disabled), "$name must not be selectable")
            }
            assertFalse(row(scene, "Torrentio").config.contains(SemanticsProperties.Disabled))
            click(row(scene, "Torrentio"))
            assertEquals(listOf("s1"), chosen)
            assertTrue(nodes(scene).none { description(it) == SOURCE_MENU_TARGET_LABEL }, "download mode has no play menu")
        } finally { scene.close() }
    }

    @Test fun theSourceOfAnIncompleteDownloadSaysSoAndCanBePickedAgain() {
        val chosen = mutableListOf<String>()
        val scene = sources(forDownload = true, downloaded = mapOf("s3" to saved.copy(endsAtMillis = 6_480_000), "s2" to saving)) { chosen += it.id }
        try {
            val shown = texts(scene)
            assertTrue(shown.any { it.contains("Incomplete · ends at 1:48:00") }, "$shown")
            assertTrue(shown.none { it.contains("On this device") }, "$shown")
            assertTrue(row(scene, "Comet").config.contains(SemanticsProperties.Disabled))
            click(row(scene, "MediaFusion"))
            assertEquals(listOf("s3"), chosen)
        } finally { scene.close() }
    }

    @Test fun theBestSourceThatCanBeSavedIsTheRecommendedOne() {
        val ranked = SourceGroups(bestMatches = listOf("s1", "s2", "s3"), bestMatchId = "s1")
        for (reason in listOf(DOWNLOAD_NEEDS_CONVERSION, DOWNLOAD_TORRENT_ONLY)) {
            assertEquals(listOf("Comet"), recommended(ranked, blocked = mapOf("s1" to reason, "s2" to null)), reason)
            assertEquals(listOf("MediaFusion"), recommended(ranked, blocked = mapOf("s1" to reason, "s2" to reason)), reason)
        }
        assertEquals(listOf("Torrentio"), recommended(ranked, blocked = mapOf("s1" to null, "s2" to DOWNLOAD_NEEDS_CONVERSION)))
        assertEquals(listOf("Torrentio"), recommended(ranked, blocked = emptyMap(), forDownload = false))
    }

    @Test fun withEveryBestMatchBlockedTheNextSourceInTheListIsRecommended() {
        val blocked = mapOf("s1" to DOWNLOAD_NEEDS_CONVERSION, "s2" to DOWNLOAD_TORRENT_ONLY)
        assertEquals(listOf("MediaFusion"), recommended(SourceGroups(listOf("s1", "s2"), "s1"), blocked))
        val camera = sources.map { if (it.id == "s3") it.copy(release_type = "cam") else it }
        assertEquals(listOf("Jackettio"), recommended(SourceGroups(listOf("s1", "s2"), "s1"), blocked, camera))
    }

    @Test fun withNothingToSaveNoSourceIsRecommended() {
        val ranked = SourceGroups(listOf("s1", "s2"), "s1")
        assertEquals(emptyList(), recommended(ranked, sources.associate { it.id to DOWNLOAD_NEEDS_CONVERSION }))
        assertEquals(emptyList(), recommended(SourceGroups(), mapOf("s1" to DOWNLOAD_NEEDS_CONVERSION)))
    }

    @Test fun aFilterDoesNotMoveTheRecommendation() {
        val mixed = sources.map { if (it.id == "s2") it.copy(quality_height = 2160) else it }
        val scene = sources(forDownload = true, downloaded = emptyMap(), blocked = mapOf("s1" to DOWNLOAD_NEEDS_CONVERSION), listed = mixed,
            groups = SourceGroups(listOf("s1", "s2", "s3"), "s1")) {}
        try {
            assertEquals(listOf("Comet"), marked(scene))
            pick(scene, "Quality: All", "1080p")
            assertTrue(texts(scene).none { it.contains("Comet") }, "the filter hides the recommended source")
            assertEquals(emptyList(), marked(scene))
            pick(scene, "Quality: 1080p", "4K")
            assertEquals(listOf("Comet"), marked(scene))
        } finally { scene.close() }
    }

    private fun recommended(groups: SourceGroups, blocked: Map<String, String?>, listed: List<SourceCandidate> = sources, forDownload: Boolean = true): List<String> {
        val scene = sources(forDownload, downloaded = emptyMap(), blocked, listed, groups) {}
        return try { marked(scene) } finally { scene.close() }
    }

    private fun marked(scene: ImageComposeScene): List<String> = PROVIDERS.filter { name ->
        nodes(scene).any { node -> node.config.contains(SemanticsActions.OnClick) &&
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.let { name in it && BEST_MATCH_MARKER in it } }
    }

    private fun pick(scene: ImageComposeScene, trigger: String, option: String) {
        fun press(role: Role, label: String) {
            click(nodes(scene).first { node -> node.config.getOrNull(SemanticsProperties.Role) == role &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } })
            repeat(30) { scene.renderFrame(frame++ * 16_666_667L) }
        }
        press(Role.DropdownList, trigger)
        press(Role.RadioButton, option)
    }

    private fun source(id: String, provider: String) = SourceCandidate(id, "addon:${provider.lowercase()}", "$provider 1080p",
        "Severance.S01E03.1080p.WEB-DL-$provider", quality_height = 1080,
        presentation = SourcePresentation(provider_name = provider, size_bytes = 2 * GIB))

    private fun sources(forDownload: Boolean, downloaded: Map<String, DownloadItem>, blocked: Map<String, String?> = emptyMap(),
        listed: List<SourceCandidate> = sources, groups: SourceGroups = this.groups, choose: (SourceCandidate) -> Unit): ImageComposeScene {
        val scene = uiScene(1280, 1000) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                SourcesScreen(card, listed, false, null, choose, {}, groups = groups, forDownload = forDownload,
                    blockedSources = blocked, downloadedSources = downloaded)
            }
        } }
        scene.renderUntil(what = "the source rows") { texts(scene).any { it.contains("Jackettio") } }
        repeat(30) { scene.renderFrame(frame++ * 16_666_667L) }
        return scene
    }

    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun texts(scene: ImageComposeScene) = nodes(scene).map { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() }
    private fun description(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(", ").orEmpty()
    private fun row(scene: ImageComposeScene, provider: String) = nodes(scene).firstOrNull { node ->
        node.config.contains(SemanticsActions.OnClick) &&
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == provider }
    } ?: fail("no row for $provider")
    private fun click(node: SemanticsNode) { assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke()) }

    private companion object { val PROVIDERS = listOf("Torrentio", "Comet", "MediaFusion", "Jackettio") }
}
