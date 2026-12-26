@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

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
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.OfflineStatus
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.components.TvOfflineBanner
import org.viptv.app.components.TITLE_LOGO_TAG
import org.viptv.app.connection.Profile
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
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

data class TitleOverlapCase(val banner: Boolean, val failure: Boolean, val description: Boolean, val textScale: Float) {
    override fun toString() = listOf(
        if (banner) "banner" else "no-banner",
        if (failure) "failure" else "no-failure",
        if (description) "description" else "no-description",
        "text-$textScale",
    ).joinToString(" ")
}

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

    private fun card(id: String, title: String, description: String?) = Card(MediaIdentity(id, "movie", emptyList()), provider_id = "fixture",
        title = title, badges = emptyList(), description = description,
        metadata = CardMetadata(year = 2024, runtime_minutes = 104, genres = listOf("Drama")))

    private fun snapshot(description: String?): Pair<HomeSnapshot, Card> {
        val first = card("p1", "Harbor Lights 1", description)
        val row = HomeRow(id = "popular", title = "Popular", provider_id = "fixture", state = RowState.READY,
            cards = listOf(first) + listOf(2, 3, 4).map { card("p$it", "Harbor Lights $it", description) })
        return HomeSnapshot(Scope("server", "owner", "12", 1), 1, hero = first, featured = listOf(first), rows = listOf(row), complete = true) to first
    }

    private fun failures(first: Card, failed: Boolean) = if (!failed) PendingMutations() else PendingMutations(mapOf(
        saveTarget(first) to PendingMutation(MutationPhase.Failed,
            WriteFailure("Could not reach your server. Check the connection and try again.", FailureKind.NoAnswer))))

    private fun scene(surface: TestSurface, snapshot: HomeSnapshot, showBanner: () -> Boolean, mutations: PendingMutations) =
        surface.scene(deterministicImages) { surface.Themed {
            CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(mutations)) {
                Column(Modifier.fillMaxSize()) {
                    if (showBanner()) TvOfflineBanner(OfflineStatus(OfflineCause.ServerUnreachable, retry = {}), null)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        TvHomeScreen(snapshot, open = {}, play = {}, retry = {}, navigate = {}, profile = Profile("12", "Parent", null), busy = false)
                    }
                }
            }
        } }

    private fun ImageComposeScene.nodes(): List<SemanticsNode> = semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }

    private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() +
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun ImageComposeScene.renderFrames(from: Long, count: Int): Long {
        var frame = from
        repeat(count) { renderFrame((frame++) * FRAME_NANOS) }
        return frame
    }

    private fun ImageComposeScene.focusFirstCard(from: Long): Long {
        val shown = renderUntil(from = from, what = "the first row's first card") {
            nodes().any { node -> texts(node).any { it.contains("Harbor Lights 1") } && node.config.contains(SemanticsActions.RequestFocus) }
        }
        val ready = renderUntil(from = shown, what = "the page's initial focus") {
            nodes().any { it.config.getOrNull(SemanticsProperties.Focused) == true }
        }
        val first = nodes().first { node -> texts(node).any { it.contains("Harbor Lights 1") } && node.config.contains(SemanticsActions.RequestFocus) }
        assertTrue(first.config[SemanticsActions.RequestFocus].action?.invoke() == true, "Harbor Lights 1 takes focus")
        val browsing = renderUntil(from = ready, what = "the first card focused while browsing") {
            nodes().any { node -> node.config.getOrNull(SemanticsProperties.Focused) == true && texts(node).any { it.contains("Harbor Lights 1") } } &&
                nodes().any { node -> texts(node).any { it == "Popular" } }
        }
        return renderFrames(browsing, 60)
    }

    private fun ImageComposeScene.heading(): SemanticsNode =
        nodes().first { node -> texts(node).any { it == "Popular" } }

    private fun ImageComposeScene.titleBlockNodes(): List<SemanticsNode> {
        val metadata = setOf("2024", "·", "1h 44m", "Drama")
        return nodes().filter { node ->
            node.config.getOrNull(SemanticsProperties.TestTag) == TITLE_LOGO_TAG ||
                texts(node).any { it == "Harbor Lights 1" || it == descriptionText || it in metadata }
        }
    }

    private fun checkTitleBlockDoesNotCoverFirstRow(scene: ImageComposeScene, label: String) {
        val heading = scene.heading().boundsInRoot
        val block = scene.titleBlockNodes()
        for (node in block) {
            val bounds = node.boundsInRoot
            assertTrue(bounds.bottom <= heading.top + .5f,
                "$label: '${texts(node).joinToString(" ").ifBlank { "title logo" }}' ends at ${bounds.bottom} over the first row heading at ${heading.top}")
        }
    }

    private fun capture(scene: ImageComposeScene, case: TitleOverlapCase, dir: String, frame: Long) {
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
    }

    @Test @Each("cases") fun theTitleBlockNeverCoversTheFirstRowHeading(case: TitleOverlapCase) {
        val surface = TestSurface("tv-${case.textScale}", 960, 540, 2f, FormFactor.Television, tvTextScale = case.textScale)
        val (snapshot, first) = snapshot(if (case.description) descriptionText else null)
        val scene = scene(surface, snapshot, { case.banner }, failures(first, case.failure))
        try {
            var frame = scene.focusFirstCard(0)
            System.getenv("VIPTV_TITLE_OVERLAP_CAPTURE")?.let { dir ->
                frame = scene.renderFrames(frame, 1)
                capture(scene, case, dir, frame)
            }
            checkTitleBlockDoesNotCoverFirstRow(scene, case.toString())
        } finally { scene.close() }
    }

    @Test fun theRowAndTheRemoteStayStillWhenTheBannerComesAndGoes() {
        val surface = TestSurface("tv-1.3", 960, 540, 2f, FormFactor.Television, tvTextScale = 1.3f)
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
            banner = false
            frame = scene.renderFrames(frame, 2)
            val headingGone = settled({ scene.heading().boundsInRoot }, { scene.heading().id })
            val focusedGone = settled({ scene.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.boundsInRoot },
                { scene.nodes().first { it.config.getOrNull(SemanticsProperties.Focused) == true }.id })
            assertTrue(abs(headingGone.top - headingBefore.top) <= 1f, "the row jumps when the banner goes: ${headingBefore.top} to ${headingGone.top}")
            assertTrue(abs(focusedGone.top - focusedBefore.top) <= 1f && abs(focusedGone.left - focusedBefore.left) <= 1f,
                "the remote moves when the banner goes: $focusedBefore to $focusedGone")
            checkTitleBlockDoesNotCoverFirstRow(scene, "banner gone")
        } finally { scene.close() }
    }
}
